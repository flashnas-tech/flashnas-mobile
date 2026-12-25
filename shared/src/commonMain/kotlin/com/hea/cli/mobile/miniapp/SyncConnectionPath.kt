package com.hea.cli.mobile.miniapp

import com.hea.cli.mobile.client.TailcatPath
import com.hea.cli.mobile.client.decodeTailcatPath
import kotlinx.serialization.json.*

/** Safe presentation only. Raw engine endpoints never leave this projection. */
internal fun syncConnectionPath(connection:JsonObject?,bridgeAddress:String?,tailcat:TailcatPath):String {
    if(connection?.get("connected")?.jsonPrimitive?.booleanOrNull!=true)return "disconnected"
    val entries=listOf((connection["primary"] as? JsonObject)?:connection)+
        (connection["secondary"] as? JsonArray).orEmpty().mapNotNull{it as? JsonObject}
    val paths=entries.map { row ->
        val address=(row["address"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val type=(row["type"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        when {
            bridgeAddress!=null && address==bridgeAddress.removePrefix("tcp://") && type.startsWith("tcp-") -> when(tailcat) {
                TailcatPath.DIRECT_IPV4 -> "tailcatIpv4"
                TailcatPath.DIRECT_IPV6 -> "tailcatIpv6"
                TailcatPath.RELAY -> "tailcatRelay"
                TailcatPath.UNKNOWN -> "tailcatUnknown"
            }
            type in setOf("relay-client","relay-server") -> "relay"
            address.startsWith("127.") || address.startsWith("[::1]:") ||
                address.startsWith("[::ffff:127.",ignoreCase=true) -> "unknown"
            type in setOf("tcp-client","tcp-server","quic-client","quic-server") -> {
                val path=decodeTailcatPath(buildJsonObject{put("endpoint",address)}.toString())
                when(path){TailcatPath.DIRECT_IPV4->"directIpv4";TailcatPath.DIRECT_IPV6->"directIpv6";else->"unknown"}
            }
            else -> "unknown"
        }
    }.distinct()
    return paths.singleOrNull()?:"mixed"
}

internal fun syncUsesBridge(connection:JsonObject?,bridgeAddress:String?):Boolean = bridgeAddress!=null &&
    syncConnectionPath(connection,bridgeAddress,TailcatPath.UNKNOWN).let{it=="tailcatUnknown"||it=="mixed"} &&
    (listOfNotNull((connection?.get("primary") as? JsonObject)?:connection)+
        (connection?.get("secondary") as? JsonArray).orEmpty().mapNotNull{it as? JsonObject})
        .any{it["address"]?.jsonPrimitive?.contentOrNull==bridgeAddress.removePrefix("tcp://") &&
            it["type"]?.jsonPrimitive?.contentOrNull?.startsWith("tcp-")==true}
