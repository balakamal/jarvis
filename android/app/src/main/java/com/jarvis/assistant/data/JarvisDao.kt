package com.jarvis.assistant.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface JarvisDao {
    @Insert
    suspend fun insertHabit(event: HabitEventEntity)

    @Query("SELECT * FROM habit_events WHERE hourOfDay = :hour AND dayOfWeek = :dayOfWeek ORDER BY timestamp DESC LIMIT 50")
    suspend fun getHabitsForTimeWindow(hour: Int, dayOfWeek: Int): List<HabitEventEntity>

    @Query("SELECT packageName, COUNT(*) as count FROM habit_events WHERE hourOfDay = :hour GROUP BY packageName ORDER BY count DESC LIMIT 5")
    suspend fun getTopAppsForHour(hour: Int): List<AppFrequency>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAutoReplyRule(rule: AutoReplyRuleEntity)

    @Query("SELECT * FROM auto_reply_rules WHERE packageName = :packageName")
    suspend fun getRulesForApp(packageName: String): List<AutoReplyRuleEntity>

    @Query("SELECT * FROM auto_reply_rules")
    fun observeRules(): Flow<List<AutoReplyRuleEntity>>

    @Insert
    suspend fun insertLog(log: InteractionLogEntity)

    @Query("SELECT * FROM interaction_logs ORDER BY timestamp DESC LIMIT 100")
    fun observeRecentLogs(): Flow<List<InteractionLogEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSession(session: ConversationSessionEntity)

    @Query("SELECT * FROM conversation_sessions WHERE messageCount > 0 ORDER BY updatedAt DESC LIMIT 50")
    fun observeSessions(): Flow<List<ConversationSessionEntity>>

    @Query("SELECT * FROM conversation_sessions WHERE messageCount > 0 ORDER BY updatedAt DESC LIMIT 1")
    suspend fun getLatestSession(): ConversationSessionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMessage(message: ConversationMessageEntity)

    @Query("SELECT * FROM conversation_messages WHERE sessionId = :sessionId ORDER BY timestamp ASC")
    suspend fun getMessagesForSession(sessionId: String): List<ConversationMessageEntity>

    @Query("DELETE FROM conversation_messages WHERE sessionId = :sessionId")
    suspend fun deleteMessagesForSession(sessionId: String)

    @Query("DELETE FROM conversation_sessions WHERE id = :sessionId")
    suspend fun deleteSession(sessionId: String)
}

data class AppFrequency(
    val packageName: String,
    val count: Int
)
