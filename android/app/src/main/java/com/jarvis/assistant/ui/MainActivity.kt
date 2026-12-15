package com.jarvis.assistant.ui

import android.Manifest
import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CalendarToday
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import com.jarvis.assistant.BuildConfig
import com.jarvis.assistant.JarvisApp
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.jarvis.assistant.audio.BudsAudioManager
import com.jarvis.assistant.audio.HotwordMode
import com.jarvis.assistant.audio.HotwordState
import com.jarvis.assistant.audio.SpeakerVoiceprint
import com.jarvis.assistant.brain.AppUpdateManager
import com.jarvis.assistant.brain.AppUpdateState
import com.jarvis.assistant.brain.ConversationMessage
import com.jarvis.assistant.brain.ConversationStore
import com.jarvis.assistant.brain.JarvisBrain
import com.jarvis.assistant.brain.LocalModelState
import com.jarvis.assistant.brain.MessageRole
import com.jarvis.assistant.brain.MessageStatus
import com.jarvis.assistant.brain.ModelPreset
import com.jarvis.assistant.brain.SamsungRoutineBridge
import com.jarvis.assistant.data.AutoReplyRuleEntity
import com.jarvis.assistant.service.JarvisAccessibilityService
import com.jarvis.assistant.service.JarvisCoreService
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class JarvisTab { HOME, ROUTINES, MEMORY, SYSTEM }
private enum class OrbState { IDLE, LISTENING, THINKING, SPEAKING }
private enum class RestrictedPermissionType(
    val title: String,
    val settingsPathHint: String,
    val settingsAction: String
) {
    NOTIFICATION_LISTENER(
        title = "Notification Auto-Reply",
        settingsPathHint = "Notification access → Jarvis Notification Listener",
        settingsAction = Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS
    ),
    ACCESSIBILITY(
        title = "Hands-Free Accessibility",
        settingsPathHint = "Installed apps → Jarvis Hands-Free Automation",
        settingsAction = Settings.ACTION_ACCESSIBILITY_SETTINGS
    )
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        JarvisCoreService.start(this)

        setContent {
            val fontManager = remember { AppFontManager.getInstance(this) }
            val activeFontFamily by fontManager.fontFamily.collectAsState()
            LaunchedEffect(Unit) {
                fontManager.ensureActiveFontLoaded()
            }
            JarvisTheme(fontFamily = activeFontFamily) {
                JarvisHudScreen()
            }
        }
    }
}

@Composable
fun JarvisTheme(
    fontFamily: FontFamily = FontFamily.SansSerif,
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Color(0xFF7AA2F7),
            secondary = Color(0xFF818CF8),
            background = Color(0xFF0B0C0E),
            surface = Color(0xFF13151A),
            surfaceVariant = Color(0xFF1B1E25),
            onPrimary = Color(0xFF080B12),
            onBackground = Color(0xFFF5F4F0),
            onSurface = Color(0xFFF5F4F0),
            onSurfaceVariant = Color(0xFFA6A6AD)
        ),
        typography = Typography(
            headlineMedium = TextStyle(
                fontFamily = fontFamily,
                fontWeight = FontWeight.Medium,
                fontSize = 22.sp,
                letterSpacing = (-0.5).sp
            ),
            titleLarge = TextStyle(
                fontFamily = fontFamily,
                fontWeight = FontWeight.Normal,
                fontSize = 20.sp,
                lineHeight = 28.sp,
                letterSpacing = (-0.3).sp
            ),
            titleMedium = TextStyle(
                fontFamily = fontFamily,
                fontWeight = FontWeight.SemiBold,
                fontSize = 16.sp
            ),
            bodyLarge = TextStyle(
                fontFamily = fontFamily,
                fontWeight = FontWeight.Normal,
                fontSize = 16.sp,
                lineHeight = 24.sp
            ),
            bodyMedium = TextStyle(
                fontFamily = fontFamily,
                fontWeight = FontWeight.Normal,
                fontSize = 14.sp,
                lineHeight = 20.sp
            ),
            bodySmall = TextStyle(
                fontFamily = fontFamily,
                fontWeight = FontWeight.Normal,
                fontSize = 12.sp,
                lineHeight = 16.sp
            ),
            labelLarge = TextStyle(
                fontFamily = fontFamily,
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp
            ),
            labelSmall = TextStyle(
                fontFamily = fontFamily,
                fontWeight = FontWeight.Medium,
                fontSize = 11.sp,
                letterSpacing = 0.4.sp
            )
        ),
        content = content
    )
}

