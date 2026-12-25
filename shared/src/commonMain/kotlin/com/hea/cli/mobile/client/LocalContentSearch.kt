package com.hea.cli.mobile.client

import com.hea.cli.fs.FsNode
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Bounded result window over already saved metadata. Never claims server-wide or full-text coverage. */
interface LocalSearchSource {
    suspend fun files(page: Int, size: Int): List<FsNode>
    suspend fun albums(visit: suspend (ClientAlbum) -> Unit)
}
class LocalContentSearch(private val source: LocalSearchSource, private val checkSession: () -> Unit) {
    companion object { const val SCAN_PAGE_SIZE = 128 }
    suspend fun query(text: String, scope: ClientSearchScope, page: Int, perPage: Int): ClientSearchPage {
        checkSession()
        require(page > 0 && perPage in 1..1000)
        val term=text.trim();require(term.isNotEmpty())
        // Document content search needs a saved query result; names alone must not masquerade as full text.
        if(scope==ClientSearchScope.DOCUMENTS) fail("not_cached")
        val end=page.toLong()*perPage
        require(end <= Int.MAX_VALUE - 1)
        val limit=end.toInt()+1
        val selected=mutableListOf<ClientSearchHit>()
        fun key(hit: ClientSearchHit) = (hit.file?.name ?: hit.album?.name).orEmpty().lowercase() + "\u0000" + (hit.file?.path?.value ?: hit.album?.id)
        fun offer(hit: ClientSearchHit) {
            val name=hit.file?.name ?: hit.album?.name ?: return
            if(!name.contains(term,ignoreCase=true))return
            if(selected.any { key(it)==key(hit) })return
            val at=selected.binarySearch { key(it).compareTo(key(hit)) }.let { if(it<0) -it-1 else it }
            if(at<limit){selected.add(at,hit);if(selected.size>limit)selected.removeAt(selected.lastIndex)}
        }
        if(scope==ClientSearchScope.ALBUMS) source.albums { currentCoroutineContext().ensureActive();checkSession();offer(ClientSearchHit("album",album=it)) }
        else {
            var cursor=1
            while(true) {
                currentCoroutineContext().ensureActive();checkSession()
                val nodes=source.files(cursor++,SCAN_PAGE_SIZE)
                nodes.forEach { node ->
                    val media=node.mimeType?.let { it.startsWith("image/") || it.startsWith("video/") }==true
                    if(scope==ClientSearchScope.FILES || scope==ClientSearchScope.MEDIA && media)offer(ClientSearchHit("file",file=node))
                }
                if(nodes.size<SCAN_PAGE_SIZE)break
            }
        }
        checkSession()
        return ClientSearchPage(selected.drop((page-1)*perPage).take(perPage),page,selected.size> end)
    }
}
