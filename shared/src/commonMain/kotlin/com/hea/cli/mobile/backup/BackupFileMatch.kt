package com.hea.cli.mobile.backup

import com.hea.cli.fs.FsNode
import com.hea.cli.protocol.common.*

/** File identity comes before size; changed local revision does not invalidate remote facts. */
fun matchBackupFile(files: Collection<FsNode>, mappedId: String?, expectedPath: String): Outcome<FsNode?> {
    mappedId?.let { id -> files.firstOrNull { it.id == id }?.let { return Outcome.Success(it) } }
    val candidates = files.filter { it.path.value == expectedPath }
    return if (candidates.size > 1) Outcome.Failure(ProtocolFailure.Conflict) else Outcome.Success(candidates.singleOrNull())
}
