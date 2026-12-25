package com.hea.cli
import com.hea.cli.mobile.client.*
import com.hea.cli.fs.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*
class LocalContentSearchTest {
 @Test fun uncachedKeywordSearchUsesOnlySavedNamesWithBoundedPaging()=runTest {
  val nodes=(0 until 300).map { FsNode("id-$it",null,"Saved " + it.toString().padStart(3, '0') + ".jpg",AccessPath("/spaces/sp_a/files/$it.jpg"),FsNodeKind.FILE,mimeType="image/jpeg") }
  var pages=0
  val local=LocalContentSearch(object:LocalSearchSource {
   override suspend fun files(page:Int,size:Int):List<FsNode>{pages++;return nodes.drop((page-1)*size).take(size)}
   override suspend fun albums(visit:suspend(ClientAlbum)->Unit){visit(ClientAlbum("album","Saved Album",3))}
  }){}
  val result=local.query("saved",ClientSearchScope.MEDIA,2,30)
  assertEquals((30 until 60).map {"id-$it"},result.items.map {it.file!!.id});assertTrue(result.hasMore);assertEquals(3,pages)
  assertEquals("album",local.query("album",ClientSearchScope.ALBUMS,1,4).items.single().album!!.id)
  assertFailsWith<ClientException>{local.query("word",ClientSearchScope.DOCUMENTS,1,30)}
 }
}
