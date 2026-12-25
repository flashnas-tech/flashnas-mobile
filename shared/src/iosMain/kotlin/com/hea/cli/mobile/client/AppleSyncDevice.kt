package com.hea.cli.mobile.client

import com.hea.cli.mobile.miniapp.SyncDevice
import kotlinx.serialization.json.JsonObject

/** A page keeps its account guard but obtains the new foreground owner after suspension. */
internal class AppleSyncDevice(private val owner: () -> SyncDevice, private val id: String? = null) : SyncDevice {
    private fun current() = owner().let { target -> id?.let(target::folder) ?: target }
    override val nativeFolderPicker get() = true
    override val supportsSharedFolder get() = current().supportsSharedFolder
    override suspend fun configureShared(ticket: String, request: JsonObject) = current().configureShared(ticket, request)
    override suspend fun reviewPhone(path: String) = current().reviewPhone(path)
    override suspend fun joinShared() = current().joinShared()
    override suspend fun localFolders() = current().localFolders()
    override fun folder(folderId: String) = AppleSyncDevice(owner, folderId)
    override suspend fun status() = current().status()
    override suspend fun observeServer(status: JsonObject) = current().observeServer(status)
    override suspend fun observedStatus(server: JsonObject) = current().observedStatus(server)
    override suspend fun directories(path: String, page: Int, requestPermission: Boolean) = current().directories(path, page, requestPermission)
    override suspend fun creationParent(path: String, page: Int, requestPermission: Boolean) = current().creationParent(path, page, requestPermission)
    override suspend fun createDirectory(path: String, name: String) = current().createDirectory(path, name)
    override suspend fun setLocation(path: String, acceptExisting: Boolean, previousMarker:String?) = current().setLocation(path, acceptExisting, previousMarker)
    override suspend fun join() = current().join()
    override suspend fun pause(paused: Boolean) = current().pause(paused)
    override suspend fun scan() = current().scan()
    override suspend fun leave() = current().leave()
    override suspend fun files(path: String, page: Int) = current().files(path, page)
    override suspend fun importFile() = current().importFile()
    override suspend fun exportFile(path: String) = current().exportFile(path)
    override suspend fun removeFile(path: String) = current().removeFile(path)
}
