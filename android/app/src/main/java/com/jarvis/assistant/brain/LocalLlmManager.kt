package com.jarvis.assistant.brain

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

enum class ModelPreset(
    val label: String,
    val fileName: String,
    val url: String,
    val requiresHfToken: Boolean
) {
    GEMMA3N_E2B_Q4(
        label = "Gemma 3n E2B (Best, int4)",
        fileName = "gemma-3n-E2B-it-int4.task",
        url = "https://huggingface.co/google/gemma-3n-E2B-it-litert-preview/resolve/main/gemma-3n-E2B-it-int4.task",
        requiresHfToken = true
    ),
    GEMMA3_1B_Q4(
        label = "Gemma 3 1B (Fast, int4)",
        fileName = "Gemma3-1B-IT_multi-prefill-seq_q4_ekv2048.task",
        url = "https://huggingface.co/litert-community/Gemma3-1B-IT/resolve/main/Gemma3-1B-IT_multi-prefill-seq_q4_ekv2048.task",
        requiresHfToken = true
    ),
    QWEN25_15B_Q8(
        label = "Qwen 2.5 1.5B (No token)",
        fileName = "Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.task",
        url = "https://huggingface.co/litert-community/Qwen2.5-1.5B-Instruct/resolve/main/Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.task",
        requiresHfToken = false
    )
}

sealed class LocalModelState {
    data object NotInstalled : LocalModelState()
    data class Downloading(val progress: Float, val downloadedMb: Long, val totalMb: Long) : LocalModelState()
    data object Importing : LocalModelState()
    data class Ready(val fileName: String, val sizeMb: Long) : LocalModelState()
    data class Error(val message: String) : LocalModelState()
}

class LocalLlmManager(private val context: Context) {

    private val modelsDir = File(context.filesDir, "models").apply { mkdirs() }
    private val prefs = context.getSharedPreferences("jarvis_llm", Context.MODE_PRIVATE)
    private val inferenceMutex = Mutex()
    private val idleScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var llmInference: LlmInference? = null
    private var loadedModelPath: String? = null
    private var activeDownloadJob: Job? = null
    private var idleUnloadJob: Job? = null

    private val downloadClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val _state = MutableStateFlow<LocalModelState>(LocalModelState.NotInstalled)
    val state: StateFlow<LocalModelState> = _state

    init {
        refreshState()
    }

    fun getHfToken(): String = prefs.getString(KEY_HF_TOKEN, "").orEmpty()

    fun saveHfToken(token: String) {
        prefs.edit().putString(KEY_HF_TOKEN, token.trim()).apply()
    }

    fun refreshState() {
        val activeFile = getActiveModelFile()
        _state.value = if (activeFile != null && activeFile.exists() && activeFile.length() > 1_000_000L) {
            LocalModelState.Ready(
                fileName = activeFile.name,
                sizeMb = activeFile.length() / (1024L * 1024L)
            )
        } else {
            LocalModelState.NotInstalled
        }
    }

    private fun getActiveModelFile(): File? {
        val savedName = prefs.getString(KEY_ACTIVE_MODEL, null)
        if (!savedName.isNullOrBlank()) {
            val f = File(modelsDir, savedName)
            if (f.exists()) return f
        }
        return modelsDir.listFiles()
            ?.firstOrNull { it.isFile && (it.name.endsWith(".task") || it.name.endsWith(".bin") || it.name.endsWith(".litertlm")) }
    }

