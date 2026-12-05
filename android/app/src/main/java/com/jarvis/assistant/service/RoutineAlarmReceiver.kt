package com.jarvis.assistant.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class RoutineAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val actionType = intent.getStringExtra(EXTRA_ACTION_TYPE) ?: return
        val meetingUrl = intent.getStringExtra(EXTRA_MEETING_URL)
        val meetingTitle = intent.getStringExtra(EXTRA_MEETING_TITLE)

        val serviceIntent = Intent(context, JarvisCoreService::class.java).apply {
            action = JarvisCoreService.ACTION_EXECUTE_TRIGGER
            putExtra(EXTRA_ACTION_TYPE, actionType)
            putExtra(EXTRA_MEETING_URL, meetingUrl)
            putExtra(EXTRA_MEETING_TITLE, meetingTitle)
        }
        try {
            context.startForegroundService(serviceIntent)
        } catch (e: Exception) {
            android.util.Log.w("RoutineAlarmReceiver", "Could not start JarvisCoreService: ${e.message}")
        }
    }

    companion object {
        const val ACTION_JOIN_MEETING = "com.jarvis.assistant.ACTION_JOIN_MEETING"
        const val EXTRA_ACTION_TYPE = "action_type"
        const val EXTRA_MEETING_URL = "meeting_url"
        const val EXTRA_MEETING_TITLE = "meeting_title"
        const val TYPE_JOIN_MEETING = "JOIN_MEETING"
    }
}
