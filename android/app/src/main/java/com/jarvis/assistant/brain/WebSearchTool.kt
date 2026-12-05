package com.jarvis.assistant.brain

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Lightweight internet lookup tool invoked ONLY when the offline brain
 * determines live web data is required.
 */
class WebSearchTool {

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    suspend fun searchSummary(query: String): String? = withContext(Dispatchers.IO) {
        try {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val url = "https://api.duckduckgo.com/?q=$encoded&format=json&no_html=1&skip_disambig=1"
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "JarvisAndroid/1.0")
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext null
                val body = response.body?.string() ?: return@withContext null
                val json = JSONObject(body)

                val abstractText = json.optString("AbstractText", "").trim()
                if (abstractText.isNotEmpty()) return@withContext abstractText

                val answer = json.optString("Answer", "").trim()
                if (answer.isNotEmpty()) return@withContext answer

                val related = json.optJSONArray("RelatedTopics")
                if (related != null && related.length() > 0) {
                    val first = related.optJSONObject(0)?.optString("Text", "")?.trim()
                    if (!first.isNullOrEmpty()) return@withContext first
                }
                null
            }
        } catch (_: Exception) {
            null
        }
    }
}
