package com.jarvis.assistant.audio

import android.Manifest
import android.app.NotificationManager
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.resume

/**
 * Manages Samsung Galaxy Buds 3 audio routing:
 * - Keeps Buds 3 in high-quality A2DP/SSC stereo by default.
 * - Opens Bluetooth SCO / communication mic ONLY for a short window when
 *   Jarvis asks a question or is triggered, then releases it immediately.
 */
class BudsAudioManager private constructor(private val context: Context) {

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val audioMutex = Mutex()
    private var tts: TextToSpeech? = null
    @Volatile
    private var isTtsReady = false
    private var ttsInitDeferred = CompletableDeferred<Boolean>()

    private val assistantAudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private val _earphoneConnected = MutableStateFlow(false)
    val earphoneConnected: StateFlow<Boolean> = _earphoneConnected

    private val _isListening = MutableStateFlow(false)
    val isListening: StateFlow<Boolean> = _isListening

    private val _isSpeaking = MutableStateFlow(false)
    val isSpeaking: StateFlow<Boolean> = _isSpeaking

    companion object {
        private const val TAG = "BudsAudioManager"

        @Volatile
        private var INSTANCE: BudsAudioManager? = null

        fun getInstance(context: Context): BudsAudioManager {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: BudsAudioManager(context.applicationContext).also { INSTANCE = it }
            }
        }
    }

    init {
        initTts()
        refreshEarphoneStatus()
    }

    private fun initTts() {
        ttsInitDeferred = CompletableDeferred()
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.language = Locale.US
                tts?.setAudioAttributes(assistantAudioAttributes)
                isTtsReady = true
                ttsInitDeferred.complete(true)
            } else {
                isTtsReady = false
                ttsInitDeferred.complete(false)
            }
        }
    }

    fun refreshEarphoneStatus(): Boolean {
        val devices = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val connected = devices.any {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
        }
        _earphoneConnected.value = connected
        return connected
    }

    fun isEarphonesConnected(): Boolean = refreshEarphoneStatus()

    fun getConnectedEarphoneName(): String? =
        getConnectedDeviceName().takeIf { it != "Unknown" && it != "Phone Speaker" }

    fun getConnectedDeviceName(): String {
        val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = btManager?.adapter ?: return "Unknown"
        return try {
            val devices = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            devices.firstOrNull {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
            }?.productName?.toString() ?: if (adapter.isEnabled) "Bluetooth Audio" else "Phone Speaker"
        } catch (_: SecurityException) {
            "Bluetooth Audio"
        }
    }

    /**
     * Returns true when voice output should be suppressed:
     * - Media stream is muted or volume is 0 (always).
     * - On phone speaker (no Buds/earphones): ringer is Silent/Vibrate or DND is Total Silence.
     * - When Buds/earphones are connected: always speak as long as media volume > 0.
     */
    fun isOutputMuted(): Boolean {
        val mediaVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        if (audioManager.isStreamMute(AudioManager.STREAM_MUSIC) || mediaVol <= 0) {
            return true
        }
        if (isEarphonesConnected()) {
            return false
        }
        if (audioManager.ringerMode != AudioManager.RINGER_MODE_NORMAL) {
            return true
        }
        val dnd = notificationManager?.currentInterruptionFilter
        if (dnd == NotificationManager.INTERRUPTION_FILTER_NONE) {
            return true
        }
        return false
    }

    private fun requestSpeechFocus(duckOnly: Boolean): AudioFocusRequest? {
        val focusGain = if (duckOnly) {
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
        } else {
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
        }
        val req = AudioFocusRequest.Builder(focusGain)
            .setAudioAttributes(assistantAudioAttributes)
            .setAcceptsDelayedFocusGain(false)
            .setOnAudioFocusChangeListener { /* transient assistant focus */ }
            .build()
        val granted = audioManager.requestAudioFocus(req)
        return if (granted == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) req else null
    }

    private fun abandonSpeechFocus(req: AudioFocusRequest?) {
        if (req != null) {
            try {
                audioManager.abandonAudioFocusRequest(req)
            } catch (_: Exception) {
            }
        }
    }

    suspend fun speak(text: String) {
        if (text.isBlank() || isOutputMuted()) return
        if (!isTtsReady) {
            val ready = withTimeoutOrNull(1_500L) { ttsInitDeferred.await() } ?: false
            if (!ready) return
        }
        val focusReq = requestSpeechFocus(duckOnly = true)
        _isSpeaking.value = true
        try {
            withContext(Dispatchers.Main) {
                suspendCancellableCoroutine<Unit> { cont ->
                    val utteranceId = UUID.randomUUID().toString()
                    tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(id: String?) {}
                        override fun onDone(id: String?) {
                            if (id == utteranceId && cont.isActive) cont.resume(Unit)
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onError(id: String?) {
                            if (id == utteranceId && cont.isActive) cont.resume(Unit)
                        }

                        override fun onError(id: String?, errorCode: Int) {
                            if (id == utteranceId && cont.isActive) cont.resume(Unit)
                        }
                    })
                    cont.invokeOnCancellation {
                        mainHandler.post { tts?.stop() }
                    }
                    val params = Bundle().apply {
                        putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
                    }
                    tts?.speak(text, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "TTS speak error: ${e.message}")
        } finally {
            _isSpeaking.value = false
            abandonSpeechFocus(focusReq)
        }
    }

    fun stopSpeaking() {
        tts?.stop()
        _isSpeaking.value = false
    }

    /**
     * Speaks a prompt through Buds 3, then briefly opens the Buds 3 mic
     * for [listenTimeoutMs] to capture the user's reply before restoring A2DP.
     * Serialized with [audioMutex] so overlapping notifications never talk over each other.
     */
    suspend fun askAndListen(prompt: String, listenTimeoutMs: Long = 8000L): String? =
        audioMutex.withLock {
            speak(prompt)
            listenOnceUnlocked(listenTimeoutMs)
        }

    suspend fun listenOnce(timeoutMs: Long = 8000L): String? =
        audioMutex.withLock {
            listenOnceUnlocked(timeoutMs)
        }

    private suspend fun listenOnceUnlocked(timeoutMs: Long = 8000L): String? {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return null
        }
        val focusReq = requestSpeechFocus(duckOnly = false)
        val btConnected = refreshEarphoneStatus()
        routeMicToEarphones(true)
        if (btConnected) {
            // Allow Galaxy Buds 3 / Android 14+ time to switch from A2DP to SCO/BLE communication mic
            delay(400L)
        }
        _isListening.value = true
        return try {
            withTimeoutOrNull(timeoutMs) {
                withContext(Dispatchers.Main) {
                    runSpeechRecognizer()
                }
            }
        } finally {
            _isListening.value = false
            routeMicToEarphones(false)
            abandonSpeechFocus(focusReq)
        }
    }

    private fun routeMicToEarphones(enable: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (enable) {
                val commDevice = audioManager.availableCommunicationDevices.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                        it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
                }
                if (commDevice != null) {
                    audioManager.setCommunicationDevice(commDevice)
                }
            } else {
                audioManager.clearCommunicationDevice()
            }
        } else {
            @Suppress("DEPRECATION")
            if (enable && audioManager.isBluetoothScoAvailableOffCall) {
                audioManager.startBluetoothSco()
                audioManager.isBluetoothScoOn = true
            } else {
                audioManager.stopBluetoothSco()
                audioManager.isBluetoothScoOn = false
            }
        }
    }

    private suspend fun runSpeechRecognizer(): String? = suspendCancellableCoroutine { cont ->
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            cont.resume(null)
            return@suspendCancellableCoroutine
        }
        val recognizer = try {
            SpeechRecognizer.createSpeechRecognizer(context)
        } catch (e: Exception) {
            Log.w(TAG, "createSpeechRecognizer failed: ${e.message}")
            if (cont.isActive) cont.resume(null)
            return@suspendCancellableCoroutine
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }

        fun safeDestroy() {
            mainHandler.post {
                try {
                    recognizer.destroy()
                } catch (_: Exception) {
                }
            }
        }

        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}

            override fun onError(error: Int) {
                safeDestroy()
                if (cont.isActive) cont.resume(null)
            }

            override fun onResults(results: Bundle?) {
                val text = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                safeDestroy()
                if (cont.isActive) cont.resume(text)
            }
        })

        cont.invokeOnCancellation { safeDestroy() }
        try {
            recognizer.startListening(intent)
        } catch (e: Exception) {
            Log.w(TAG, "startListening failed: ${e.message}")
            safeDestroy()
            if (cont.isActive) cont.resume(null)
        }
    }

    fun release() {
        routeMicToEarphones(false)
        tts?.stop()
        tts?.shutdown()
    }
}
