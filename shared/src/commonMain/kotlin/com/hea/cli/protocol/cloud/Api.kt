package com.hea.cli.protocol.cloud

import com.hea.cli.protocol.common.Outcome

/** Candidate discovery is separate from access selection and from device API calls. */
interface CloudAccessProtocol {
    suspend fun resolve(accessName: String, accessCode: String?): Outcome<ResolvedDevice>
}