@Composable
fun JarvisHudScreen() {
    val context = LocalContext.current
    val app = context.applicationContext as JarvisApp
    val dao = app.database.jarvisDao()
    val scope = rememberCoroutineScope()
    val brain = remember { JarvisBrain.getInstance(context) }
    val audio = remember { BudsAudioManager.getInstance(context) }
    val updateManager = remember { AppUpdateManager(context) }

    val logs by dao.observeRecentLogs().collectAsState(initial = emptyList())
    val sessions by dao.observeSessions().collectAsState(initial = emptyList())
    val activeSessionId by ConversationStore.activeSessionId.collectAsState()
    val rules by dao.observeRules().collectAsState(initial = emptyList())
    val modelState by brain.localLlm.state.collectAsState()
    val updateState by updateManager.state.collectAsState()
    var selectedPreset by remember { mutableStateOf(ModelPreset.GEMMA3N_E2B_Q4) }
    var hfToken by remember { mutableStateOf(brain.localLlm.getHfToken()) }

    val modelPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch { brain.localLlm.importFromUri(uri) }
        }
    }

    var selectedTab by remember { mutableStateOf(JarvisTab.HOME) }
    var promptText by remember { mutableStateOf("") }
    var savedWakeWord by remember { mutableStateOf(JarvisCoreService.getWakeWord(context)) }
    val assistantName = remember(savedWakeWord) {
        val stripped = savedWakeWord.replace(Regex("^hey\\s+"), "").trim().ifBlank { "friday" }
        stripped.split(" ").filter { it.isNotBlank() }.joinToString(" ") { w ->
            w.replaceFirstChar { it.uppercase() }
        }
    }
    var showProfileSheet by remember { mutableStateOf(false) }
    var personaMode by remember { mutableStateOf(brain.getPersonaMode()) }
    var archetype by remember { mutableStateOf(brain.getArchetype()) }
    var userName by remember { mutableStateOf(brain.getUserName()) }
    var customInstructions by remember { mutableStateOf(brain.getCustomInstructions()) }
    val vipContacts = remember { brain.getVipContacts() }
    var briefingPlaying by remember { mutableStateOf(false) }
    val messages by ConversationStore.messages.collectAsState()
    val isListening by audio.isListening.collectAsState()
    val isSpeaking by audio.isSpeaking.collectAsState()
    val isThinking = messages.any { it.status == MessageStatus.THINKING }
    val orbState = when {
        isListening -> OrbState.LISTENING
        isThinking -> OrbState.THINKING
        isSpeaking -> OrbState.SPEAKING
        else -> OrbState.IDLE
    }
    val homeListState = rememberLazyListState()

    var isNotifEnabled by remember {
        mutableStateOf(NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName))
    }
    var isAccessEnabled by remember { mutableStateOf(JarvisAccessibilityService.isEnabled(context)) }
    var isUsageEnabled by remember { mutableStateOf(hasUsageStatsPermission(context)) }
    var isOverlayEnabled by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var isBatteryUnrestricted by remember {
        mutableStateOf(
            (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)
                ?.isIgnoringBatteryOptimizations(context.packageName) == true
        )
    }
    var restrictedGuideTarget by remember { mutableStateOf<RestrictedPermissionType?>(null) }
    val budsConnected by audio.earphoneConnected.collectAsState()
    val budsName = remember(budsConnected) { audio.getConnectedEarphoneName() ?: "Buds 3" }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        // Re-promote foreground service with newly granted mic/bluetooth types
        JarvisCoreService.start(context)
        JarvisCoreService.refreshHotword()
        audio.refreshEarphoneStatus()
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                isNotifEnabled = NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
                isAccessEnabled = JarvisAccessibilityService.isEnabled(context)
                isUsageEnabled = hasUsageStatsPermission(context)
                isOverlayEnabled = Settings.canDrawOverlays(context)
                isBatteryUnrestricted = (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)
                    ?.isIgnoringBatteryOptimizations(context.packageName) == true
                if ((restrictedGuideTarget == RestrictedPermissionType.ACCESSIBILITY && isAccessEnabled) ||
                    (restrictedGuideTarget == RestrictedPermissionType.NOTIFICATION_LISTENER && isNotifEnabled)
                ) {
                    restrictedGuideTarget = null
                }
                audio.refreshEarphoneStatus()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(Unit) {
        val perms = mutableListOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.READ_CALENDAR,
            Manifest.permission.WRITE_CALENDAR,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.CALL_PHONE
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            perms.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val missing = perms.filter {
            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            permissionLauncher.launch(missing.toTypedArray())
        }
        updateManager.checkForUpdate()
    }

    val readyCount = listOf(isNotifEnabled, isAccessEnabled, isUsageEnabled).count { it }

    fun submitQuery(query: String, fromVoice: Boolean = false) {
        val q = query.trim()
        if (q.isEmpty()) return
        selectedTab = JarvisTab.HOME
        audio.stopSpeaking()
        val history = ConversationStore.getRecentHistory(6)
        ConversationStore.addUserMessage(q)
        val thinkingId = ConversationStore.startJarvisThinking("Understanding request…")
        scope.launch {
            try {
                val res = brain.processUserQuery(
                    query = q,
                    history = history,
                    onStageChange = { stage ->
                        ConversationStore.updateThinkingStage(thinkingId, stage)
                    }
                )
                ConversationStore.completeJarvisMessage(thinkingId, res)
                if (fromVoice) {
                    audio.speak(res)
                }
            } catch (e: Exception) {
                ConversationStore.completeJarvisMessage(
                    thinkingId,
                    "Something went wrong: ${e.message ?: "unknown error"}",
                    isError = true
                )
            }
        }
    }

    fun triggerVoiceWindow() {
        if (isSpeaking) {
            audio.stopSpeaking()
            return
        }
        if (isListening) {
            return
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            ConversationStore.addNotificationEvent("Microphone permission is required for voice commands.")
            permissionLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
            return
        }
        scope.launch {
            JarvisCoreService.pauseHotword()
            try {
                val spoken = audio.askAndListen("Listening.", listenTimeoutMs = 8_000L)
                if (!spoken.isNullOrBlank()) {
                    submitQuery(spoken, fromVoice = true)
                }
            } finally {
                JarvisCoreService.resumeHotword()
            }
        }
    }

    LaunchedEffect(messages.size, messages.lastOrNull()?.status) {
        if (selectedTab == JarvisTab.HOME && messages.isNotEmpty()) {
            homeListState.animateScrollToItem(messages.lastIndex)
        }
    }

    val auraAlpha by animateFloatAsState(
        targetValue = when (orbState) {
            OrbState.LISTENING -> 0.55f
            OrbState.THINKING -> 0.40f
            OrbState.SPEAKING -> 0.30f
            OrbState.IDLE -> 0f
        },
        animationSpec = tween(350),
        label = "edgeAura"
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0B0C0E))
    ) {
        // Subtle cool ambient top glow
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(220.dp)
                .background(
                    Brush.verticalGradient(
                        listOf(
                            Color(0xFF7AA2F7).copy(alpha = if (auraAlpha > 0f) auraAlpha * 0.35f else 0.08f),
                            Color.Transparent
                        )
                    )
                )
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
        ) {
            // Standard Mobile Header: Leading Back + Brand + Mode Pill, Trailing Profile Avatar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (selectedTab == JarvisTab.HOME && messages.isNotEmpty()) {
                        IconButton(
                            onClick = {
                                audio.stopSpeaking()
                                ConversationStore.clearConversation()
                            },
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(
                                Icons.Rounded.ArrowBack,
                                contentDescription = "Back to Brief",
                                tint = Color(0xFFF5F4F0),
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    Text(
                        assistantName,
                        style = MaterialTheme.typography.headlineMedium,
                        color = Color(0xFFF5F4F0),
                        fontWeight = FontWeight.SemiBold
                    )
                    Surface(
                        shape = CircleShape,
                        color = Color(0xFF13151A),
                        border = BorderStroke(1.dp, Color(0xFFF5F4F0).copy(alpha = 0.07f))
                    ) {
                        Text(
                            text = personaMode,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = Color(0xFF7AA2F7),
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                    if (orbState != OrbState.IDLE) {
                        CompactStatusBadge(
                            orbState = orbState,
                            onStopSpeaking = { audio.stopSpeaking() }
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (budsConnected) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(if (orbState == OrbState.LISTENING) Color(0xFF4ADE80) else Color(0xFF7AA2F7))
                            )
                            Text(
                                text = if (orbState == OrbState.LISTENING) "Listening" else budsName,
                                fontSize = 12.sp,
                                color = if (orbState == OrbState.LISTENING) Color(0xFF4ADE80) else Color(0xFFA6A6AD)
                            )
                        }
                    }

                    // Profile Avatar (replaces duplicate Settings button)
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF1B1E25))
                            .border(1.dp, Color(0xFFF5F4F0).copy(alpha = 0.14f), CircleShape)
                            .clickable { showProfileSheet = true },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = userName.take(1).uppercase(),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(0xFF7AA2F7)
                        )
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(2.dp)
                                .size(9.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF4ADE80))
                                .border(1.5.dp, Color(0xFF0B0C0E), CircleShape)
                        )
                    }
                }
            }

            // Tab Content
            LazyColumn(
                state = homeListState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                contentPadding = PaddingValues(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                when (selectedTab) {
                    JarvisTab.HOME -> {
                        if (messages.isEmpty()) {
                            item {
                                val greetingText = when (archetype) {
                                    "FRIDAY" -> "Morning, $userName."
                                    "JARVIS" -> "Good morning, Sir."
                                    else -> "Ready, $userName."
                                }
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 12.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(18.dp)
                                ) {
                                    Text(
                                        text = greetingText,
                                        fontSize = 26.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        letterSpacing = (-0.5).sp,
                                        color = Color(0xFFF5F4F0),
                                        textAlign = TextAlign.Center
                                    )

                                    SignatureVoiceWaveCore(
                                        orbState = orbState,
                                        isBriefingPlaying = briefingPlaying,
                                        onClick = { triggerVoiceWindow() }
                                    )

                                    Text(
                                        text = when {
                                            orbState == OrbState.LISTENING -> "Listening…"
                                            briefingPlaying -> "Playing brief…"
                                            else -> "Tap or pinch $budsName"
                                        },
                                        fontSize = 12.sp,
                                        color = Color(0xFF86868E)
                                    )

                                    Spacer(modifier = Modifier.height(6.dp))

                                    // 1-Line Morning Brief Card
                                    Surface(
                                        shape = RoundedCornerShape(18.dp),
                                        color = Color(0xFF13151A),
                                        border = BorderStroke(1.dp, Color(0xFFF5F4F0).copy(alpha = 0.07f)),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable { submitQuery("Give me my morning briefing of calendar and unread messages") }
                                                .padding(horizontal = 16.dp, vertical = 12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text("Morning Brief", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFFF5F4F0))
                                                Text(
                                                    if (briefingPlaying) "Speaking via $budsName…" else "Calendar & VIP summary",
                                                    fontSize = 12.sp,
                                                    color = Color(0xFF86868E)
                                                )
                                            }
                                            IconButton(
                                                onClick = {
                                                    if (briefingPlaying) {
                                                        audio.stopSpeaking()
                                                        briefingPlaying = false
                                                    } else {
                                                        briefingPlaying = true
                                                        submitQuery("Give me a quick 2-sentence morning briefing", fromVoice = true)
                                                    }
                                                },
                                                modifier = Modifier
                                                    .size(40.dp)
                                                    .clip(CircleShape)
                                                    .background(Color(0xFF7AA2F7))
                                            ) {
                                                Icon(
                                                    if (briefingPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                                    contentDescription = "Play brief",
                                                    tint = Color(0xFF080B12)
                                                )
                                            }
                                        }
                                    }

                                    // 1-Line Up Next Card
                                    Surface(
                                        onClick = { submitQuery("What is my next meeting?") },
                                        shape = RoundedCornerShape(18.dp),
                                        color = Color(0xFF13151A),
                                        border = BorderStroke(1.dp, Color(0xFFF5F4F0).copy(alpha = 0.07f)),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                                        ) {
                                            Icon(Icons.Rounded.CalendarToday, contentDescription = null, tint = Color(0xFF7AA2F7), modifier = Modifier.size(18.dp))
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text("Next Meeting", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFFF5F4F0))
                                                Text("Check calendar & auto-join", fontSize = 12.sp, color = Color(0xFF86868E))
                                            }
                                        }
                                    }

                                    // 2 Minimal Quick Workflows
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Surface(
                                            onClick = { submitQuery("Run Commute Mode: check unread messages and open Spotify") },
                                            shape = RoundedCornerShape(18.dp),
                                            color = Color(0xFF13151A),
                                            border = BorderStroke(1.dp, Color(0xFFF5F4F0).copy(alpha = 0.07f)),
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                Icon(Icons.Rounded.Bolt, contentDescription = null, tint = Color(0xFF7AA2F7), modifier = Modifier.size(16.dp))
                                                Text("Commute", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFFF5F4F0))
                                            }
                                        }
                                        Surface(
                                            onClick = { submitQuery("Prep my next meeting and check notifications") },
                                            shape = RoundedCornerShape(18.dp),
                                            color = Color(0xFF13151A),
                                            border = BorderStroke(1.dp, Color(0xFFF5F4F0).copy(alpha = 0.07f)),
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                Icon(Icons.Rounded.Bolt, contentDescription = null, tint = Color(0xFF7AA2F7), modifier = Modifier.size(16.dp))
                                                Text("Meeting Prep", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFFF5F4F0))
                                            }
                                        }
                                    }
                                }
                            }
                        } else {
                            val lastJarvisId = messages.lastOrNull {
                                it.role == MessageRole.JARVIS && it.status == MessageStatus.DONE
                            }?.id
                            items(messages, key = { it.id }) { msg ->
                                ConversationMessageRow(
                                    message = msg,
                                    isLatestJarvis = msg.id == lastJarvisId,
                                    isSpeaking = isSpeaking,
                                    onFollowUp = { followUp -> submitQuery(followUp) },
                                    onStopSpeaking = { audio.stopSpeaking() }
                                )
                            }
                        }
                    }

                    JarvisTab.ROUTINES -> {
                        item {
                            Surface(
                                shape = RoundedCornerShape(20.dp),
                                color = Color(0xFF17191D),
                                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.10f))
                            ) {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text("App Updates", fontWeight = FontWeight.SemiBold, color = Color.White)
                                        Text(
                                            "v${BuildConfig.VERSION_NAME}",
                                            fontSize = 11.sp,
                                            color = Color(0xFFA1A1AA)
                                        )
                                    }
                                    when (val us = updateState) {
                                        is AppUpdateState.Idle,
                                        is AppUpdateState.UpToDate -> {
                                            Text(
                                                "You are on the latest build (${BuildConfig.VERSION_NAME}).",
                                                fontSize = 12.sp,
                                                color = Color(0xFF34D399)
                                            )
                                            OutlinedButton(
                                                onClick = { scope.launch { updateManager.checkForUpdate() } },
                                                shape = CircleShape
                                            ) {
                                                Text("Check for Updates", fontSize = 12.sp, color = Color(0xFF93C5FD))
                                            }
                                        }
                                        is AppUpdateState.Checking -> {
                                            Text("Checking GitHub artifact version…", fontSize = 12.sp, color = Color(0xFF93C5FD))
                                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                        }
                                        is AppUpdateState.UpdateAvailable -> {
                                            Text(
                                                "New APK available: v${us.info.versionName} (build ${us.info.versionCode})",
                                                fontSize = 12.sp,
                                                color = Color(0xFF93C5FD),
                                                fontWeight = FontWeight.Medium
                                            )
                                            Button(
                                                onClick = { updateManager.openUpdateInBrowser(us.info) },
                                                shape = CircleShape,
                                                colors = ButtonDefaults.buttonColors(
                                                    containerColor = Color(0xFF93C5FD),
                                                    contentColor = Color(0xFF0D0E10)
                                                )
                                            ) {
                                                Text("Download Update in Browser", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                            }
                                        }
                                        is AppUpdateState.Error -> {
                                            Text(us.message, fontSize = 12.sp, color = Color(0xFFF87171))
                                            OutlinedButton(
                                                onClick = { scope.launch { updateManager.checkForUpdate() } },
                                                shape = CircleShape
                                            ) {
                                                Text("Retry Check", fontSize = 12.sp, color = Color(0xFF93C5FD))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        item {
                            Surface(
                                shape = RoundedCornerShape(20.dp),
                                color = Color(0xFF17191D),
                                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.10f))
                            ) {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text("SAMSUNG NATIVE", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF34D399))
                                        Text(
                                            if (SamsungRoutineBridge.isSamsungRoutinesInstalled(context)) "One UI Detected" else "Fallback Mode",
                                            fontSize = 11.sp,
                                            color = Color(0xFFA1A1AA)
                                        )
                                    }
                                    Text(
                                        "Delegate System Habits to Samsung Modes & Routines",
                                        fontWeight = FontWeight.Medium,
                                        fontSize = 14.sp,
                                        color = Color(0xFFF4F4F5)
                                    )
                                    Text(
                                        "DND during meetings, Battery Saver, Wi-Fi & Display rules run natively in One UI without extra battery drain.",
                                        fontSize = 12.sp,
                                        color = Color(0xFFA1A1AA)
                                    )
                                    Button(
                                        onClick = {
                                            SamsungRoutineBridge.openSamsungRoutines(
                                                context,
                                                "Turn on DND & Mute Media during calendar meetings"
                                            )
                                        },
                                        shape = CircleShape,
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = Color(0xFF22252B),
                                            contentColor = Color(0xFF93C5FD)
                                        )
                                    ) {
                                        Text("Open Samsung Modes & Routines", fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                        item {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("Jarvis AI Rules (${rules.size})", fontWeight = FontWeight.SemiBold, color = Color.White)
                                TextButton(onClick = {
                                    scope.launch {
                                        dao.insertAutoReplyRule(
                                            AutoReplyRuleEntity(
                                                packageName = "com.whatsapp",
                                                senderPattern = "*",
                                                condition = "in_meeting",
                                                replyTemplate = "In a meeting right now, will call you back shortly.",
                                                autoSendWithoutAsking = false
                                            )
                                        )
                                    }
                                }) { Text("+ Add Rule") }
                            }
                        }
                        items(rules) { rule ->
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = Color(0xFF111827),
                                border = BorderStroke(1.dp, Color(0xFF1F2937))
                            ) {
                                Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text("${rule.packageName.substringAfterLast('.')} (${rule.senderPattern})", fontWeight = FontWeight.Medium, color = Color.White, fontSize = 14.sp)
                                        Text(
                                            if (rule.autoSendWithoutAsking) "Auto-send" else "Ask Buds 3",
                                            color = if (rule.autoSendWithoutAsking) Color(0xFF4ADE80) else Color(0xFFFBBF24),
                                            fontSize = 12.sp
                                        )
                                    }
                                    Text("\"${rule.replyTemplate}\"", color = Color(0xFF94A3B8), fontSize = 13.sp)
                                }
                            }
                        }
                    }

                    JarvisTab.MEMORY -> {
                        item {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("Past Conversations", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFFF4F4F5))
                                TextButton(onClick = {
                                    ConversationStore.startNewSession()
                                    selectedTab = JarvisTab.HOME
                                }) {
                                    Text("+ New Chat", fontSize = 12.sp, color = Color(0xFF93C5FD))
                                }
                            }
                        }
                        if (sessions.isEmpty()) {
                            item {
                                Text(
                                    "No saved conversations yet. Start chatting on Home!",
                                    fontSize = 12.sp,
                                    color = Color(0xFFA1A1AA),
                                    modifier = Modifier.padding(vertical = 8.dp)
                                )
                            }
                        } else {
                            items(sessions, key = { it.id }) { session ->
                                val isCurrent = session.id == activeSessionId
                                Surface(
                                    onClick = {
                                        ConversationStore.loadSession(session.id)
                                        selectedTab = JarvisTab.HOME
                                    },
                                    shape = RoundedCornerShape(16.dp),
                                    color = if (isCurrent) Color(0xFF1A2234) else Color(0xFF17191D),
                                    border = BorderStroke(
                                        1.dp,
                                        if (isCurrent) Color(0xFF93C5FD).copy(alpha = 0.45f) else Color.White.copy(alpha = 0.08f)
                                    )
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                Text(
                                                    session.title,
                                                    fontSize = 14.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = Color(0xFFF4F4F5),
                                                    maxLines = 1,
                                                    modifier = Modifier.weight(1f, fill = false)
                                                )
                                                Text(
                                                    if (isCurrent) "Active" else "Resume →",
                                                    fontSize = 11.sp,
                                                    color = if (isCurrent) Color(0xFF34D399) else Color(0xFF93C5FD),
                                                    fontWeight = FontWeight.Medium
                                                )
                                            }
                                            if (session.preview.isNotBlank()) {
                                                Text(
                                                    session.preview,
                                                    fontSize = 12.sp,
                                                    color = Color(0xFFA1A1AA),
                                                    maxLines = 2
                                                )
                                            }
                                        }
                                        IconButton(
                                            onClick = { ConversationStore.deleteSession(session.id) },
                                            modifier = Modifier.size(32.dp)
                                        ) {
                                            Icon(
                                                Icons.Rounded.Close,
                                                contentDescription = "Delete conversation",
                                                tint = Color(0xFF71717A),
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        item {
                            Text(
                                "Activity Logs",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFFF4F4F5),
                                modifier = Modifier.padding(top = 8.dp)
                            )
                        }
                        items(logs.take(25)) { log ->
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = Color(0xFF111827),
                                border = BorderStroke(1.dp, Color(0xFF1F2937))
                            ) {
                                Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(log.source, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF38BDF8))
                                    Text(log.message, fontSize = 13.sp, color = Color(0xFFE2E8F0))
                                }
                            }
                        }
                    }

                    JarvisTab.SYSTEM -> {
                        item {
                            Surface(
                                shape = RoundedCornerShape(20.dp),
                                color = Color(0xFF17191D),
                                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.10f))
                            ) {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text("App Updates", fontWeight = FontWeight.SemiBold, color = Color.White)
                                        Text(
                                            "v${BuildConfig.VERSION_NAME}",
                                            fontSize = 11.sp,
                                            color = Color(0xFFA1A1AA)
                                        )
                                    }
                                    when (val us = updateState) {
                                        is AppUpdateState.Idle,
                                        is AppUpdateState.UpToDate -> {
                                            Text(
                                                "You are on the latest build (${BuildConfig.VERSION_NAME}).",
                                                fontSize = 12.sp,
                                                color = Color(0xFF34D399)
                                            )
                                            OutlinedButton(
                                                onClick = { scope.launch { updateManager.checkForUpdate() } },
                                                shape = CircleShape
                                            ) {
                                                Text("Check for Updates", fontSize = 12.sp, color = Color(0xFF93C5FD))
                                            }
                                        }
                                        is AppUpdateState.Checking -> {
                                            Text("Checking GitHub artifact version…", fontSize = 12.sp, color = Color(0xFF93C5FD))
                                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                        }
                                        is AppUpdateState.UpdateAvailable -> {
                                            Text(
                                                "New APK available: v${us.info.versionName} (build ${us.info.versionCode})",
                                                fontSize = 12.sp,
                                                color = Color(0xFF93C5FD),
                                                fontWeight = FontWeight.Medium
                                            )
                                            Button(
                                                onClick = { updateManager.openUpdateInBrowser(us.info) },
                                                shape = CircleShape,
                                                colors = ButtonDefaults.buttonColors(
                                                    containerColor = Color(0xFF93C5FD),
                                                    contentColor = Color(0xFF0D0E10)
                                                )
                                            ) {
                                                Text("Download Update in Browser", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                            }
                                        }
                                        is AppUpdateState.Error -> {
                                            Text(us.message, fontSize = 12.sp, color = Color(0xFFF87171))
                                            OutlinedButton(
                                                onClick = { scope.launch { updateManager.checkForUpdate() } },
                                                shape = CircleShape
                                            ) {
                                                Text("Retry Check", fontSize = 12.sp, color = Color(0xFF93C5FD))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        item {
                            Surface(
                                shape = RoundedCornerShape(20.dp),
                                color = Color(0xFF17191D),
                                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.10f))
                            ) {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Text("Local AI Model (Offline LLM)", fontWeight = FontWeight.SemiBold, color = Color.White)
                                    when (val ms = modelState) {
                                        is LocalModelState.NotInstalled -> {
                                            Text(
                                                "Choose an optimized model to download, or import a .task / .litertlm file from Downloads.",
                                                fontSize = 12.sp,
                                                color = Color(0xFFA1A1AA)
                                            )
                                            Row(
                                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                ModelPreset.entries.forEach { preset ->
                                                    FilterChip(
                                                        selected = selectedPreset == preset,
                                                        onClick = { selectedPreset = preset },
                                                        label = { Text(preset.label, fontSize = 11.sp) }
                                                    )
                                                }
                                            }
                                            if (selectedPreset.requiresHfToken) {
                                                OutlinedTextField(
                                                    value = hfToken,
                                                    onValueChange = {
                                                        hfToken = it
                                                        brain.localLlm.saveHfToken(it)
                                                    },
                                                    label = { Text("HuggingFace Token (hf_...)", fontSize = 12.sp) },
                                                    visualTransformation = PasswordVisualTransformation(),
                                                    singleLine = true,
                                                    modifier = Modifier.fillMaxWidth()
                                                )
                                            }
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                Button(
                                                    onClick = { scope.launch { brain.localLlm.downloadModel(selectedPreset) } },
                                                    shape = CircleShape,
                                                    colors = ButtonDefaults.buttonColors(
                                                        containerColor = Color(0xFF93C5FD),
                                                        contentColor = Color(0xFF0D0E10)
                                                    )
                                                ) {
                                                    Text("Download Model", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                                }
                                                OutlinedButton(
                                                    onClick = { modelPickerLauncher.launch(arrayOf("*/*")) },
                                                    shape = CircleShape
                                                ) {
                                                    Text("Import .task", fontSize = 12.sp, color = Color(0xFF93C5FD))
                                                }
                                            }
                                        }
                                        is LocalModelState.Downloading -> {
                                            val pct = (ms.progress * 100).toInt()
                                            Text(
                                                if (ms.totalMb > 0) "Downloading... $pct% (${ms.downloadedMb} / ${ms.totalMb} MB)"
                                                else "Downloading... ${ms.downloadedMb} MB",
                                                fontSize = 12.sp,
                                                color = Color(0xFF93C5FD)
                                            )
                                            LinearProgressIndicator(
                                                progress = { ms.progress },
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                            TextButton(onClick = { brain.localLlm.cancelDownload() }) {
                                                Text("Cancel", color = Color(0xFFFBBF24))
                                            }
                                        }
                                        is LocalModelState.Importing -> {
                                            Text("Importing model into app storage...", fontSize = 12.sp, color = Color(0xFF93C5FD))
                                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                        }
                                        is LocalModelState.Ready -> {
                                            Text(
                                                "Ready: ${ms.fileName} (${ms.sizeMb} MB)",
                                                fontSize = 12.sp,
                                                color = Color(0xFF34D399)
                                            )
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                OutlinedButton(
                                                    onClick = { modelPickerLauncher.launch(arrayOf("*/*")) },
                                                    shape = CircleShape
                                                ) {
                                                    Text("Switch Model", fontSize = 12.sp, color = Color(0xFF93C5FD))
                                                }
                                                TextButton(onClick = { scope.launch { brain.localLlm.deleteModel() } }) {
                                                    Text("Delete", fontSize = 12.sp, color = Color(0xFFF87171))
                                                }
                                            }
                                        }
                                        is LocalModelState.Error -> {
                                            Text(ms.message, fontSize = 12.sp, color = Color(0xFFF87171))
                                            if (selectedPreset.requiresHfToken) {
                                                OutlinedTextField(
                                                    value = hfToken,
                                                    onValueChange = {
                                                        hfToken = it
                                                        brain.localLlm.saveHfToken(it)
                                                    },
                                                    label = { Text("HuggingFace Token (hf_...)", fontSize = 12.sp) },
                                                    visualTransformation = PasswordVisualTransformation(),
                                                    singleLine = true,
                                                    modifier = Modifier.fillMaxWidth()
                                                )
                                            }
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                Button(
                                                    onClick = { scope.launch { brain.localLlm.downloadModel(selectedPreset) } },
                                                    shape = CircleShape
                                                ) {
                                                    Text("Retry Download", fontSize = 12.sp)
                                                }
                                                OutlinedButton(
                                                    onClick = { modelPickerLauncher.launch(arrayOf("*/*")) },
                                                    shape = CircleShape
                                                ) {
                                                    Text("Import .task", fontSize = 12.sp, color = Color(0xFF93C5FD))
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        item {
                            val hotwordState by JarvisCoreService.hotwordState.collectAsState()
                            var hotwordMode by remember {
                                mutableStateOf(JarvisCoreService.getHotwordMode(context))
                            }
                            var wakeWordInput by remember {
                                mutableStateOf(savedWakeWord)
                            }
                            var geminiKeyInput by remember {
                                mutableStateOf(brain.getGeminiApiKey())
                            }
                            var isVoiceEnrolled by remember {
                                mutableStateOf(SpeakerVoiceprint.isEnrolled(context))
                            }
                            var enrollPromptText by remember { mutableStateOf<String?>(null) }
                            Surface(
                                shape = RoundedCornerShape(20.dp),
                                color = Color(0xFF13151A),
                                border = BorderStroke(1.dp, Color(0xFFF5F4F0).copy(alpha = 0.07f))
                            ) {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Text(
                                        "Wake Word (\"$savedWakeWord\") & Agent",
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color.White
                                    )
                                    val statusLabel = when (val s = hotwordState) {
                                        is HotwordState.Listening -> "Listening for \"$savedWakeWord\" (${hotwordMode.label})"
                                        is HotwordState.Paused -> "Paused (screen off or active voice command)"
                                        is HotwordState.Ready -> if (hotwordMode == HotwordMode.OFF) {
                                            "Off (saves battery • use Buds 3 or mic button)"
                                        } else {
                                            "Model ready"
                                        }
                                        is HotwordState.Downloading -> "Downloading wake-word model ${(s.progress * 100).toInt()}%"
                                        is HotwordState.ModelMissing -> if (hotwordMode == HotwordMode.OFF) {
                                            "Off (optional ~40 MB wake-word model)"
                                        } else {
                                            "Wake-word model not downloaded (~40 MB)"
                                        }
                                        is HotwordState.Error -> "Error: ${s.message}"
                                    }
                                    Text(statusLabel, color = Color(0xFF94A3B8), fontSize = 12.sp)
                                    Text(
                                        "Zero-battery pocket wake: map a Bixby Quick Command or Google Assistant to \"open Ask Jarvis\".",
                                        color = Color(0xFF64748B),
                                        fontSize = 11.sp
                                    )

                                    Text("Hotword Mode", color = Color(0xFFE2E8F0), fontSize = 13.sp)
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        HotwordMode.entries.forEach { mode ->
                                            val selected = hotwordMode == mode
                                            Surface(
                                                shape = RoundedCornerShape(12.dp),
                                                color = if (selected) Color(0xFF2563EB) else Color(0xFF1E293B),
                                                border = BorderStroke(
                                                    1.dp,
                                                    if (selected) Color(0xFF60A5FA) else Color(0xFF334155)
                                                ),
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .clickable {
                                                        hotwordMode = mode
                                                        JarvisCoreService.setHotwordMode(mode)
                                                    }
                                            ) {
                                                Text(
                                                    text = mode.label,
                                                    color = if (selected) Color.White else Color(0xFFCBD5E1),
                                                    fontSize = 11.sp,
                                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                                    textAlign = TextAlign.Center,
                                                    modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp)
                                                )
                                            }
                                        }
                                    }

                                    Text("Custom Wake Word", color = Color(0xFFE2E8F0), fontSize = 13.sp)
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        modifier = Modifier.horizontalScroll(rememberScrollState())
                                    ) {
                                        listOf("friday", "hey friday", "jarvis", "ultron").forEach { preset ->
                                            val active = savedWakeWord == preset
                                            Surface(
                                                shape = RoundedCornerShape(10.dp),
                                                color = if (active) Color(0xFF1B1E25) else Color(0xFF0B0C0E),
                                                border = BorderStroke(
                                                    1.dp,
                                                    if (active) Color(0xFF7AA2F7) else Color(0xFFF5F4F0).copy(alpha = 0.07f)
                                                ),
                                                modifier = Modifier.clickable {
                                                    wakeWordInput = preset
                                                    savedWakeWord = preset
                                                    JarvisCoreService.setWakeWord(preset)
                                                }
                                            ) {
                                                Text(
                                                    text = preset,
                                                    color = Color(0xFFE2E8F0),
                                                    fontSize = 11.sp,
                                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                                )
                                            }
                                        }
                                    }
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        OutlinedTextField(
                                            value = wakeWordInput,
                                            onValueChange = { wakeWordInput = it },
                                            label = { Text("Wake word phrase", fontSize = 12.sp) },
                                            singleLine = true,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Button(
                                            onClick = {
                                                JarvisCoreService.setWakeWord(wakeWordInput)
                                                savedWakeWord = JarvisCoreService.getWakeWord(context)
                                                wakeWordInput = savedWakeWord
                                            },
                                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2563EB))
                                        ) {
                                            Text("Save", fontSize = 12.sp)
                                        }
                                    }

                                    if (hotwordState is HotwordState.ModelMissing || hotwordState is HotwordState.Error) {
                                        Button(
                                            onClick = { JarvisCoreService.downloadHotwordModel() },
                                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2563EB)),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Text("Download Offline Wake-Word Model")
                                        }
                                    }

                                    Text(
                                        text = enrollPromptText ?: if (isVoiceEnrolled) {
                                            "Voiceprint enrolled: only your voice triggers \"$savedWakeWord\""
                                        } else {
                                            "Voiceprint not enrolled (any voice saying \"$savedWakeWord\" can wake)"
                                        },
                                        color = if (isVoiceEnrolled) Color(0xFF34D399) else Color(0xFF94A3B8),
                                        fontSize = 12.sp
                                    )
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        OutlinedButton(
                                            onClick = {
                                                JarvisCoreService.enrollVoice(
                                                    onPrompt = { step ->
                                                        enrollPromptText = "Say \"Jarvis\" now ($step/3)…"
                                                    },
                                                    onComplete = { ok ->
                                                        isVoiceEnrolled = SpeakerVoiceprint.isEnrolled(context)
                                                        enrollPromptText = if (ok) {
                                                            "Voiceprint saved!"
                                                        } else {
                                                            "Enrollment failed — speak clearly & retry."
                                                        }
                                                    }
                                                )
                                            },
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Text(if (isVoiceEnrolled) "Re-enroll Voice" else "Enroll My Voice (3×)")
                                        }
                                        if (isVoiceEnrolled) {
                                            OutlinedButton(
                                                onClick = {
                                                    SpeakerVoiceprint.clear(context)
                                                    isVoiceEnrolled = false
                                                    enrollPromptText = null
                                                }
                                            ) {
                                                Text("Clear")
                                            }
                                        }
                                    }

                                    OutlinedTextField(
                                        value = geminiKeyInput,
                                        onValueChange = { geminiKeyInput = it },
                                        label = { Text("Gemini API Key (optional cloud fallback)") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    OutlinedButton(
                                        onClick = { brain.saveGeminiApiKey(geminiKeyInput) },
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text("Save Gemini Key")
                                    }
                                }
                            }
                        }
                        item {
                            val fontManager = remember { AppFontManager.getInstance(context) }
                            val activeFontName by fontManager.activeFontName.collectAsState()
                            var customFontInput by remember { mutableStateOf(activeFontName) }
                            var fontStatusMsg by remember { mutableStateOf<String?>(null) }
                            val fontPickerLauncher = rememberLauncherForActivityResult(
                                ActivityResultContracts.OpenDocument()
                            ) { uri ->
                                if (uri != null) {
                                    scope.launch {
                                        val ok = fontManager.importFontFromUri(uri)
                                        fontStatusMsg = if (ok) "Loaded custom font file" else "Could not load font file"
                                    }
                                }
                            }
                            Surface(
                                shape = RoundedCornerShape(20.dp),
                                color = Color(0xFF13151A),
                                border = BorderStroke(1.dp, Color(0xFFF5F4F0).copy(alpha = 0.07f))
                            ) {
                                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text("Typography", fontWeight = FontWeight.SemiBold, color = Color(0xFFF5F4F0))
                                        Text(activeFontName, fontSize = 12.sp, color = Color(0xFF7AA2F7))
                                    }
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        modifier = Modifier.horizontalScroll(rememberScrollState())
                                    ) {
                                        listOf("DM Sans", "Plus Jakarta Sans", "Inter", "Outfit", "Space Grotesk", "System").forEach { preset ->
                                            val active = activeFontName.equals(preset, ignoreCase = true)
                                            Surface(
                                                shape = RoundedCornerShape(10.dp),
                                                color = if (active) Color(0xFF1B1E25) else Color(0xFF0B0C0E),
                                                border = BorderStroke(
                                                    1.dp,
                                                    if (active) Color(0xFF7AA2F7) else Color(0xFFF5F4F0).copy(alpha = 0.07f)
                                                ),
                                                modifier = Modifier.clickable {
                                                    customFontInput = preset
                                                    scope.launch {
                                                        val ok = fontManager.loadGoogleFont(preset)
                                                        fontStatusMsg = if (ok) "Applied $preset" else "Download failed (offline?)"
                                                    }
                                                }
                                            ) {
                                                Text(
                                                    text = preset,
                                                    color = if (active) Color(0xFF7AA2F7) else Color(0xFFA6A6AD),
                                                    fontSize = 11.sp,
                                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                                )
                                            }
                                        }
                                    }
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        OutlinedTextField(
                                            value = customFontInput,
                                            onValueChange = { customFontInput = it },
                                            label = { Text("Any Google Font name", fontSize = 12.sp) },
                                            singleLine = true,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Button(
                                            onClick = {
                                                scope.launch {
                                                    val ok = fontManager.loadGoogleFont(customFontInput)
                                                    fontStatusMsg = if (ok) "Applied ${customFontInput.trim()}" else "Font not found or offline"
                                                }
                                            },
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = Color(0xFF7AA2F7),
                                                contentColor = Color(0xFF080B12)
                                            )
                                        ) {
                                            Text("Load", fontSize = 12.sp)
                                        }
                                    }
                                    OutlinedButton(
                                        onClick = { fontPickerLauncher.launch(arrayOf("font/ttf", "font/otf", "application/x-font-ttf", "application/octet-stream")) },
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text("Import .ttf / .otf Font File", fontSize = 12.sp)
                                    }
                                    fontStatusMsg?.let { msg ->
                                        Text(msg, fontSize = 11.sp, color = Color(0xFFA6A6AD))
                                    }
                                }
                            }
                        }
                        item {
                            Surface(
                                shape = RoundedCornerShape(20.dp),
                                color = Color(0xFF13151A),
                                border = BorderStroke(1.dp, Color(0xFFF5F4F0).copy(alpha = 0.07f))
                            ) {
                                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Text("One UI 9 Permissions", fontWeight = FontWeight.SemiBold, color = Color.White)
                                    PermissionRow("Appear on Top (Overlay)", isOverlayEnabled) {
                                        val intent = Intent(
                                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                            android.net.Uri.parse("package:${context.packageName}")
                                        )
                                        context.startActivity(intent)
                                    }
                                    PermissionRow("Notification Auto-Reply", isNotifEnabled) {
                                        if (!isNotifEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                            restrictedGuideTarget = RestrictedPermissionType.NOTIFICATION_LISTENER
                                        } else {
                                            context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                                        }
                                    }
                                    PermissionRow("Hands-Free Accessibility", isAccessEnabled) {
                                        if (!isAccessEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                            restrictedGuideTarget = RestrictedPermissionType.ACCESSIBILITY
                                        } else {
                                            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                                        }
                                    }
                                    PermissionRow("App Usage Habits", isUsageEnabled) {
                                        context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                                    }
                                    PermissionRow("Default Assistant (Buds 3)", false) {
                                        context.startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))
                                    }
                                    PermissionRow("Unrestricted Battery (No Deep Sleep)", isBatteryUnrestricted) {
                                        val reqIntent = Intent(
                                            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                            Uri.parse("package:${context.packageName}")
                                        )
                                        try {
                                            context.startActivity(reqIntent)
                                        } catch (_: Exception) {
                                            context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Bottom Thumb-Zone Command Pill + Floating Capsule Navbar
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, Color(0xFF0D0E10).copy(alpha = 0.92f), Color(0xFF0D0E10))
                        )
                    )
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    shape = CircleShape,
                    color = Color(0xFF17191D).copy(alpha = 0.94f),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.10f))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(modifier = Modifier.weight(1f)) {
                            if (promptText.isEmpty()) {
                                Text("Ask $assistantName…", color = Color(0xFF86868E), fontSize = 14.sp)
                            }
                            BasicTextField(
                                value = promptText,
                                onValueChange = { promptText = it },
                                textStyle = TextStyle(color = Color(0xFFF4F4F5), fontSize = 14.sp),
                                cursorBrush = SolidColor(Color(0xFF93C5FD)),
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                                keyboardActions = KeyboardActions(
                                    onSend = {
                                        val q = promptText
                                        promptText = ""
                                        submitQuery(q)
                                    }
                                ),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        IconButton(
                            onClick = { triggerVoiceWindow() },
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF1B1E25))
                        ) {
                            Icon(Icons.Rounded.Mic, contentDescription = "Voice trigger", tint = Color(0xFF7AA2F7))
                        }
                        Button(
                            onClick = {
                                val q = promptText
                                promptText = ""
                                submitQuery(q)
                            },
                            shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFF7AA2F7),
                                contentColor = Color(0xFF080B12)
                            ),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                            modifier = Modifier.height(38.dp)
                        ) {
                            Text("Ask", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }

                // Floating Capsule Navbar
                Surface(
                    shape = CircleShape,
                    color = Color(0xFF13151A).copy(alpha = 0.94f),
                    border = BorderStroke(1.dp, Color(0xFFF5F4F0).copy(alpha = 0.08f)),
                    shadowElevation = 12.dp
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(6.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly
                    ) {
                        NavPillItem("Brief", Icons.Rounded.Home, selectedTab == JarvisTab.HOME) { selectedTab = JarvisTab.HOME }
                        NavPillItem("Workflows", Icons.Rounded.Bolt, selectedTab == JarvisTab.ROUTINES) { selectedTab = JarvisTab.ROUTINES }
                        NavPillItem("Memory", Icons.Rounded.History, selectedTab == JarvisTab.MEMORY) { selectedTab = JarvisTab.MEMORY }
                        NavPillItem("System", Icons.Rounded.Settings, selectedTab == JarvisTab.SYSTEM) { selectedTab = JarvisTab.SYSTEM }
                    }
                }
            }
        }
    }

    if (showProfileSheet) {
        ProfilePersonalizationSheet(
            userName = userName,
            personaMode = personaMode,
            archetype = archetype,
            customInstructions = customInstructions,
            vipContacts = vipContacts,
            onUserNameChange = { userName = it; brain.setUserName(it) },
            onPersonaModeChange = { personaMode = it; brain.setPersonaMode(it) },
            onArchetypeChange = { archetype = it; brain.setArchetype(it) },
            onInstructionsChange = { customInstructions = it; brain.setCustomInstructions(it) },
            onDismiss = { showProfileSheet = false }
        )
    }

    restrictedGuideTarget?.let { target ->
        RestrictedSettingsGuideDialog(
            target = target,
            onOpenSettings = {
                context.startActivity(Intent(target.settingsAction))
            },
            onOpenAppInfo = {
                val appInfoIntent = Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", context.packageName, null)
                )
                context.startActivity(appInfoIntent)
            },
            onSkipToSettings = {
                restrictedGuideTarget = null
                context.startActivity(Intent(target.settingsAction))
            },
            onDismiss = { restrictedGuideTarget = null }
        )
    }
}

