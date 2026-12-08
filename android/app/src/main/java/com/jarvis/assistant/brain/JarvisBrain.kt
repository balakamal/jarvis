package com.jarvis.assistant.brain

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.jarvis.assistant.JarvisApp
import com.jarvis.assistant.data.InteractionLogEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

data class AutoReplyDecision(
    val shouldAutoSend: Boolean,
    val shouldAskUserViaBuds: Boolean,
    val suggestedReply: String,
    val confidence: Float
)

/**
 * Offline-first reasoning & tool-routing brain.
 * Plug a local GGUF / LiteRT-LM model into [generateWithLocalModel] for full LLM reasoning.
 */
class JarvisBrain private constructor(private val context: Context) {

    private val dao = (context.applicationContext as JarvisApp).database.jarvisDao()
    private val httpClient = OkHttpClient()
    val localLlm = LocalLlmManager(context.applicationContext)

    companion object {
        @Volatile
        private var INSTANCE: JarvisBrain? = null

        fun getInstance(context: Context): JarvisBrain {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: JarvisBrain(context.applicationContext).also { INSTANCE = it }
            }
        }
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

        // Default: if message looks urgent/question, ask user via Buds 3
        val lower = messageText.lowercase(Locale.US)
        val looksLikeQuestion = lower.contains("?") || lower.contains("where") || lower.contains("when") || lower.contains("call")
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
        onStageChange: (String) -> Unit = {}
    ): String {
        val lower = query.lowercase(Locale.US)
        val reply = when {
            lower.contains("time") || lower.contains("date") -> {
                onStageChange("Checking time & date…")
                SimpleDateFormat("EEEE, MMM d 'at' h:mm a", Locale.US).format(Date())
            }

            lower.contains("suggest") || lower.contains("habit") -> {
                onStageChange("Checking your app habits…")
                val cal = Calendar.getInstance()
                val top = dao.getTopAppsForHour(cal.get(Calendar.HOUR_OF_DAY)).firstOrNull()
                if (top != null) {
                    "Around this hour you usually use ${top.packageName.substringAfterLast('.')}. Want me to open it?"
                } else {
                    "I am still learning your routine for this hour."
                }
            }

            lower.startsWith("open ") -> {
                val target = lower.removePrefix("open ").trim()
                onStageChange("Opening $target…")
                openAppByName(target)
                "Opening $target."
            }

            lower.startsWith("search ") || lower.contains("weather") || lower.contains("news") || lower.contains("who is") || lower.contains("what is") -> {
                onStageChange("Searching DuckDuckGo…")
                searchInternet(query) ?: run {
                    onStageChange("Thinking with ${localLlm.getActiveModelLabel()}…")
                    generateWithLocalModel(query, history)
                }
            }

            else -> {
                onStageChange("Thinking with ${localLlm.getActiveModelLabel()}…")
                generateWithLocalModel(query, history)
            }
        }

        dao.insertLog(
            InteractionLogEntity(
                source = "VOICE",
                message = "Q: $query -> A: $reply",
                confidence = 0.9f
            )
        )
        return reply
    }

    private fun openAppByName(appName: String) {
        val pm = context.packageManager
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val match = pm.queryIntentActivities(launcherIntent, 0).firstOrNull {
            it.loadLabel(pm).toString().contains(appName, ignoreCase = true)
        }
        val intent = match?.activityInfo?.packageName?.let { pm.getLaunchIntentForPackage(it) }
        if (intent != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        } else {
            val browser = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=${Uri.encode(appName)}")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(browser)
        }
    }

    private suspend fun searchInternet(query: String): String? = withContext(Dispatchers.IO) {
        try {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val req = Request.Builder()
                .url("https://api.duckduckgo.com/?q=$encoded&format=json&no_html=1&skip_disambig=1")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val body = resp.body?.string() ?: return@withContext null
                val json = JSONObject(body)
                val abstract = json.optString("AbstractText").takeIf { it.isNotBlank() }
                val answer = json.optString("Answer").takeIf { it.isNotBlank() }
                answer ?: abstract
            }
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun generateWithLocalModel(
        prompt: String,
        history: List<Pair<String, String>> = emptyList()
    ): String {
        return localLlm.generate(prompt, history)
            ?: "No local AI model loaded yet. Open System → Local AI Model to download Gemma 3n / Qwen 2.5 or import a .task file."
    }
}
