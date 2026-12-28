package com.hea.cli.mobile.miniapp

import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.util.AtomicFile
import com.hea.cli.mobile.storage.openAtomicReadOrNull
import com.hea.cli.mobile.storage.storageKey
import kotlinx.serialization.json.*
import java.io.File

/** Shared across account engines. Paths never come from URI-to-path guesses. */
internal class AndroidSyncLocations(private val context:Context, private val owner:String) {
    private val registry=AtomicFile(File(context.noBackupFilesDir,"sync-locations.json"))
    fun permitted()=if(Build.VERSION.SDK_INT>=30)Environment.isExternalStorageManager() else
        androidx.core.content.ContextCompat.checkSelfPermission(context,android.Manifest.permission.WRITE_EXTERNAL_STORAGE)==android.content.pm.PackageManager.PERMISSION_GRANTED
    private fun roots():List<File> = if(Build.VERSION.SDK_INT>=30)
        context.getSystemService(StorageManager::class.java).storageVolumes.mapNotNull{it.directory}.filter{it.isDirectory}.map{it.canonicalFile}.distinct()
        else listOf(Environment.getExternalStorageDirectory().canonicalFile)
    private fun rows(): JsonObject = openAtomicReadOrNull(registry.baseFile)?.bufferedReader()?.use {
        Json.parseToJsonElement(it.readText()).jsonObject
    } ?: buildJsonObject {}
    private fun write(value:JsonObject){val out=registry.startWrite();try{out.write(value.toString().toByteArray());registry.finishWrite(out)}catch(e:Exception){registry.failWrite(out);throw e}}
    internal fun key(folder:String) = syncLocationKey(owner, folder)
    private fun ownerKey(all: JsonObject, folder: String): String? {
        val id = key(folder)
        return all.keys.singleOrNull { it == id || id in (all.getValue(it).jsonObject["members"] as? JsonObject).orEmpty() }
    }
    fun binding(folder:String):JsonObject?=synchronized(lock){
        val all = rows()
        ownerKey(all,folder)?.let { all.getValue(it).jsonObject }
    }
    fun groups():List<JsonObject> = synchronized(lock) {
        rows().values.map { it.jsonObject }.filter { it["members"] is JsonObject }
    }
    fun isGuest(folder:String):Boolean = synchronized(lock) {
        ownerKey(rows(),folder)?.let { it != key(folder) } == true
    }
    fun verifiedRoot(folder:String, path:String, binding:File):JsonObject = synchronized(lock) {
        val directory = validate(path)
        val marker = previousMarker(directory) ?: error("sync_root_changed")
        val id = identity(directory)
        val all = rows()
        val k = requireNotNull(ownerKey(all,folder))
        val row = all.getValue(k).jsonObject
        check(all.filterValues { overlap(directory,id,it.jsonObject)!=null }.keys == setOf(k) &&
            overlap(directory,id,row)==Overlap.SAME_PATH && binding.canonicalFile==binding.absoluteFile)
        val proof = Json.parseToJsonElement(AtomicFile(binding).openRead().bufferedReader().use { it.readText() }).jsonObject
        verifyProof(folder, directory, id, marker, k, row, proof)
        JsonObject(row + ("marker" to JsonPrimitive(marker)) + ("identity" to JsonPrimitive(id)))
    }
    private fun verifyProof(folder:String, directory:File, id:String, marker:String,
                            anchor:String, row:JsonObject, proof:JsonObject) {
        if (row["members"] != null) check(row["marker"] == JsonPrimitive(marker) &&
            row["folderId"] == JsonPrimitive(folder) && row["anchor"] == JsonPrimitive(anchor) &&
            (key(folder) in row.getValue("members").jsonObject ||
                (row["retained"] == JsonPrimitive(true) && key(folder) == anchor))) { "sync_root_changed" }
        check(proof["initialized"]==JsonPrimitive(true) && proof["marker"]==JsonPrimitive(marker))
        for (value in listOf(row,proof))
            check(AndroidSyncIdentity.verified(context,directory,value.getValue("identity").jsonPrimitive.content,marker)==id)
    }
    /** One atomic registry row. The source remains the only engine/index owner. */
    fun share(folder:String, binding:File, expected:JsonObject, memberKey:String, members:JsonObject, certificate:String) = synchronized(lock) {
        val all=rows()
        val anchor=requireNotNull(ownerKey(all,folder))
        check(memberKey !in all && all.values.none { memberKey in (it.jsonObject["members"] as? JsonObject).orEmpty() })
        check(verifiedRoot(folder,expected.getValue("path").jsonPrimitive.content,binding)==expected)
        check((anchor in members || expected["retained"] == JsonPrimitive(true)) && memberKey in members)
        val row=JsonObject(expected+buildJsonObject {
            put("anchor",anchor);put("folderId",folder);put("members",members);put("certificate",certificate)
        })
        write(JsonObject(all+(anchor to row)))
    }
    private fun identity(file:File):String = AndroidSyncIdentity.read(context,file).first
    private fun inside(file:File,root:File)=file==root||file.toPath().startsWith(root.toPath())
    private enum class Overlap { SAME_PATH, NESTED, ALIAS }
    private fun overlap(file:File,id:String,row:JsonObject):Overlap? {
        val other=File(row.getValue("path").jsonPrimitive.content)
        return when {
            file==other -> Overlap.SAME_PATH
            inside(file,other)||inside(other,file) -> Overlap.NESTED
            // An inode can be recycled. A moved root can still carry its marker
            // even when the original path no longer resolves.
            row.getValue("identity").jsonPrimitive.content==id &&
                (java.nio.file.Files.exists(File(file,".stfolder").toPath(),java.nio.file.LinkOption.NOFOLLOW_LINKS) ||
                    (other.isDirectory && runCatching { identity(other) }.getOrNull()==id)) -> Overlap.ALIAS
            else -> null
        }
    }
    private fun validate(path:String,allowVolume:Boolean=false):File {
        check(permitted()){"sync_storage_permission_required"}
        val raw=File(path);val file=raw.canonicalFile
        require(raw.isAbsolute&&raw.absoluteFile==file){"sync_invalid_location"}
        val volume=roots().firstOrNull{inside(file,it)}?:error("sync_root_missing")
        require(allowVolume||file!=volume){"sync_select_subdirectory"}
        require(!inside(file,File(volume,"Android"))&&!file.relativeTo(volume).invariantSeparatorsPath.split('/').any{it.startsWith('.')}){"sync_invalid_location"}
        check(file.isDirectory&&file.canRead()&&file.canWrite()){"sync_storage_unavailable"}
        return file
    }
    fun verify(folder:String, marker:String?=null):File=synchronized(lock){
        val b=binding(folder)?:error("sync_location_required");val file=validate(b.getValue("path").jsonPrimitive.content)
        val expected=b.getValue("identity").jsonPrimitive.content
        val current=AndroidSyncIdentity.verified(context,file,expected,marker)
        if(current!=expected){
            val all=rows()
            write(JsonObject(all+(requireNotNull(ownerKey(all,folder)) to JsonObject(b+("identity" to JsonPrimitive(current))))))
        }
        file
    }
    // Older releases wrote one UUID, without an account or NAS folder identifier.
    fun previousMarker(directory:File):String? {
        val parent=File(directory,".stfolder")
        val marker=File(parent,"flashnas-root")
        if(parent.canonicalFile!=parent || marker.canonicalFile!=marker || !marker.isFile || marker.length()!=36L) return null
        if(android.system.Os.lstat(marker.path).st_nlink!=1L)return null
        if(parent.list()?.singleOrNull()!=marker.name)return null
        return marker.inputStream().use { stream ->
            val bytes=ByteArray(36)
            java.io.DataInputStream(stream).readFully(bytes)
            String(bytes, Charsets.US_ASCII).takeIf { stream.read()==-1 && uuid.matches(it) }
        }
    }
    fun finishAdoption(folder:String)=synchronized(lock){
        val all=rows()
        val k=key(folder)
        val row=all[k] as? JsonObject ?: return@synchronized
        if("adoptMarker" in row)write(JsonObject(all+(k to JsonObject(row-"adoptMarker"))))
    }
    // Browsing never calls verify() (which can upgrade a stored identity). Only
    // the active account supplies candidate private bindings, never another NAS.
    private fun review(directory:File,trace:SyncSelectionTrace?,onCandidate:(String)->Unit,bindings:()->Map<String,File>):JsonObject=synchronized(lock){
        val id=identity(directory)
        val all=rows()
        val matches=all.mapNotNull { (key,row) ->
            overlap(directory,id,row.jsonObject)?.let { Triple(key,row.jsonObject,it) }
        }
        if(matches.any { it.third==Overlap.NESTED })return@synchronized buildJsonObject {put("rootConflict","occupied")}
        val marker=previousMarker(directory)
        if(matches.isNotEmpty()){
            val match=matches.singleOrNull()
            if (match == null || marker == null || match.third != Overlap.SAME_PATH) {
                trace?.record(if (marker == null) "marker_unverified" else "ambiguous_binding", true)
                return@synchronized buildJsonObject { put("rootConflict", "mismatch") }
            }
            val candidates = bindings().entries.filter {
                key(it.key) == match.first || key(it.key) in (match.second["members"] as? JsonObject).orEmpty()
            }
            if (candidates.isEmpty()) {
                trace?.record("no_local_binding")
                return@synchronized buildJsonObject { put("rootConflict","blocked") }
            }
            val folder=runCatching {
                val (matchKey,row)=match
                val (folderId,binding)=candidates.single()
                check(row["folderId"] == null || row["folderId"] == JsonPrimitive(folderId))
                check(ownerKey(all,folderId)==matchKey && binding.canonicalFile==binding.absoluteFile&&binding.isFile)
                val local=Json.parseToJsonElement(binding.readText()).jsonObject
                verifyProof(folderId,directory,id,marker,matchKey,row,local)
                folderId
            }.getOrNull()
            return@synchronized buildJsonObject {
                if (folder == null) {
                    trace?.record("proof_unverified",true)
                    put("rootConflict","mismatch")
                } else put("registeredFolderId",folder)
            }
        }
        buildJsonObject {
            if(marker!=null)put("previousMarker",marker)
            else if(java.nio.file.Files.exists(File(directory,".stfolder").toPath(),java.nio.file.LinkOption.NOFOLLOW_LINKS))
                put("rootConflict","mismatch")
        }.also { if ("rootConflict" !in it) onCandidate(id) }
    }
    fun browse(path:String,page:Int,trace:SyncSelectionTrace?=null,forCreation:Boolean=false,onCandidate:(String)->Unit={},bindings:()->Map<String,File> = {emptyMap()}):JsonObject {
        require(page in 1..100000){"invalid_request"};check(permitted()){"sync_storage_permission_required"}
        val directory=path.takeIf{it.isNotEmpty()}?.let{validate(it,true)}
        val all=(directory?.listFiles()?.toList()?:if(directory==null)roots()else error("sync_storage_unavailable"))
            .filter{it.isDirectory&&runCatching{validate(it.absolutePath,true)}.isSuccess}.sortedBy{it.name.lowercase()}
        val entries=all.drop((page-1)*100).take(100)
        val volume=directory?.let{d->roots().first{inside(d,it)}}
        return buildJsonObject {
            put("path",directory?.path?:"");put("parent",if(directory==null||directory==volume)"" else directory.parent!!)
            if(!forCreation && directory!=null && directory!=volume) {
                val result=runCatching { review(directory, trace, onCandidate, bindings) }.getOrElse {
                    trace?.record("registry_unreadable",true)
                    buildJsonObject { put("rootConflict","mismatch") }
                }
                result.forEach{(key,value)->put(key,value)}
                put("canSelect","rootConflict" !in result)
            } else put("canSelect",false)
            put("hasMore",page*100<all.size)
            put("directories",buildJsonArray{entries.forEach{f->add(buildJsonObject{put("name",if(directory==null)f.path else f.name);put("path",f.path)})}})
        }
    }
    // Authorize only a single child. Ancestors of an existing sync root may
    // contain its siblings, but the registered tree itself is off limits.
    fun creationParent(path: String): String = synchronized(lock) {
        val parent = validate(path, true)
        val id = identity(parent)
        val volume = roots().first { inside(parent, it) }
        check(rows().values.none { value ->
            val row = value.jsonObject
            inside(parent, File(row.getValue("path").jsonPrimitive.content)) ||
                overlap(parent, id, row) == Overlap.ALIAS
        }) { "sync_location_overlap" }
        var directory = parent
        while (directory != volume) {
            check(!java.nio.file.Files.exists(File(directory, ".stfolder").toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                "sync_foreign_root"
            }
            directory = directory.parentFile ?: error("sync_invalid_location")
        }
        id
    }

    fun create(folder: String, parent: String, expected: String, name: String): Pair<String, String> = synchronized(lock) {
        requireSyncDirectoryName(name)
        check(binding(folder) == null) { "sync_location_already_bound" }
        check(creationParent(parent) == expected) { "sync_root_changed" }
        val file = File(parent, name)
        fun exists() = java.nio.file.Files.exists(file.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)
        check(!exists()) { "sync_file_exists" }
        check(rows().values.none { overlap(file, "", it.jsonObject) != null }) { "sync_location_overlap" }
        check(file.canonicalFile == file.absoluteFile && file.parent == parent) { "sync_invalid_location" }
        check(file.mkdir()) { if (exists()) "sync_file_exists" else "sync_storage_unavailable" }
        check(creationParent(parent) == expected) { "sync_root_changed" }
        val child = validate(file.path)
        check(child.list()?.isEmpty() == true) { "sync_root_changed" }
        child.path to identity(child)
    }

    fun bind(folder:String,path:String,acceptExisting:Boolean,previousMarker:String?=null,expectedIdentity:String=identity(validate(path))):JsonObject=synchronized(lock){
        val file=validate(path);val id=identity(file);val all=rows();val k=key(folder);val previous=binding(folder)
        check(id == expectedIdentity) { "sync_root_changed" }
        if(previous!=null){check(previous.getValue("path").jsonPrimitive.content==file.path&&previous.getValue("identity").jsonPrimitive.content==id){"sync_location_already_bound"};return@synchronized previous}
        for(row in all.values)when(overlap(file,id,row.jsonObject)){
            Overlap.NESTED -> error("sync_location_overlap")
            Overlap.SAME_PATH,Overlap.ALIAS -> error("sync_foreign_root")
            null -> Unit
        }
        val markerDir=File(file,".stfolder")
        if(previousMarker!=null){
            check(this.previousMarker(file)==previousMarker){"sync_foreign_root"}
        }else check(!java.nio.file.Files.exists(markerDir.toPath(),java.nio.file.LinkOption.NOFOLLOW_LINKS)){"sync_foreign_root"}
        check(previousMarker!=null||acceptExisting||file.list()?.isEmpty()==true){"sync_existing_files_confirmation_required"}
        // Confirm direct native write access before pairing; delete only our own temporary probe.
        val probe=File.createTempFile(".flashnas-access-",".tmp",file)
        try{probe.outputStream().use{it.write(byteArrayOf(1))}}finally{check(probe.delete()){"sync_storage_unavailable"}}
        // Keep the id in the same atomic write. A crash before state.json must still
        // allow the owning account (and only that account) to release its local claim.
        check(identity(validate(path)) == expectedIdentity) { "sync_root_changed" }
        val result=buildJsonObject{put("path",file.path);put("identity",id);put("folderId",folder);previousMarker?.let{put("adoptMarker",it)}}
        write(JsonObject(all+(k to result)));result
    }

    /** Only the private registry changes. Never follow a stored path into the user's files. */
    fun releaseAccount(scope: com.hea.cli.common.scope.AccountScope, commit: Boolean,
                       expected: String? = null): String? = synchronized(lock) {
        val root = File(owner)
        val known = mutableSetOf<String>()
        for (name in listOf("folders", "shared-folders")) {
            val directory = File(root, name)
            if (directory.exists()) known += requireNotNull(directory.list()).toList()
        }
        for (name in listOf("legacy-folder.json", "state.json")) {
            val record = openAtomicReadOrNull(File(root, name))?.bufferedReader()?.use {
                Json.parseToJsonElement(it.readText()).jsonObject
            } ?: continue
            val folder = if (name == "state.json") record["enrollment"] as? JsonObject else record
            folder?.get("folderId")?.jsonPrimitive?.content?.let { known += it }
        }
        val all = rows()
        val transfer = AndroidRetainedSync(context.noBackupFilesDir, root, scope) { syncMobileId(context, it) }
        val revised = checkNotNull(releaseLocalBindings(all, scope, known, transfer::retain, ::key))
        val changed = (all.keys + revised.keys).filter { all[it] != revised[it] }.sorted()
        val fingerprint = if (changed.isEmpty()) null else storageKey(buildJsonArray {
            for (id in changed) {
                add(id)
                add(all[id] ?: JsonNull)
                add(revised[id] ?: JsonNull)
            }
        }.toString())
        if (commit) {
            check(fingerprint == expected) { "sync_root_changed" }
            if (revised != all) transfer.publish(all, revised, canRollBack = { rows() == all }) { updated ->
                write(updated)
                check(rows() == updated) { "sync_storage_unavailable" }
            }
        }
        fingerprint
    }
    companion object {private val lock=Any(); internal val uuid=Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")}
}
