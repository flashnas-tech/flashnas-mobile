package com.hea.cli.mobile.client

import com.hea.cli.fs.*
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*

class ClientException(val code: String, val detail: String = "",
    val remoteAccessFailure: com.hea.cli.common.routing.RemoteAccessFailure? = null) : Exception(code)

internal fun fail(code: String): Nothing = throw ClientException(code)

internal fun JsonObject.text(key: String): String =
    (get(key) as? JsonPrimitive)?.contentOrNull ?: ""

internal fun JsonObject.obj(key: String): JsonObject =
    get(key) as? JsonObject ?: fail("invalid_response")

internal fun JsonObject.rows(key: String): List<JsonObject> =
    (get(key) as? JsonArray)?.map { it as? JsonObject ?: fail("invalid_response") }
        ?: fail("invalid_response")

internal fun JsonObject.number(key: String): Long? = (get(key) as? JsonPrimitive)?.longOrNull

internal fun JsonObject.flag(key: String): Boolean =
    (get(key) as? JsonPrimitive)?.booleanOrNull ?: false

internal fun fields(vararg values: Pair<String, Any?>): JsonObject =
    JsonObject(values.associate { it.first to jsonValue(it.second) })

private fun jsonValue(value: Any?): JsonElement =
    when (value) {
        null -> JsonNull
        is JsonElement -> value
        is String -> JsonPrimitive(value)
        is Boolean -> JsonPrimitive(value)
        is Number -> JsonPrimitive(value)
        is Map<*, *> ->
            JsonObject(value.entries.associate { it.key.toString() to jsonValue(it.value) })
        else -> fail("invalid_request")
    }

data class ClientEndpoint(val address: String, val lan: Boolean, val expectedDeviceId: String?,
    val connectionPath: com.hea.cli.protocol.common.ConnectionPath = com.hea.cli.protocol.common.ConnectionPath.DIRECT,
    val transport: com.hea.cli.protocol.common.EndpointTransport = com.hea.cli.protocol.common.EndpointTransport.HTTP) {
    val displayAddress: String? get() = address.takeIf { transport == com.hea.cli.protocol.common.EndpointTransport.HTTP }
}

data class ClientSession(
    val deviceId: String,
    val userId: String,
    val userName: String,
    val candidate: ClientEndpoint,
    val generation: String,
    val offline: Boolean,
    val passwordChangeRequired: Boolean = false,
    val presentation: ClientAccountPresentation = ClientAccountPresentation(),
) {
    val displayName: String get() = presentation.nickname?.trim()?.takeIf { it.isNotEmpty() } ?: userName
}

/** Display facts only. Never used as account, credential or routing identity. */
data class ClientAccountPresentation(val nickname: String? = null, val serverName: String? = null)

data class ClientAlbum(val id: String, val name: String, val count: Int, val cover: FsNode? = null, val uploadDirectory: String? = null, val showInAll: Boolean = true,
    val collections: List<ClientCollectionRef> = emptyList()) {
    val collectionNames: String get() = collections.joinToString(" · ") { it.name }
}

data class ClientAlbums(val items: List<ClientAlbum>, val hasMore: Boolean)

data class ClientNodes(val items: List<FsNode>, val hasMore: Boolean)

data class ClientAccessFields(
    val accessName: String,
    val accessCode: String,
    val directURL: String,
    val userName: String,
    val password: String,
    val imported: NasConnectionImport? = null,
)

/**
 * Wire/crypto/URL primitives belong to platforms; authentication sequence and response contracts do
 * not.
 */
internal interface ClientWire {
    suspend fun rpc(
        endpoint: String,
        method: String,
        params: JsonObject,
        token: String? = null,
    ): JsonObject

    fun origin(address: String, local: Boolean): String

    fun hash(value: String): String

    fun uuid(): String
}

internal data class AuthenticatedClient(val session: ClientSession, val token: String, val expiresAt: Long? = null, val server: ClientServerInfo? = null, val nickname: String? = null, val personalRoot: String? = null)

