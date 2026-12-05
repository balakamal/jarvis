package com.jarvis.assistant.brain

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.widget.Toast

/**
 * Bridges Jarvis habit detection with Samsung One UI's built-in "Modes and Routines"
 * (com.samsung.android.app.routines). System-level routines (DND, Wi-Fi, Bluetooth,
 * Battery Saver, Display/Sleep modes) are delegated to Samsung; AI, voice, and
 * app-automation routines stay inside Jarvis.
 */
object SamsungRoutineBridge {

    private const val SAMSUNG_ROUTINES_PKG = "com.samsung.android.app.routines"

    enum class RoutineTarget {
        SAMSUNG_NATIVE,
        JARVIS_INTERNAL
    }

    data class RoutineClassification(
        val target: RoutineTarget,
        val reason: String
    )

    private val SAMSUNG_NATIVE_KEYWORDS = listOf(
        "dnd", "do not disturb", "mute", "silent", "vibrate",
        "wifi", "wi-fi", "bluetooth", "mobile data", "5g",
        "battery", "power saving", "dark mode", "eye comfort",
        "brightness", "aod", "always on", "sleep mode", "driving mode", "work mode"
    )

    fun classifyRoutine(description: String): RoutineClassification {
        val lower = description.lowercase()
        val matched = SAMSUNG_NATIVE_KEYWORDS.firstOrNull { lower.contains(it) }
        return if (matched != null) {
            RoutineClassification(
                target = RoutineTarget.SAMSUNG_NATIVE,
                reason = "System setting ('$matched') is handled natively by Samsung Modes & Routines."
            )
        } else {
            RoutineClassification(
                target = RoutineTarget.JARVIS_INTERNAL,
                reason = "Requires Jarvis AI, Buds 3 voice, RemoteInput, or Accessibility automation."
            )
        }
    }

    fun isSamsungRoutinesInstalled(context: Context): Boolean {
        return try {
            context.packageManager.getPackageInfo(SAMSUNG_ROUTINES_PKG, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }

    fun openSamsungRoutines(context: Context, suggestedSummary: String? = null): Boolean {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(SAMSUNG_ROUTINES_PKG)
        return if (launchIntent != null) {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(launchIntent)
            if (!suggestedSummary.isNullOrBlank()) {
                Toast.makeText(
                    context,
                    "Jarvis suggestion: $suggestedSummary",
                    Toast.LENGTH_LONG
                ).show()
            }
            true
        } else {
            Toast.makeText(
                context,
                "Samsung Modes & Routines not found on this device.",
                Toast.LENGTH_SHORT
            ).show()
            false
        }
    }
}
