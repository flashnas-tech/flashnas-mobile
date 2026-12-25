package com.hea.cli.mobile.miniapp

import com.hea.cli.mobile.app.AndroidClientRuntime
import com.hea.cli.common.routing.ReplaySafety
import kotlinx.serialization.json.*
import org.json.JSONObject
import java.security.MessageDigest
import com.hea.cli.mobile.network.AuthRequiredException
import com.hea.cli.mobile.network.RemoteRpcException

/** Bind to one session generation. Existing account transport owns route choice and token injection. */
suspend fun androidNvrHost(runtime: AndroidClientRuntime, media: MiniHost, recordingResults: Boolean = false): MiniHost {
    val account = runtime.currentAccount() ?: error("authentication_required")
    val wire = androidMiniWire(runtime)
    val updates = androidComponentUpdates(account.session.account.scope.server.deviceId, androidAccessWire(runtime))
    check(runtime.currentAccount() === account) { "session_closed" }
    return NvrHost(wire, media, updates, tracksDownloads = true, recordingResults = recordingResults)
}

suspend fun androidMiniWire(runtime: AndroidClientRuntime): NvrWire {
    val account=runtime.currentAccount() ?: error("authentication_required")
    val generation=account.session.generation
    return object:NvrWire {
        override suspend fun call(method:String,params:JsonObject,mutation:Boolean):JsonObject {
            check(runtime.currentAccount()?.session?.generation==generation) { "session_closed" }
            val result=try { account.serverWire().call(method,JSONObject(params.toString()),if(mutation) ReplaySafety.NON_REPLAYABLE else ReplaySafety.READ_ONLY) }
            catch(e: AuthRequiredException) { error("authentication_required") }
            catch(e: RemoteRpcException) {
                when(e.code) { "1001" -> error("authentication_required"); "1002" -> error("permission_denied"); "1014" -> error("provider_authentication_failed"); else -> throw e }
            }
            check(runtime.currentAccount()?.session?.generation==generation) { "session_closed" }
            return Json.parseToJsonElement(result.toString()).jsonObject
        }
    }
}
