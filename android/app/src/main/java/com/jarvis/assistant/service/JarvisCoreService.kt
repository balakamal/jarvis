package com.jarvis.assistant.service

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.jarvis.assistant.JarvisApp
import com.jarvis.assistant.audio.BudsAudioManager
import com.jarvis.assistant.brain.CalendarWatcher
import com.jarvis.assistant.brain.ConversationStore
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
        const val ACTION_EXECUTE_TRIGGER = "com.jarvis.assistant.ACTION_EXECUTE_TRIGGER"
        const val EXTRA_FROM_BOOT = "extra_from_boot"

        @Volatile
        private var activeInstance: JarvisCoreService? = null

        fun start(context: Context) {
            val intent = Intent(context, JarvisCoreService::class.java)
            try {
                context.startForegroundService(intent)
            } catch (e: Exception) {
                Log.w(TAG, "Unable to start foreground service right now: ${e.message}")
            }
        }

        fun handleNotificationVoiceReply(
            context: Context,
            sbnKey: String,
            sender: String,
            message: String,
            suggestedRuleReply: String,
            confidence: Float
        ) {
            val svc = activeInstance ?: return
            if (!svc.budsAudio.isEarphonesConnected()) {
                Log.d(TAG, "Earphones not connected; skipping voice prompt")
                return
            }
            val dao = (context.applicationContext as JarvisApp).database.jarvisDao()
            val hasRuleReply = suggestedRuleReply.isNotBlank()
            val prompt = if (hasRuleReply) {
                "Message from $sender: $message. Want me to send your saved reply, say something else, or skip?"
            } else {
                "Message from $sender: $message. Want to reply?"
            }

            ConversationStore.addNotificationEvent("From $sender: \"$message\"")

            svc.scope.launch {
                val rawResponse = svc.budsAudio.askAndListen(prompt, listenTimeoutMs = 8_000L)?.trim()
                if (rawResponse.isNullOrBlank()) {
                    svc.budsAudio.speak("No reply heard, skipping.")
                    return@launch
                }

                val lower = rawResponse.lowercase()
                val isSkip = lower == "no" || lower == "nope" || lower.contains("skip") ||
                    lower.contains("cancel") || lower.contains("ignore") || lower.contains("never mind")
                if (isSkip) {
                    svc.budsAudio.speak("Okay, skipped.")
                    return@launch
                }

                val isAffirmOnly = lower == "yes" || lower == "yeah" || lower == "yep" ||
                    lower == "sure" || lower == "okay" || lower == "ok" ||
                    lower == "send" || lower == "send it" || lower == "do it"

                val replyToSend: String? = when {
                    isAffirmOnly && hasRuleReply -> suggestedRuleReply
                    isAffirmOnly -> {
                        val dictated = svc.budsAudio.askAndListen("What should I say?", listenTimeoutMs = 10_000L)?.trim()
                        dictated?.takeIf { it.isNotBlank() }
                    }
                    else -> stripReplyPrefix(rawResponse)
                }

                if (replyToSend.isNullOrBlank()) {
                    svc.budsAudio.speak("No reply heard, skipping.")
                    return@launch
                }

                val sent = JarvisNotificationService.sendInlineReply(sbnKey, replyToSend)
                if (sent) {
                    svc.budsAudio.speak("Sent to $sender.")
                    ConversationStore.addNotificationEvent("Replied to $sender: \"$replyToSend\"")
                    dao.insertLog(
                        InteractionLogEntity(
                            source = "VOICE_REPLY",
                            message = "Replied to $sender: $replyToSend",
                            confidence = confidence
                        )
                    )
                } else {
                    svc.budsAudio.speak("Couldn't send the reply to $sender.")
                }
            }
        }

        private fun stripReplyPrefix(spoken: String): String {
            val prefixes = listOf(
                "yes tell them ", "yes tell him ", "yes tell her ",
                "tell them ", "tell him ", "tell her ",
                "reply ", "say ", "yes "
            )
            val lower = spoken.lowercase()
            val matched = prefixes.firstOrNull { lower.startsWith(it) }
            return if (matched != null) spoken.drop(matched.length).trim() else spoken
        }

        suspend fun onIncomingNotification(
            context: Context,
            sbnKey: String,
            packageName: String,
            sender: String,
            message: String,
            canDirectReply: Boolean
        ) {
            val brain = JarvisBrain.getInstance(context)
            val decision = brain.evaluateIncomingMessage(packageName, sender, message)
            val dao = (context.applicationContext as JarvisApp).database.jarvisDao()

            if (decision.shouldAutoSend && canDirectReply) {
                val sent = JarvisNotificationService.sendInlineReply(sbnKey, decision.suggestedReply)
                if (sent) {
                    ConversationStore.addNotificationEvent("Auto-replied to $sender: \"${decision.suggestedReply}\"")
                    dao.insertLog(
                        InteractionLogEntity(
                            source = "AUTO_REPLY",
                            message = "Auto-replied to $sender: ${decision.suggestedReply}",
                            confidence = decision.confidence
                        )
                    )
                }
            } else if (decision.shouldAskUserViaBuds && canDirectReply) {
                handleNotificationVoiceReply(
                    context = context,
                    sbnKey = sbnKey,
                    sender = sender,
                    message = message,
                    suggestedRuleReply = decision.suggestedReply,
                    confidence = decision.confidence
                )
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        budsAudio = BudsAudioManager(this)
        createNotificationChannel()
        if (!promoteToForeground(fromBoot = false)) {
            stopSelf()
            return
        }
        startProactiveLoop()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val fromBoot = intent?.getBooleanExtra(EXTRA_FROM_BOOT, false) ?: false
        if (!promoteToForeground(fromBoot = fromBoot)) {
            stopSelf()
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_VOICE_TRIGGER -> handleManualVoiceTrigger()
            ACTION_EXECUTE_TRIGGER -> handleScheduledTrigger(intent)
        }
        return START_STICKY
    }

    private fun promoteToForeground(fromBoot: Boolean): Boolean {
        val notification = buildNotification("Jarvis active • Offline brain ready")
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                var fgsTypes = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                if (!fromBoot) {
                    if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
                        PackageManager.PERMISSION_GRANTED
                    ) {
                        fgsTypes = fgsTypes or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                    }
                    if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) ==
                        PackageManager.PERMISSION_GRANTED
                    ) {
                        fgsTypes = fgsTypes or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                    }
                }
                ServiceCompat.startForeground(this, NOTIF_ID, notification, fgsTypes)
            } else {
                startForeground(NOTIF_ID, notification)
            }
            true
        } catch (e: SecurityException) {
            Log.e(TAG, "Foreground service permission denied", e)
            false
        } catch (e: IllegalStateException) {
            Log.e(TAG, "Foreground service start not allowed", e)
            false
        }
    }

    private fun handleScheduledTrigger(intent: Intent) {
        val actionType = intent.getStringExtra(RoutineAlarmReceiver.EXTRA_ACTION_TYPE)
        if (actionType == RoutineAlarmReceiver.TYPE_JOIN_MEETING) {
            val meetingUrl = intent.getStringExtra(RoutineAlarmReceiver.EXTRA_MEETING_URL)
            val meetingTitle = intent.getStringExtra(RoutineAlarmReceiver.EXTRA_MEETING_TITLE).orEmpty()
            if (!meetingUrl.isNullOrBlank()) {
                JarvisAccessibilityService.instance?.launchAndJoinMeeting(meetingUrl)
                scope.launch {
                    (application as JarvisApp).database.jarvisDao().insertLog(
                        InteractionLogEntity(
                            source = "CALENDAR",
                            message = "Auto-joining '$meetingTitle'"
                        )
                    )
                }
            }
        }
    }

    private fun handleManualVoiceTrigger() {
        scope.launch {
            val query = budsAudio.askAndListen("Listening.", listenTimeoutMs = 8_000L)
            if (!query.isNullOrBlank()) {
                ConversationStore.addUserMessage(query)
                val thinkingId = ConversationStore.startJarvisThinking("Understanding request…")
                val history = ConversationStore.getRecentHistory()
                val response = JarvisBrain.getInstance(applicationContext).processUserQuery(
                    query = query,
                    history = history,
                    onStageChange = { stage -> ConversationStore.updateThinkingStage(thinkingId, stage) }
                )
                ConversationStore.completeJarvisMessage(thinkingId, response)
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
            putExtra(RoutineAlarmReceiver.EXTRA_ACTION_TYPE, RoutineAlarmReceiver.TYPE_JOIN_MEETING)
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
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !alarmManager.canScheduleExactAlarms()) {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi)
            } else {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi)
            }
        } catch (_: SecurityException) {
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi)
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
        budsAudio.release()
        scope.cancel()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
