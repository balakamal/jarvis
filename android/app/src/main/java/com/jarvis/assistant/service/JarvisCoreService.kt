package com.jarvis.assistant.service

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.jarvis.assistant.JarvisApp
import com.jarvis.assistant.audio.BudsAudioManager
import com.jarvis.assistant.brain.CalendarWatcher
import com.jarvis.assistant.brain.JarvisBrain
import com.jarvis.assistant.brain.UsageHabitTracker
import com.jarvis.assistant.data.InteractionLogEntity
import com.jarvis.assistant.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class JarvisCoreService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var budsAudio: BudsAudioManager

    companion object {
        private const val TAG = "JarvisCoreService"
        private const val CHANNEL_ID = "jarvis_core_channel"
        private const val NOTIF_ID = 1001

        const val ACTION_VOICE_TRIGGER = "com.jarvis.assistant.ACTION_VOICE_TRIGGER"

        @Volatile
        private var activeInstance: JarvisCoreService? = null

        fun start(context: Context) {
            val intent = Intent(context, JarvisCoreService::class.java)
            context.startForegroundService(intent)
        }

        fun requestVoiceConfirmation(
            context: Context,
            prompt: String,
            onConfirmed: () -> Unit
        ) {
            val svc = activeInstance ?: return
            if (!svc.budsAudio.isEarphonesConnected()) {
                Log.d(TAG, "Earphones not connected; skipping voice prompt")
                return
            }
            svc.scope.launch {
                val reply = svc.budsAudio.askAndListen(prompt, listenWindowMs = 8_000L)?.lowercase()
                if (reply != null && (reply.contains("yes") || reply.contains("yeah") || reply.contains("send") || reply.contains("do it"))) {
                    onConfirmed()
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        budsAudio = BudsAudioManager(this)
        createNotificationChannel()
        startForeground(NOTIF_ID, buildNotification("Jarvis active • Offline brain ready"))
        startProactiveLoop()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_VOICE_TRIGGER) {
            handleManualVoiceTrigger()
        }
        return START_STICKY
    }

    private fun handleManualVoiceTrigger() {
        scope.launch {
            val query = budsAudio.askAndListen("Listening.", listenWindowMs = 8_000L)
            if (!query.isNullOrBlank()) {
                val response = JarvisBrain.getInstance(applicationContext).processUserQuery(query)
                budsAudio.speak(response)
            }
        }
    }

    private fun startProactiveLoop() {
        scope.launch {
            val calendarWatcher = CalendarWatcher(applicationContext)
            val usageTracker = UsageHabitTracker(applicationContext)
            val dao = (application as JarvisApp).database.jarvisDao()

            while (true) {
                try {
                    usageTracker.recordRecentUsage()
                    val upcoming = calendarWatcher.getUpcomingMeetings(withinMinutes = 15)
                    for (meeting in upcoming) {
                        if (!meeting.alreadyScheduled) {
                            scheduleExactMeetingJoin(meeting.startTimeMs, meeting.title, meeting.meetingUrl)
                            dao.insertLog(
                                InteractionLogEntity(
                                    source = "CALENDAR",
                                    message = "Scheduled auto-join for '${meeting.title}'"
                                )
                            )
                            if (budsAudio.isEarphonesConnected() && !meeting.meetingUrl.isNullOrBlank()) {
                                budsAudio.speak("Heads up, ${meeting.title} starts soon. I'll join you automatically when it begins.")
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Proactive loop error", e)
                }
                delay(60_000L)
            }
        }
    }

    private fun scheduleExactMeetingJoin(triggerAtMs: Long, title: String, meetingUrl: String?) {
        if (meetingUrl.isNullOrBlank()) return
        val alarmManager = getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(this, RoutineAlarmReceiver::class.java).apply {
            action = RoutineAlarmReceiver.ACTION_JOIN_MEETING
            putExtra(RoutineAlarmReceiver.EXTRA_MEETING_TITLE, title)
            putExtra(RoutineAlarmReceiver.EXTRA_MEETING_URL, meetingUrl)
        }
        val pi = PendingIntent.getBroadcast(
            this,
            title.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        try {
            alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi)
        } catch (_: SecurityException) {
            Log.w(TAG, "Exact alarm permission not granted")
        }
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Jarvis Background Core",
            NotificationManager.IMPORTANCE_LOW
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(statusText: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val pi = PendingIntent.getActivity(this, 0, openIntent, PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Jarvis")
            .setContentText(statusText)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (activeInstance == this) activeInstance = null
        budsAudio.shutdown()
        scope.cancel()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
