package com.hea.cli.mobile.client

/** Devices are a location chooser, not a file directory: no sorting/favorites/trash actions. */
class ClientStorageBrowser {
    var grid: Boolean = false
        private set
    fun toggleLayout() { grid = !grid }
    fun ordered(devices: List<ClientStorageDevice>): List<ClientStorageDevice> = devices
}
