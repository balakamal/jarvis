package com.jarvis.assistant.audio

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.PowerManager
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import kotlin.math.sqrt

enum class HotwordMode(val label: String) {
    OFF("Off"),
    SCREEN_ON_ONLY("Screen-On Only"),
    ALWAYS_ON("Always On")
}

sealed class HotwordState {
    data object ModelMissing : HotwordState()
    data class Downloading(val progress: Float) : HotwordState()
    data object Ready : HotwordState()
    data object Listening : HotwordState()
    data object Paused : HotwordState()
    data class Error(val message: String) : HotwordState()
}

/**
 * Offline wake-word detector using Vosk grammar-restricted KWS on the phone's VOICE_RECOGNITION mic.
 * Defaults to OFF to save battery; supports Screen-On Only, Always On, and custom wake words.
 */
class HotwordManager(
    private val context: Context,
    private val onWakeDetected: () -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private val modelDir = File(context.filesDir, "vosk-model")

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val _state = MutableStateFlow<HotwordState>(HotwordState.ModelMissing)
    val state: StateFlow<HotwordState> = _state

    private var voskModel: Model? = null
    private var listenJob: Job? = null
    private var downloadJob: Job? = null
    private var screenReceiverRegistered = false

    @Volatile
    private var pausedForCommand = false

    @Volatile
    private var lastTriggerMs = 0L

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (getMode() != HotwordMode.SCREEN_ON_ONLY) return
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> stopListening()
                Intent.ACTION_SCREEN_ON -> startListening()
            }
        }
    }

    init {
        refreshModelState()
        registerScreenReceiver()
    }

    private fun registerScreenReceiver() {
        if (screenReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                context.registerReceiver(screenReceiver, filter)
            }
            screenReceiverRegistered = true
        } catch (e: Exception) {
            Log.w(TAG, "Failed to register screen receiver: ${e.message}")
        }
    }

    fun getMode(): HotwordMode {
        val raw = prefs.getString(KEY_MODE, null)
        return HotwordMode.entries.firstOrNull { it.name == raw } ?: HotwordMode.OFF
    }

    fun setMode(mode: HotwordMode) {
        prefs.edit()
            .putString(KEY_MODE, mode.name)
            .putBoolean(KEY_ENABLED, mode != HotwordMode.OFF)
            .apply()
        if (mode == HotwordMode.OFF) {
            stopListening()
        } else if (mode == HotwordMode.SCREEN_ON_ONLY && powerManager?.isInteractive == false) {
            stopListening()
        } else {
            startListening()
        }
    }

    fun isEnabled(): Boolean = getMode() != HotwordMode.OFF

    fun setEnabled(enabled: Boolean) {
        setMode(if (enabled) HotwordMode.SCREEN_ON_ONLY else HotwordMode.OFF)
    }

    fun getWakeWord(): String {
        val saved = prefs.getString(KEY_WAKE_WORD, DEFAULT_WAKE_WORD).orEmpty()
        return sanitizeWakeWord(saved)
    }

    /** Derives a capitalized display name from the current wake phrase (e.g. "hey friday" -> "Friday"). */
    fun getAssistantDisplayName(): String {
        val stripped = getWakeWord().replace(Regex("^hey\\s+"), "").trim().ifBlank { DEFAULT_WAKE_WORD }
        return stripped.split(" ")
            .filter { it.isNotBlank() }
            .joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
    }

    fun setWakeWord(phrase: String) {
        val clean = sanitizeWakeWord(phrase)
        prefs.edit().putString(KEY_WAKE_WORD, clean).apply()
        if (listenJob?.isActive == true) {
            stopListening()
            startListening()
        }
    }

    private fun sanitizeWakeWord(raw: String): String {
        val cleaned = raw.lowercase()
            .replace(Regex("[^a-z\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return cleaned.ifBlank { DEFAULT_WAKE_WORD }
    }

    fun isModelInstalled(): Boolean {
        val amDir = File(modelDir, "am")
        val confDir = File(modelDir, "conf")
        return modelDir.exists() && amDir.exists() && confDir.exists()
    }

    fun refreshModelState() {
        if (isModelInstalled()) {
            if (_state.value is HotwordState.ModelMissing || _state.value is HotwordState.Downloading) {
                _state.value = HotwordState.Ready
            }
        } else if (_state.value !is HotwordState.Downloading) {
            _state.value = HotwordState.ModelMissing
        }
    }

    fun downloadModel() {
        if (_state.value is HotwordState.Downloading) return
        downloadJob?.cancel()
        downloadJob = scope.launch {
            val zipFile = File(context.cacheDir, "vosk-small-en.zip")
            val tempExtract = File(context.filesDir, "vosk-model-tmp")
            try {
                _state.value = HotwordState.Downloading(0f)
                val req = Request.Builder().url(MODEL_URL).build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        _state.value = HotwordState.Error("Download failed (${resp.code})")
                        return@launch
                    }
                    val body = resp.body ?: throw IllegalStateException("Empty response")
                    val total = body.contentLength().coerceAtLeast(1L)
                    var downloaded = 0L
                    body.byteStream().use { input ->
                        FileOutputStream(zipFile).use { out ->
                            val buf = ByteArray(16 * 1024)
                            while (isActive) {
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                downloaded += n
                                _state.value = HotwordState.Downloading((downloaded.toFloat() / total).coerceIn(0f, 0.95f))
                            }
                        }
                    }
                }

                if (tempExtract.exists()) tempExtract.deleteRecursively()
                tempExtract.mkdirs()

                ZipInputStream(BufferedInputStream(zipFile.inputStream())).use { zis ->
                    var entry = zis.nextEntry
                    val buf = ByteArray(16 * 1024)
                    while (entry != null && isActive) {
                        val outFile = File(tempExtract, entry.name)
                        if (!outFile.canonicalPath.startsWith(tempExtract.canonicalPath)) {
                            throw SecurityException("Invalid zip path")
                        }
                        if (entry.isDirectory) {
                            outFile.mkdirs()
                        } else {
                            outFile.parentFile?.mkdirs()
                            FileOutputStream(outFile).use { fos ->
                                var len: Int
                                while (zis.read(buf).also { len = it } > 0) {
                                    fos.write(buf, 0, len)
                                }
                            }
                        }
                        zis.closeEntry()
                        entry = zis.nextEntry
                    }
                }

                // Unwrap nested folder (vosk-model-small-en-us-0.15) into modelDir
                val rootCandidate = tempExtract.listFiles()?.firstOrNull { it.isDirectory } ?: tempExtract
                if (modelDir.exists()) modelDir.deleteRecursively()
                if (!rootCandidate.renameTo(modelDir)) {
                    rootCandidate.copyRecursively(modelDir, overwrite = true)
                    tempExtract.deleteRecursively()
                }
                zipFile.delete()

                _state.value = HotwordState.Ready
                if (isEnabled()) {
                    startListening()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Hotword model download error", e)
                _state.value = HotwordState.Error(e.message ?: "Model download failed")
            } finally {
                zipFile.delete()
                if (tempExtract.exists()) tempExtract.deleteRecursively()
            }
        }
    }

    fun startListening() {
        val mode = getMode()
        if (mode == HotwordMode.OFF || !isModelInstalled()) {
            refreshModelState()
            return
        }
        if (mode == HotwordMode.SCREEN_ON_ONLY && powerManager?.isInteractive == false) {
            refreshModelState()
            return
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            _state.value = HotwordState.Error("Microphone permission needed")
            return
        }
        if (listenJob?.isActive == true) return

        val wakePhrase = getWakeWord()
        listenJob = scope.launch {
            var audioRecord: AudioRecord? = null
            var recognizer: Recognizer? = null
            var consecutiveReadErrors = 0
            try {
                val model = voskModel ?: Model(modelDir.absolutePath).also { voskModel = it }
                val grammar = buildGrammarJson(wakePhrase)
                recognizer = Recognizer(model, SAMPLE_RATE.toFloat(), grammar).apply {
                    setWords(true)
                }

                val minBuf = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(4096)

                fun createAndStartAudioRecord(): AudioRecord? {
                    val rec = AudioRecord(
                        MediaRecorder.AudioSource.VOICE_RECOGNITION,
                        SAMPLE_RATE,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        minBuf * 2
                    )
                    if (rec.state != AudioRecord.STATE_INITIALIZED) {
                        rec.release()
                        return null
                    }
                    rec.startRecording()
                    return rec
                }

                fun releaseAudioRecord() {
                    try {
                        audioRecord?.stop()
                    } catch (_: Exception) {
                    }
                    try {
                        audioRecord?.release()
                    } catch (_: Exception) {
                    }
                    audioRecord = null
                }

                val buffer = ShortArray(2048)
                val ringBuffer = ShortArray(RING_BUFFER_SAMPLES)
                var ringWriteIdx = 0
                var speechHangoverFrames = 0
                var silentFramesSinceSpeech = 0
                var recognizerHasAudio = false

                while (isActive) {
                    if (pausedForCommand || (getMode() == HotwordMode.SCREEN_ON_ONLY && powerManager?.isInteractive == false)) {
                        if (audioRecord != null) {
                            releaseAudioRecord()
                        }
                        _state.value = HotwordState.Paused
                        delay(200L)
                        continue
                    }

                    if (audioRecord == null) {
                        audioRecord = createAndStartAudioRecord()
                        if (audioRecord == null) {
                            consecutiveReadErrors++
                            if (consecutiveReadErrors >= 3) {
                                _state.value = HotwordState.Error("Mic init failed")
                                break
                            }
                            delay(500L * consecutiveReadErrors)
                            continue
                        }
                        _state.value = HotwordState.Listening
                    }

                    val rec = audioRecord ?: continue
                    val read = rec.read(buffer, 0, buffer.size)
                    if (read > 0) {
                        consecutiveReadErrors = 0
                        for (i in 0 until read) {
                            ringBuffer[ringWriteIdx] = buffer[i]
                            ringWriteIdx = (ringWriteIdx + 1) % RING_BUFFER_SAMPLES
                        }

                        if (exceedsEnergyThreshold(buffer, read)) {
                            speechHangoverFrames = 5
                            silentFramesSinceSpeech = 0
                            recognizerHasAudio = true
                        } else if (speechHangoverFrames > 0) {
                            speechHangoverFrames--
                        } else {
                            if (recognizerHasAudio) {
                                silentFramesSinceSpeech++
                                if (silentFramesSinceSpeech >= 10) {
                                    recognizer.reset()
                                    recognizerHasAudio = false
                                    silentFramesSinceSpeech = 0
                                }
                            }
                            continue
                        }

                        val isFinal = recognizer.acceptWaveForm(buffer, read)
                        if (isFinal) {
                            val resultJson = recognizer.result
                            if (isHighConfidenceWakeWord(resultJson, wakePhrase)) {
                                val clip = extractOrderedClip(ringBuffer, ringWriteIdx)
                                val (isOwner, sim) = SpeakerVoiceprint.matchesOwner(context, clip)
                                Log.d(TAG, "Wake candidate '$wakePhrase': owner=$isOwner sim=$sim")
                                if (isOwner) {
                                    val now = System.currentTimeMillis()
                                    if (now - lastTriggerMs > TRIGGER_COOLDOWN_MS) {
                                        lastTriggerMs = now
                                        recognizer.reset()
                                        pausedForCommand = true
                                        releaseAudioRecord()
                                        _state.value = HotwordState.Paused
                                        onWakeDetected()
                                    }
                                } else {
                                    recognizer.reset()
                                }
                            }
                        }
                    } else if (read < 0) {
                        consecutiveReadErrors++
                        Log.w(TAG, "AudioRecord.read error: $read (attempt $consecutiveReadErrors)")
                        releaseAudioRecord()
                        if (consecutiveReadErrors >= 3) {
                            _state.value = HotwordState.Error("Mic interrupted ($read)")
                            break
                        }
                        delay(400L * consecutiveReadErrors)
                    } else {
                        delay(25L)
                    }
                }
            } catch (e: SecurityException) {
                _state.value = HotwordState.Error("Microphone permission denied")
            } catch (e: Exception) {
                Log.e(TAG, "Hotword loop error", e)
                _state.value = HotwordState.Error(e.message ?: "Hotword error")
            } finally {
                try {
                    audioRecord?.stop()
                } catch (_: Exception) {
                }
                try {
                    audioRecord?.release()
                } catch (_: Exception) {
                }
                recognizer?.close()
                if (_state.value is HotwordState.Listening || _state.value is HotwordState.Paused) {
                    _state.value = if (isModelInstalled()) HotwordState.Ready else HotwordState.ModelMissing
                }
            }
        }
    }

    fun pauseForVoiceCommand() {
        pausedForCommand = true
    }

    fun resumeAfterVoiceCommand() {
        pausedForCommand = false
        if (isEnabled() && isModelInstalled() && listenJob?.isActive != true) {
            startListening()
        }
    }

    fun stopListening() {
        listenJob?.cancel()
        listenJob = null
        refreshModelState()
    }

    fun release() {
        stopListening()
        downloadJob?.cancel()
        if (screenReceiverRegistered) {
            try {
                context.unregisterReceiver(screenReceiver)
            } catch (_: Exception) {
            }
            screenReceiverRegistered = false
        }
        voskModel?.close()
        voskModel = null
    }

    fun enrollOwnerVoice(
        onPrompt: (Int) -> Unit,
        onComplete: (Boolean) -> Unit
    ) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            onComplete(false)
            return
        }
        scope.launch {
            pausedForCommand = true
            delay(250L)
            val samples = mutableListOf<ShortArray>()
            var record: AudioRecord? = null
            try {
                val minBuf = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(4096)
                record = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2
                )
                if (record.state != AudioRecord.STATE_INITIALIZED) {
                    onComplete(false)
                    return@launch
                }

                val clipLen = (SAMPLE_RATE * 1.6).toInt()
                for (step in 1..3) {
                    onPrompt(step)
                    val clip = ShortArray(clipLen)
                    var offset = 0
                    record.startRecording()
                    while (offset < clipLen && isActive) {
                        val n = record.read(clip, offset, minOf(1024, clipLen - offset))
                        if (n > 0) offset += n else delay(10L)
                    }
                    record.stop()
                    samples.add(clip)
                    delay(400L)
                }
                val ok = SpeakerVoiceprint.enrollFromSamples(context, samples)
                onComplete(ok)
            } catch (e: Exception) {
                Log.e(TAG, "Voice enrollment failed", e)
                onComplete(false)
            } finally {
                try {
                    record?.stop()
                } catch (_: Exception) {
                }
                record?.release()
                resumeAfterVoiceCommand()
            }
        }
    }

    private fun exceedsEnergyThreshold(buf: ShortArray, len: Int): Boolean {
        if (len <= 0) return false
        var sumSq = 0L
        for (i in 0 until len) {
            val s = buf[i].toLong()
            sumSq += s * s
        }
        return sumSq >= (VAD_RMS_THRESHOLD_SQ * len)
    }

    private fun extractOrderedClip(ring: ShortArray, writeIdx: Int): ShortArray {
        val out = ShortArray(RING_BUFFER_SAMPLES)
        val firstPart = RING_BUFFER_SAMPLES - writeIdx
        System.arraycopy(ring, writeIdx, out, 0, firstPart)
        System.arraycopy(ring, 0, out, firstPart, writeIdx)
        return out
    }

    private fun buildGrammarJson(wakePhrase: String): String {
        val phraseWords = wakePhrase.split(" ").filter { it.isNotBlank() }
        val entries = linkedSetOf<String>().apply {
            add(wakePhrase)
            addAll(phraseWords)
            addAll(listOf("yes", "no", "okay", "hello", "what", "how", "the", "and", "is", "[unk]"))
        }
        return org.json.JSONArray(entries.toList()).toString()
    }

    private fun isHighConfidenceWakeWord(jsonStr: String?, wakePhrase: String): Boolean {
        if (jsonStr.isNullOrBlank()) return false
        return try {
            val obj = JSONObject(jsonStr)
            val text = obj.optString("text", "").lowercase().trim()
            if (!text.contains(wakePhrase)) return false
            val targetWords = wakePhrase.split(" ").filter { it.isNotBlank() }.toSet()
            val words = obj.optJSONArray("result") ?: return false
            for (i in 0 until words.length()) {
                val w = words.optJSONObject(i) ?: continue
                val wordStr = w.optString("word").lowercase()
                if (wordStr in targetWords) {
                    val conf = w.optDouble("conf", 0.0)
                    if (conf >= MIN_WAKE_CONFIDENCE) return true
                }
            }
            false
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        private const val TAG = "HotwordManager"
        private const val PREFS_NAME = "jarvis_hotword"
        private const val KEY_ENABLED = "hotword_enabled"
        private const val KEY_MODE = "hotword_mode"
        private const val KEY_WAKE_WORD = "wake_word"
        private const val DEFAULT_WAKE_WORD = "friday"
        private const val SAMPLE_RATE = 16000
        private const val RING_BUFFER_SAMPLES = 24000
        private const val VAD_RMS_THRESHOLD_SQ = 302_500L // 550^2 integer threshold
        private const val MIN_WAKE_CONFIDENCE = 0.78
        private const val TRIGGER_COOLDOWN_MS = 2500L
        private const val MODEL_URL = "https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip"
    }
}
