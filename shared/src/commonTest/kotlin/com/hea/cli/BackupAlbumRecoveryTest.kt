package com.hea.cli

import com.hea.cli.mobile.backup.BackupProfile
import com.hea.cli.mobile.client.*
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class BackupAlbumRecoveryTest {
    private val root = "/spaces/sp_user/files/Mobile/Pictures/WeChat"
    private val local = SourceAlbum.android("photo-v1-new", "external_primary", "42", "WeChat", "Pictures/WeChat/").json()
    private val old = JsonObject(local + ("deviceId" to JsonPrimitive("legacy-installation")))
    private val original = "$root/old.jpg"
    private val hash = "f".repeat(64)
    private fun album(id: String, source: JsonObject?, directory: String = root, created: Long = 1) =
        fields("albumId" to id, "source" to source, "name" to "Renamed on NAS",
            "createdAt" to created, "uploadDirectory" to ServerContract.target(directory))
    private fun file(id: String, path: String, size: Long = 5) =
        fields("itemId" to id, "size" to size, "kind" to "file", "location" to ServerContract.target(path))

    private inner class Gallery(var albums: List<JsonObject>) {
        val calls = mutableListOf<String>()
        val photos = mutableMapOf<String, List<JsonObject>>()
        val contents = mutableMapOf<String, String>()
        var missingMember = false
        var broken = false
        var failRead = false
        var hashes = 0
        var lookups = 0
        var created = 0
        val api = ServerAccountApi { method, params, _ ->
            calls += method
            when (method) {
                "gallery.list", "gallery.media" -> {
                    if (failRead) throw ClientException("offline")
                    val list = method == "gallery.list"
                    val page = params.obj("pagination").number("page")!!.toInt()
                    val rows = if (list) albums else photos[params.text("albumId")].orEmpty().map { fields("file" to it) }
                    if (broken) fields("albums" to JsonArray(emptyList()))
                    else fields((if (list) "albums" else "items") to JsonArray(rows.drop(page - 1).take(1)),
                        "pagination" to fields("page" to page, "hasMore" to (rows.size > page)))
                }
                "storage.recoverBackup" -> {
                    lookups++
                    val path = ServerContract.path(params.obj("target"))
                    val found = photos[params.text("albumId")].orEmpty().find {
                        ServerContract.path(it.obj("location")) == path && it.number("size") == params.number("totalBytes") &&
                            params.text("sha256") == contents[path]
                    }
                    fields("upload" to found?.let { fields("state" to "completed",
                        "result" to fields("uploadId" to "upload", "file" to it,
                        "album" to fields("albumId" to "previous", "state" to "added"))) })
                }
                "gallery.verifyBackup" -> {
                    val item = params.rows("items").single()
                    val file = photos[item.text("albumId")].orEmpty().single { it.text("itemId") == item.text("mappedItemId") }
                    fields("items" to JsonArray(listOf(fields("file" to file, "member" to !missingMember))))
                }
                "gallery.syncSource" -> { created++; fields("albumId" to "fresh") }
                else -> error("Unexpected write: $method")
            }
        }
        var roots = mapOf("/spaces/sp_user/files" to setOf("default"))
        var siblings = listOf<Pair<Long, String>>()
        var siblingReads = 0
        val resolver = BackupAlbumRecovery(api) { roots }
        suspend fun resolve(source: JsonObject = local, destination: String = root, size: Long = 5,
            profile: BackupProfile? = null, recovering: Boolean = true) =
            resolver.resolve(source, destination, profile, "new.jpg", size, recovering, { matches ->
                for ((bytes, value) in siblings) if (matches(bytes) { siblingReads++; value }) break
            }) { hashes++; hash }
    }

    @Test fun reinstallFindsOriginalEvenAfterRenameAndExistingSplit() = runTest {
        val g = Gallery(listOf(album("second", old, created = 10), album("first", old)))
        g.photos["first"] = listOf(file("item", original))
        g.contents[original] = hash
        val result = g.resolve()
        assertEquals("first", result.albumId)
        assertEquals("item", result.existing?.itemId)
        assertEquals(original, result.existing?.path)
        val next = g.resolve(size = 8, recovering = false)
        assertEquals("first", next.albumId)
        assertNull(next.existing)
        assertEquals(1, g.hashes)
        assertEquals(0, g.created)
        assertEquals(1, g.calls.count { it == "gallery.media" })
    }

    @Test fun otherPhoneFindsSameBytesOnLaterPageWithChangedDirectoryAndName() = runTest {
        val g = Gallery(listOf(album("manual", null), album("original", old)))
        g.photos["original"] = listOf(file("wrong", "$root/other.jpg"), file("correct", original))
        g.contents[original] = hash
        val ios = SourceAlbum("photo-v1-other", "ios", "collection", "WeChat").json()
        val match = g.resolve(ios, "/spaces/sp_user/files/Other")
        assertEquals("original", match.albumId)
        assertEquals("correct", match.existing?.itemId)
        assertEquals(2, g.lookups)
        assertEquals(0, g.created)
        assertEquals("original", g.resolve(ios, "/spaces/sp_user/files/Other", 12).albumId)
        assertEquals(0, g.created)
    }

    @Test fun sameNameAndSizeAloneDoNotJoinDifferentSource() = runTest {
        val g = Gallery(listOf(album("other", old)))
        g.photos["other"] = listOf(file("different", original))
        g.contents[original] = "a".repeat(64)
        val distinct = SourceAlbum.android("photo-v1-a", "card", "99", "WeChat", "Card/WeChat/").json()
        val result = g.resolve(distinct, "/spaces/sp_user/files/Card/WeChat")
        assertEquals("fresh", result.albumId)
        assertNull(result.existing)
        assertEquals(listOf("gallery.list", "gallery.media", "storage.recoverBackup", "gallery.syncSource"), g.calls)
    }

    @Test fun newPhotoFirstFindsOriginalUsingAnotherLocalPhotoWithoutConsumingItsReceipt() = runTest {
        val g = Gallery(listOf(album("original", old)))
        g.photos["original"] = listOf(file("previous", original))
        g.contents[original] = hash
        g.siblings = listOf(8L to hash, 5L to "a".repeat(64), 5L to hash)
        val ios = SourceAlbum("photo-v1-other", "ios", "collection", "WeChat").json()
        val first = g.resolve(ios, "/spaces/sp_user/files/Other", 7)
        assertEquals("original", first.albumId)
        assertNull(first.existing)
        assertEquals(0, g.hashes)
        assertEquals(2, g.siblingReads)
        assertEquals("previous", g.resolve(ios, "/spaces/sp_user/files/Other").existing?.itemId)
        assertEquals(0, g.created)
    }

    @Test fun otherTagsCannotCaptureDefaultEvenWithIdenticalContentAndNestedRoots() = runTest {
        val g = Gallery(listOf(album("private", old, "$root/private"), album("original", old)))
        g.roots = g.roots + ("$root/private" to setOf("other"))
        g.photos["private"] = listOf(file("other", "$root/private/photo.jpg"))
        g.contents["$root/private/photo.jpg"] = hash
        g.photos["original"] = listOf(file("correct", original))
        g.contents[original] = hash
        val ios = SourceAlbum("photo-v1-other", "ios", "collection", "WeChat").json()
        val previous = g.resolve(ios, "/spaces/sp_user/files/Other")
        assertEquals("original", previous.albumId)
        assertEquals("correct", previous.existing?.itemId)
        assertEquals(1, g.lookups)
        assertEquals("private", g.resolve(ios, "$root/private", profile = BackupProfile("phone", "other")).albumId)
        g.roots = emptyMap()
        assertFailsWith<ClientException> { g.resolve() }
        assertEquals(0, g.created)
    }

    @Test fun cannotGuessOwnershipFromAmbiguousOrUnconfiguredDirectories() = runTest {
        val g = Gallery(listOf(album("orphan", old, "/spaces/sp_user/files/Missing")))
        g.roots = mapOf(root to setOf("default", "private"))
        assertFailsWith<ClientException> { g.resolve() }
        assertTrue(g.calls.isEmpty())
        g.roots = mapOf(root to setOf("default"))
        assertEquals("fresh", g.resolve().albumId)
        assertEquals(listOf("gallery.list", "gallery.syncSource"), g.calls)
    }

    @Test fun unavailableAndMalformedLookupsMustNotCreate() = runTest {
        val g = Gallery(listOf(album("first", old)))
        g.failRead = true
        assertFailsWith<ClientException> { g.resolve() }
        g.failRead = false
        g.broken = true
        assertFailsWith<ClientException> { g.resolve() }
        g.broken = false
        assertEquals("first", g.resolve().albumId)
        assertEquals(0, g.created)
    }

    @Test fun staleMembershipCannotPublishOrCreate() = runTest {
        val g = Gallery(listOf(album("first", old)))
        g.photos["first"] = listOf(file("item", original))
        g.contents[original] = hash
        g.missingMember = true
        assertEquals("backup_gallery_changed", assertFailsWith<ClientException> { g.resolve() }.code)
        assertEquals(0, g.created)
        g.missingMember = false
        assertEquals("item", g.resolve().existing?.itemId)
    }

    @Test fun ordinaryUploadUsesStableBindingAndKeepsCustomTagsSeparate() = runTest {
        val g = Gallery(listOf(album("existing", local)))
        val normal = g.resolve(recovering = false)
        assertEquals("existing", normal.albumId)
        assertEquals(listOf("gallery.list"), g.calls)
        val custom = "/spaces/sp_user/files/Custom"
        g.roots = g.roots + (custom to setOf("separate"))
        assertEquals("fresh", g.resolve(destination = custom, profile = BackupProfile("phone", "separate")).albumId)
        assertEquals(0, g.hashes)
    }

    @Test fun concurrentFirstUploadsUseOneBindingAndOtherAccountHasNoAccessToIt() = runTest {
        val a = Gallery(emptyList())
        val b = Gallery(listOf(album("other", local)))
        val results = List(12) { async { a.resolve() } }.awaitAll()
        assertTrue(results.all { it.albumId == "fresh" })
        assertEquals(1, a.created)
        assertEquals("other", b.resolve().albumId)
        assertEquals(0, b.created)
    }
}
