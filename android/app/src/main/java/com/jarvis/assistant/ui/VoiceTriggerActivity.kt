package com.jarvis.assistant.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import com.jarvis.assistant.service.JarvisCoreService

/**
 * Lightweight trampoline activity ("Ask Jarvis") for hands-free launching via
 * Bixby Quick Commands, Google Assistant ("open Ask Jarvis"), or launcher shortcuts.
 * Immediately triggers a Jarvis voice session and finishes with no UI flash.
 */
class VoiceTriggerActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val triggerIntent = Intent(this, JarvisCoreService::class.java).apply {
            action = JarvisCoreService.ACTION_VOICE_TRIGGER
        }
        try {
            startForegroundService(triggerIntent)
        } catch (_: Exception) {
            JarvisCoreService.start(this)
        }
        finish()
    }
}