    suspend fun downloadModel(preset: ModelPreset = ModelPreset.GEMMA3_1B_Q4) = coroutineScope {
        if (_state.value is LocalModelState.Downloading) return@coroutineScope
        val token = getHfToken()
        if (preset.requiresHfToken && token.isBlank()) {
            _state.value = LocalModelState.Error("Enter your HuggingFace token first (with Gemma 3 license accepted).")
            return@coroutineScope
        }

        activeDownloadJob?.cancel()
        activeDownloadJob = launch(Dispatchers.IO) {
            val targetFile = File(modelsDir, preset.fileName)
            val tempFile = File(modelsDir, "${preset.fileName}.part")
            try {
                _state.value = LocalModelState.Downloading(0f, 0L, 0L)
                val reqBuilder = Request.Builder().url(preset.url)
                if (token.isNotBlank()) {
                    reqBuilder.header("Authorization", "Bearer $token")
                }
                downloadClient.newCall(reqBuilder.build()).execute().use { response ->
                    if (response.code == 401 || response.code == 403) {
                        _state.value = LocalModelState.Error(
                            "Access denied (HTTP ${response.code}). Verify your HF token and accept the Gemma 3 license on HuggingFace."
                        )
                        return@launch
                    }
                    if (!response.isSuccessful) {
                        _state.value = LocalModelState.Error("Download failed (HTTP ${response.code})")
                        return@launch
                    }
                    val body = response.body ?: run {
                        _state.value = LocalModelState.Error("Empty response body")
                        return@launch
                    }
                    val totalBytes = body.contentLength()
                    val totalMb = if (totalBytes > 0) totalBytes / (1024L * 1024L) else 0L
                    var downloadedBytes = 0L

                    body.byteStream().use { input ->
                        FileOutputStream(tempFile).use { output ->
                            val buffer = ByteArray(64 * 1024)
                            var lastEmit = 0L
                            while (isActive) {
                                val read = input.read(buffer)
                                if (read == -1) break
                                output.write(buffer, 0, read)
                                downloadedBytes += read
                                val now = System.currentTimeMillis()
                                if (now - lastEmit > 250L) {
                                    lastEmit = now
                                    val progress = if (totalBytes > 0) {
                                        (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                                    } else {
                                        0f
                                    }
                                    _state.value = LocalModelState.Downloading(
                                        progress = progress,
                                        downloadedMb = downloadedBytes / (1024L * 1024L),
                                        totalMb = totalMb
                                    )
                                }
                            }
                        }
                    }

                    if (!isActive) {
                        tempFile.delete()
                        refreshState()
                        return@launch
                    }

                    if (targetFile.exists()) targetFile.delete()
                    if (!tempFile.renameTo(targetFile)) {
                        _state.value = LocalModelState.Error("Failed to save downloaded model")
                        return@launch
                    }
                    closeInference()
                    prefs.edit().putString(KEY_ACTIVE_MODEL, targetFile.name).apply()
                    refreshState()
                }
            } catch (e: Exception) {
                tempFile.delete()
                _state.value = LocalModelState.Error(e.message ?: "Download error")
            }
        }
    }

    fun cancelDownload() {
        activeDownloadJob?.cancel()
        activeDownloadJob = null
        refreshState()
    }

    suspend fun importFromUri(uri: Uri) = withContext(Dispatchers.IO) {
        try {
            _state.value = LocalModelState.Importing
            val fileName = resolveFileName(uri) ?: "imported_model.task"
            if (!fileName.endsWith(".task") && !fileName.endsWith(".bin") && !fileName.endsWith(".litertlm")) {
                _state.value = LocalModelState.Error("Please select a .task, .litertlm, or .bin model file")
                return@withContext
            }
            val destFile = File(modelsDir, fileName)
            val tempFile = File(modelsDir, "$fileName.part")
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(tempFile).use { output ->
                    input.copyTo(output, bufferSize = 64 * 1024)
                }
            } ?: run {
                _state.value = LocalModelState.Error("Could not read selected file")
                return@withContext
            }

            if (tempFile.length() < 1_000_000L) {
                tempFile.delete()
                _state.value = LocalModelState.Error("Selected file is too small to be a valid model")
                return@withContext
            }

            if (destFile.exists()) destFile.delete()
            tempFile.renameTo(destFile)
            closeInference()
            prefs.edit().putString(KEY_ACTIVE_MODEL, destFile.name).apply()
            refreshState()
        } catch (e: Exception) {
            _state.value = LocalModelState.Error(e.message ?: "Import failed")
        }
    }

    suspend fun deleteModel() = withContext(Dispatchers.IO) {
        closeInference()
        modelsDir.listFiles()?.forEach { it.delete() }
        prefs.edit().remove(KEY_ACTIVE_MODEL).apply()
        refreshState()
    }

    fun getActiveModelLabel(): String {
        val fileName = getActiveModelFile()?.name ?: return "Local AI"
        return when {
            fileName.contains("gemma-3n", ignoreCase = true) -> "Gemma 3n"
            fileName.contains("gemma3", ignoreCase = true) -> "Gemma 3"
            fileName.contains("qwen", ignoreCase = true) -> "Qwen 2.5"
            else -> fileName.substringBeforeLast('.')
        }
    }