@Composable
private fun SiriGeminiOrb(orbState: OrbState, onClick: () -> Unit) {
    val infiniteTransition = rememberInfiniteTransition(label = "orb")
    val rotation by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (orbState == OrbState.IDLE) 9000 else 3200, easing = LinearEasing)
        ),
        label = "rotation"
    )
    val breathe by infiniteTransition.animateFloat(
        initialValue = 0.92f,
        targetValue = 1.06f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (orbState == OrbState.LISTENING) 900 else 2800, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "breathe"
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(120.dp)
                .clip(CircleShape)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val r = (size.minDimension / 2f) * 0.78f * breathe
                rotate(rotation) {
                    drawCircle(
                        brush = Brush.sweepGradient(
                            listOf(
                                Color(0xFF38BDF8),
                                Color(0xFF818CF8),
                                Color(0xFFC084FC),
                                Color(0xFF2DD4BF),
                                Color(0xFF38BDF8)
                            )
                        ),
                        radius = r,
                        style = Stroke(width = if (orbState == OrbState.LISTENING) 10f else 6f)
                    )
                }
                drawCircle(
                    brush = Brush.radialGradient(
                        listOf(
                            if (orbState == OrbState.LISTENING) Color(0xFF4ADE80).copy(alpha = 0.45f)
                            else Color(0xFF38BDF8).copy(alpha = 0.35f),
                            Color.Transparent
                        )
                    ),
                    radius = r * 0.85f
                )
            }
            Box(
                modifier = Modifier
                    .size(14.dp)
                    .clip(CircleShape)
                    .background(if (orbState == OrbState.LISTENING) Color(0xFF4ADE80) else Color(0xFF38BDF8))
            )
        }
        Text(
            text = if (orbState == OrbState.LISTENING) "Tap orb to cancel" else "Tap orb or pinch Buds 3",
            fontSize = 12.sp,
            color = Color(0xFF94A3B8)
        )
    }
}

