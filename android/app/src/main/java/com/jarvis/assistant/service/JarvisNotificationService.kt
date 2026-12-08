package com.jarvis.assistant.service

import android.app.Notification
import android.app.RemoteInput
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Listens for incoming notifications (WhatsApp, SMS, Teams, Gmail, Calendar)
 * and caches any inline RemoteInput reply actions for hands-free background replies.
 */
class JarvisNotificationService : NotificationListenerService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        instance = null
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        if (sbn.packageName == packageName) return
        val flags = sbn.notification.flags
        if ((flags and Notification.FLAG_GROUP_SUMMARY) != 0 ||
            (flags and Notification.FLAG_ONGOING_EVENT) != 0
        ) {
            return
        }

        val extras = sbn.notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        if (title.isBlank() && text.isBlank()) return

        val dedupKey = "${sbn.key}:$text"
        val now = System.currentTimeMillis()
        val lastSeen = recentNotifications[dedupKey]
        if (lastSeen != null && now - lastSeen < 15_000L) {
            return
        }
        recentNotifications[dedupKey] = now

        val replyAction = findReplyAction(sbn.notification)
        if (replyAction != null) {
            pendingReplies[sbn.key] = PendingReply(
                key = sbn.key,
                packageName = sbn.packageName,
                sender = title,
                message = text,
                action = replyAction.first,
                remoteInput = replyAction.second
            )
        }

        scope.launch {
            JarvisCoreService.onIncomingNotification(
                context = applicationContext,
                sbnKey = sbn.key,
                packageName = sbn.packageName,
                sender = title,
                message = text,
                canDirectReply = replyAction != null
            )
        }
    }

    private fun findReplyAction(notification: Notification): Pair<Notification.Action, RemoteInput>? {
        val actions = notification.actions ?: return null
        for (action in actions) {
            val inputs = action.remoteInputs ?: continue
            val textInput = inputs.firstOrNull { it.allowFreeFormInput }
            if (textInput != null) {
                return action to textInput
            }
        }
        return null
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    data class PendingReply(
        val key: String,
        val packageName: String,
        val sender: String,
        val message: String,
        val action: Notification.Action,
        val remoteInput: RemoteInput
    )

    companion object {
        @Volatile
        var instance: JarvisNotificationService? = null
            private set

        private val pendingReplies = ConcurrentHashMap<String, PendingReply>()
        private val recentNotifications = ConcurrentHashMap<String, Long>()

        fun sendInlineReply(sbnKey: String, replyText: String): Boolean {
            val pending = pendingReplies[sbnKey] ?: return false
            val ctx = instance?.applicationContext ?: return false
            val intent = Intent()
            val bundle = Bundle().apply {
                putCharSequence(pending.remoteInput.resultKey, replyText)
            }
            RemoteInput.addResultsToIntent(arrayOf(pending.remoteInput), intent, bundle)
            return try {
                pending.action.actionIntent.send(ctx, 0, intent)
                pendingReplies.remove(sbnKey)
                true
            } catch (_: Exception) {
                false
            }
        }
    }
}
