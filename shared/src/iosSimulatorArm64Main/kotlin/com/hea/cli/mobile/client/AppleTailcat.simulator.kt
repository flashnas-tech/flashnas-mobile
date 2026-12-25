package com.hea.cli.mobile.client

internal actual suspend fun openAppleTailcat(connection: TailcatMaterial): AppleTailcatClient =
    throw TailcatTransportFailure("unsupported")
