package com.jarvis.assistant.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            val serviceIntent = Intent(context, JarvisCoreService::class.java).apply {
                putExtra(JarvisCoreService.EXTRA_FROM_BOOT, true)
            }
            try {
                context.startForegroundService(serviceIntent)
            } catch (e: Exception) {
                Log.w("BootReceiver", "Could not start JarvisCoreService on boot: ${e.message}")
            }
        }
    }
}
