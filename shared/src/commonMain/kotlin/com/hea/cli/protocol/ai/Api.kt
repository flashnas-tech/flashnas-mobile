package com.hea.cli.protocol.ai

import com.hea.cli.protocol.common.OperationReceipt
import com.hea.cli.protocol.common.Outcome

/** The adapter may use HTTP/SSE today; consumers observe typed events only. */
interface AiConversationProtocol {
    suspend fun health(): Outcome<OperationReceipt>
    suspend fun listConversations(): Outcome<List<Conversation>>
    suspend fun messages(conversationId: String): Outcome<List<ChatMessage>>
    suspend fun chat(request: ChatRequest, onEvent: suspend (ChatEvent) -> Unit): Outcome<OperationReceipt>
    suspend fun cancel(requestId: String): Outcome<OperationReceipt>
}
