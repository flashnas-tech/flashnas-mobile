package com.hea.cli

import com.hea.cli.mobile.client.*
import com.hea.cli.common.scope.*
import com.hea.cli.common.routing.ReplaySafety
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class QuerySnapshotsTest {
 private class Store(override val scope:AccountScope=AccountScope(ServerIdentity("server-a"),"alice")):QuerySnapshotStore {
  val values=mutableMapOf<String,JsonObject>()
  var clearFails=false
  override suspend fun read(key:String)=values[key]
  override suspend fun write(key:String,value:JsonObject){values[key]=value}
  override suspend fun remove(key:String){values.remove(key)}
  override suspend fun clear(){if(clearFails) error("cache unavailable");values.clear()}
  override suspend fun visitPages(visit:suspend (JsonObject)->Unit){values.values.toList().forEach {visit(it)}}
 }
 private fun params(page:Int=1)=fields("pagination" to fields("page" to page,"perPage" to 30))
 private fun albums(name:String,more:Boolean=false)=fields("albums" to JsonArray(listOf(fields("albumId" to name,"name" to name))),"pagination" to fields("hasMore" to more))
 @Test fun offlineAlbumMetadataOnlyUsesCurrentAccountAndGeneration()=runTest {
  val store=Store();val cache=QuerySnapshots(store){}
  cache.read("gallery.list",params(),QueryReadPolicy.CACHE_FIRST,{true}){albums("old",true)}
  cache.read("gallery.list",params(2),QueryReadPolicy.CACHE_FIRST,{true}){albums("old-page2")}
  cache.read("gallery.list",params(),QueryReadPolicy.REFRESH,{true}){albums("new")}
  val rows=mutableListOf<String>()
  QuerySnapshots(store){}.visitAlbums {rows+=it.name}
  assertEquals(listOf("new"),rows)
  val other=Store(AccountScope(ServerIdentity("server-b"),"alice"));other.values.putAll(store.values)
  QuerySnapshots(other){}.visitAlbums {error("cross-account albums")}
 }
 @Test fun cachedRestartOfflineAndRefreshFailureKeepOldPage()=runTest {
  val store=Store();var requests=0
  var cache=QuerySnapshots(store){}
  val first=cache.read("gallery.list",params(),QueryReadPolicy.CACHE_FIRST,{true}){requests++;albums("old")}
  cache=QuerySnapshots(store){}
  assertEquals(first,cache.read("gallery.list",params(),QueryReadPolicy.CACHE_FIRST,{false}){error("network forbidden")})
  assertFailsWith<IllegalStateException>{cache.read("gallery.list",params(),QueryReadPolicy.REFRESH,{true}){error("503")}}
  assertEquals(first,cache.read("gallery.list",params(),QueryReadPolicy.CACHE_FIRST,{false}){error("network")})
  assertEquals(1,requests)
 }
 @Test fun firstPageRefreshInvalidatesLaterPagesAcrossRestart()=runTest {
  val store=Store();var cache=QuerySnapshots(store){}
  cache.read("gallery.list",params(),QueryReadPolicy.CACHE_FIRST,{true}){albums("old",true)}
  cache.read("gallery.list",params(2),QueryReadPolicy.CACHE_FIRST,{true}){albums("old2")}
  cache=QuerySnapshots(store){}
  cache.read("gallery.list",params(),QueryReadPolicy.REFRESH,{true}){albums("new",true)}
  cache=QuerySnapshots(store){}
  assertFailsWith<ClientException>{cache.read("gallery.list",params(2),QueryReadPolicy.CACHE_FIRST,{false}){error("network")}}
 }
 @Test fun mutationAndSessionCloseRejectLatePublication()=runTest {
  val store=Store();var closed=false;val cache=QuerySnapshots(store){check(!closed){"session_closed"}}
  val gate=CompletableDeferred<Unit>();val started=CompletableDeferred<Unit>()
  val read=async {runCatching {cache.read("gallery.list",params(),QueryReadPolicy.REFRESH,{true}){started.complete(Unit);gate.await();albums("stale")}}}
  started.await();cache.invalidate();gate.complete(Unit)
  assertTrue(read.await().isFailure);assertTrue(store.values.isEmpty())
  closed=true
  assertFailsWith<IllegalStateException>{cache.read("gallery.list",params(),QueryReadPolicy.CACHE_FIRST,{false}){albums("wrong")}}
 }
 @Test fun queryAndAccountIsolationAndMalformedPagesAreNotCached()=runTest {
  val a=Store();val cache=QuerySnapshots(a){}
  cache.read("gallery.list",params(),QueryReadPolicy.CACHE_FIRST,{true}){albums("private")}
  val b=Store(AccountScope(ServerIdentity("server-b"),"alice"));b.values.putAll(a.values)
  assertFailsWith<ClientException>{QuerySnapshots(b){}.read("gallery.list",params(),QueryReadPolicy.CACHE_FIRST,{false}){error("no network")}}
  assertFailsWith<ClientException>{cache.read("gallery.media",fields("albumId" to "other","pagination" to params().getValue("pagination")),QueryReadPolicy.CACHE_FIRST,{false}){error("no network")}}
  assertFailsWith<ClientException>{cache.read("gallery.list",params(),QueryReadPolicy.REFRESH,{true}){fields("albums" to JsonArray(emptyList()),"pagination" to fields("hasMore" to true))}}
  assertEquals("private",cache.read("gallery.list",params(),QueryReadPolicy.CACHE_FIRST,{false}){error("network")}.rows("albums").single().text("name"))
 }
 @Test fun offlineWriteKeepsSavedAlbumsAndNeverDispatches()=runTest {
  val cache=QuerySnapshots(Store()){}
  val saved=cache.read("gallery.list",params(),QueryReadPolicy.REFRESH,{true}){albums("preserved")}
  val offline=cache.transport(ServerAccountTransport {_,_,_->error("offline dispatch")},{false})
  val error=assertFailsWith<ClientException>{offline.call("storage.remove",fields(),ReplaySafety.NON_REPLAYABLE)}
  assertEquals("online_required",error.code)
  assertEquals(saved,offline.call("gallery.list",params(),ReplaySafety.READ_ONLY))
 }
 @Test fun writeFailureNeverReplaysAndInvalidatesBothSides()=runTest {
  val store=Store();val cache=QuerySnapshots(store){};var writes=0
  cache.read("gallery.list",params(),QueryReadPolicy.CACHE_FIRST,{true}){albums("old")}
  val transport=cache.transport(ServerAccountTransport {_,_,_->writes++;throw ClientException("unsupported")},{true})
  assertFailsWith<ClientException>{transport.call("storage.remove",fields(),ReplaySafety.NON_REPLAYABLE)}
  assertEquals(1,writes);assertTrue(store.values.isEmpty())
 }
 @Test fun backgroundLeaseInvalidatesForegroundReadAndReleasesTickets()=runTest {
  val store=Store();val state=QuerySnapshotState();val foreground=QuerySnapshots(store,state){};val background=QuerySnapshots(store,state){}
  val started=CompletableDeferred<Unit>();val gate=CompletableDeferred<Unit>()
  val pending=async { runCatching { foreground.read("gallery.list",params(),QueryReadPolicy.REFRESH,{true}) { started.complete(Unit);gate.await();albums("stale") } } }
  started.await();background.mutation { };gate.complete(Unit)
  assertTrue(pending.await().isFailure);assertTrue(store.values.isEmpty());assertTrue(state.latest.isEmpty());assertTrue(state.families.isEmpty())
  repeat(50) { assertFailsWith<ClientException> { foreground.read("gallery.list",params(it+1),QueryReadPolicy.CACHE_FIRST,{false}){error("offline")} } }
  assertTrue(state.latest.isEmpty());assertTrue(state.families.isEmpty())
 }
 @Test fun uploadsDoNotRejectForegroundButDoNotCacheStaleResponse()=runTest {
  val store=Store();val state=QuerySnapshotState();val ui=QuerySnapshots(store,state){};val worker=QuerySnapshots(store,state){}
  val started=CompletableDeferred<Unit>();val gate=CompletableDeferred<Unit>()
  val read=async {ui.read("gallery.list",params(),QueryReadPolicy.REFRESH,{true}) {started.complete(Unit);gate.await();albums("before-upload")}}
  started.await();repeat(20) {worker.contentMutation { }};gate.complete(Unit)
  assertEquals("before-upload",read.await().rows("albums").single().text("name"));assertTrue(store.values.isEmpty())
  assertEquals("after-upload",ui.read("gallery.list",params(),QueryReadPolicy.CACHE_FIRST,{true}) {albums("after-upload")}.rows("albums").single().text("name"))
  assertTrue(state.latest.isEmpty());assertTrue(state.families.isEmpty())
  assertEquals("after-upload",ui.read("gallery.list",params(),QueryReadPolicy.CACHE_FIRST,{false}) {error("network")}.rows("albums").single().text("name"))
 }
 @Test fun destructiveChangeStillRejectsReadDuringUpload()=runTest {
  val store=Store();val cache=QuerySnapshots(store){}
  val started=CompletableDeferred<Unit>();val gate=CompletableDeferred<Unit>()
  val read=async {runCatching {cache.read("gallery.list",params(),QueryReadPolicy.REFRESH,{true}) {started.complete(Unit);gate.await();albums("deleted")}}}
  started.await();cache.contentChanged();cache.mutation {};gate.complete(Unit)
  assertEquals("content_invalidated",(read.await().exceptionOrNull() as ClientException).code)
  assertTrue(store.values.isEmpty())
 }
 @Test fun softChangeStillFencesOldPaginationAfterFirstPageRefresh()=runTest {
  val store=Store();val cache=QuerySnapshots(store){}
  cache.read("gallery.list",params(),QueryReadPolicy.CACHE_FIRST,{true}){albums("old",true)}
  val started=CompletableDeferred<Unit>();val gate=CompletableDeferred<Unit>()
  val second=async {runCatching {cache.read("gallery.list",params(2),QueryReadPolicy.REFRESH,{true}) {started.complete(Unit);gate.await();albums("old-second")}}}
  started.await()
  cache.read("gallery.list",params(),QueryReadPolicy.REFRESH,{true}) {cache.contentChanged();albums("fresh-first",true)}
  gate.complete(Unit)
  assertEquals("content_invalidated",(second.await().exceptionOrNull() as ClientException).code)
 }
 @Test fun cacheClearFailureDoesNotFailUploadOrReviveOldFamilies()=runTest {
  val store=Store();val cache=QuerySnapshots(store){}
  val other=fields("filter" to "other", "pagination" to params().getValue("pagination"))
  cache.read("gallery.list",other,QueryReadPolicy.CACHE_FIRST,{true}){albums("stale-other")}
  store.clearFails=true
  var uploads=0
  assertEquals("uploaded",cache.contentMutation {uploads++;"uploaded"})
  assertEquals("fresh",cache.read("gallery.list",params(),QueryReadPolicy.CACHE_FIRST,{true}){albums("fresh")}.rows("albums").single().text("name"))
  assertFailsWith<ClientException>{cache.read("gallery.list",other,QueryReadPolicy.CACHE_FIRST,{false}){error("offline")}}
  store.clearFails=false
  cache.read("gallery.list",params(),QueryReadPolicy.CACHE_FIRST,{true}){albums("fresh")}
  assertFailsWith<ClientException>{cache.read("gallery.list",other,QueryReadPolicy.CACHE_FIRST,{false}){error("offline")}}
  assertEquals(1,uploads)
 }
}
