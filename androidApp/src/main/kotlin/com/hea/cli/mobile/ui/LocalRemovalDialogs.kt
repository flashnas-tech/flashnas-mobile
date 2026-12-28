package com.hea.cli.mobile.ui

import androidx.compose.foundation.layout.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.hea.cli.common.scope.AccountRecord
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.common.scope.ServerRecord
import com.hea.cli.mobile.client.LocalRemovalIssue
import com.hea.cli.mobile.client.LocalRemovalPlan
import com.hea.cli.mobile.client.RemovalCounts
import com.hea.cli.mobile.testhost.R
import com.hea.cli.mobile.ui.localization.stringResource

// Keep the captured grant in memory only. Reopening after process death must ask again.
internal data class RemovalPrompt(
    val device: ServerIdentity,
    val account: AccountScope?,
    val plan: LocalRemovalPlan? = null,
    val applying: Boolean = false,
    val issue: LocalRemovalIssue? = null,
    val reviewing: Boolean = false,
    val saving: Boolean = false,
    val saveFailed: Boolean = false,
)

@Composable
private fun RemovalIdentity(server: ServerRecord) {
    AccountProperty(stringResource(R.string.mobile_service_name),
        server.accessName?.takeIf(String::isNotBlank) ?: stringResource(R.string.mobile_service_name_unset))
    AccountProperty(stringResource(R.string.mobile_host_name), server.displayName?.takeIf(String::isNotBlank) ?: "—")
    AccountProperty(stringResource(R.string.mobile_device_id), server.identity.deviceId)
}

