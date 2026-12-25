package com.hea.cli.common.scope

import com.hea.cli.protocol.common.UserIdentity

/** Confirmed backend identity. Discovery names and URLs never identify local data. */
data class ServerIdentity(val deviceId: String) {
    init { require(deviceId.isNotBlank()) }
}

/** The complete isolation key. User names and server access names may change. */
data class AccountScope(val server: ServerIdentity, val userId: String) {
    init { require(userId.isNotBlank()) }
}

data class ServerRecord(val identity: ServerIdentity, val accessName: String?, val displayName: String?)

data class AccountRecord(val scope: AccountScope, val user: UserIdentity) {
    init { require(scope.userId == user.userId) }
}
