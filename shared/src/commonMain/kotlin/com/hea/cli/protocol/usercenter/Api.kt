package com.hea.cli.protocol.usercenter

import com.hea.cli.protocol.common.OperationReceipt
import com.hea.cli.protocol.common.Outcome

interface AccountProtocol {
    suspend fun preAuthenticate(userName: String? = null): Outcome<PreAuthChallenge>
    suspend fun login(proof: LoginProof): Outcome<SessionGrant>
    suspend fun register(request: RegisterUser): Outcome<RegisteredUser>
    suspend fun currentUser(): Outcome<UserProfile>
    suspend fun changePassword(request: ChangePassword): Outcome<OperationReceipt>
    suspend fun listUsers(): Outcome<List<UserProfile>>
    suspend fun addUser(request: AddUser): Outcome<CreatedUser>
    suspend fun resetUserPassword(request: ResetUserPassword): Outcome<OperationReceipt>
}
