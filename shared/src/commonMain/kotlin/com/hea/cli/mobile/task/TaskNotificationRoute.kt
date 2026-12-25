package com.hea.cli.mobile.task

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.scope.ServerIdentity
import kotlinx.serialization.json.*

/** Navigation only. A notification is never a credential, account selection, or task command. */
enum class TaskNotificationDecision { REJECT, WAIT, SELECT_ACCOUNT, OPEN_TASKS }

object TaskNotificationRoute {
    private const val MAX_TARGET_LENGTH = 2048
    private val keys = setOf("version", "deviceId", "userId")
    private fun identity(value: String) = value.isNotBlank() && value.length <= 256 && value.none { it.code < 32 }

    fun encode(deviceId: String, userId: String): String? {
        if (!identity(deviceId) || !identity(userId)) return null
        return buildJsonObject {
            put("version", 1)
            put("deviceId", deviceId)
            put("userId", userId)
        }.toString()
    }

    internal fun decode(value: String): AccountScope? {
        if (value.length > MAX_TARGET_LENGTH) return null
        return try {
            val json = Json.parseToJsonElement(value).jsonObject
            if (json.keys != keys || json.getValue("version") != JsonPrimitive(1)) return null
            fun field(key: String): String = json.getValue(key).jsonPrimitive.also { require(it.isString) }.content
            val device = field("deviceId")
            val user = field("userId")
            if (!identity(device) || !identity(user)) return null
            AccountScope(ServerIdentity(device), user)
        } catch (_: IllegalArgumentException) { null }
    }

    fun decide(target: String, currentDeviceId: String?, currentUserId: String?,
               restorationSettled: Boolean, canOpen: Boolean): TaskNotificationDecision {
        val scope = decode(target) ?: return TaskNotificationDecision.REJECT
        if (!restorationSettled) return TaskNotificationDecision.WAIT
        return if (canOpen && scope.server.deviceId == currentDeviceId && scope.userId == currentUserId)
            TaskNotificationDecision.OPEN_TASKS else TaskNotificationDecision.SELECT_ACCOUNT
    }
}
