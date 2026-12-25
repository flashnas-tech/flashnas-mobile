package com.hea.cli.mobile.client

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

interface SearchHistoryStore {
    suspend fun read(): List<String>
    suspend fun write(values: List<String>)
}

data class ClientSearchGroup(val scope: ClientSearchScope, val items: List<ClientSearchHit>,
    val page: Int, val hasMore: Boolean, val failed: Boolean = false)

/** Content search shared by native clients; no WebView, package loader or bridge dependency. */
class ClientSearch(private val search: ServerSearch, private val history: SearchHistoryStore) {
    private val historyLock = Mutex()
    suspend fun history(): List<String> = historyLock.withLock { history.read() }
    suspend fun removeHistory(term: String) = historyLock.withLock { history.write(history.read().filterNot { it == term }) }
    suspend fun clearHistory() = historyLock.withLock { history.write(emptyList()) }
    suspend fun query(text: String, scope: ClientSearchScope? = null, page: Int = 1, refresh: Boolean = false): List<ClientSearchGroup> {
        val term = text.trim()
        require(term.isNotEmpty() && term.length <= 200 && term.encodeToByteArray().size <= 512) { "invalid_request" }
        require(page > 0 && (scope != null || page == 1)) { "invalid_request" }
        require(scope == null || scope in ClientSearchScope.content) { "invalid_request" }
        if(page == 1) historyLock.withLock {
            history.write((listOf(term) + history.read().filterNot { it.equals(term, ignoreCase = true) }).take(10))
        }
        return coroutineScope { (scope?.let(::listOf) ?: ClientSearchScope.content).map { domain -> async {
            try {
                val result = search.query(term, domain, page, perPage = if(scope == null) 4 else 30, refresh = refresh)
                ClientSearchGroup(domain, result.items.distinctBy { it.file?.id ?: it.album?.id }, result.page, result.hasMore)
            } catch(e: CancellationException) { throw e }
            catch(e: Exception) {
                if(e.message in setOf("session_closed", "authentication_required", "permission_denied")) throw e
                ClientSearchGroup(domain, emptyList(), page, false, failed = true)
            }
        } }.awaitAll() }
    }
}