    suspend fun generate(
        prompt: String,
        history: List<Pair<String, String>> = emptyList()
    ): String? = withContext(Dispatchers.IO) {
        val modelFile = getActiveModelFile() ?: return@withContext null
        idleUnloadJob?.cancel()
        inferenceMutex.withLock {
            try {
                if (llmInference == null || loadedModelPath != modelFile.absolutePath) {
                    try {
                        llmInference?.close()
                    } catch (_: Throwable) {
                    }
                    llmInference = createInferenceWithGpuFallback(modelFile.absolutePath)
                    loadedModelPath = modelFile.absolutePath
                }
                val formatted = buildSafePrompt(prompt, history)
                llmInference?.generateResponse(formatted)?.trim()?.takeIf { it.isNotBlank() }
            } catch (oom: OutOfMemoryError) {
                try {
                    llmInference?.close()
                } catch (_: Throwable) {
                }
                llmInference = null
                loadedModelPath = null
                "Local model ran out of memory. Try a smaller model or Gemini API fallback."
            } catch (t: Throwable) {
                try {
                    llmInference?.close()
                } catch (_: Throwable) {
                }
                llmInference = null
                loadedModelPath = null
                "Local model error: ${t.message ?: "inference reset"}"
            } finally {
                scheduleIdleUnload()
            }
        }
    }

    private fun buildSafePrompt(prompt: String, history: List<Pair<String, String>>): String {
        val header = "You are Jarvis, a concise personal assistant on Android.\n\n"
        val footer = "User: $prompt\nAssistant:"
        val budgetForHistory = (MAX_PROMPT_CHARS - header.length - footer.length).coerceAtLeast(0)
        val recentHistory = history.takeLast(3)
        val historyBlock = buildString {
            for ((u, a) in recentHistory) {
                val entry = "User: ${u.take(180)}\nAssistant: ${a.take(220)}\n"
                if (length + entry.length <= budgetForHistory) {
                    append(entry)
                }
            }
        }
        val combined = "$header$historyBlock$footer"
        return if (combined.length > MAX_PROMPT_CHARS) {
            // Preserve the header/instructions and tail of the user prompt rather than chopping instructions
            val maxTail = (MAX_PROMPT_CHARS - header.length).coerceAtLeast(256)
            header + footer.take(maxTail)
        } else {
            combined
        }
    }

    private fun scheduleIdleUnload() {
        idleUnloadJob?.cancel()
        idleUnloadJob = idleScope.launch {
            delay(IDLE_UNLOAD_MS)
            closeInference()
        }
    }

    private fun createInferenceWithGpuFallback(modelPath: String): LlmInference {
        return try {
            val gpuOptions = LlmInference.LlmInferenceOptions.builder()
                .setModelPath(modelPath)
                .setMaxTokens(MAX_CONTEXT_TOKENS)
                .setPreferredBackend(LlmInference.Backend.GPU)
                .build()
            LlmInference.createFromOptions(context.applicationContext, gpuOptions)
        } catch (_: Throwable) {
            val cpuOptions = LlmInference.LlmInferenceOptions.builder()
                .setModelPath(modelPath)
                .setMaxTokens(MAX_CONTEXT_TOKENS)
                .setPreferredBackend(LlmInference.Backend.CPU)
                .build()
            LlmInference.createFromOptions(context.applicationContext, cpuOptions)
        }
    }

    private suspend fun closeInference() {
        inferenceMutex.withLock {
            try {
                llmInference?.close()
            } catch (_: Exception) {
            }
            llmInference = null
            loadedModelPath = null
        }
    }

    private fun resolveFileName(uri: Uri): String? {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) return cursor.getString(idx)
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')
    }

    companion object {
        private const val KEY_ACTIVE_MODEL = "active_model_name"
        private const val KEY_HF_TOKEN = "hf_token"
        private const val MAX_CONTEXT_TOKENS = 2048
        private const val MAX_PROMPT_CHARS = 3200
        private const val IDLE_UNLOAD_MS = 180_000L
    }
}