@Composable
internal fun AccountIdentityProperty(account: AccountRecord, state: AppModel.State) {
    val name = account.user.userName
    val number = state.accountNumber(account)
    val current = account.scope == state.effectiveScope
    val distinguish = current && state.knownComputers.any { computer ->
        computer.server.identity == account.scope.server &&
            computer.accounts.any { it.scope.server == account.scope.server && it.scope != account.scope }
    }
    val display = number?.let { stringResource(R.string.mobile_account_with_number, name, it) } ?: name
    val spoken = number?.let { stringResource(R.string.mobile_numbered_account, it, name) } ?: name
    val description = if (current) spoken + ", " + stringResource(R.string.mobile_current_label) else spoken
    AccountPropertyRow(stringResource(R.string.mobile_username)) { modifier ->
        Row(modifier.clearAndSetSemantics { contentDescription = description },
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically) {
            if (distinguish) Icon(ImageVector.vectorResource(R.drawable.material_symbol_check), null,
                Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
            Text(display, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.End)
        }
    }
}

@Composable
internal fun RemovalActions(
    model: AppModel, device: ServerIdentity, account: AccountScope?, enabled: Boolean, close: () -> Unit,
) {
    if (account != null) TextButton(
        onClick = { close(); model.prepareRemoval(device, account) },
        enabled = enabled, modifier = Modifier.fillMaxWidth(),
    ) { Text(stringResource(R.string.mobile_remove_local_account), color = MaterialTheme.colorScheme.error) }
    TextButton(
        onClick = { close(); model.prepareRemoval(device, null) },
        enabled = enabled, modifier = Modifier.fillMaxWidth(),
    ) { Text(stringResource(R.string.mobile_forget_device), color = MaterialTheme.colorScheme.error) }
}

@Composable
internal fun SavedDeviceDetails(
    model: AppModel, server: ServerRecord, account: AccountRecord?, state: AppModel.State, close: () -> Unit,
) {
    PaneDialog(close) {
        Text(stringResource(R.string.mobile_computer_info), style = MaterialTheme.typography.titleLarge)
        RemovalIdentity(server)
        if (account != null) AccountIdentityProperty(account, state)
        RemovalActions(model, server.identity, account?.scope, !state.busy, close)
        TextButton(onClick = close) { Text(stringResource(R.string.mobile_close)) }
    }
}

@Composable
private fun RemovalIssueMessage(issue: LocalRemovalIssue) {
    Text(stringResource(when (issue) {
        LocalRemovalIssue.UNCOMMITTED_FILES -> R.string.mobile_removal_changed
        LocalRemovalIssue.SHARED_OWNER -> R.string.mobile_removal_unreadable
        LocalRemovalIssue.SYNC_DISCONNECT -> R.string.mobile_removal_sync_retry
        LocalRemovalIssue.CHANGED -> R.string.mobile_removal_changed
        LocalRemovalIssue.INCOMPLETE -> R.string.mobile_removal_incomplete
        LocalRemovalIssue.READ_FAILED -> R.string.mobile_removal_unreadable
        LocalRemovalIssue.SOURCE_UNAVAILABLE -> R.string.mobile_removal_source
    }))
}

@Composable
private fun PendingCounts(counts: RemovalCounts) {
    if (counts.pendingTasks > 0) Text(stringResource(R.string.mobile_removal_tasks,
        counts.uploads, counts.backups, counts.albums))
    if (counts.remainingFiles > 0) Text(stringResource(R.string.mobile_removal_files,
        counts.staged, counts.sync, counts.offline))
    if (counts.saved > 0) Text(stringResource(R.string.mobile_removal_saved, counts.saved))
    counts.issue?.let { RemovalIssueMessage(it) }
}

@Composable
private fun RemovalOptions(
    model: AppModel, state: AppModel.State, request: RemovalPrompt, account: AccountRecord,
    counts: RemovalCounts, showTasks: () -> Unit, signIn: () -> Unit,
) {
    if (counts.remainingFiles == 0 && counts.pendingTasks == 0) return
    if (account.scope != state.effectiveScope) {
        TextButton(onClick = { model.selectRemovalAccount(request, account, signIn) }, enabled = !state.busy) {
            Text(stringResource(R.string.mobile_removal_open_account))
        }
        return
    }
    if (counts.remainingFiles > 0) Button(onClick = { model.saveRemoval(request, account) }, enabled = !state.busy) {
        Text(stringResource(R.string.mobile_removal_save))
    }
    if (counts.issue == LocalRemovalIssue.SOURCE_UNAVAILABLE)
        TextButton(onClick = model::openPermissionSettings, enabled = !state.busy) {
            Text(stringResource(R.string.mobile_system_manage))
        }
    if (counts.pendingTasks > 0) TextButton(onClick = { model.retryRemovalTasks(request, account, showTasks) },
        enabled = !state.busy) {
        Text(stringResource(R.string.mobile_removal_retry_tasks))
    }
}

@Composable
internal fun LocalRemovalDialog(model: AppModel, state: AppModel.State, showTasks: () -> Unit, signIn: () -> Unit) {
    val request = model.removal ?: return
    val title = if (request.account == null) R.string.mobile_forget_device else R.string.mobile_remove_local_account
    val plan = request.plan
    val working = request.applying || request.saving
    val unreadable = plan?.counts?.any { it.issue == LocalRemovalIssue.READ_FAILED } == true
    PaneDialog(model::dismissRemoval) {
        Text(stringResource(title), style = MaterialTheme.typography.titleLarge)
        when {
            request.issue != null -> {
                RemovalIssueMessage(request.issue)
                if (request.issue == LocalRemovalIssue.SYNC_DISCONNECT && plan != null) {
                    for (account in plan.accounts.filter { plan.disconnectsSync(it.scope) }) {
                        AccountIdentityLabel(account.user.userName, plan.accountNumber(account), account.scope == state.effectiveScope)
                        TextButton(onClick = { model.selectRemovalAccount(request, account, signIn) }, enabled = !state.busy) {
                            Text(stringResource(R.string.mobile_removal_open_account))
                        }
                    }
                }
            }
            plan == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            else -> {
                RemovalIdentity(plan.server)
                Text(stringResource(if (plan.wholeDevice) R.string.mobile_forget_device_note
                    else R.string.mobile_remove_local_account_note))
                if (request.saveFailed) Text(stringResource(R.string.mobile_removal_save_failed))
                for ((account, counts) in plan.accounts.zip(plan.counts)) {
                    HorizontalDivider()
                    AccountIdentityLabel(account.user.userName, plan.accountNumber(account), account.scope == state.effectiveScope)
                    PendingCounts(counts)
                    if (plan.disconnectsSync(account.scope)) Text(stringResource(R.string.mobile_removal_shared))
                    if (request.reviewing && !working && !unreadable)
                        RemovalOptions(model, state, request, account, counts, showTasks, signIn)
                }
                val requiresReview = plan.needsTaskConsent || plan.counts.any { it.remainingFiles > 0 }
                when {
                    working -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    unreadable -> Unit
                    requiresReview && !request.reviewing -> Button(onClick = { model.reviewRemoval(request) },
                        enabled = !state.busy) { Text(stringResource(R.string.mobile_removal_review)) }
                    plan.canRemove && !request.saveFailed -> {
                        if (plan.needsTaskConsent) Text(stringResource(R.string.mobile_removal_stop_note))
                        val action = when {
                            !plan.needsTaskConsent -> title
                            plan.wholeDevice -> R.string.mobile_removal_stop_device
                            else -> R.string.mobile_removal_stop_account
                        }
                        Button(onClick = { model.confirmRemoval(request, stopPending = plan.needsTaskConsent) },
                            enabled = !state.busy, colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError)) {
                            Text(stringResource(action))
                        }
                    }
                }
            }
        }
        if (!working && (request.issue != null || request.saveFailed ||
                plan != null && (!plan.canRemove || request.reviewing))) {
            TextButton(onClick = { model.prepareRemoval(request.device, request.account, reviewing = true) },
                enabled = !state.busy) {
                Text(stringResource(if (request.issue == LocalRemovalIssue.SYNC_DISCONNECT)
                    R.string.mobile_retry else R.string.mobile_removal_check_again))
            }
        }
        if (!request.applying) TextButton(onClick = model::dismissRemoval) { Text(stringResource(R.string.mobile_cancel)) }
    }
}