@Composable
private fun CompactStatusBadge(
    orbState: OrbState,
    onStopSpeaking: () -> Unit
) {
    val label = when (orbState) {
        OrbState.LISTENING -> "Listening"
        OrbState.THINKING -> "Thinking"
        OrbState.SPEAKING -> "Speaking"
        OrbState.IDLE -> ""
    }
    val dotColor = when (orbState) {
        OrbState.LISTENING -> Color(0xFF34D399)
        OrbState.THINKING -> Color(0xFFC4B5FD)
        OrbState.SPEAKING -> Color(0xFF93C5FD)
        OrbState.IDLE -> Color.Transparent
    }
    Surface(
        onClick = { if (orbState == OrbState.SPEAKING) onStopSpeaking() },
        shape = CircleShape,
        color = Color(0xFF17191D),
        border = BorderStroke(1.dp, dotColor.copy(alpha = 0.4f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Text(label, fontSize = 11.sp, color = dotColor, fontWeight = FontWeight.Medium)
            if (orbState == OrbState.SPEAKING) {
                Icon(
                    Icons.Rounded.Stop,
                    contentDescription = "Stop speaking",
                    tint = dotColor,
                    modifier = Modifier.size(12.dp)
                )
            }
        }
    }
}

@Composable
private fun ConversationMessageRow(
    message: ConversationMessage,
    isLatestJarvis: Boolean,
    isSpeaking: Boolean,
    onFollowUp: (String) -> Unit,
    onStopSpeaking: () -> Unit
) {
    when (message.role) {
        MessageRole.USER -> {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = Color(0xFF22252B),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.08f)),
                    modifier = Modifier.widthIn(max = 290.dp)
                ) {
                    Text(
                        text = message.text,
                        fontSize = 15.sp,
                        lineHeight = 21.sp,
                        color = Color(0xFFF4F4F5),
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                    )
                }
            }
        }

        MessageRole.NOTIFICATION -> {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center
            ) {
                Surface(
                    shape = CircleShape,
                    color = Color(0xFF17191D),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.08f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            Icons.Rounded.Notifications,
                            contentDescription = null,
                            tint = Color(0xFF93C5FD),
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            text = message.text,
                            fontSize = 12.sp,
                            color = Color(0xFFA1A1AA)
                        )
                    }
                }
            }
        }

        MessageRole.JARVIS -> {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (message.status == MessageStatus.THINKING) {
                    ThinkingIndicatorBubble(stageLabel = message.stageLabel ?: "Thinking…")
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Box(
                            modifier = Modifier
                                .padding(top = 4.dp)
                                .size(22.dp)
                                .clip(CircleShape)
                                .background(
                                    Brush.linearGradient(
                                        listOf(Color(0xFF38BDF8), Color(0xFFC084FC))
                                    )
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Rounded.AutoAwesome,
                                contentDescription = "Jarvis",
                                tint = Color(0xFF0D0E10),
                                modifier = Modifier.size(13.dp)
                            )
                        }
                        Text(
                            text = message.text,
                            fontSize = 15.sp,
                            lineHeight = 22.sp,
                            color = if (message.status == MessageStatus.ERROR) Color(0xFFF87171) else Color(0xFFF4F4F5),
                            modifier = Modifier.weight(1f)
                        )
                    }

                    if (isLatestJarvis) {
                        Row(
                            modifier = Modifier
                                .padding(start = 32.dp)
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (isSpeaking) {
                                SuggestionChip("Stop speaking", onClick = onStopSpeaking)
                            }
                            SuggestionChip("Tell me more") { onFollowUp("Tell me more about that") }
                            SuggestionChip("Summarize") { onFollowUp("Summarize that in one sentence") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ThinkingIndicatorBubble(stageLabel: String) {
    val infiniteTransition = rememberInfiniteTransition(label = "thinking")
    val pulse by infiniteTransition.animateFloat(
        initialValue = 0.25f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 700, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse"
    )
    val phase2 by infiniteTransition.animateFloat(
        initialValue = 1.0f,
        targetValue = 0.25f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 700, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "phase2"
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(CircleShape)
                .background(
                    Brush.linearGradient(
                        listOf(
                            Color(0xFF38BDF8).copy(alpha = pulse),
                            Color(0xFFC084FC).copy(alpha = pulse)
                        )
                    )
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                Icons.Rounded.AutoAwesome,
                contentDescription = "Thinking",
                tint = Color(0xFF0D0E10),
                modifier = Modifier.size(13.dp)
            )
        }
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = Color(0xFF17191D),
            border = BorderStroke(1.dp, Color(0xFF93C5FD).copy(alpha = 0.22f))
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF93C5FD).copy(alpha = pulse))
                    )
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(Color(0xFFC4B5FD).copy(alpha = phase2))
                    )
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF2DD4BF).copy(alpha = pulse))
                    )
                }
                Text(
                    text = stageLabel,
                    fontSize = 13.sp,
                    color = Color(0xFF93C5FD),
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}

