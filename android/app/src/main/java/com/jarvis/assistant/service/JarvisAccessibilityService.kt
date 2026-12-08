package com.jarvis.assistant.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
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

    fun readScreenSummary(): String {
        val root = rootInActiveWindow ?: return "No active window accessible right now."
        val pkg = root.packageName?.toString().orEmpty()
        val texts = LinkedHashSet<String>()
        val clickables = LinkedHashSet<String>()
        val inputs = LinkedHashSet<String>()
        collectNodeInfo(root, texts, clickables, inputs, depth = 0)
        return buildString {
            appendLine("Active app: $pkg")
            if (clickables.isNotEmpty()) {
                appendLine("Buttons/clickable: ${clickables.take(15).joinToString(" | ")}")
            }
            if (inputs.isNotEmpty()) {
                appendLine("Input fields: ${inputs.take(6).joinToString(" | ")}")
            }
            if (texts.isNotEmpty()) {
                appendLine("Visible text: ${texts.take(25).joinToString(" | ")}")
            }
        }.trim()
    }

    fun performUiAction(action: String, targetText: String? = null, inputText: String? = null): String {
        return when (action.lowercase()) {
            "back" -> if (performGlobalAction(GLOBAL_ACTION_BACK)) "Pressed Back." else "Back action failed."
            "home" -> if (performGlobalAction(GLOBAL_ACTION_HOME)) "Went Home." else "Home action failed."
            "scroll_down" -> {
                val root = rootInActiveWindow ?: return "No active window."
                if (findAndScroll(root, AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) "Scrolled down." else "Nothing scrollable found."
            }
            "scroll_up" -> {
                val root = rootInActiveWindow ?: return "No active window."
                if (findAndScroll(root, AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)) "Scrolled up." else "Nothing scrollable found."
            }
            "tap", "click" -> {
                val target = targetText?.takeIf { it.isNotBlank() } ?: return "Missing target_text to tap."
                val root = rootInActiveWindow ?: return "No active window."
                if (findAndClickContains(root, target)) "Tapped '$target'." else "Could not find '$target' on screen."
            }
            "type", "input" -> {
                val textToType = inputText ?: return "Missing input_text to type."
                val root = rootInActiveWindow ?: return "No active window."
                if (findAndTypeText(root, targetText, textToType)) "Typed text into field." else "Could not find an editable field."
            }
            else -> "Unsupported UI action: $action"
        }
    }

    private fun collectNodeInfo(
        node: AccessibilityNodeInfo,
        texts: MutableSet<String>,
        clickables: MutableSet<String>,
        inputs: MutableSet<String>,
        depth: Int
    ) {
        if (depth > 14 || texts.size > 40) return
        val label = node.text?.toString()?.trim()?.takeIf { it.isNotBlank() }
            ?: node.contentDescription?.toString()?.trim()?.takeIf { it.isNotBlank() }
        if (label != null) {
            if (node.isEditable) {
                inputs.add(label)
            } else if (node.isClickable) {
                clickables.add(label)
            } else {
                texts.add(label)
            }
        } else if (node.isEditable) {
            inputs.add(node.hintText?.toString()?.takeIf { it.isNotBlank() } ?: "Text field")
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collectNodeInfo(child, texts, clickables, inputs, depth + 1)
        }
    }

    private fun findAndClickContains(node: AccessibilityNodeInfo, query: String): Boolean {
        val text = node.text?.toString()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        val matches = text.contains(query, ignoreCase = true) || desc.contains(query, ignoreCase = true)
        if (matches) {
            var cur: AccessibilityNodeInfo? = node
            var hops = 0
            while (cur != null && hops < 4) {
                if (cur.isClickable) {
                    return cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                }
                cur = cur.parent
                hops++
            }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            if (findAndClickContains(child, query)) return true
        }
        return false
    }

    private fun findAndTypeText(node: AccessibilityNodeInfo, targetHint: String?, text: String): Boolean {
        if (node.isEditable) {
            val hint = node.hintText?.toString().orEmpty()
            val curText = node.text?.toString().orEmpty()
            val desc = node.contentDescription?.toString().orEmpty()
            val matches = targetHint.isNullOrBlank() ||
                hint.contains(targetHint, ignoreCase = true) ||
                curText.contains(targetHint, ignoreCase = true) ||
                desc.contains(targetHint, ignoreCase = true)
            if (matches) {
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                }
                return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            if (findAndTypeText(child, targetHint, text)) return true
        }
        return false
    }

    private fun findAndScroll(node: AccessibilityNodeInfo, action: Int): Boolean {
        if (node.isScrollable) {
            return node.performAction(action)
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            if (findAndScroll(child, action)) return true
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
