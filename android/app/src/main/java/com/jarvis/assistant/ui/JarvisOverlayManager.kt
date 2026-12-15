package com.jarvis.assistant.ui

import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

enum class OverlayPhase {
    LISTENING,
    THINKING,
    AWAITING_CONFIRM,
    SPEAKING,
    DONE,
    ERROR
}

data class OverlayUiState(
    val visible: Boolean = false,
    val phase: OverlayPhase = OverlayPhase.LISTENING,
    val statusText: String = "Listening…",
    val userQuery: String = "",
    val toolSteps: List<String> = emptyList(),
    val responseText: String = "",
    val confirmationPrompt: String? = null
)

/**
 * Gemini/Siri-style floating Titanium Slate bottom sheet rendered over any foreground app
 * via WindowManager TYPE_APPLICATION_OVERLAY.
 */
class JarvisOverlayManager(
    private val context: Context,
    private val onFollowUpMic: () -> Unit,
    private val onSubmitText: (String) -> Unit,
    private val onConfirmAction: (Boolean) -> Unit,
    private val onDismissed: () -> Unit = {}
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val uiContext: Context = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
        try {
            context.createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
        } catch (_: Exception) {
            context
        }
    } else {
        context
    }
    private val windowManager = uiContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    private val _state = MutableStateFlow(OverlayUiState())
    val state: StateFlow<OverlayUiState> = _state

    private var overlayView: ComposeView? = null
    private var lifecycleOwner: OverlayLifecycleOwner? = null
    private var autoDismissRunnable: Runnable? = null

    fun canDrawOverlay(): Boolean = Settings.canDrawOverlays(context)

    fun showListening(status: String = "Listening…") {
        cancelAutoDismiss()
        _state.value = OverlayUiState(
            visible = true,
            phase = OverlayPhase.LISTENING,
            statusText = status
        )
        attachIfNeeded()
    }

    fun setUserQuery(query: String) {
        _state.update {
            it.copy(
                userQuery = query,
                phase = OverlayPhase.THINKING,
                statusText = "Thinking…"
            )
        }
    }

    fun updateStage(stage: String) {
        _state.update { current ->
            val steps = if (stage.startsWith("⚙") || stage.startsWith("✓")) {
                (current.toolSteps + stage).distinct().takeLast(5)
            } else {
                current.toolSteps
            }
            current.copy(
                phase = OverlayPhase.THINKING,
                statusText = stage,
                toolSteps = steps
            )
        }
    }

    fun showConfirmation(prompt: String) {
        cancelAutoDismiss()
        _state.update {
            it.copy(
                visible = true,
                phase = OverlayPhase.AWAITING_CONFIRM,
                statusText = "Confirm action",
                confirmationPrompt = prompt
            )
        }
        attachIfNeeded()
    }

    fun showSpeaking(response: String) {
        cancelAutoDismiss()
        _state.update {
            it.copy(
                visible = true,
                phase = OverlayPhase.SPEAKING,
                statusText = "Speaking…",
                responseText = response,
                confirmationPrompt = null
            )
        }
        attachIfNeeded()
    }

    fun showDone(response: String, autoDismissMs: Long = 9_000L) {
        _state.update {
            it.copy(
                visible = true,
                phase = OverlayPhase.DONE,
                statusText = "Done",
                responseText = response,
                confirmationPrompt = null
            )
        }
        scheduleAutoDismiss(autoDismissMs)
    }

    fun showError(message: String) {
        _state.update {
            it.copy(
                visible = true,
                phase = OverlayPhase.ERROR,
                statusText = "Error",
                responseText = message,
                confirmationPrompt = null
            )
        }
        scheduleAutoDismiss(6_000L)
    }

    fun dismiss() {
        cancelAutoDismiss()
        mainHandler.post {
            val view = overlayView ?: return@post
            overlayView = null
            if (view.isAttachedToWindow) {
                try {
                    windowManager.removeViewImmediate(view)
                } catch (_: Exception) {
                }
            }
            lifecycleOwner?.handleDestroy()
            lifecycleOwner = null
            _state.value = OverlayUiState(visible = false)
            onDismissed()
        }
    }

    private fun scheduleAutoDismiss(delayMs: Long) {
        cancelAutoDismiss()
        val r = Runnable { dismiss() }
        autoDismissRunnable = r
        mainHandler.postDelayed(r, delayMs)
    }

    private fun cancelAutoDismiss() {
        autoDismissRunnable?.let { mainHandler.removeCallbacks(it) }
        autoDismissRunnable = null
    }

    private fun attachIfNeeded() {
        if (!canDrawOverlay()) return
        mainHandler.post {
            if (overlayView != null) return@post
            val owner = OverlayLifecycleOwner().also { it.handleCreate() }
            lifecycleOwner = owner

            val composeView = ComposeView(uiContext).apply {
                setViewTreeLifecycleOwner(owner)
                setViewTreeSavedStateRegistryOwner(owner)
                setViewTreeViewModelStoreOwner(owner)
                setContent {
                    val uiState by state.collectAsState()
                    MaterialTheme(
                        colorScheme = darkColorScheme(
                            background = Color(0xFF0D0E10),
                            surface = Color(0xFF17191D),
                            primary = Color(0xFF93C5FD),
                            secondary = Color(0xFFC4B5FD),
                            onBackground = Color(0xFFF4F4F5),
                            onSurface = Color(0xFFF4F4F5)
                        )
                    ) {
                        JarvisOverlaySheet(
                            state = uiState,
                            onInteraction = { cancelAutoDismiss() },
                            onFollowUpMic = {
                                cancelAutoDismiss()
                                onFollowUpMic()
                            },
                            onSubmitText = { txt ->
                                cancelAutoDismiss()
                                onSubmitText(txt)
                            },
                            onConfirm = { approved ->
                                cancelAutoDismiss()
                                onConfirmAction(approved)
                            },
                            onClose = { dismiss() }
                        )
                    }
                }
            }

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                y = 32
                softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            }

            try {
                windowManager.addView(composeView, params)
                overlayView = composeView
                owner.handleResume()
            } catch (_: Exception) {
                owner.handleDestroy()
                lifecycleOwner = null
            }
        }
    }

    private class OverlayLifecycleOwner :
        LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {
        private val registry = LifecycleRegistry(this)
        private val savedStateController = SavedStateRegistryController.create(this)
        private val store = ViewModelStore()

        override val lifecycle: Lifecycle get() = registry
        override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry
        override val viewModelStore: ViewModelStore get() = store

        fun handleCreate() {
            savedStateController.performRestore(null)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        }

        fun handleResume() {
            registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }

        fun handleDestroy() {
            registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
            store.clear()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun JarvisOverlaySheet(
    state: OverlayUiState,
    onInteraction: () -> Unit,
    onFollowUpMic: () -> Unit,
    onSubmitText: (String) -> Unit,
    onConfirm: (Boolean) -> Unit,
    onClose: () -> Unit
) {
    var showKeyboard by remember { mutableStateOf(false) }
    var draftText by remember { mutableStateOf("") }
    val overlayContext = androidx.compose.ui.platform.LocalContext.current
    val assistantName = remember {
        val wakeRaw = overlayContext.getSharedPreferences("jarvis_hotword", Context.MODE_PRIVATE)
            .getString("wake_word", "friday").orEmpty().ifBlank { "friday" }
        wakeRaw.replace(Regex("^hey\\s+"), "").trim()
            .split(" ").filter { it.isNotBlank() }
            .joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
            .ifBlank { "Friday" }
    }

    val transition = rememberInfiniteTransition(label = "orb")
    val pulse by transition.animateFloat(
        initialValue = 0.92f,
        targetValue = 1.12f,
        animationSpec = infiniteRepeatable(
            animation = tween(900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "orbScale"
    )
    val orbColor by animateColorAsState(
        targetValue = when (state.phase) {
            OverlayPhase.LISTENING -> Color(0xFF7AA2F7)
            OverlayPhase.THINKING -> Color(0xFF818CF8)
            OverlayPhase.AWAITING_CONFIRM -> Color(0xFFFBBF24)
            OverlayPhase.SPEAKING -> Color(0xFF4ADE80)
            OverlayPhase.DONE -> Color(0xFF7AA2F7)
            OverlayPhase.ERROR -> Color(0xFFF87171)
        },
        label = "orbColor"
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .imePadding()
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = Color(0xF513151A),
            border = BorderStroke(1.dp, Color(0xFFF5F4F0).copy(alpha = 0.10f)),
            shadowElevation = 16.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 14.dp)
            ) {
                // Header: Glowing Mini Orb + Status + Keyboard + Close
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .scale(if (state.phase == OverlayPhase.LISTENING || state.phase == OverlayPhase.THINKING) pulse else 1f)
                            .clip(CircleShape)
                            .background(
                                Brush.radialGradient(
                                    colors = listOf(orbColor, orbColor.copy(alpha = 0.25f), Color.Transparent)
                                )
                            )
                            .border(1.5.dp, orbColor.copy(alpha = 0.8f), CircleShape)
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = assistantName,
                            color = Color(0xFFF5F4F0),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = state.statusText,
                            color = orbColor,
                            fontSize = 12.sp
                        )
                    }
                    IconButton(
                        onClick = {
                            onInteraction()
                            showKeyboard = !showKeyboard
                        },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            Icons.Rounded.Keyboard,
                            contentDescription = "Type command",
                            tint = Color(0xFFA1A1AA),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    IconButton(
                        onClick = onClose,
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            Icons.Rounded.Close,
                            contentDescription = "Close overlay",
                            tint = Color(0xFFA1A1AA),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                // User transcript
                if (state.userQuery.isNotBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "“${state.userQuery}”",
                        color = Color(0xFFA1A1AA),
                        fontSize = 13.sp
                    )
                }

                // Live tool steps
                if (state.toolSteps.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        state.toolSteps.forEach { step ->
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color(0xFF1E2128))
                                    .border(1.dp, Color(0xFF2E333D), RoundedCornerShape(10.dp))
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Text(
                                    text = step,
                                    color = Color(0xFFCBD5E1),
                                    fontSize = 11.sp
                                )
                            }
                        }
                    }
                }

                // Confirmation Bar for high-impact actions
                if (state.phase == OverlayPhase.AWAITING_CONFIRM && !state.confirmationPrompt.isNullOrBlank()) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = state.confirmationPrompt,
                        color = Color(0xFFF4F4F5),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        OutlinedButton(
                            onClick = { onConfirm(false) },
                            border = BorderStroke(1.dp, Color(0xFF3F4451)),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Cancel", color = Color(0xFFD4D4D8))
                        }
                        Button(
                            onClick = { onConfirm(true) },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFF93C5FD),
                                contentColor = Color(0xFF0D0E10)
                            ),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Confirm", fontWeight = FontWeight.SemiBold)
                        }
                    }
                } else if (state.responseText.isNotBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 190.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        Text(
                            text = state.responseText,
                            color = Color(0xFFF4F4F5),
                            fontSize = 14.sp,
                            lineHeight = 20.sp
                        )
                    }
                }

                // Optional quick keyboard input
                if (showKeyboard) {
                    Spacer(Modifier.height(10.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color(0xFF1D2026))
                            .border(1.dp, Color(0xFF2F3440), RoundedCornerShape(16.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        BasicTextField(
                            value = draftText,
                            onValueChange = {
                                onInteraction()
                                draftText = it
                            },
                            textStyle = TextStyle(color = Color(0xFFF4F4F5), fontSize = 14.sp),
                            cursorBrush = SolidColor(Color(0xFF93C5FD)),
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                            decorationBox = { inner ->
                                if (draftText.isEmpty()) {
                                    Text("Ask or tell Jarvis to do something…", color = Color(0xFF71717A), fontSize = 13.sp)
                                }
                                inner()
                            }
                        )
                        Icon(
                            Icons.Rounded.Send,
                            contentDescription = "Send",
                            tint = if (draftText.isNotBlank()) Color(0xFF93C5FD) else Color(0xFF52525B),
                            modifier = Modifier
                                .size(20.dp)
                                .clickable(enabled = draftText.isNotBlank()) {
                                    val q = draftText.trim()
                                    draftText = ""
                                    showKeyboard = false
                                    onSubmitText(q)
                                }
                        )
                    }
                }

                // Follow-up mic pill when done/error
                if (state.phase == OverlayPhase.DONE || state.phase == OverlayPhase.ERROR) {
                    Spacer(Modifier.height(10.dp))
                    Row(
                        horizontalArrangement = Arrangement.End,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(RoundedCornerShape(20.dp))
                                .background(Color(0xFF22252B))
                                .border(1.dp, Color(0xFF333844), RoundedCornerShape(20.dp))
                                .clickable { onFollowUpMic() }
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Icon(
                                Icons.Rounded.Mic,
                                contentDescription = "Follow up",
                                tint = Color(0xFF93C5FD),
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("Follow up", color = Color(0xFFE4E4E7), fontSize = 12.sp)
                        }
                    }
                }
            }
        }
    }
}