@Composable
private fun SuggestionChip(label: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = Color(0xFF17191D),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.10f))
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            color = Color(0xFFD4D4D8),
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
        )
    }
}

@Composable
private fun RowScope.NavPillItem(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        modifier = Modifier
            .weight(1f)
            .height(46.dp),
        shape = CircleShape,
        color = if (selected) Color(0xFF1B1E25) else Color.Transparent,
        border = if (selected) BorderStroke(1.dp, Color(0xFFF5F4F0).copy(alpha = 0.08f)) else null
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                icon,
                contentDescription = label,
                tint = if (selected) Color(0xFF7AA2F7) else Color(0xFFA6A6AD),
                modifier = Modifier.size(18.dp)
            )
            Text(
                label,
                fontSize = 11.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) Color(0xFF7AA2F7) else Color(0xFFA6A6AD)
            )
        }
    }
}

@Composable
private fun PermissionRow(label: String, enabled: Boolean, onConfigure: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 44.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(label, fontSize = 14.sp, color = Color.White)
            Text(
                if (enabled) "Active" else "Tap to enable",
                fontSize = 12.sp,
                color = if (enabled) Color(0xFF4ADE80) else Color(0xFFFBBF24)
            )
        }
        TextButton(onClick = onConfigure) {
            Text(if (enabled) "Manage" else "Enable")
        }
    }
}

