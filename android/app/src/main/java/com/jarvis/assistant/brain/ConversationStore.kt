package com.jarvis.assistant.brain

import android.content.Context
import com.jarvis.assistant.JarvisApp
import com.jarvis.assistant.data.ConversationMessageEntity
import com.jarvis.assistant.data.ConversationSessionEntity
import com.jarvis.assistant.data.JarvisDao
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

enum class MessageRole {
    USER,
    JARVIS,
    NOTIFICATION
}

enum class MessageStatus {
    THINKING,
    DONE,
    ERROR
}

data class ConversationMessage(
    val id: String = UUID.randomUUID().toString(),
    val role: MessageRole,
    val text: String,
    val status: MessageStatus = MessageStatus.DONE,
    val stageLabel: String? = null,
    val timestamp: Long = System.currentTimeMillis()
)

/**
 * Shared persistent multi-turn conversation store used by the Compose HUD,
 * floating overlay, and background services.
 */
object ConversationStore {

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var dao: JarvisDao? = null

    private val _activeSessionId = MutableStateFlow(UUID.randomUUID().toString())
    val activeSessionId: StateFlow<String> = _activeSessionId

    private val _messages = MutableStateFlow<List<ConversationMessage>>(emptyList())
    val messages: StateFlow<List<ConversationMessage>> = _messages

    fun init(context: Context) {
        if (dao != null) return
        val appDao = (context.applicationContext as JarvisApp).database.jarvisDao()
        dao = appDao
        ioScope.launch {
            val latest = appDao.getLatestSession()
            if (latest != null && _messages.value.isEmpty()) {
                val rows = appDao.getMessagesForSession(latest.id)
                if (rows.isNotEmpty()) {
                    _activeSessionId.value = latest.id
                    _messages.value = rows.map { it.toDomain() }
                }
            }
        }
    }

    fun startNewSession() {
        _activeSessionId.value = UUID.randomUUID().toString()
        _messages.value = emptyList()
    }

    fun loadSession(sessionId: String) {
        val appDao = dao ?: return
        ioScope.launch {
            val rows = appDao.getMessagesForSession(sessionId)
            _activeSessionId.value = sessionId
            _messages.value = rows.map { it.toDomain() }
        }
    }

    fun deleteSession(sessionId: String) {
        val appDao = dao ?: return
        ioScope.launch {
            appDao.deleteMessagesForSession(sessionId)
            appDao.deleteSession(sessionId)
            if (_activeSessionId.value == sessionId) {
                startNewSession()
            }
        }
    }

    fun addUserMessage(text: String): ConversationMessage {
        val msg = ConversationMessage(
            role = MessageRole.USER,
            text = text,
            status = MessageStatus.DONE
        )
        val sid = _activeSessionId.value
        _messages.update { it + msg }
        persistMessage(sid, msg)
        return msg
    }

    fun startJarvisThinking(initialStage: String = "Thinking…"): String {
        val id = UUID.randomUUID().toString()
        val msg = ConversationMessage(
            id = id,
            role = MessageRole.JARVIS,
            text = "",
            status = MessageStatus.THINKING,
            stageLabel = initialStage
        )
        _messages.update { it + msg }
        return id
    }

    fun updateThinkingStage(messageId: String, stageLabel: String) {
        _messages.update { list ->
            list.map { item ->
                if (item.id == messageId && item.status == MessageStatus.THINKING) {
                    item.copy(stageLabel = stageLabel)
                } else {
                    item
                }
            }
        }
    }

    fun completeJarvisMessage(messageId: String, text: String, isError: Boolean = false) {
        val sid = _activeSessionId.value
        var completed: ConversationMessage? = null
        _messages.update { list ->
            list.map { item ->
                if (item.id == messageId) {
                    item.copy(
                        text = text,
                        status = if (isError) MessageStatus.ERROR else MessageStatus.DONE,
                        stageLabel = null
                    ).also { completed = it }
                } else {
                    item
                }
            }
        }
        completed?.let { persistMessage(sid, it) }
    }

    fun addNotificationEvent(text: String) {
        val msg = ConversationMessage(
            role = MessageRole.NOTIFICATION,
            text = text,
            status = MessageStatus.DONE
        )
        val sid = _activeSessionId.value
        _messages.update { it + msg }
        persistMessage(sid, msg)
    }

    fun clearConversation() {
        startNewSession()
    }

    /**
     * Returns recent completed (user, jarvis) turn pairs for multi-turn LLM context.
     */
    fun getRecentHistory(maxTurns: Int = 6): List<Pair<String, String>> {
        val completed = _messages.value.filter {
            (it.role == MessageRole.USER || it.role == MessageRole.JARVIS) &&
                it.status == MessageStatus.DONE &&
                it.text.isNotBlank()
        }
        val pairs = mutableListOf<Pair<String, String>>()
        var i = 0
        while (i + 1 < completed.size) {
            val first = completed[i]
            val second = completed[i + 1]
            if (first.role == MessageRole.USER && second.role == MessageRole.JARVIS) {
                pairs.add(first.text to second.text)
                i += 2
            } else {
                i += 1
            }
        }
        return pairs.takeLast(maxTurns)
    }

    private fun persistMessage(sessionId: String, msg: ConversationMessage) {
        val appDao = dao ?: return
        val snapshot = _messages.value.filter { it.status != MessageStatus.THINKING }
        ioScope.launch {
            appDao.upsertMessage(
                ConversationMessageEntity(
                    id = msg.id,
                    sessionId = sessionId,
                    role = msg.role.name,
                    text = msg.text,
                    status = msg.status.name,
                    timestamp = msg.timestamp
                )
            )
            val title = snapshot.firstOrNull { it.role == MessageRole.USER }?.text
                ?.take(48)
                ?.ifBlank { "Conversation" }
                ?: "Conversation"
            val preview = snapshot.lastOrNull { it.text.isNotBlank() }?.text?.take(90).orEmpty()
            appDao.upsertSession(
                ConversationSessionEntity(
                    id = sessionId,
                    title = title,
                    preview = preview,
                    messageCount = snapshot.size,
                    updatedAt = msg.timestamp
                )
            )
        }
    }

    private fun ConversationMessageEntity.toDomain(): ConversationMessage = ConversationMessage(
        id = id,
        role = runCatching { MessageRole.valueOf(role) }.getOrDefault(MessageRole.JARVIS),
        text = text,
        status = runCatching { MessageStatus.valueOf(status) }.getOrDefault(MessageStatus.DONE),
        timestamp = timestamp
    )
}
