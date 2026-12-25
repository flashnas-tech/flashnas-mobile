package com.hea.cli.protocol.common

enum class AccessKind { LOCAL_NETWORK, PUBLIC_NETWORK, CUSTOM }

/** Physical reachability and the forwarding path are independent; public Internet is not relay. */
enum class ConnectionPath { DIRECT, RELAY, UNKNOWN }

enum class EndpointTransport { HTTP, TAILCAT }

data class ServiceEntry(val address: String, val kind: AccessKind, val connectionPath: ConnectionPath = ConnectionPath.DIRECT,
    val transport: EndpointTransport = EndpointTransport.HTTP) {
    val displayAddress: String? get() = address.takeIf { transport == EndpointTransport.HTTP }
}
