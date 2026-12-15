package com.jarvis.assistant.ui

import android.content.Context
import android.graphics.Typeface
import android.net.Uri
import androidx.compose.ui.text.font.FontFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Manages the active app typeface.
 * Defaults to "DM Sans" (fetched & cached locally on first launch via OkHttp)
 * and supports loading any Google Font by name or importing any .ttf/.otf file.
 */
class AppFontManager private constructor(private val context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val fontsDir = File(context.filesDir, "fonts").apply { mkdirs() }
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private val _fontFamily = MutableStateFlow(loadSavedFontFamily())
    val fontFamily: StateFlow<FontFamily> = _fontFamily

    private val _activeFontName = MutableStateFlow(getSavedFontName())
    val activeFontName: StateFlow<String> = _activeFontName

    fun getSavedFontName(): String =
        prefs.getString(KEY_FONT_NAME, DEFAULT_FONT).orEmpty().ifBlank { DEFAULT_FONT }

    private fun loadSavedFontFamily(): FontFamily {
        val customFile = File(fontsDir, CUSTOM_FONT_FILE)
        val savedName = getSavedFontName()
        if (savedName == "Custom File" && customFile.exists()) {
            return createFontFamilyFromFile(customFile) ?: FontFamily.SansSerif
        }
        val cachedGoogle = File(fontsDir, sanitizeFileName(savedName) + ".ttf")
        if (cachedGoogle.exists()) {
            return createFontFamilyFromFile(cachedGoogle) ?: FontFamily.SansSerif
        }
        return FontFamily.SansSerif
    }

    private fun createFontFamilyFromFile(file: File): FontFamily? {
        return try {
            val tf = Typeface.createFromFile(file)
            FontFamily(tf)
        } catch (_: Exception) {
            null
        }
    }

    /** Ensures the active Google Font (default: DM Sans) is downloaded and cached locally. */
    suspend fun ensureActiveFontLoaded(): Boolean {
        val name = getSavedFontName()
        if (name == "System" || name == "Custom File") return true
        val cached = File(fontsDir, sanitizeFileName(name) + ".ttf")
        if (cached.exists()) {
            createFontFamilyFromFile(cached)?.let { _fontFamily.value = it }
            return true
        }
        return loadGoogleFont(name)
    }

    /** Downloads any Google Font by name (e.g., "DM Sans", "Plus Jakarta Sans", "Outfit") and applies it. */
    suspend fun loadGoogleFont(fontName: String): Boolean = withContext(Dispatchers.IO) {
        val clean = fontName.trim()
        if (clean.isEmpty()) return@withContext false
        if (clean.equals("System", ignoreCase = true)) {
            prefs.edit().putString(KEY_FONT_NAME, "System").apply()
            _activeFontName.value = "System"
            _fontFamily.value = FontFamily.SansSerif
            return@withContext true
        }

        val cached = File(fontsDir, sanitizeFileName(clean) + ".ttf")
        if (!cached.exists()) {
            try {
                val encoded = URLEncoder.encode(clean, "UTF-8")
                // Request with a legacy User-Agent so Google Fonts returns .ttf URLs instead of .woff2
                val cssReq = Request.Builder()
                    .url("https://fonts.googleapis.com/css2?family=$encoded:wght@400;500;600;700&display=swap")
                    .header("User-Agent", "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36")
                    .build()
                val css = httpClient.newCall(cssReq).execute().use { resp ->
                    if (!resp.isSuccessful) return@withContext false
                    resp.body?.string().orEmpty()
                }
                val ttfUrl = Regex("url\\((https://[^)]+\\.ttf)\\)").find(css)?.groupValues?.getOrNull(1)
                    ?: return@withContext false

                val fontReq = Request.Builder().url(ttfUrl).build()
                httpClient.newCall(fontReq).execute().use { resp ->
                    if (!resp.isSuccessful) return@withContext false
                    val bytes = resp.body?.bytes() ?: return@withContext false
                    cached.writeBytes(bytes)
                }
            } catch (_: Exception) {
                return@withContext false
            }
        }

        val family = createFontFamilyFromFile(cached) ?: return@withContext false
        prefs.edit().putString(KEY_FONT_NAME, clean).apply()
        _activeFontName.value = clean
        _fontFamily.value = family
        true
    }

    /** Imports any local .ttf or .otf font file selected by the user. */
    suspend fun importFontFromUri(uri: Uri): Boolean = withContext(Dispatchers.IO) {
        try {
            val dest = File(fontsDir, CUSTOM_FONT_FILE)
            context.contentResolver.openInputStream(uri)?.use { input ->
                dest.outputStream().use { out -> input.copyTo(out) }
            } ?: return@withContext false

            val family = createFontFamilyFromFile(dest) ?: return@withContext false
            prefs.edit().putString(KEY_FONT_NAME, "Custom File").apply()
            _activeFontName.value = "Custom File"
            _fontFamily.value = family
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun sanitizeFileName(name: String): String =
        name.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').ifBlank { "font" }

    companion object {
        private const val PREFS_NAME = "jarvis_font_prefs"
        private const val KEY_FONT_NAME = "active_font_name"
        private const val DEFAULT_FONT = "DM Sans"
        private const val CUSTOM_FONT_FILE = "custom_font.ttf"

        @Volatile
        private var INSTANCE: AppFontManager? = null

        fun getInstance(context: Context): AppFontManager {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: AppFontManager(context.applicationContext).also { INSTANCE = it }
            }
        }
    }
}
