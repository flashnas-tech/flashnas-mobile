package com.hea.cli.mobile.backup

import com.hea.cli.mobile.task.BackupKind
import com.hea.cli.protocol.common.*

/** Selecting another profile stops future scans of the former profile, never retargets task rows. */
suspend fun selectPhotoBackupProfile(roots: BackupRoots, policies: BackupPolicyStore, tag: String,
    synchronize: suspend (List<BackupPolicy>) -> Outcome<Unit>): Outcome<BackupRootInitialization> {
    require(roots.scope == policies.scope)
    val normalized = normalizeBackupTag(tag)
    val current = when(val result = roots.profile()) { is Outcome.Failure -> return result; is Outcome.Success -> result.value }
    if(current.tag != normalized) {
        // Fail early on unreadable remote configuration before changing any scan policy.
        when(val available = roots.available()) { is Outcome.Failure -> return available; is Outcome.Success -> Unit }
        val all = when(val result = policies.list()) { is Outcome.Failure -> return result; is Outcome.Success -> result.value }
        val stopped = all.map { if(it.kind == BackupKind.PHOTO_BACKUP) it.copy(enabled = false) else it }
        for(policy in stopped.filterIndexed { index, policy -> policy != all[index] }) {
            when(val saved = policies.save(policy)) { is Outcome.Failure -> return saved; is Outcome.Success -> Unit }
        }
        when(val result = synchronize(stopped)) { is Outcome.Failure -> return result; is Outcome.Success -> Unit }
    }
    // If persistence fails, keep scanning disabled; retry cannot silently start another profile.
    return roots.select(normalized)
}
