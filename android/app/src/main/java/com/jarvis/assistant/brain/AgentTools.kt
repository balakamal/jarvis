package com.jarvis.assistant.brain

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.Settings
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import com.jarvis.assistant.JarvisApp
import com.jarvis.assistant.service.JarvisAccessibilityService
import com.jarvis.assistant.service.JarvisNotificationService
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
import java.util.TimeZone

data class ToolSpec(
    val name: String,
    val description: String,
    val argsSchema: String,
    val requiresConfirmation: Boolean = false
)

/**
 * Executes real device & app actions for the Jarvis ReAct agent.
 */
class AgentTools(private val context: Context) {

    private val httpClient = OkHttpClient()
    private val dao = (context.applicationContext as JarvisApp).database.jarvisDao()

    val specs: List<ToolSpec> = listOf(
        ToolSpec("get_time_date", "Get current time and date.", "{}"),
        ToolSpec("get_upcoming_meetings", "Check upcoming calendar meetings.", "{\"within_minutes\": 120}"),
        ToolSpec("create_calendar_event", "Create a calendar event.", "{\"title\": \"...\", \"offset_minutes\": 60, \"duration_minutes\": 30}"),
        ToolSpec("set_alarm", "Set an alarm.", "{\"hour\": 7, \"minute\": 30, \"label\": \"Wake up\"}"),
        ToolSpec("set_timer", "Set a countdown timer.", "{\"seconds\": 300, \"label\": \"Tea\"}"),
        ToolSpec("read_notifications", "Read recent notifications.", "{\"limit\": 8}"),
        ToolSpec("reply_notification", "Reply to a notification.", "{\"sender\": \"Name\", \"message\": \"Text\"}", requiresConfirmation = true),
        ToolSpec("send_message", "Send WhatsApp or SMS message.", "{\"app\": \"whatsapp|sms\", \"recipient\": \"Name or number\", \"message\": \"Text\"}", requiresConfirmation = true),
        ToolSpec("lookup_contact", "Find a contact's phone number.", "{\"name\": \"Name\"}"),
        ToolSpec("place_call", "Call a contact or phone number.", "{\"target\": \"Name or number\"}", requiresConfirmation = true),
        ToolSpec("open_app", "Open an installed app by name.", "{\"app_name\": \"YouTube\"}"),
        ToolSpec("read_screen", "Read visible text & buttons on current screen.", "{}"),
        ToolSpec("ui_action", "Tap, type, scroll, back, or home on current screen.", "{\"action\": \"tap|type|scroll_down|scroll_up|back|home\", \"target_text\": \"...\", \"input_text\": \"...\"}"),
        ToolSpec("media_control", "Control media playback or volume.", "{\"command\": \"play_pause|next|previous|volume_up|volume_down|mute\"}"),
        ToolSpec("toggle_flashlight", "Turn phone flashlight on or off.", "{\"on\": true}"),
        ToolSpec("open_system_setting", "Open Wi-Fi, Bluetooth, DND, or Samsung Routines.", "{\"setting\": \"wifi|bluetooth|dnd|routines\"}"),
        ToolSpec("get_app_habits", "Check user's usual app for this hour.", "{}"),
        ToolSpec("web_search", "Search the web for live info.", "{\"query\": \"...\"}")
    )

    fun toolPromptBlock(): String = specs.joinToString("\n") {
        "- ${it.name}(${it.argsSchema}): ${it.description}"
    }

    fun requiresConfirmation(toolName: String): Boolean =
        specs.firstOrNull { it.name == toolName }?.requiresConfirmation == true

    fun describeForConfirmation(toolName: String, args: JSONObject): String = when (toolName) {
        "reply_notification" -> {
            val sender = args.optString("sender", "sender")
            val msg = args.optString("message", "")
            "Reply to $sender: \"$msg\"?"
        }
        "send_message" -> {
            val app = args.optString("app", "message").uppercase()
            val recipient = args.optString("recipient", "contact")
            val msg = args.optString("message", "")
            "Send $app to $recipient: \"$msg\"?"
        }
        "place_call" -> {
            val target = args.optString("target", "contact")
            "Call $target?"
        }
        else -> "Run $toolName?"
    }

