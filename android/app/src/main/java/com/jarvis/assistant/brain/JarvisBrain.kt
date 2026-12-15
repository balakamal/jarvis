package com.jarvis.assistant.brain

import android.content.Context
import com.jarvis.assistant.JarvisApp
import com.jarvis.assistant.data.InteractionLogEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit

data class AutoReplyDecision(
    val shouldAutoSend: Boolean,
    val shouldAskUserViaBuds: Boolean,
    val suggestedReply: String,
    val confidence: Float
)

/**
 * Hybrid ReAct agent & tool-routing brain:
 * 1. Fast deterministic router for instant single-step device actions.
 * 2. Structured JSON ReAct tool-calling loop via Local LLM (MediaPipe) or optional Gemini API fallback.
 * 3. Confirmation gate for high-impact external actions (sending messages, placing calls).
 */
class JarvisBrain private constructor(private val context: Context) {

    private val dao = (context.applicationContext as JarvisApp).database.jarvisDao()
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build()

    val localLlm = LocalLlmManager(context.applicationContext)
    val tools = AgentTools(context.applicationContext)

    companion object {
        private const val PREFS_NAME = "jarvis_brain_prefs"
        private const val KEY_GEMINI_API_KEY = "gemini_api_key"
        private const val KEY_USER_NAME = "user_name"
        private const val KEY_PERSONA_MODE = "persona_mode"
        private const val KEY_ARCHETYPE = "persona_archetype"
        private const val KEY_CUSTOM_INSTRUCTIONS = "custom_instructions"
        private const val KEY_VIP_CONTACTS = "vip_contacts"
        private const val MAX_REACT_STEPS = 4

        @Volatile
        private var INSTANCE: JarvisBrain? = null

        fun getInstance(context: Context): JarvisBrain {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: JarvisBrain(context.applicationContext).also { INSTANCE = it }
            }
        }
    }

    fun getGeminiApiKey(): String = prefs.getString(KEY_GEMINI_API_KEY, "").orEmpty()

    fun saveGeminiApiKey(key: String) {
        prefs.edit().putString(KEY_GEMINI_API_KEY, key.trim()).apply()
    }

    fun getUserName(): String = prefs.getString(KEY_USER_NAME, "Boss").orEmpty().ifBlank { "Boss" }
    fun setUserName(name: String) = prefs.edit().putString(KEY_USER_NAME, name.trim().ifBlank { "Boss" }).apply()

    fun getPersonaMode(): String = prefs.getString(KEY_PERSONA_MODE, "Work").orEmpty().ifBlank { "Work" }
    fun setPersonaMode(mode: String) = prefs.edit().putString(KEY_PERSONA_MODE, mode).apply()

    fun getArchetype(): String = prefs.getString(KEY_ARCHETYPE, "FRIDAY").orEmpty().ifBlank { "FRIDAY" }
    fun setArchetype(arch: String) = prefs.edit().putString(KEY_ARCHETYPE, arch).apply()

    fun getCustomInstructions(): String = prefs.getString(
        KEY_CUSTOM_INSTRUCTIONS,
        "Sharp, composed, slightly witty like Marvel FRIDAY. Keep voice replies under 2 sentences."
    ).orEmpty()

    fun setCustomInstructions(text: String) = prefs.edit().putString(KEY_CUSTOM_INSTRUCTIONS, text.trim()).apply()

    fun getVipContacts(): List<String> {
        val raw = prefs.getString(KEY_VIP_CONTACTS, "Mom,Rahul,Sarah").orEmpty()
        return raw.split(",").map { it.trim() }.filter { it.isNotBlank() }
    }

    fun setVipContacts(list: List<String>) {
        prefs.edit().putString(KEY_VIP_CONTACTS, list.joinToString(",")).apply()
    }

    suspend fun evaluateIncomingMessage(
        packageName: String,
        sender: String,
        messageText: String
    ): AutoReplyDecision {
        val rules = dao.getRulesForApp(packageName)
        val match = rules.firstOrNull {
            it.senderPattern == "*" || sender.contains(it.senderPattern, ignoreCase = true)
        }
        if (match != null) {
            return AutoReplyDecision(
                shouldAutoSend = match.autoSendWithoutAsking,
                shouldAskUserViaBuds = !match.autoSendWithoutAsking,
                suggestedReply = match.replyTemplate,
                confidence = if (match.autoSendWithoutAsking) 0.92f else 0.65f
            )
        }

        val lower = messageText.lowercase(Locale.US)
        val looksLikeQuestion = lower.contains("?") || lower.contains("where") ||
            lower.contains("when") || lower.contains("call")
        return if (looksLikeQuestion) {
            AutoReplyDecision(
                shouldAutoSend = false,
                shouldAskUserViaBuds = true,
                suggestedReply = "",
                confidence = 0.55f
            )
        } else {
            AutoReplyDecision(
                shouldAutoSend = false,
                shouldAskUserViaBuds = false,
                suggestedReply = "",
                confidence = 0.2f
            )
        }
    }

    suspend fun processUserQuery(
        query: String,
        history: List<Pair<String, String>> = emptyList(),
        onStageChange: (String) -> Unit = {},
        onConfirmAction: suspend (String) -> Boolean = { true }
    ): String {
        val fastResult = tryFastDeterministicRoute(query, onStageChange, onConfirmAction)
        val reply = fastResult ?: runReActLoop(query, history, onStageChange, onConfirmAction)

        dao.insertLog(
            InteractionLogEntity(
                source = "VOICE",
                message = "Q: $query -> A: $reply",
                confidence = 0.9f
            )
        )
        return reply
    }

    private suspend fun tryFastDeterministicRoute(
        query: String,
        onStageChange: (String) -> Unit,
        onConfirmAction: suspend (String) -> Boolean
    ): String? {
        val lower = query.lowercase(Locale.US).trim()

        return when {
            lower == "time" || lower.contains("what time") || lower.contains("what's the time") ||
                lower.contains("what is the time") || lower.contains("today's date") -> {
                onStageChange("⚙ Checking time…")
                val res = tools.execute("get_time_date", JSONObject())
                onStageChange("✓ Time checked")
                res
            }

            lower.startsWith("open ") && !lower.contains(" and ") -> {
                val target = lower.removePrefix("open ").trim()
                onStageChange("⚙ Opening $target…")
                val res = tools.execute("open_app", JSONObject().put("app_name", target))
                onStageChange("✓ Opened $target")
                res
            }

            lower.contains("pause") && (lower.contains("music") || lower.contains("media") || lower.contains("song")) ||
                lower == "pause" || lower == "play" || lower == "resume" -> {
                onStageChange("⚙ Controlling media…")
                tools.execute("media_control", JSONObject().put("command", "play_pause"))
            }

            lower.contains("next song") || lower.contains("next track") || lower == "skip" -> {
                onStageChange("⚙ Skipping track…")
                tools.execute("media_control", JSONObject().put("command", "next"))
            }

            lower.contains("previous song") || lower.contains("previous track") -> {
                onStageChange("⚙ Previous track…")
                tools.execute("media_control", JSONObject().put("command", "previous"))
            }

            lower.contains("flashlight on") || lower.contains("turn on flashlight") || lower.contains("torch on") -> {
                onStageChange("⚙ Turning flashlight on…")
                tools.execute("toggle_flashlight", JSONObject().put("on", true))
            }

            lower.contains("flashlight off") || lower.contains("turn off flashlight") || lower.contains("torch off") -> {
                onStageChange("⚙ Turning flashlight off…")
                tools.execute("toggle_flashlight", JSONObject().put("on", false))
            }

            lower.contains("read my notifications") || lower.contains("any notifications") ||
                lower.contains("check notifications") -> {
                onStageChange("⚙ Reading notifications…")
                val res = tools.execute("read_notifications", JSONObject().put("limit", 8))
                onStageChange("✓ Notifications read")
                res
            }

            lower.contains("what's on my screen") || lower.contains("what is on my screen") ||
                lower == "read screen" -> {
                onStageChange("⚙ Reading screen…")
                val res = tools.execute("read_screen", JSONObject())
                onStageChange("✓ Screen read")
                res
            }

            lower.contains("upcoming meeting") || lower.contains("next meeting") ||
                lower.contains("my calendar") || lower.contains("schedule today") -> {
                onStageChange("⚙ Checking calendar…")
                val res = tools.execute("get_upcoming_meetings", JSONObject().put("within_minutes", 480))
                onStageChange("✓ Calendar checked")
                res
            }

            lower.startsWith("set timer for ") || lower.startsWith("set a timer for ") -> {
                val seconds = parseDurationSeconds(lower)
                if (seconds > 0) {
                    onStageChange("⚙ Starting timer…")
                    tools.execute("set_timer", JSONObject().put("seconds", seconds).put("label", "Jarvis Timer"))
                } else null
            }

            lower.startsWith("call ") && !lower.contains(" and ") -> {
                val target = query.substring(5).trim()
                val args = JSONObject().put("target", target)
                val prompt = tools.describeForConfirmation("place_call", args)
                if (onConfirmAction(prompt)) {
                    onStageChange("⚙ Placing call…")
                    tools.execute("place_call", args)
                } else {
                    "Cancelled call to $target."
                }
            }

            lower.startsWith("search ") && !lower.contains(" and ") -> {
                onStageChange("⚙ Searching web…")
                tools.execute("web_search", JSONObject().put("query", query.substring(7).trim()))
            }

            else -> null
        }
    }

    private suspend fun runReActLoop(
        query: String,
        history: List<Pair<String, String>>,
        onStageChange: (String) -> Unit,
        onConfirmAction: suspend (String) -> Boolean
    ): String {
        val scratchpad = StringBuilder()
        val systemPrompt = buildAgentSystemPrompt()

        for (step in 1..MAX_REACT_STEPS) {
            onStageChange(if (step == 1) "Thinking…" else "Reasoning (step $step)…")
            val prompt = buildString {
                appendLine(systemPrompt)
                appendLine()
                appendLine("USER REQUEST: $query")
                if (scratchpad.isNotEmpty()) {
                    appendLine()
                    appendLine(scratchpad.toString())
                }
                appendLine()
                appendLine("Respond with ONLY valid JSON: either {\"tool\":\"name\",\"args\":{...}} or {\"final\":\"answer\"}.")
            }

            val raw = generateWithAvailableModel(prompt, history)
                ?: return "No AI model configured. Download a local model or add a Gemini API key in Settings."

            val json = extractJsonObject(raw)
            if (json == null) {
                return raw.trim()
            }

            if (json.has("final")) {
                return json.optString("final").trim().ifBlank { raw.trim() }
            }

            val toolName = json.optString("tool", "").trim()
            if (toolName.isBlank()) {
                return raw.trim()
            }
            val args = json.optJSONObject("args") ?: JSONObject()

            if (tools.requiresConfirmation(toolName)) {
                val confirmPrompt = tools.describeForConfirmation(toolName, args)
                val approved = onConfirmAction(confirmPrompt)
                if (!approved) {
                    scratchpad.appendLine("STEP $step: Attempted $toolName($args) -> CANCELLED BY USER.")
                    return "Okay, I cancelled that action."
                }
            }

            onStageChange("⚙ Running $toolName…")
            val observation = tools.execute(toolName, args)
            onStageChange("✓ $toolName")
            scratchpad.appendLine("STEP $step ACTION: $toolName($args)")
            scratchpad.appendLine("OBSERVATION: $observation")
        }

        return scratchpad.toString()
            .lines()
            .lastOrNull { it.startsWith("OBSERVATION:") }
            ?.removePrefix("OBSERVATION:")
            ?.trim()
            ?: "Done."
    }

    private fun buildAgentSystemPrompt(): String {
        val hotwordPrefs = context.getSharedPreferences("jarvis_hotword", Context.MODE_PRIVATE)
        val wakeRaw = hotwordPrefs.getString("wake_word", "friday").orEmpty().ifBlank { "friday" }
        val assistantName = wakeRaw.replace(Regex("^hey\\s+"), "").trim()
            .split(" ").filter { it.isNotBlank() }
            .joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
            .ifBlank { "Friday" }
        val archetype = getArchetype()
        val mode = getPersonaMode()
        val userName = getUserName()
        val custom = getCustomInstructions()
        val personaDirective = when (archetype) {
            "FRIDAY" -> "Adopt a sharp, warm, composed, subtly witty executive co-pilot tone like Marvel's F.R.I.D.A.Y. Address the user as $userName."
            "JARVIS" -> "Adopt a refined, calm, loyal British-butler tone like Marvel's J.A.R.V.I.S. Address the user as Sir or $userName."
            else -> "Adopt an ultra-brief, direct executive tone for $userName."
        }
        return """
You are $assistantName, an on-device Android action agent on a Samsung Galaxy S24 Ultra.
Active mode: $mode. $personaDirective
${if (custom.isNotBlank()) "User instructions: $custom" else ""}
You don't just chat — you use tools to read context and get things done for the user.
Available tools:
${tools.toolPromptBlock()}

Rules:
- If you need information or need to perform an action, output ONLY:
  {"tool": "<tool_name>", "args": { ... }}
- When you have the final answer or completed the task, output ONLY:
  {"final": "<concise spoken response>"}
- Keep final responses concise and natural for voice output.
""".trimIndent()
    }

    private suspend fun generateWithAvailableModel(
        prompt: String,
        history: List<Pair<String, String>>
    ): String? {
        // 1. Prefer offline Local LLM if ready
        val localReply = localLlm.generate(prompt, history)
        if (!localReply.isNullOrBlank()) return localReply

        // 2. Fallback to optional Gemini API key if configured
        val apiKey = getGeminiApiKey()
        if (apiKey.isNotBlank()) {
            return callGeminiApi(apiKey, prompt)
        }
        return null
    }

    private suspend fun callGeminiApi(apiKey: String, prompt: String): String? = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().apply {
                put(
                    "contents",
                    JSONArray().put(
                        JSONObject().put(
                            "parts",
                            JSONArray().put(JSONObject().put("text", prompt))
                        )
                    )
                )
            }
            val url = "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=$apiKey"
            val req = Request.Builder()
                .url(url)
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val body = resp.body?.string() ?: return@withContext null
                val json = JSONObject(body)
                json.optJSONArray("candidates")
                    ?.optJSONObject(0)
                    ?.optJSONObject("content")
                    ?.optJSONArray("parts")
                    ?.optJSONObject(0)
                    ?.optString("text")
                    ?.trim()
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun extractJsonObject(raw: String): JSONObject? {
        val cleaned = raw
            .replace("```json", "", ignoreCase = true)
            .replace("```", "")
            .trim()
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return try {
            JSONObject(cleaned.substring(start, end + 1))
        } catch (_: Exception) {
            null
        }
    }

    private fun parseDurationSeconds(lower: String): Int {
        val regex = Regex("(\\d+)\\s*(second|sec|minute|min|hour|hr)")
        val match = regex.find(lower) ?: return 0
        val amount = match.groupValues[1].toIntOrNull() ?: return 0
        val unit = match.groupValues[2]
        return when {
            unit.startsWith("hour") || unit.startsWith("hr") -> amount * 3600
            unit.startsWith("min") -> amount * 60
            else -> amount
        }
    }
}
