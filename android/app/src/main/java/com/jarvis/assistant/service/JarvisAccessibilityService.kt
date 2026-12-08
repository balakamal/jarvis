package com.jarvis.assistant.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Hands-free UI automation service:
 * - Launches meeting URLs (Teams, Meet, Zoom) and taps "Join" / "Join now" automatically.
 * - Can navigate messaging apps when no inline RemoteInput notification is available.
 */
class JarvisAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var pendingAction: AutomationTask? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val task = pendingAction ?: return
        val root = rootInActiveWindow ?: return

        when (task) {
            is AutomationTask.AutoJoinMeeting -> {
                if (System.currentTimeMillis() > task.expiresAt) {
                    pendingAction = null
                    return
                }
                val joinLabels = listOf("Join now", "Join meeting", "Join", "Ask to join")
                if (findAndClickButton(root, joinLabels)) {
                    pendingAction = null
                }
            }
        }
    }

    override fun onInterrupt() {
        pendingAction = null
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    fun launchAndJoinMeeting(meetingUrl: String) {
        pendingAction = AutomationTask.AutoJoinMeeting(
            url = meetingUrl,
            expiresAt = System.currentTimeMillis() + 30_000L
        )
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(meetingUrl)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(intent)

        // Fallback poll in case window state event was missed
        mainHandler.postDelayed({
            val root = rootInActiveWindow
            if (root != null && pendingAction is AutomationTask.AutoJoinMeeting) {
                if (findAndClickButton(root, listOf("Join now", "Join meeting", "Join"))) {
                    pendingAction = null
                }
            }
        }, 3500L)
    }

    private fun findAndClickButton(node: AccessibilityNodeInfo, labels: List<String>): Boolean {
        val text = node.text?.toString()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        val matches = labels.any {
            text.equals(it, ignoreCase = true) || desc.equals(it, ignoreCase = true)
        }
        if (matches && node.isClickable) {
            return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
        if (matches && node.parent?.isClickable == true) {
            return node.parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            if (findAndClickButton(child, labels)) return true
        }
        return false
    }

    sealed class AutomationTask {
        data class AutoJoinMeeting(val url: String, val expiresAt: Long) : AutomationTask()
    }

    companion object {
        @Volatile
        var instance: JarvisAccessibilityService? = null
            private set

        fun isEnabled(): Boolean = instance != null

        fun isEnabled(context: Context): Boolean {
            if (instance != null) return true
            val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
                ?: return false
            val enabledServices = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            return enabledServices.any { info ->
                val si = info.resolveInfo?.serviceInfo ?: return@any false
                si.packageName == context.packageName && si.name == JarvisAccessibilityService::class.java.name
            }
        }
    }
}