    suspend fun execute(toolName: String, args: JSONObject): String = when (toolName) {
        "get_time_date" -> SimpleDateFormat("EEEE, MMM d, yyyy 'at' h:mm a", Locale.US).format(Date())

        "get_upcoming_meetings" -> {
            val mins = args.optInt("within_minutes", 180)
            val list = CalendarWatcher(context).getUpcomingMeetings(withinMinutes = mins)
            if (list.isEmpty()) {
                "No upcoming meetings in the next $mins minutes."
            } else {
                val fmt = SimpleDateFormat("h:mm a", Locale.US)
                list.joinToString("\n") { m ->
                    "- ${m.title} at ${fmt.format(Date(m.startTimeMs))}" +
                        (m.meetingUrl?.let { " (link ready)" } ?: "")
                }
            }
        }

        "create_calendar_event" -> createCalendarEvent(
            title = args.optString("title", "Jarvis Event"),
            offsetMinutes = args.optInt("offset_minutes", 60),
            durationMinutes = args.optInt("duration_minutes", 30)
        )

        "set_alarm" -> setAlarm(
            hour = args.optInt("hour", 7),
            minute = args.optInt("minute", 0),
            label = args.optString("label", "Jarvis Alarm")
        )

        "set_timer" -> setTimer(
            seconds = args.optInt("seconds", 60),
            label = args.optString("label", "Jarvis Timer")
        )

        "read_notifications" -> {
            val limit = args.optInt("limit", 8)
            val items = JarvisNotificationService.getRecentNotifications(limit)
            if (items.isEmpty()) {
                if (JarvisNotificationService.instance == null) {
                    "Notification Listener is not enabled in Settings."
                } else {
                    "No recent notifications."
                }
            } else {
                items.joinToString("\n") { n ->
                    val app = n.packageName.substringAfterLast('.')
                    "- [$app] ${n.sender}: ${n.message}" + if (n.canReply) " (replyable)" else ""
                }
            }
        }

        "reply_notification" -> {
            val sender = args.optString("sender", "")
            val message = args.optString("message", "")
            if (sender.isBlank() || message.isBlank()) {
                "Need both sender and message to reply."
            } else {
                val (_, status) = JarvisNotificationService.sendInlineReplyBySender(sender, message)
                status
            }
        }

        "send_message" -> sendMessage(
            app = args.optString("app", "whatsapp"),
            recipient = args.optString("recipient", ""),
            message = args.optString("message", "")
        )

        "lookup_contact" -> {
            val name = args.optString("name", "")
            val matches = findContacts(name)
            if (matches.isEmpty()) "No contact found matching '$name'."
            else matches.joinToString("\n") { "${it.first}: ${it.second}" }
        }

        "place_call" -> placeCall(args.optString("target", ""))

        "open_app" -> openAppByName(args.optString("app_name", ""))

        "read_screen" -> {
            val acc = JarvisAccessibilityService.instance
            acc?.readScreenSummary() ?: "Accessibility Service is not enabled in Settings."
        }

        "ui_action" -> {
            val acc = JarvisAccessibilityService.instance
            if (acc == null) {
                "Accessibility Service is not enabled in Settings."
            } else {
                acc.performUiAction(
                    action = args.optString("action", ""),
                    targetText = args.optString("target_text", "").takeIf { it.isNotBlank() },
                    inputText = args.optString("input_text", "").takeIf { it.isNotBlank() }
                )
            }
        }

        "media_control" -> controlMedia(args.optString("command", "play_pause"))

        "toggle_flashlight" -> toggleFlashlight(args.optBoolean("on", true))

        "open_system_setting" -> openSystemSetting(args.optString("setting", "routines"))

        "get_app_habits" -> {
            val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
            val top = dao.getTopAppsForHour(hour).firstOrNull()
            if (top != null) {
                "Around this hour you usually use ${top.packageName.substringAfterLast('.')}."
            } else {
                "Still learning your app habits for this hour."
            }
        }

        "web_search" -> searchInternet(args.optString("query", ""))
            ?: "No instant web answer found."

        else -> "Unknown tool: $toolName"
    }

