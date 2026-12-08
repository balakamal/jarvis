package com.jarvis.assistant.brain

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.jarvis.assistant.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.time.Instant
import java.util.concurrent.TimeUnit

data class AppUpdateInfo(
    val versionName: String,
    val versionCode: Int,
    val apkPath: String,
    val builtAtUtc: String
)

sealed class AppUpdateState {
    data object Idle : AppUpdateState()
    data object Checking : AppUpdateState()
    data class UpToDate(val currentVersion: String) : AppUpdateState()
    data class UpdateAvailable(val info: AppUpdateInfo) : AppUpdateState()
    data class Error(val message: String) : AppUpdateState()
}

/**
 * Checks GitHub `version.json` for newer CI-built APKs and opens the download link in the browser
 * (avoids REQUEST_INSTALL_PACKAGES / Play Protect in-app installer flags).
 */
class AppUpdateManager(private val context: Context) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val _state = MutableStateFlow<AppUpdateState>(AppUpdateState.Idle)
    val state: StateFlow<AppUpdateState> = _state

    suspend fun checkForUpdate(): AppUpdateState = withContext(Dispatchers.IO) {
        _state.value = AppUpdateState.Checking
        try {
            val req = Request.Builder()
                .url("$RAW_BASE_URL/version.json?ts=${System.currentTimeMillis()}")
                .header("Cache-Control", "no-cache")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val err = AppUpdateState.Error("Update check failed (HTTP ${resp.code})")
                    _state.value = err
                    return@withContext err
                }
                val body = resp.body?.string().orEmpty()
                val json = JSONObject(body)
                val remoteVersionName = json.optString("versionName", BuildConfig.VERSION_NAME)
                val remoteVersionCode = json.optInt("versionCode", BuildConfig.VERSION_CODE)
                val apkPath = json.optString("latestApkPath", "builds/jarvis-latest.apk")
                val builtAtUtc = json.optString("builtAtUtc", "")

                val isNewer = isRemoteNewer(remoteVersionName, remoteVersionCode, builtAtUtc)
                val next = if (isNewer) {
                    AppUpdateState.UpdateAvailable(
                        AppUpdateInfo(
                            versionName = remoteVersionName,
                            versionCode = remoteVersionCode,
                            apkPath = apkPath,
                            builtAtUtc = builtAtUtc
                        )
                    )
                } else {
                    AppUpdateState.UpToDate(BuildConfig.VERSION_NAME)
                }
                _state.value = next
                next
            }
        } catch (e: Exception) {
            val err = AppUpdateState.Error(e.message ?: "Unable to check for updates")
            _state.value = err
            err
        }
    }

    fun openUpdateInBrowser(info: AppUpdateInfo) {
        val url = "$GITHUB_RAW_URL/${info.apkPath.trimStart('/')}"
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    private fun isRemoteNewer(
        remoteVersionName: String,
        remoteVersionCode: Int,
        builtAtUtc: String
    ): Boolean {
        if (remoteVersionCode > BuildConfig.VERSION_CODE) return true
        if (remoteVersionName.isNotBlank() && remoteVersionName != BuildConfig.VERSION_NAME) return true
        if (builtAtUtc.isNotBlank()) {
            try {
                val remoteBuiltMs = Instant.parse(builtAtUtc).toEpochMilli()
                val installedMs = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
                if (remoteBuiltMs > installedMs + 120_000L) return true
            } catch (_: Exception) {
            }
        }
        return false
    }

    companion object {
        private const val RAW_BASE_URL = "https://raw.githubusercontent.com/balakamal/jarvis/main"
        private const val GITHUB_RAW_URL = "https://github.com/balakamal/jarvis/raw/main"
    }
}
