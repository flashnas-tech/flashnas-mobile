package com.hea.cli.protocol.ai

import com.hea.cli.protocol.common.ProtocolFailure
import com.hea.cli.protocol.common.RemotePath

data class Conversation(
    val id: String,
    val title: String,
    val preview: String? = null,
    val updatedAt: String? = null,
)

enum class ChatRole { USER, ASSISTANT, SYSTEM }

data class ChatMessage(
    val id: String,
    val role: ChatRole,
    val content: String,
    val createdAt: String? = null,
)

data class ChatAttachment(val remotePath: RemotePath, val mimeType: String? = null)

data class ChatRequest(
    val conversationId: String? = null,
    val text: String,
    val attachments: List<ChatAttachment> = emptyList(),
    val localeTag: String? = null,
)

sealed interface ChatEvent {
    data class Started(val requestId: String, val conversationId: String) : ChatEvent
    data class TextDelta(val text: String) : ChatEvent
    data class Status(val key: String, val args: Map<String, String> = emptyMap()) : ChatEvent
    data class Completed(val message: ChatMessage) : ChatEvent
    data class Failed(val reason: ProtocolFailure) : ChatEvent
}
