package com.hea.cli.common.logging

/** Low-frequency lifecycle evidence; never include per-file/request/bridge traffic here. */
fun isLifecycleDiagnostic(event: String): Boolean =
    event == "window.layout" || event.startsWith("restore.") || event.startsWith("directory.") || event.startsWith("legal.") ||
        event.startsWith("miniapp.directory.") || event.startsWith("miniapp.resources_") ||
        event.startsWith("miniapp.backend_check_") || event == "miniapp.open_failed" ||
        event == "miniapp.channel_selected" || event.startsWith("updates.channel_")
