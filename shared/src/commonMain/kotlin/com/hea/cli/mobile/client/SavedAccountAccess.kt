package com.hea.cli.mobile.client

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.session.SavedSession
import com.hea.cli.common.session.SessionStore
import com.hea.cli.protocol.common.Outcome

/** Both native shells must reauthenticate missing/expired grants, never infer login from history. */
suspend fun savedAccountAccess(store: SessionStore, scope: AccountScope, now: Long): Outcome<SavedSession?> =
    when(val saved = store.load(scope)) {
        is Outcome.Failure -> saved
        is Outcome.Success -> Outcome.Success(saved.value?.takeIf {
            it.account.scope == scope && it.permits(now)
        })
    }

/** Identity only: retained local content is independent of an expired or removed grant. */
suspend fun savedOfflineAccount(store: SessionStore, scope: AccountScope): Outcome<com.hea.cli.common.scope.AccountRecord?> =
    when (val saved = store.load(scope)) {
        is Outcome.Failure -> saved
        is Outcome.Success -> Outcome.Success(saved.value?.account?.takeIf { it.scope == scope })
    }
