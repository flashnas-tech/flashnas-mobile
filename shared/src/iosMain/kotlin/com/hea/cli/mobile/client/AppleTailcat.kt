package com.hea.cli.mobile.client

internal typealias AppleTailcatClient = TailcatByteClient
internal typealias AppleTailcatStream = TailcatByteStream
internal suspend fun openAppleTailcat(connection: TailcatConnection): AppleTailcatClient =
    openAppleTailcat(TailcatMaterial(connection.port, connection.capabilityForTransport(), connection.syncPort))
internal expect suspend fun openAppleTailcat(connection: TailcatMaterial): AppleTailcatClient
