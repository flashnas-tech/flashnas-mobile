package com.hea.cli.mobile.client

import com.hea.cli.common.logging.Logger
import com.hea.cli.common.routing.isHtmlResponse
import com.hea.cli.common.routing.remoteHttpFailure
import com.hea.cli.mobile.network.awaitResponse
import com.hea.cli.mobile.network.interruptibleHttpRead
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID

/** Same pre-login RPC validation for system HTTP and an explicitly bound native transport. */
internal suspend fun androidClientRpc(http: OkHttpClient, endpoint: String, method: String,
    params: JsonObject, token: String?, logger: Logger): JsonObject = withContext(Dispatchers.IO) {
    val id = UUID.randomUUID().toString()
    val trace = RequestDiagnostics(logger, id, method, "nas")
    trace.started()
    try {
        val body = fields("jsonrpc" to "2.0", "id" to id, "method" to method, "params" to params)
        val request = Request.Builder().url(endpoint)
            .header(ServerContract.REQUESTED_WITH_HEADER, ServerContract.REQUESTED_WITH_VALUE)
            .header("Accept-Encoding", "identity")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
        if (token != null) request.header("Authorization", "Bearer $token")
        val call = http.newCall(request.build())
        val result = call.awaitResponse().use { response ->
            trace.received(response.code)
            if (!response.isSuccessful || isHtmlResponse(response.header("Content-Type")))
                throw ClientException("http_failed", response.code.toString(), remoteHttpFailure(response.code,
                    response.header("Retry-After"), System.currentTimeMillis(),
                    expectedJsonButReceivedHtml = isHtmlResponse(response.header("Content-Type"))))
            val text = interruptibleHttpRead(call::cancel) {
                val source = response.body?.source() ?: fail("invalid_response")
                source.request(1_048_577)
                if (source.buffer.size > 1_048_576) fail("response_too_large")
                source.readUtf8()
            }
            val envelope = Json.parseToJsonElement(text) as? JsonObject ?: fail("invalid_response")
            validateNasRpcEnvelope(envelope, id)
            (envelope["error"] as? JsonObject)?.let { error ->
                throw ClientException((error["data"] as? JsonObject)?.text("code") ?: error.text("code"))
            }
            envelope.obj("result")
        }
        trace.completed()
        result
    } catch (error: Exception) { trace.failed(error); throw error }
}
