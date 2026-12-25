package com.hea.cli.mobile.client

import com.hea.cli.common.routing.VerifiedRoute
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.protocol.common.EndpointTransport
import kotlinx.serialization.json.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/** Recent discovery-path observation, not a claim about every subsequent packet. No addresses or keys. */
enum class TailcatPath { UNKNOWN, DIRECT_IPV4, DIRECT_IPV6, RELAY }

data class TailcatPathSnapshot(val scope: AccountScope, val route: VerifiedRoute, val path: TailcatPath)

fun currentTailcatPath(scope: AccountScope?, route: VerifiedRoute?, sample: TailcatPathSnapshot?): TailcatPath =
    sample?.takeIf { scope != null && it.scope == scope && route != null && it.route == route &&
        route.endpoint.entry.transport == EndpointTransport.TAILCAT }?.path ?: TailcatPath.UNKNOWN

/** A null selection means background/offline. Changing selection cancels and joins the old probe. */
@OptIn(ExperimentalCoroutinesApi::class)
fun observeTailcatPaths(scope: AccountScope, selection: Flow<VerifiedRoute?>,
    probe: suspend (VerifiedRoute) -> TailcatPath): Flow<TailcatPathSnapshot?> =
    selection.distinctUntilChanged().transformLatest { route ->
        emit(null)
        if (route == null || route.endpoint.server != scope.server ||
            route.endpoint.entry.transport != EndpointTransport.TAILCAT) return@transformLatest
        while (currentCoroutineContext().isActive) {
            val path = try { withTimeoutOrNull(2_500) { probe(route) } ?: TailcatPath.UNKNOWN }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { TailcatPath.UNKNOWN }
            currentCoroutineContext().ensureActive()
            emit(TailcatPathSnapshot(scope, route, path))
            delay(5_000)
        }
    }

/** Only the official disco response is accepted; a DERP region is also present on direct peers. */
internal fun decodeTailcatPath(text: String): TailcatPath = try {
    require(text.length <= 4096)
    val value = Json.parseToJsonElement(text).jsonObject
    val endpoint = (value["endpoint"] as? JsonPrimitive)?.contentOrNull.orEmpty()
    if (endpoint.isEmpty()) {
        if (((value["derp_region_id"] as? JsonPrimitive)?.intOrNull ?: 0) > 0) TailcatPath.RELAY else TailcatPath.UNKNOWN
    } else {
        val port = endpoint.substringAfterLast(':').toIntOrNull()
        require(port != null && port in 1..65535)
        val host = endpoint.substringBeforeLast(':')
        if (host.startsWith('[') && host.endsWith(']')) {
            val ip = host.drop(1).dropLast(1)
            require(ip.contains(':') && ip.all { it in "0123456789abcdefABCDEF:" })
            val halves = ip.split("::")
            require(halves.size <= 2)
            val groups = halves.flatMap { it.split(':').filter(String::isNotEmpty) }
            require(groups.all { it.length in 1..4 } &&
                if (halves.size == 2) groups.size < 8 else groups.size == 8)
            require(!ip.contains(":::") && (ip.startsWith("::") || !ip.startsWith(':')) &&
                (ip.endsWith("::") || !ip.endsWith(':')))
            TailcatPath.DIRECT_IPV6
        } else {
            val groups = host.split('.')
            require(groups.size == 4 && groups.all { part -> part.isNotEmpty() && part.all(Char::isDigit) &&
                part.toIntOrNull()?.let { it in 0..255 } == true })
            TailcatPath.DIRECT_IPV4
        }
    }
} catch (_: Exception) { TailcatPath.UNKNOWN }
