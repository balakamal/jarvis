package com.jarvis.assistant.audio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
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

sealed class HotwordState {
    data object ModelMissing : HotwordState()
    data class Downloading(val progress: Float) : HotwordState()
    data object Ready : HotwordState()
    data object Listening : HotwordState()
    data object Paused : HotwordState()
    data class Error(val message: String) : HotwordState()
}

/**
 * Always-on offline wake-word detector ("Jarvis" / "Hey Jarvis") using Vosk grammar-restricted KWS
 * on the phone's VOICE_RECOGNITION mic so it works with or without Galaxy Buds 3 connected
 * and never forces Buds 3 into low-bitrate Bluetooth SCO call audio.
 */
class HotwordManager(
    private val context: Context,
    private val onWakeDetected: () -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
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

    @Volatile
    private var pausedForCommand = false

    @Volatile
    private var lastTriggerMs = 0L

    init {
        refreshModelState()
    }

    fun isEnabled(): Boolean = prefs.getBoolean(KEY_ENABLED, true)

    fun setEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_ENABLED, enabled).apply()
        if (enabled) {
            startListening()
        } else {
            stopListening()
        }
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
        if (!isEnabled() || !isModelInstalled()) {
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

        listenJob = scope.launch {
            var audioRecord: AudioRecord? = null
            var recognizer: Recognizer? = null
            try {
                val model = voskModel ?: Model(modelDir.absolutePath).also { voskModel = it }
                val grammar = """["jarvis", "hey jarvis", "yes", "no", "okay", "hello", "what", "how", "the", "and", "is", "[unk]"]"""
                recognizer = Recognizer(model, SAMPLE_RATE.toFloat(), grammar).apply {
                    setWords(true)
                }

                val minBuf = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(4096)

                audioRecord = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2
                )
                if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
                    _state.value = HotwordState.Error("Mic init failed")
                    return@launch
                }

                audioRecord.startRecording()
                _state.value = HotwordState.Listening
                val buffer = ShortArray(2048)
                val ringBuffer = ShortArray(RING_BUFFER_SAMPLES)
                var ringWriteIdx = 0
                var speechHangoverFrames = 0

                while (isActive) {
                    if (pausedForCommand) {
                        if (audioRecord.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                            audioRecord.stop()
                        }
                        _state.value = HotwordState.Paused
                        delay(150L)
                        continue
                    } else if (audioRecord.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                        audioRecord.startRecording()
                        _state.value = HotwordState.Listening
                    }

                    val read = audioRecord.read(buffer, 0, buffer.size)
                    if (read > 0) {
                        // Append into rolling 1.5s ring buffer for speaker verification
                        for (i in 0 until read) {
                            ringBuffer[ringWriteIdx] = buffer[i]
                            ringWriteIdx = (ringWriteIdx + 1) % RING_BUFFER_SAMPLES
                        }

                        val rms = computeRms(buffer, read)
                        if (rms >= VAD_RMS_THRESHOLD) {
                            speechHangoverFrames = 6
                        } else if (speechHangoverFrames > 0) {
                            speechHangoverFrames--
                        } else {
                            // Silence / low ambient noise: skip feeding recognizer to prevent drift
                            continue
                        }

                        val isFinal = recognizer.acceptWaveForm(buffer, read)
                        if (isFinal) {
                            val resultJson = recognizer.result
                            if (isHighConfidenceWakeWord(resultJson)) {
                                val clip = extractOrderedClip(ringBuffer, ringWriteIdx)
                                val (isOwner, sim) = SpeakerVoiceprint.matchesOwner(context, clip)
                                Log.d(TAG, "Wake candidate: owner=$isOwner sim=$sim")
                                if (isOwner) {
                                    val now = System.currentTimeMillis()
                                    if (now - lastTriggerMs > TRIGGER_COOLDOWN_MS) {
                                        lastTriggerMs = now
                                        recognizer.reset()
                                        pausedForCommand = true
                                        audioRecord.stop()
                                        _state.value = HotwordState.Paused
                                        onWakeDetected()
                                    }
                                } else {
                                    recognizer.reset()
                                }
                            }
                        }
                    } else {
                        delay(20L)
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
                audioRecord?.release()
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

    private fun computeRms(buf: ShortArray, len: Int): Double {
        var sum = 0.0
        for (i in 0 until len) {
            val s = buf[i].toDouble()
            sum += s * s
        }
        return sqrt(sum / len.coerceAtLeast(1))
    }

    private fun extractOrderedClip(ring: ShortArray, writeIdx: Int): ShortArray {
        val out = ShortArray(RING_BUFFER_SAMPLES)
        val firstPart = RING_BUFFER_SAMPLES - writeIdx
        System.arraycopy(ring, writeIdx, out, 0, firstPart)
        System.arraycopy(ring, 0, out, firstPart, writeIdx)
        return out
    }

    private fun isHighConfidenceWakeWord(jsonStr: String?): Boolean {
        if (jsonStr.isNullOrBlank()) return false
        return try {
            val obj = JSONObject(jsonStr)
            val text = obj.optString("text", "").lowercase()
            if (!text.contains("jarvis")) return false
            val words = obj.optJSONArray("result") ?: return false
            for (i in 0 until words.length()) {
                val w = words.optJSONObject(i) ?: continue
                if (w.optString("word").equals("jarvis", ignoreCase = true)) {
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
        private const val SAMPLE_RATE = 16000
        private const val RING_BUFFER_SAMPLES = 24000
        private const val VAD_RMS_THRESHOLD = 380.0
        private const val MIN_WAKE_CONFIDENCE = 0.78
        private const val TRIGGER_COOLDOWN_MS = 2500L
        private const val MODEL_URL = "https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip"
    }
}
