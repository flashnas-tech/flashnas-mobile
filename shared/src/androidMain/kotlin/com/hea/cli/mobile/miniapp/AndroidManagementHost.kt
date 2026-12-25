package com.hea.cli.mobile.miniapp

import com.hea.cli.mobile.app.AndroidClientRuntime
import com.hea.cli.common.routing.ReplaySafety
import kotlinx.serialization.json.*
import org.json.JSONObject
import java.security.MessageDigest
import com.hea.cli.mobile.network.AuthRequiredException
import com.hea.cli.mobile.network.RemoteRpcException

/** Bind to one session generation. Existing account transport owns route choice and token injection. */
suspend fun androidManagementHost(runtime: AndroidClientRuntime): MiniHost {
    val account=runtime.currentAccount() ?: error("authentication_required")
    val generation=account.session.generation
    return ManagementHost(object:ManagementWire {
        override fun sha256(value:String)=MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
        override suspend fun call(method:String,params:JsonObject,mutation:Boolean):JsonObject {
            check(runtime.currentAccount()?.session?.generation==generation) { "session_closed" }
            val result=try { account.serverWire().call(method,JSONObject(params.toString()),if(mutation) ReplaySafety.NON_REPLAYABLE else ReplaySafety.READ_ONLY) }
            catch(e: AuthRequiredException) { error("authentication_required") }
            catch(e: RemoteRpcException) {
                when(e.code) { "1001" -> error("authentication_required"); "1002" -> error("permission_denied"); else -> throw e }
            }
            check(runtime.currentAccount()?.session?.generation==generation) { "session_closed" }
            return Json.parseToJsonElement(result.toString()).jsonObject
        }
    }).withOfflineOverview(account.miniQueryCache) { account.miniComputerName }
}
