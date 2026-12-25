package com.hea.cli.mobile.ui
import com.hea.cli.mobile.miniapp.*
/** Production business adapters are deliberately not enabled by the page-preview task. */
internal fun miniPageHost(app: InstalledMiniApp, files: AndroidMiniPackages): MiniHost = MiniHost { _, _ -> error("service_unavailable") }
