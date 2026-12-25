package com.hea.cli.mobile.backup

import com.hea.cli.common.logging.Logger
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.mobile.task.TaskCenter
import com.hea.cli.protocol.common.Outcome

typealias AndroidBackupSummary = BackupRunSummary
fun AndroidBackupCoordinator(scope:AccountScope, policies:BackupPolicyStore, source:BackupSourceReader,
    planner:BackupPlanner, tasks:TaskCenter, catalog:BackupCatalog, logger:Logger, checkOpen:()->Unit,
    allowed:suspend (BackupPolicy)->Boolean, verifyLocation:suspend (BackupPolicy)->Outcome<Unit>) =
    DefaultBackupCoordinator(scope,policies,source,planner,tasks,catalog,logger,checkOpen,allowed,verifyLocation,System::currentTimeMillis)
