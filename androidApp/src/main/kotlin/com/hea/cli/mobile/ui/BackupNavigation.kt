package com.hea.cli.mobile.ui

internal enum class BackupNavigation { WAIT_FOR_OWNER, KEEP, NORMAL }

// Saved navigation events contain device, user, authentication and login counters.
// The counters may restart after process death. They are not the account identity.
internal fun backupNavigation(previous: List<String>?, current: List<String>, restoring: Boolean,
                              explicitNavigation: Boolean): BackupNavigation {
    if (explicitNavigation || previous == null || previous[0].isBlank() || previous[1].isBlank())
        return BackupNavigation.NORMAL
    if (restoring && current[0].isEmpty() && current[1].isEmpty() && current[2] == "0")
        return BackupNavigation.WAIT_FOR_OWNER
    return if (previous[0] == current[0] && previous[1] == current[1]) BackupNavigation.KEEP
    else BackupNavigation.NORMAL
}
