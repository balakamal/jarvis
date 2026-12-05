package com.jarvis.assistant.ui

import android.Manifest
import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Settings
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import com.jarvis.assistant.JarvisApp
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.jarvis.assistant.audio.BudsAudioManager
import com.jarvis.assistant.brain.JarvisBrain
import com.jarvis.assistant.brain.LocalModelState
import com.jarvis.assistant.brain.ModelPreset
import com.jarvis.assistant.brain.SamsungRoutineBridge
import com.jarvis.assistant.data.AutoReplyRuleEntity
import com.jarvis.assistant.service.JarvisAccessibilityService
import com.jarvis.assistant.service.JarvisCoreService
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class JarvisTab { HOME, ROUTINES, MEMORY, SYSTEM }
private enum class OrbState { IDLE, LISTENING, THINKING, SPEAKING }

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        JarvisCoreService.start(this)

        setContent {
            JarvisTheme {
                JarvisHudScreen()
            }
        }
    }
}

@Composable
fun JarvisTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Color(0xFF93C5FD),
            secondary = Color(0xFFC4B5FD),
            background = Color(0xFF0D0E10),
            surface = Color(0xFF17191D),
            surfaceVariant = Color(0xFF22252B),
            onPrimary = Color(0xFF0D0E10),
            onBackground = Color(0xFFF4F4F5),
            onSurface = Color(0xFFF4F4F5),
            onSurfaceVariant = Color(0xFFA1A1AA)
        ),
        typography = Typography(
            headlineMedium = TextStyle(
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.Medium,
                fontSize = 22.sp,
                letterSpacing = (-0.5).sp
            ),
            titleLarge = TextStyle(
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.Normal,
                fontSize = 20.sp,
                lineHeight = 28.sp,
                letterSpacing = (-0.3).sp
            ),
            bodyMedium = TextStyle(
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.Normal,
                fontSize = 14.sp,
                lineHeight = 20.sp
            ),
            labelSmall = TextStyle(
                fontFamily = FontFamily.SansSerif,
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
    val audio = remember { BudsAudioManager(context) }

    val logs by dao.observeRecentLogs().collectAsState(initial = emptyList())
    val rules by dao.observeRules().collectAsState(initial = emptyList())
    val modelState by brain.localLlm.state.collectAsState()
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
    var orbState by remember { mutableStateOf(OrbState.IDLE) }
    var promptText by remember { mutableStateOf("") }
    var lastReply by remember { mutableStateOf("Offline Core ready. Pinch Buds 3 or type below.") }

    var isNotifEnabled by remember {
        mutableStateOf(NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName))
    }
    var isAccessEnabled by remember { mutableStateOf(JarvisAccessibilityService.isEnabled()) }
    var isUsageEnabled by remember { mutableStateOf(hasUsageStatsPermission(context)) }
    val budsConnected by audio.earphoneConnected.collectAsState()
    val budsName = remember(budsConnected) { audio.getConnectedEarphoneName() ?: "Buds 3" }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        // Re-promote foreground service with newly granted mic/bluetooth types
        JarvisCoreService.start(context)
        audio.refreshEarphoneStatus()
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                isNotifEnabled = NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
                isAccessEnabled = JarvisAccessibilityService.isEnabled()
                isUsageEnabled = hasUsageStatsPermission(context)
                audio.refreshEarphoneStatus()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(Unit) {
        val perms = mutableListOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.READ_CALENDAR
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
    }

    val readyCount = listOf(isNotifEnabled, isAccessEnabled, isUsageEnabled).count { it }

    fun submitQuery(query: String) {
        val q = query.trim()
        if (q.isEmpty()) return
        selectedTab = JarvisTab.HOME
        scope.launch {
            orbState = OrbState.THINKING
            val res = brain.processUserQuery(q)
            lastReply = res
            orbState = OrbState.SPEAKING
            audio.speak(res)
            orbState = OrbState.IDLE
        }
    }

    fun triggerVoiceWindow() {
        if (orbState == OrbState.LISTENING) {
            orbState = OrbState.IDLE
            return
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            lastReply = "Microphone permission is required for voice commands."
            permissionLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
            return
        }
        scope.launch {
            orbState = OrbState.LISTENING
            val spoken = audio.askAndListen("Listening.", listenTimeoutMs = 8_000L)
            if (!spoken.isNullOrBlank()) {
                submitQuery(spoken)
            } else {
                orbState = OrbState.IDLE
            }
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
            .background(Color(0xFF0D0E10))
    ) {
        // Siri / Gemini style ambient edge aura when active
        if (auraAlpha > 0f) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .border(
                        width = 3.dp,
                        brush = Brush.sweepGradient(
                            listOf(
                                Color(0xFF38BDF8).copy(alpha = auraAlpha),
                                Color(0xFF818CF8).copy(alpha = auraAlpha),
                                Color(0xFFC084FC).copy(alpha = auraAlpha),
                                Color(0xFF2DD4BF).copy(alpha = auraAlpha),
                                Color(0xFF38BDF8).copy(alpha = auraAlpha)
                            )
                        ),
                        shape = RoundedCornerShape(0.dp)
                    )
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            // Minimal Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 18.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Jarvis",
                    style = MaterialTheme.typography.headlineMedium,
                    color = Color(0xFFF4F4F5)
                )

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
                                    .background(if (orbState == OrbState.LISTENING) Color(0xFF34D399) else Color(0xFF93C5FD))
                            )
                            Text(
                                text = if (orbState == OrbState.LISTENING) "Listening" else budsName,
                                fontSize = 12.sp,
                                color = if (orbState == OrbState.LISTENING) Color(0xFF34D399) else Color(0xFFA1A1AA)
                            )
                        }
                    }

                    Surface(
                        onClick = { selectedTab = JarvisTab.SYSTEM },
                        shape = CircleShape,
                        color = Color(0xFF17191D),
                        modifier = Modifier.size(34.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(if (readyCount == 3) Color(0xFF34D399) else Color(0xFFFBBF24))
                            )
                        }
                    }
                }
            }

            // Tab Content
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                contentPadding = PaddingValues(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                when (selectedTab) {
                    JarvisTab.HOME -> {
                        item {
                            Spacer(modifier = Modifier.height(16.dp))
                            SiriGeminiOrb(
                                orbState = orbState,
                                onClick = { triggerVoiceWindow() }
                            )
                            Spacer(modifier = Modifier.height(20.dp))
                        }
                        item {
                            AnimatedContent(
                                targetState = lastReply,
                                transitionSpec = {
                                    (fadeIn(tween(280)) + slideInVertically(spring(stiffness = Spring.StiffnessMediumLow)) { it / 5 })
                                        .togetherWith(fadeOut(tween(150)))
                                },
                                label = "reply"
                            ) { text ->
                                Text(
                                    text = text,
                                    style = MaterialTheme.typography.titleLarge,
                                    color = Color(0xFFF4F4F5),
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp)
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
                            Surface(
                                shape = RoundedCornerShape(20.dp),
                                color = Color(0xFF111827),
                                border = BorderStroke(1.dp, Color(0xFF1F2937))
                            ) {
                                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Text("One UI 9 Permissions", fontWeight = FontWeight.SemiBold, color = Color.White)
                                    PermissionRow("Notification Auto-Reply", isNotifEnabled) {
                                        context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                                    }
                                    PermissionRow("Hands-Free Accessibility", isAccessEnabled) {
                                        context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                                    }
                                    PermissionRow("App Usage Habits", isUsageEnabled) {
                                        context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                                    }
                                    PermissionRow("Default Assistant (Buds 3)", false) {
                                        context.startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))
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
                                Text("Ask Jarvis anything...", color = Color(0xFF71717A), fontSize = 14.sp)
                            }
                            BasicTextField(
                                value = promptText,
                                onValueChange = { promptText = it },
                                textStyle = TextStyle(color = Color(0xFFF4F4F5), fontSize = 14.sp),
                                cursorBrush = SolidColor(Color(0xFF93C5FD)),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        IconButton(
                            onClick = { triggerVoiceWindow() },
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF22252B))
                        ) {
                            Icon(Icons.Rounded.Mic, contentDescription = "Voice trigger", tint = Color(0xFF93C5FD))
                        }
                        Button(
                            onClick = {
                                val q = promptText
                                promptText = ""
                                submitQuery(q)
                            },
                            shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFF93C5FD),
                                contentColor = Color(0xFF0D0E10)
                            ),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                            modifier = Modifier.height(38.dp)
                        ) {
                            Text("Ask", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }

                // Floating Liquid-Glass Capsule Navbar
                Surface(
                    shape = CircleShape,
                    color = Color(0xFF17191D).copy(alpha = 0.90f),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)),
                    shadowElevation = 12.dp
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(6.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly
                    ) {
                        NavPillItem("Home", Icons.Rounded.Home, selectedTab == JarvisTab.HOME) { selectedTab = JarvisTab.HOME }
                        NavPillItem("Routines", Icons.Rounded.AutoAwesome, selectedTab == JarvisTab.ROUTINES) { selectedTab = JarvisTab.ROUTINES }
                        NavPillItem("Memory", Icons.Rounded.History, selectedTab == JarvisTab.MEMORY) { selectedTab = JarvisTab.MEMORY }
                        NavPillItem("System", Icons.Rounded.Settings, selectedTab == JarvisTab.SYSTEM) { selectedTab = JarvisTab.SYSTEM }
                    }
                }
            }
        }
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
private fun SuggestionChip(label: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = Color(0xFF0B1120),
        border = BorderStroke(1.dp, Color(0xFF1E293B))
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            color = Color(0xFFCBD5E1),
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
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
        color = if (selected) Color(0xFF22252B) else Color.Transparent,
        border = if (selected) BorderStroke(1.dp, Color.White.copy(alpha = 0.10f)) else null
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                icon,
                contentDescription = label,
                tint = if (selected) Color(0xFF93C5FD) else Color(0xFFA1A1AA),
                modifier = Modifier.size(18.dp)
            )
            Text(
                label,
                fontSize = 11.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) Color(0xFF93C5FD) else Color(0xFFA1A1AA)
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

private fun hasUsageStatsPermission(context: Context): Boolean {
    val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
    val mode = appOps.unsafeCheckOpNoThrow(
        AppOpsManager.OPSTR_GET_USAGE_STATS,
        Process.myUid(),
        context.packageName
    )
    return mode == AppOpsManager.MODE_ALLOWED
}
