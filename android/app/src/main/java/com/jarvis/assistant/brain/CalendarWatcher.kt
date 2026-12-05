package com.jarvis.assistant.brain

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat

data class UpcomingMeeting(
    val eventId: Long,
    val title: String,
    val startTimeMs: Long,
    val meetingUrl: String?,
    val alreadyScheduled: Boolean
)

class CalendarWatcher(private val context: Context) {

    private val scheduledEventIds = mutableSetOf<Long>()
    private val urlRegex = Regex("""https?://[^\s<>"]+(teams\.microsoft\.com|meet\.google\.com|zoom\.us)[^\s<>"]*""")

    fun getUpcomingMeetings(withinMinutes: Int): List<UpcomingMeeting> {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return emptyList()
        }

        val now = System.currentTimeMillis()
        val windowEnd = now + withinMinutes * 60_000L
        val results = mutableListOf<UpcomingMeeting>()

        val projection = arrayOf(
            CalendarContract.Events._ID,
            CalendarContract.Events.TITLE,
            CalendarContract.Events.DTSTART,
            CalendarContract.Events.DESCRIPTION,
            CalendarContract.Events.EVENT_LOCATION
        )

        val selection = "${CalendarContract.Events.DTSTART} >= ? AND ${CalendarContract.Events.DTSTART} <= ?"
        val selectionArgs = arrayOf(now.toString(), windowEnd.toString())

        context.contentResolver.query(
            CalendarContract.Events.CONTENT_URI,
            projection,
            selection,
            selectionArgs,
            "${CalendarContract.Events.DTSTART} ASC"
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getLong(0)
                val title = cursor.getString(1) ?: "Untitled Meeting"
                val startMs = cursor.getLong(2)
                val desc = cursor.getString(3) ?: ""
                val loc = cursor.getString(4) ?: ""
                val url = urlRegex.find("$loc $desc")?.value

                val seen = !scheduledEventIds.add(id)
                results.add(
                    UpcomingMeeting(
                        eventId = id,
                        title = title,
                        startTimeMs = startMs,
                        meetingUrl = url,
                        alreadyScheduled = seen
                    )
                )
            }
        }
        return results
    }
}
