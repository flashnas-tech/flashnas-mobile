package com.hea.cli.mobile.miniapp

enum class MiniPrimaryAction { INSTALL, UPDATE, OPEN }
data class MiniLocalVersion(val version: String, val label: String?, val bundled: Boolean)
fun canRepairMiniApp(id: String, local: MiniLocalVersion?, entry: MiniCatalogEntry?): Boolean =
    id in MINI_APP_IDS && entry?.id == id && entry.hostSupported &&
        (local == null || compareMiniVersions(entry.version, local.version) >= 0)

fun miniPrimaryAction(local: MiniLocalVersion?, available: String): MiniPrimaryAction = when {
    local == null || local.bundled -> MiniPrimaryAction.INSTALL
    compareMiniVersions(available, local.version) > 0 -> MiniPrimaryAction.UPDATE
    else -> MiniPrimaryAction.OPEN
}