    private fun openAppByName(appName: String): String {
        if (appName.isBlank()) return "Which app should I open?"
        val pm = context.packageManager
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val match = pm.queryIntentActivities(launcherIntent, 0).firstOrNull {
            it.loadLabel(pm).toString().contains(appName, ignoreCase = true)
        }
        val intent = match?.activityInfo?.packageName?.let { pm.getLaunchIntentForPackage(it) }
        return if (intent != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            "Opened ${match.loadLabel(pm)}."
        } else {
            val browser = Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://www.google.com/search?q=${Uri.encode(appName)}")
            ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            context.startActivity(browser)
            "Could not find installed app '$appName'; opened web search instead."
        }
    }

    private fun setAlarm(hour: Int, minute: Int, label: String): String {
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour.coerceIn(0, 23))
            putExtra(AlarmClock.EXTRA_MINUTES, minute.coerceIn(0, 59))
            putExtra(AlarmClock.EXTRA_MESSAGE, label)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(intent)
            String.format(Locale.US, "Alarm set for %02d:%02d (%s).", hour, minute, label)
        } catch (e: Exception) {
            "Could not set alarm: ${e.message}"
        }
    }

    private fun setTimer(seconds: Int, label: String): String {
        val clamped = seconds.coerceAtLeast(1)
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, clamped)
            putExtra(AlarmClock.EXTRA_MESSAGE, label)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(intent)
            val mins = clamped / 60
            val rem = clamped % 60
            val desc = if (mins > 0) "${mins}m ${rem}s" else "${rem}s"
            "Timer started for $desc ($label)."
        } catch (e: Exception) {
            "Could not start timer: ${e.message}"
        }
    }

    private fun createCalendarEvent(title: String, offsetMinutes: Int, durationMinutes: Int): String {
        val startMs = System.currentTimeMillis() + offsetMinutes * 60_000L
        val endMs = startMs + durationMinutes.coerceAtLeast(15) * 60_000L
        val hasWrite = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.WRITE_CALENDAR
        ) == PackageManager.PERMISSION_GRANTED

        if (hasWrite) {
            try {
                val calId = getPrimaryCalendarId()
                if (calId != null) {
                    val values = ContentValues().apply {
                        put(CalendarContract.Events.DTSTART, startMs)
                        put(CalendarContract.Events.DTEND, endMs)
                        put(CalendarContract.Events.TITLE, title)
                        put(CalendarContract.Events.CALENDAR_ID, calId)
                        put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
                    }
                    val uri = context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values)
                    if (uri != null) {
                        val fmt = SimpleDateFormat("h:mm a", Locale.US)
                        return "Created calendar event '$title' at ${fmt.format(Date(startMs))}."
                    }
                }
            } catch (_: Exception) {
            }
        }

        val intent = Intent(Intent.ACTION_INSERT).apply {
            data = CalendarContract.Events.CONTENT_URI
            putExtra(CalendarContract.Events.TITLE, title)
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startMs)
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, endMs)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return "Opened Calendar to save '$title'."
    }

    private fun getPrimaryCalendarId(): Long? {
        val cursor = context.contentResolver.query(
            CalendarContract.Calendars.CONTENT_URI,
            arrayOf(CalendarContract.Calendars._ID),
            "${CalendarContract.Calendars.VISIBLE} = 1",
            null,
            null
        ) ?: return null
        cursor.use {
            if (it.moveToFirst()) return it.getLong(0)
        }
        return null
    }

    private fun findContacts(query: String): List<Pair<String, String>> {
        if (query.isBlank()) return emptyList()
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return emptyList()
        }
        val results = mutableListOf<Pair<String, String>>()
        val cursor = context.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER
            ),
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
            arrayOf("%$query%"),
            null
        ) ?: return emptyList()
        cursor.use {
            while (it.moveToNext() && results.size < 5) {
                val name = it.getString(0).orEmpty()
                val num = it.getString(1).orEmpty()
                if (name.isNotBlank() && num.isNotBlank()) {
                    results.add(name to num)
                }
            }
        }
        return results
    }

    private fun placeCall(target: String): String {
        if (target.isBlank()) return "Who should I call?"
        val digitsOnly = target.filter { it.isDigit() || it == '+' }
        val resolvedNumber = if (digitsOnly.length >= 6) {
            digitsOnly
        } else {
            findContacts(target).firstOrNull()?.second
        } ?: return "Could not find a phone number for '$target'."

        val hasCallPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CALL_PHONE
        ) == PackageManager.PERMISSION_GRANTED
        val action = if (hasCallPerm) Intent.ACTION_CALL else Intent.ACTION_DIAL
        val intent = Intent(action, Uri.parse("tel:${Uri.encode(resolvedNumber)}")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return if (hasCallPerm) "Calling $target ($resolvedNumber)." else "Opened dialer for $target ($resolvedNumber)."
    }

    private fun sendMessage(app: String, recipient: String, message: String): String {
        if (recipient.isBlank() || message.isBlank()) {
            return "Need both recipient and message text."
        }
        val digits = recipient.filter { it.isDigit() || it == '+' }
        val number = if (digits.length >= 7) digits else findContacts(recipient).firstOrNull()?.second

        if (app.equals("sms", ignoreCase = true)) {
            val targetUri = Uri.parse("smsto:${Uri.encode(number ?: recipient)}")
            val intent = Intent(Intent.ACTION_SENDTO, targetUri).apply {
                putExtra("sms_body", message)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            return "Opened SMS draft to $recipient."
        }

        // WhatsApp deep link if phone number is available, else share sheet / WhatsApp
        return if (!number.isNullOrBlank()) {
            val cleanPhone = number.filter { it.isDigit() }
            val url = "https://wa.me/$cleanPhone?text=${Uri.encode(message)}"
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            "Opened WhatsApp chat with $recipient."
        } else {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, message)
                setPackage("com.whatsapp")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                context.startActivity(intent)
                "Opened WhatsApp to send message."
            } catch (_: Exception) {
                "Could not find a phone number for '$recipient'."
            }
        }
    }

    private fun controlMedia(command: String): String {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return when (command.lowercase()) {
            "play_pause", "pause", "play" -> {
                dispatchMediaKey(am, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                "Toggled media playback."
            }
            "next", "skip" -> {
                dispatchMediaKey(am, KeyEvent.KEYCODE_MEDIA_NEXT)
                "Skipped to next track."
            }
            "previous", "prev", "back" -> {
                dispatchMediaKey(am, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
                "Went to previous track."
            }
            "volume_up" -> {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                "Turned media volume up."
            }
            "volume_down" -> {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                "Turned media volume down."
            }
            "mute" -> {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
                "Muted media volume."
            }
            else -> "Unknown media command: $command"
        }
    }

    private fun dispatchMediaKey(am: AudioManager, keyCode: Int) {
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    }

    private fun toggleFlashlight(on: Boolean): String {
        return try {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val id = cm.cameraIdList.firstOrNull() ?: return "No camera flash found."
            cm.setTorchMode(id, on)
            if (on) "Flashlight turned on." else "Flashlight turned off."
        } catch (e: Exception) {
            "Could not toggle flashlight: ${e.message}"
        }
    }

    private fun openSystemSetting(setting: String): String {
        val action = when (setting.lowercase()) {
            "wifi", "wi-fi" -> Settings.Panel.ACTION_WIFI
            "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "dnd", "do not disturb" -> Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS
            else -> {
                SamsungRoutineBridge.openSamsungRoutines(context)
                return "Opened Samsung Modes & Routines."
            }
        }
        val intent = Intent(action).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        context.startActivity(intent)
        return "Opened $setting settings."
    }

    private suspend fun searchInternet(query: String): String? = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext null
        try {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val req = Request.Builder()
                .url("https://api.duckduckgo.com/?q=$encoded&format=json&no_html=1&skip_disambig=1")
                .header("User-Agent", "JarvisAndroid/1.0")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val body = resp.body?.string() ?: return@withContext null
                val json = JSONObject(body)
                val abstract = json.optString("AbstractText").trim()
                val answer = json.optString("Answer").trim()
                val heading = json.optString("Heading").trim()
                when {
                    answer.isNotEmpty() -> answer
                    abstract.isNotEmpty() -> if (heading.isNotEmpty()) "$heading: $abstract" else abstract
                    else -> {
                        val topics = json.optJSONArray("RelatedTopics")
                        val first = topics?.optJSONObject(0)?.optString("Text")?.trim().orEmpty()
                        first.takeIf { it.isNotEmpty() }
                    }
                }
            }
        } catch (_: Exception) {
            null
        }
    }
}
