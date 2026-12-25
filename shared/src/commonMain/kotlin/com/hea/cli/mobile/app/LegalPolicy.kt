package com.hea.cli.mobile.app

import com.hea.cli.common.logging.Logger
import com.hea.cli.protocol.common.Outcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.TimeSource
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Wire contract: contracts/cloud/legal.rs. No device identity or business credentials. */
@Serializable
data class LegalTexts(val privacy: String, val terms: String)

/** A display decision from one validated publication. Never stored as consent. */
data class LegalReading(val language: String, val text: String)

@Serializable
data class LegalPublication(
    val productId: String,
    val audience: String,
    val version: String,
    val documents: Map<String, LegalTexts>,
) {
    fun validate(product: String): LegalPublication = apply {
        require(productId == product && audience == "mobile-client")
        require(version.matches(Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,79}")))
        require(documents.containsKey("en") && documents.size <= 32)
        require(documents.values.all { it.privacy.isNotBlank() && it.terms.isNotBlank() })
    }
    fun reading(language: String, document: LegalDocument): LegalReading {
        val selected = if (language in documents) language else "en"
        val value = documents.getValue(selected)
        return LegalReading(selected, if (document == LegalDocument.PRIVACY_POLICY) value.privacy else value.terms)
    }

    fun text(language: String, document: LegalDocument): String = reading(language, document).text
}

interface LegalDocumentsPlatform {
    suspend fun fetch(url: String): String
    suspend fun readCache(): String?
    suspend fun writeCache(value: String)
}

/** Runtime-only decision shared by UI, networking and background work. */
class LegalNetworkPolicy {
    private val state = kotlinx.coroutines.flow.MutableStateFlow(false)
    val allowed: Boolean get() = state.value
    fun update(allowed: Boolean) { state.value = allowed }
}

class LegalPolicy(
    private val store: AppStore,
    private val platform: LegalDocumentsPlatform,
    private val bundled: LegalPublication,
    private val url: String,
    private val timeoutMs: Long,
    private val network: LegalNetworkPolicy,
    private val logger: Logger,
) {
    private val mutex = Mutex()
    private data class View(
        val publication: LegalPublication,
        val ready: Boolean = false,
        val revoked: Boolean = false,
        val online: Boolean = false,
        val updatedConsentRequired: Boolean = false,
    )
    // Readers on UI and worker threads always observe one coherent runtime decision.
    private val view = kotlinx.coroutines.flow.MutableStateFlow(View(bundled.validate(bundled.productId)))
    val publication: LegalPublication get() = view.value.publication
    /** Only a successful online check changes the requirement for this process. */
    val online: Boolean get() = view.value.online
    val updatedConsentRequired: Boolean get() = view.value.updatedConsentRequired
    val version: String get() = publication.version
    val requirements get() = LegalDocument.entries.map { LegalRequirement(it, version) }
    init {
        require(timeoutMs in 1..30_000)
        require(Regex("https?://[^/?#@\\s]+/[^?#\\s]+").matches(url))
    }

    suspend fun start(): LegalPolicy = mutex.withLock {
        if (view.value.ready) return@withLock this
        network.update(false)
        // A cancelled check must not leave its online version as the next attempt's requirement.
        view.value = View(bundled, revoked = view.value.revoked)
        val started = TimeSource.Monotonic.markNow()
        logger.info("legal.check.started")
        val local = (store.load() as? Outcome.Success)?.value?.consent ?: ConsentState()
        try {
            val cached = platform.readCache()?.let(::decode)
            if (cached != null) view.value = view.value.copy(publication = cached)
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { logger.warn("legal.cache.unavailable") }
        // Prefer the accepted version's bundled text if an unaccepted newer cache exists.
        if (local.accepted && publication.version != local.version && bundled.version == local.version) view.value = view.value.copy(publication = bundled)
        val remote = try {
            withTimeoutOrNull(timeoutMs) { decode(platform.fetch(url)) }
        } catch (cancel: CancellationException) { throw cancel }
        catch (error: Exception) {
            logger.warn("legal.check.failed", mapOf("kind" to (error::class.simpleName ?: "Exception")))
            null
        }
        if (remote == null) logger.info("legal.check.fallback", mapOf("accepted" to local.accepted.toString()))
        if (remote != null) {
            view.value = view.value.copy(publication = remote, online = true,
                updatedConsentRequired = local.accepted && local.version != remote.version)
            try { platform.writeCache(Json.encodeToString(LegalPublication.serializer(), remote)) }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { logger.warn("legal.cache.write_failed") }
        }
        view.value = view.value.copy(ready = true)
        network.update(isAccepted(local))
        logger.info("legal.check.completed", mapOf("version" to version, "source" to if (online) "cloud" else "local",
            "accepted" to network.allowed.toString(), "elapsedMs" to started.elapsedNow().inWholeMilliseconds.toString()))
        this
    }

    fun isAccepted(consent: ConsentState): Boolean = view.value.let { current ->
        current.ready && !current.revoked && consent.accepted && (!current.online || consent.version == current.publication.version)
    }
    fun refresh(consent: ConsentState) { network.update(isAccepted(consent)) }

    suspend fun accept(): Outcome<AppState> = mutex.withLock {
        check(view.value.ready)
        val result = LegalOnboarding(store, requirements).accept(0)
        if (result is Outcome.Success) { view.value = view.value.copy(revoked = false); refresh(result.value.consent) }
        logger.info("legal.accept.completed", mapOf("version" to version, "saved" to (result is Outcome.Success).toString()))
        result
    }

    suspend fun revoke(): Outcome<AppState> = mutex.withLock {
        view.value = view.value.copy(revoked = true)
        network.update(false)
        LegalOnboarding(store, requirements).revoke()
    }

    private fun decode(raw: String): LegalPublication {
        require(raw.length <= MAX_LEGAL_BYTES)
        return Json.decodeFromString(LegalPublication.serializer(), raw).validate(bundled.productId)
    }

    companion object { const val MAX_LEGAL_BYTES = 1024 * 1024 }
}
