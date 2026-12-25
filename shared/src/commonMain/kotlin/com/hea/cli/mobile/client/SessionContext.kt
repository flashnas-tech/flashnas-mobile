package com.hea.cli.mobile.client

import com.hea.cli.common.scope.AccountScope
import kotlinx.serialization.json.JsonObject

/** Never attach another device/user response to a saved account's local storage. */
internal fun validateSessionContext(context: JsonObject, scope: AccountScope) {
    verifySavedIdentity(scope, context.obj("server").text("deviceId"), context.obj("user").text("userId"))
    if (context.obj("user").flag("needChangePassword")) fail("password_change_required")
}

/** Password-proof verification must distinguish a still-valid restricted grant from an invalid token. */
internal fun decodeAuthorizationVerification(result: JsonObject, scope: AccountScope): com.hea.cli.common.session.AuthorizationVerification {
    val context = result.obj("context")
    verifySavedIdentity(scope, context.obj("server").text("deviceId"), context.obj("user").text("userId"))
    val expiry = result.obj("session").number("expiresAt")?.takeIf { it > 0 } ?: fail("invalid_response")
    return com.hea.cli.common.session.AuthorizationVerification(
        if (context.obj("user").flag("needChangePassword")) com.hea.cli.common.session.AuthorizationState.PASSWORD_CHANGE_REQUIRED
        else com.hea.cli.common.session.AuthorizationState.ALLOWED, expiry)
}
