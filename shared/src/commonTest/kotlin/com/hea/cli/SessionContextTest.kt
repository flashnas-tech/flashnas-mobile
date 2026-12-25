package com.hea.cli

import com.hea.cli.common.scope.*
import com.hea.cli.mobile.client.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.*

class SessionContextTest {
    private val scope = AccountScope(ServerIdentity("server-a"), "user-a")
    private fun context(server: String = "server-a", user: String = "user-a", change: Boolean = false) =
        Json.parseToJsonElement("""{"server":{"deviceId":"$server"},"user":{"userId":"$user","needChangePassword":$change}}""").jsonObject
    @Test fun acceptsOnlyTheSavedDeviceAndUser() {
        validateSessionContext(context(), scope)
        assertFailsWith<ClientException> { validateSessionContext(context(server = "server-b"), scope) }
        assertFailsWith<ClientException> { validateSessionContext(context(user = "user-b"), scope) }
        assertFailsWith<ClientException> { validateSessionContext(Json.parseToJsonElement("{}").jsonObject, scope) }
    }
    @Test fun passwordRestrictionCannotBeBypassedByRestart() {
        assertFailsWith<ClientException> { validateSessionContext(context(change = true), scope) }
    }
}
