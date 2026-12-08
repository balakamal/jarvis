package com.jarvis.assistant.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "habit_events")
data class HabitEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val packageName: String,
    val actionType: String, // "app_open", "notification_reply", "meeting_join", "voice_cmd"
    val hourOfDay: Int,
    val dayOfWeek: Int,
    val metadataJson: String = "{}",
    val timestamp: Long = System.currentTimeMillis()
)

@Entity(tableName = "auto_reply_rules")
data class AutoReplyRuleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val packageName: String, // e.g., com.whatsapp
    val senderPattern: String, // "*" or specific contact name
    val condition: String, // "always", "in_meeting", "driving"
    val replyTemplate: String,
    val autoSendWithoutAsking: Boolean = false
)

@Entity(tableName = "interaction_logs")
data class InteractionLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val source: String, // "VOICE", "PROACTIVE", "NOTIFICATION", "CALENDAR", "ACCESSIBILITY"
    val message: String,
    val confidence: Float = 1.0f,
    val timestamp: Long = System.currentTimeMillis()
)

@Entity(tableName = "conversation_sessions")
data class ConversationSessionEntity(
    @PrimaryKey val id: String,
    val title: String,
    val preview: String = "",
    val messageCount: Int = 0,
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "conversation_messages")
data class ConversationMessageEntity(
    @PrimaryKey val id: String,
    val sessionId: String,
    val role: String,
    val text: String,
    val status: String,
    val timestamp: Long = System.currentTimeMillis()
)
