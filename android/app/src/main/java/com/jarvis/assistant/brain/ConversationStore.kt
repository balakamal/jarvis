package com.jarvis.assistant.brain

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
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
 * Shared multi-turn conversation store used by both the Compose HUD and background services.
 */
object ConversationStore {

    private val _messages = MutableStateFlow<List<ConversationMessage>>(emptyList())
    val messages: StateFlow<List<ConversationMessage>> = _messages

    fun addUserMessage(text: String): ConversationMessage {
        val msg = ConversationMessage(
            role = MessageRole.USER,
            text = text,
            status = MessageStatus.DONE
        )
        _messages.update { it + msg }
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
        _messages.update { list ->
            list.map { item ->
                if (item.id == messageId) {
                    item.copy(
                        text = text,
                        status = if (isError) MessageStatus.ERROR else MessageStatus.DONE,
                        stageLabel = null
                    )
                } else {
                    item
                }
            }
        }
    }

    fun addNotificationEvent(text: String) {
        val msg = ConversationMessage(
            role = MessageRole.NOTIFICATION,
            text = text,
            status = MessageStatus.DONE
        )
        _messages.update { it + msg }
    }

    fun clearConversation() {
        _messages.value = emptyList()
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
}