@Composable
private fun RestrictedSettingsGuideDialog(
    target: RestrictedPermissionType,
    onOpenSettings: () -> Unit,
    onOpenAppInfo: () -> Unit,
    onSkipToSettings: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF17191D),
        titleContentColor = Color(0xFFF4F4F5),
        textContentColor = Color(0xFFA1A1AA),
        shape = RoundedCornerShape(24.dp),
        title = {
            Text(
                text = "Unlock ${target.title}",
                fontWeight = FontWeight.SemiBold,
                fontSize = 18.sp,
                color = Color(0xFFF4F4F5)
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "Android 13+ / One UI greys out ${target.title} for sideloaded APKs until restricted settings are allowed.",
                    fontSize = 13.sp,
                    color = Color(0xFFA1A1AA)
                )
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = Color(0xFF22252B),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.08f))
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "1. Tap Open Settings and tap the greyed-out entry (${target.settingsPathHint}) once so Android registers the request.",
                            fontSize = 12.sp,
                            color = Color(0xFFF4F4F5)
                        )
                        Text(
                            text = "2. Tap Open App Info → tap ⋮ (top right) → Allow restricted settings, then return and toggle it ON.",
                            fontSize = 12.sp,
                            color = Color(0xFFF4F4F5)
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onOpenSettings,
                        modifier = Modifier.weight(1f),
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF93C5FD),
                            contentColor = Color(0xFF0D0E10)
                        )
                    ) {
                        Text("1. Settings", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                    OutlinedButton(
                        onClick = onOpenAppInfo,
                        modifier = Modifier.weight(1f),
                        shape = CircleShape,
                        border = BorderStroke(1.dp, Color(0xFF93C5FD).copy(alpha = 0.6f))
                    ) {
                        Text("2. App Info", fontSize = 12.sp, color = Color(0xFF93C5FD))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onSkipToSettings) {
                Text("Already Allowed", color = Color(0xFF93C5FD))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Close", color = Color(0xFFA1A1AA))
            }
        }
    )
}

