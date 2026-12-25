package com.hea.cli.mobile.client

/** Shared form intent; platform transport performs TLS/LAN origin validation before I/O. */
object DirectServerAddress {
    fun origin(host: String, port: String, secure: Boolean): String {
        val name = host.trim().removePrefix("[").removeSuffix("]")
        require(name.isNotEmpty() && name.none { it.isWhitespace() || it in "/\\@?#[]" }) { "invalid_address" }
        val number = port.toIntOrNull()
        require(number != null && number in 1..65535) { "invalid_address" }
        val authority = if(':' in name) "[$name]" else name
        return "${if(secure) "https" else "http"}://$authority:$number"
    }
}
