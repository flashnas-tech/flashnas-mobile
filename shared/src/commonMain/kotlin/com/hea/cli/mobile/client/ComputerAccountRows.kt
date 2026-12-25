package com.hea.cli.mobile.client

import com.hea.cli.common.scope.AccountRecord
import com.hea.cli.common.scope.AccountScope

/** Compact navigation rows: identity stays account-scoped even when only the computer name is shown. */
data class ComputerAccountRow(
    val account: AccountRecord,
    val name: String,
    val subtitle: String?,
    val selected: Boolean,
    val serviceName: String? = null,
    val deviceName: String? = null,
    val accountNumber: String? = null,
)

/** The same account can surface in more than one snapshot. Names and nicknames
 * never establish identity. Decide ambiguity before applying a search. */
fun AccountRecord.disambiguatingNumber(records: List<AccountRecord>): String? =
    scope.userId.takeIf {
        records.any { other -> other.scope.server == scope.server && other.scope != scope &&
            other.user.userName == user.userName }
    }

fun computerAccountRows(
    computers: List<KnownComputer>,
    presentations: Map<AccountScope, ClientAccountPresentation>,
    current: AccountScope?,
    currentNickname: String?,
    query: String,
): List<ComputerAccountRow> {
    val needle = query.trim()
    return computers.groupBy { it.server.identity }.values.flatMap { entries ->
        val computer = entries.first()
        val accounts = entries.flatMap { it.accounts }.filter { it.scope.server == computer.server.identity }
            .distinctBy { it.scope }
        val serviceName = computer.server.accessName?.trim()?.takeIf { it.isNotEmpty() }
        val deviceName = computer.server.displayName?.trim()?.takeIf { it.isNotEmpty() }
        val name = if (serviceName != null && deviceName != null && serviceName != deviceName)
            "$serviceName（$deviceName）" else serviceName ?: deviceName ?: computer.server.identity.deviceId
        val labels = accounts.map { account ->
            val nickname = (if (account.scope == current) currentNickname else null)
                ?: presentations[account.scope]?.nickname
            val display = nickname?.trim()?.takeIf { it.isNotEmpty() && it != account.user.userName }
            account to listOfNotNull(display, account.user.userName).joinToString(" · ")
        }
        labels.mapNotNull { (account, label) ->
            val number = account.disambiguatingNumber(accounts)
            if (needle.isNotEmpty() && !name.contains(needle, ignoreCase = true) &&
                !label.contains(needle, ignoreCase = true) && (number == null || !"#$number".contains(needle))) {
                null
            } else {
                ComputerAccountRow(account, name, label.takeIf { accounts.size > 1 },
                    account.scope == current, serviceName, deviceName, number)
            }
        }
    }
}
