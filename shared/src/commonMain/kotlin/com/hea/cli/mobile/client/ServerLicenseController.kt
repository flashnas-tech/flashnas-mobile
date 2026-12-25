package com.hea.cli.mobile.client

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One authenticated page session. Codes are never retained; unknown writes keep their operation ID. */
class ServerLicenseController(
    private val api: ServerLicensingApi,
    val administrator: Boolean,
    private val newId: () -> String,
) {
    private val lock = Mutex()
    var status: ClientLicenseStatus? = null
        private set
    var operation: ClientLicenseOperation? = null
        private set
    private data class Pending(val id: String, val revision: Long, val activation: Boolean)
    private var pending: Pending? = null
    var certificateRejected: Boolean = false
        private set
    val awaitingResult: Boolean get() = pending != null && operation?.state != ClientLicenseOperationState.NEEDS_INPUT

    /** Let native file pickers report a malformed file without starting a NAS operation. */
    fun acceptsActivationFile(source: String): Boolean = try {
        api.validateActivation(source)
        true
    } catch (_: ClientException) {
        false
    }

    @Throws(Exception::class)
    suspend fun load(): ClientLicenseStatus = lock.withLock { api.status().also { status = it } }

    @Throws(Exception::class)
    suspend fun refresh(): ClientLicenseStatus = lock.withLock {
        certificateRejected = false
        val request = pending
        if (request != null) accept(api.operation(request.id))
        else {
            status = if (administrator) api.refresh() else api.status()
            if (api.certificateOnly) operation = null
        }
        requireNotNull(status)
    }

    @Throws(Exception::class)
    suspend fun submit(code: String? = null): ClientLicenseStatus {
        // A second tap must not become a second write after a fast first reply.
        if (!lock.tryLock()) throw ClientException("busy")
        try {
            if (!administrator) throw ClientException("permission_denied")
            certificateRejected = false
            val old = pending
            if (old != null && operation?.state != ClientLicenseOperationState.NEEDS_INPUT) {
                accept(api.operation(old.id))
                return requireNotNull(status)
            }
            if (code != null) api.validateActivation(code)
            if (old != null && old.activation != (code != null)) throw ClientException("invalid_params")
            val current = status ?: throw ClientException("invalid_response")
            if (api.certificateOnly) {
                if (current.status == null) throw ClientException("invalid_response")
                // FlashNAS starts locally when the first personal folder is ready.
                if (code == null) throw ClientException("conflict")
            }
            val request = old ?: Pending(newId(), current.status?.revision ?: 0L, code != null)
            pending = request
            operation = null
            val receipt = try {
                if (request.activation) api.activate(request.id, request.revision, requireNotNull(code))
                else api.startTrial(request.id, request.revision)
            } catch (error: ClientException) {
                // Only the NAS write RPC can prove a definitive rejection. Never infer it
                // from a transport error, a missing operation or the read after a write.
                if (api.certificateOnly && error.code in setOf("invalid_params", "conflict")) {
                    pending = null
                    certificateRejected = request.activation && error.code == "invalid_params"
                }
                throw error
            }
            accept(receipt)
            return requireNotNull(status)
        } finally {
            lock.unlock()
        }
    }

    private suspend fun accept(result: ClientLicenseOperation) {
        val verified = if (api.certificateOnly && result.state == ClientLicenseOperationState.APPLIED) {
            val revision = result.status.status?.revision ?: throw ClientException("invalid_response")
            if (revision < requireNotNull(pending).revision) throw ClientException("invalid_response")
            val current = api.status()
            if ((current.status?.revision ?: -1) < revision) throw ClientException("invalid_response")
            result.copy(status = current)
        } else result
        operation = verified
        status = verified.status
        if (result.state == ClientLicenseOperationState.APPLIED || result.state == ClientLicenseOperationState.REJECTED)
            pending = null
    }
}