private fun hasUsageStatsPermission(context: Context): Boolean {
    val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
    val mode = appOps.unsafeCheckOpNoThrow(
        AppOpsManager.OPSTR_GET_USAGE_STATS,
        Process.myUid(),
        context.packageName
    )
    return mode == AppOpsManager.MODE_ALLOWED
}


@Composable
private fun SignatureVoiceWaveCore(
    orbState: OrbState,
    isBriefingPlaying: Boolean,
    onClick: () -> Unit
) {
    val active = orbState != OrbState.IDLE || isBriefingPlaying
    val infiniteTransition = rememberInfiniteTransition(label = "voiceWave")
    val offsets = listOf(0, 120, 240, 360, 480)
    val baseHeights = listOf(16f, 28f, 14f, 28f, 16f)

    Box(
        modifier = Modifier
            .size(112.dp)
            .clip(CircleShape)
            .background(Color(0xFF13151A))
            .border(
                width = 1.dp,
                color = if (active) Color(0xFF7AA2F7).copy(alpha = 0.55f) else Color(0xFFF5F4F0).copy(alpha = 0.10f),
                shape = CircleShape
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            offsets.forEachIndexed { idx, delayMs ->
                val scaleY by infiniteTransition.animateFloat(
                    initialValue = if (active) 0.30f else 0.35f,
                    targetValue = if (active) 1.0f else 0.60f,
                    animationSpec = infiniteRepeatable(
                        animation = tween(
                            durationMillis = if (active) 550 else 1900,
                            delayMillis = delayMs,
                            easing = FastOutSlowInEasing
                        ),
                        repeatMode = RepeatMode.Reverse
                    ),
                    label = "bar$idx"
                )
                Box(
                    modifier = Modifier
                        .width(4.dp)
                        .height((baseHeights[idx] * scaleY).dp)
                        .clip(CircleShape)
                        .background(if (idx == 2) Color(0xFFF5F4F0) else Color(0xFF7AA2F7))
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProfilePersonalizationSheet(
    userName: String,
    personaMode: String,
    archetype: String,
    customInstructions: String,
    vipContacts: List<String>,
    onUserNameChange: (String) -> Unit,
    onPersonaModeChange: (String) -> Unit,
    onArchetypeChange: (String) -> Unit,
    onInstructionsChange: (String) -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF13151A),
        contentColor = Color(0xFFF5F4F0)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF1B1E25))
                        .border(1.dp, Color(0xFF7AA2F7).copy(alpha = 0.5f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        userName.take(1).uppercase(),
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFF7AA2F7)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(userName, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFFF5F4F0))
                    Text("Voiceprint & Personalization", fontSize = 12.sp, color = Color(0xFF86868E))
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("MODE", fontSize = 11.sp, fontWeight = FontWeight.Medium, color = Color(0xFF86868E))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    listOf("Work", "Driving", "Focus", "Personal").forEach { mode ->
                        val selected = personaMode == mode
                        Surface(
                            onClick = { onPersonaModeChange(mode) },
                            shape = RoundedCornerShape(12.dp),
                            color = if (selected) Color(0xFF7AA2F7) else Color(0xFF0B0C0E),
                            border = BorderStroke(1.dp, Color(0xFFF5F4F0).copy(alpha = 0.08f)),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                mode,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (selected) Color(0xFF080B12) else Color(0xFFA6A6AD),
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(vertical = 10.dp)
                            )
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("PERSONA", fontSize = 11.sp, fontWeight = FontWeight.Medium, color = Color(0xFF86868E))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    listOf("FRIDAY", "JARVIS", "Executive").forEach { arch ->
                        val selected = archetype == arch
                        Surface(
                            onClick = { onArchetypeChange(arch) },
                            shape = RoundedCornerShape(12.dp),
                            color = if (selected) Color(0xFF1B1E25) else Color(0xFF0B0C0E),
                            border = BorderStroke(1.dp, if (selected) Color(0xFF7AA2F7) else Color(0xFFF5F4F0).copy(alpha = 0.08f)),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                arch,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (selected) Color(0xFF7AA2F7) else Color(0xFFA6A6AD),
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(vertical = 10.dp)
                            )
                        }
                    }
                }
            }

            OutlinedTextField(
                value = userName,
                onValueChange = onUserNameChange,
                label = { Text("Call me", fontSize = 12.sp) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = customInstructions,
                onValueChange = onInstructionsChange,
                label = { Text("Instructions", fontSize = 12.sp) },
                maxLines = 3,
                modifier = Modifier.fillMaxWidth()
            )

            if (vipContacts.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("VIPS", fontSize = 11.sp, fontWeight = FontWeight.Medium, color = Color(0xFF86868E))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        vipContacts.forEach { vip ->
                            Surface(
                                shape = CircleShape,
                                color = Color(0xFF0B0C0E),
                                border = BorderStroke(1.dp, Color(0xFFF5F4F0).copy(alpha = 0.08f))
                            ) {
                                Text(
                                    vip,
                                    fontSize = 12.sp,
                                    color = Color(0xFFF5F4F0),
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
