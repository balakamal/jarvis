package com.jarvis.assistant.service

import android.content.Intent
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService

class JarvisVoiceInteractionService : VoiceInteractionService()

class JarvisVoiceSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession {
        return object : VoiceInteractionSession(this) {
            override fun onShow(args: Bundle?, showFlags: Int) {
                super.onShow(args, showFlags)
                val trigger = Intent(context, JarvisCoreService::class.java).apply {
                    action = JarvisCoreService.ACTION_VOICE_TRIGGER
                }
                try {
                    context.startForegroundService(trigger)
                } catch (_: Exception) {
                    // Ignored if background FGS start is restricted
                }
                hide()
            }
        }
    }
}