internal class ClientProtocol(private val wire: ClientWire) {
    suspend fun login(
        candidate: ClientEndpoint,
        name: String,
        password: String,
        deviceInfo: Map<String, String>,
    ): AuthenticatedClient {
        if (name.isEmpty() || password.isEmpty()) fail("missing_credentials")
        val endpoint = candidate.address.trimEnd('/') + "/api/v1/call/generic"
        val id = wire.rpc(endpoint, "sysc:status", fields()).text("deviceId")
        if (id.isEmpty() || candidate.expectedDeviceId?.let { it != id } == true)
            fail("identity_mismatch")
        val challenge = wire.rpc(endpoint, "uc:pre_auth", fields("name" to name))
        fun required(key: String) = challenge.text(key).ifEmpty { fail("invalid_response") }
        val result =
            wire.rpc(
                endpoint,
                "uc:login",
                fields(
                    "name" to name,
                    "password" to "",
                    "preAuthId" to required("preAuthId"),
                    "clientProof" to
                        wire.hash(required("challenge") + wire.hash(required("salt") + password)),
                    "deviceInfo" to deviceInfo,
                ),
            )
        val userId = result.text("userId").ifEmpty { fail("invalid_response") }
        val token = result.text("token").ifEmpty { fail("invalid_response") }
        return AuthenticatedClient(
            ClientSession(
                id,
                userId,
                result.text("userName").ifEmpty { name },
                candidate,
                wire.uuid(),
                false,
            ),
            token,
        )
    }
}

internal fun decodeNode(value: JsonObject): FsNode {
    val row = value["fileInfo"] as? JsonObject ?: value
    val path =
        listOf("accessPath", "path", "filePath").firstNotNullOfOrNull {
            row.text(it).takeIf(String::isNotEmpty)
        } ?: fail("invalid_response")
    val name =
        listOf("name", "fileName").firstNotNullOfOrNull {
            (row[it] as? JsonPrimitive)?.contentOrNull
        } ?: fail("invalid_response")
    val kind = row.text("fileType").ifEmpty { row.text("type") }.lowercase()
    val metadata = (row["mediaProfile"] as? JsonObject)?.get("metadata") as? JsonObject
    val modified = row.text("modifiedTimestamp")
    return FsNode(
        id = row.text("id").ifEmpty { path },
        parentId = row.text("parentId").ifEmpty { null },
        name = name,
        path = AccessPath(path),
        kind =
            when {
                kind in listOf("1", "directory", "dir", "folder") || row.flag("isDirectory") ->
                    FsNodeKind.DIRECTORY
                kind in listOf("2", "symlink", "link") -> FsNodeKind.SYMLINK
                kind in listOf("3", "other") -> FsNodeKind.OTHER
                else -> FsNodeKind.FILE
            },
        sizeBytes = row.number("size") ?: row.number("sizeBytes") ?: 0,
        mimeType = row.text("mimeType").ifEmpty { value.text("mimeType") },
        revision = modified.ifEmpty { null },
        modifiedAt = modified,
        thumbnailPath =
            row.text("thumbnailPath")
                .ifEmpty { row.text("thumbnailUrl") }
                .takeIf(String::isNotEmpty)
                ?.let(::AccessPath),
        motionPhoto =
            (metadata?.get("isMotionPhoto") as? JsonPrimitive)?.booleanOrNull
                ?: (row["isMotionPhoto"] as? JsonPrimitive)?.booleanOrNull
                ?: (row["motionPhoto"] as? JsonPrimitive)?.booleanOrNull
                ?: false,
        createdAt = row.text("createdTimestamp").ifEmpty { null },
        takenAt =
            metadata?.text("takenAt")?.ifEmpty { null } ?: row.text("takenAt").ifEmpty { null },
    )
}

internal fun hasMore(value: JsonObject, page: Int, count: Int): Boolean =
    (value["pagination"] as? JsonObject)?.number("totalPages")?.let { page < it } ?: (count == 100)

/** Platform-independent invite semantics; platforms supply already-decoded URL components. */
internal fun accessFields(
    query: List<Pair<String, String>>,
    directOrigin: String,
    decodePassword: (String) -> String,
): ClientAccessFields {
    if (query.map { it.first }.toSet().size != query.size) fail("invalid_qr")
    val values = query.toMap()
    fun value(key: String) = values[key].orEmpty()
    val action = value("action")
    if (action !in listOf("", "login", "invite")) fail("unsupported_qr")
    val name = value("d").trim()
    val user = if (action == "invite") value("user") else ""
    val password = if (action == "invite") decodePassword(value("pwd")) else ""
    if (action == "invite" && (user.isEmpty() || password.isEmpty())) fail("invalid_qr")
    return ClientAccessFields(
        name,
        value("c"),
        if (name.isEmpty()) directOrigin else "",
        user,
        password,
    )
}

internal suspend fun <T> fsAttempt(block: suspend () -> T): FsResult<T> =
    try {
        FsResult.Success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        FsResult.Failure(
            FsError.RemoteFailure((e as? ClientException)?.code ?: "storage_or_transport_failed")
        )
    }
