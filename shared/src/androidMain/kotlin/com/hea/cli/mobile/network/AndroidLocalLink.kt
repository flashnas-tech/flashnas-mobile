package com.hea.cli.mobile.network

import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import javax.net.SocketFactory

/** Tethering downstream links need not be represented by ConnectivityManager.Network. */
internal data class AndroidLocalLink(val name: String, val address: InetAddress, val prefix: Int) {
    val wifi: Boolean get() = name.startsWith("wlan") || name.startsWith("swlan") || name.startsWith("ap")
    val identity: String get() = "$name:${address.hostAddress}/$prefix"
    fun contains(host: String): Boolean {
        if (!host.matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+\\.[0-9]+"))) return false
        val remote = try { InetAddress.getByName(host) } catch (_: Exception) { return false }
        if (remote !is Inet4Address || address !is Inet4Address || prefix !in 1..32) return false
        return address.address.indices.all { index ->
            val bits = (prefix - index * 8).coerceIn(0, 8)
            val mask = (0xff shl (8 - bits)) and 0xff
            (address.address[index].toInt() and mask) == (remote.address[index].toInt() and mask)
        }
    }
    fun socketFactory(): SocketFactory = object : SocketFactory() {
        override fun createSocket(): Socket = Socket().apply { bind(InetSocketAddress(address, 0)) }
        private fun connect(host: String, port: Int): Socket {
            require(contains(host)) { "destination outside local link" }
            return createSocket().apply { connect(InetSocketAddress(host, port)) }
        }
        override fun createSocket(host: String, port: Int): Socket = connect(host, port)
        override fun createSocket(host: InetAddress, port: Int): Socket = connect(requireNotNull(host.hostAddress), port)
        override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int): Socket {
            require(local == address && localPort == 0); return connect(host, port)
        }
        override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int): Socket =
            createSocket(requireNotNull(host.hostAddress), port, local, localPort)
    }
    companion object {
        fun available(): List<AndroidLocalLink> = try {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().filter { link ->
                link.isUp && !link.isLoopback && listOf("wlan", "swlan", "ap", "eth", "rndis").any { link.name.startsWith(it) }
            }.flatMap { link -> link.interfaceAddresses.mapNotNull {
                if (it.address is Inet4Address && !it.address.isLoopbackAddress && !it.address.isLinkLocalAddress)
                    AndroidLocalLink(link.name, it.address, it.networkPrefixLength.toInt()) else null
            } }
        } catch (_: java.net.SocketException) { emptyList() }
    }
}
