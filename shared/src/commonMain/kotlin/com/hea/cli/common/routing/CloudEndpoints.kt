package com.hea.cli.common.routing

import com.hea.cli.common.scope.ServerIdentity

/** Cloud owns only its own source; direct entries and mDNS observations survive refresh. */
fun mergeCloudEndpoints(server: ServerIdentity, previous: List<Endpoint>, fresh: List<Endpoint>): List<Endpoint> {
    require((previous + fresh).all { it.server == server }) { "identity_mismatch" }
    require(fresh.all { it.id.startsWith("cloud-") } && fresh.map { it.id }.distinct().size == fresh.size)
    return previous.filterNot { it.id.startsWith("cloud-") } + fresh
}

/** Successful local NAS snapshots supersede the retired Cloud source on upgraded devices. */
fun mergeNasEndpoints(server: ServerIdentity, previous: List<Endpoint>, fresh: List<Endpoint>): List<Endpoint> {
    require((previous + fresh).all { it.server == server })
    require(fresh.all { it.id.startsWith("nas-") } && fresh.distinctBy { it.id }.size == fresh.size)
    return previous.filterNot { it.id.startsWith("cloud-") || it.id.startsWith("nas-") } + fresh
}
