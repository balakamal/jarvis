package com.jarvis.assistant.brain

import android.app.AppOpsManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Process
import com.jarvis.assistant.JarvisApp
import com.jarvis.assistant.data.HabitEventEntity
import java.util.Calendar

class UsageHabitTracker(private val context: Context) {

    private var lastRecordedPkg: String? = null

    fun hasUsageStatsPermission(): Boolean {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = appOps.unsafeCheckOpNoThrow(
            AppOpsManager.OPSTR_GET_USAGE_STATS,
            Process.myUid(),
            context.packageName
        )
        return mode == AppOpsManager.MODE_ALLOWED
    }

    suspend fun recordRecentUsage() {
        if (!hasUsageStatsPermission()) return
        val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val now = System.currentTimeMillis()
        val stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, now - 120_000L, now)
        val mostRecent = stats?.maxByOrNull { it.lastTimeUsed } ?: return

        if (mostRecent.packageName != context.packageName &&
            mostRecent.packageName != lastRecordedPkg
        ) {
            lastRecordedPkg = mostRecent.packageName
            val cal = Calendar.getInstance()
            val dao = (context.applicationContext as JarvisApp).database.jarvisDao()
            dao.insertHabit(
                HabitEventEntity(
                    packageName = mostRecent.packageName,
                    actionType = "app_open",
                    hourOfDay = cal.get(Calendar.HOUR_OF_DAY),
                    dayOfWeek = cal.get(Calendar.DAY_OF_WEEK)
                )
            )
        }
    }
}
