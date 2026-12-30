package com.hea.cli

import com.hea.cli.common.routing.ReplaySafety
import com.hea.cli.mobile.client.*
import com.hea.cli.mobile.miniapp.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.io.encoding.Base64

class RemoteAccessHostTest {
    private class Wire : AccessWire {
        var customAddress:String?=null;var admin=true;var installed=true;var selected:String?=null;var pending:String?=null;var operation:String?=null
        var activeDevice="nas";var component="zeronews-official";var readFailure:Exception?=null;var writeFailure:Exception?=null
        var commit=true;var writes=0;var cooldown=0L;var tailcatAvailable=false;var activeUrl:String?="https://nas.invalid/"
        var cloudflareOrigin:String?="http://127.0.0.1:54321"
        var cloudflareSaved=true
        var keyFailure:Exception?=null
        val extraChannels=mutableMapOf<String,JsonObject>()
        val calls=mutableListOf<Triple<String,JsonObject,Boolean>>()
        fun view()=fields("canManage" to admin,"selected" to selected,"enabled" to (selected!=null),"autoStart" to true,
            "channels" to JsonObject(extraChannels + listOfNotNull(selected?.let { it to fields("enabled" to true,"autoStart" to true,
                "active" to fields("provider" to it,"url" to activeUrl,"deviceId" to activeDevice,"token" to "CHANNEL_SECRET"),
                "connectionFailure" to null,"lastFailure" to null) }).toMap()),
            "customAddress" to customAddress,"pending" to pending,"operationId" to operation,"observedAt" to 1000,"activeObservedAt" to 1000,
            "lastFailure" to null,"connectionFailure" to null,"token" to "SERVER_SECRET",
            "active" to selected?.let {fields("provider" to it,"url" to activeUrl,"deviceId" to activeDevice,"token" to "ACTIVE_SECRET")},
            "providers" to JsonArray(listOf("zeronews","tailcat","cloudflare","ngrok","custom").map {p->fields(
                "provider" to p,"available" to (p!="tailcat"||tailcatAvailable),"configured" to (p!="cloudflare"||cloudflareSaved),
                "cloudflareOrigin" to if(p=="cloudflare")cloudflareOrigin else null,"installed" to (installed||p=="custom"),
                "retryAfterMillis" to if(p=="ngrok")cooldown else 0L,"componentId" to when(p){"zeronews"->component;"cloudflare"->"cloudflared";"ngrok"->"ngrok";"tailcat"->"tailcat";else->null},"token" to "ROW_SECRET")}))
        override suspend fun call(method:String,params:JsonObject,mutation:Boolean):JsonObject {
            calls+=Triple(method,params,mutation)
            if(!mutation){readFailure?.let{throw it};return view()}
            if(method=="remoteAccessor.cloudflareKey"){
                keyFailure?.let {throw it}
                return fields("challengeId" to "synthetic")
            }
            writes++
            if(commit){selected=if(method=="remoteAccessor.disable")null else params["provider"]!!.jsonPrimitive.content;operation="op-$writes"}
            writeFailure?.let{throw it};return view()
        }
        // Exercise the underlying NAS protocol independently of the mobile visibility policy.
        fun host(api:ServerUpdatesApi?=null):MiniHost {
            val protocol=RemoteAccessHost(this,"nas",api,CloudflareTokenSealer { challenge,_,auto ->
            assertEquals("synthetic",challenge.getValue("challengeId").jsonPrimitive.content)
            assertTrue(auto)
            fields("challengeId" to "synthetic","clientKey" to "ephemeral","nonce" to "once","sealed" to "opaque")
            })
            return MiniHost { _, params -> protocol.invoke(params.getValue("method").jsonPrimitive.content,params) }
        }
    }
    @Test fun mobileHidesCloudflareWithoutChangingSavedConnections()=runTest {
        for (installed in listOf(false,true)) for (selected in listOf(null,"cloudflare","ngrok")) {
            val w=Wire().apply { this.installed=installed;this.selected=selected }
            val host=AccessHost(w,null,"nas")
            val view=host.invoke("rpc",req("remote.view")).jsonObject
            assertEquals(setOf("zeronews","tailcat","ngrok","custom"),
                view.getValue("providers").jsonArray.map { it.jsonObject.getValue("provider").jsonPrimitive.content }.toSet())
            assertFalse(view.getValue("channels").jsonObject.containsKey("cloudflare"))
            assertEquals(selected?.takeUnless { it=="cloudflare" },view.getValue("selected").jsonPrimitive.contentOrNull)
            if(selected=="cloudflare")assertEquals(JsonNull,view["active"])
            for(method in AccessHost.REMOTE_METHODS-"remote.view") {
                val request=if(method=="remote.configure")withToken() else req(method,"cloudflare")
                assertEquals("capability_denied",assertFailsWith<IllegalArgumentException>{host.invoke("rpc",request)}.message)
            }
            assertEquals(selected,w.selected)
            assertEquals(listOf("remoteAccessor.view"),w.calls.map { it.first })
            host.invoke("rpc",JsonObject(configure("custom")+fields("address" to "https://nas.invalid/")))
            assertEquals("custom",w.calls.last().second["provider"]?.jsonPrimitive?.content)
        }
    }
    private fun req(method:String,provider:String?=null)=if(provider==null)fields("method" to method)else fields("method" to method,"provider" to provider)
    private fun configure(provider:String="cloudflare")=fields("method" to "remote.configure","provider" to provider,"autoStart" to true)
    private val sample = """{"a":"a1","t":"00000000-0000-4000-8000-000000000001","s":"AQI="}"""
    private fun encoded(raw:String)=Base64.encode(raw.encodeToByteArray())
    private fun withToken(token:String=encoded(sample))=JsonObject(configure()+fields("token" to token))
    @Test fun firstSetupUsesADeviceBoundOneShotEnvelopeAndReopenNeedsNoToken()=runTest {
        val w=Wire();w.cloudflareSaved=false
        val host=w.host()
        assertFailsWith<IllegalArgumentException>{host.invoke("rpc",configure())}
        val response=host.invoke("rpc",withToken()).jsonObject
        assertFalse(response.toString().contains(encoded(sample)))
        assertFalse(response.toString().contains("opaque"))
        assertEquals(listOf("remoteAccessor.cloudflareKey","remoteAccessor.configure"),w.calls.filter{it.third}.map{it.first})
        assertEquals(fields("expectedDeviceId" to "nas"),w.calls.first{it.third}.second)
        val payload=w.calls.last().second
        assertEquals(setOf("provider","autoStart","cloudflareToken"),payload.keys)
        assertEquals("opaque",payload.getValue("cloudflareToken").jsonObject.getValue("sealed").jsonPrimitive.content)
        assertTrue(w.calls.none{it.second.toString().contains(encoded(sample))})
        w.cloudflareSaved=true
        host.invoke("rpc",configure())
        assertEquals(fields("provider" to "cloudflare","autoStart" to true),w.calls.last().second)
        assertEquals(1,w.calls.count{it.first=="remoteAccessor.cloudflareKey"})
    }
    @Test fun legacyMissingOrInvalidOriginNeverGetsAKeyOrTokenButCanStillStop()=runTest {
        for(origin in listOf(null,"","http://127.0.0.1:0","http://127.0.0.1:65536","http://127.0.0.1:80/","http://localhost:80","https://example.invalid")){
            val w=Wire();w.cloudflareOrigin=origin;w.selected="cloudflare"
            val host=w.host()
            val row=host.invoke("rpc",req("remote.view")).jsonObject.getValue("providers").jsonArray
                .single{it.jsonObject.getValue("provider").jsonPrimitive.content=="cloudflare"}.jsonObject
            assertEquals(JsonNull,row.getValue("cloudflareOrigin"))
            assertFalse(row.getValue("canConfigure").jsonPrimitive.boolean)
            assertTrue(row.getValue("canDisable").jsonPrimitive.boolean)
            for(p in listOf(withToken(),configure()))assertEquals("server_upgrade_required",assertFailsWith<IllegalStateException>{host.invoke("rpc",p)}.message)
            assertFalse(w.calls.any{it.third})
            host.invoke("rpc",req("remote.disable","cloudflare"))
            assertEquals("remoteAccessor.disable",w.calls.single{it.third}.first)
        }
        val w=Wire()
        assertEquals("capability_denied",assertFailsWith<IllegalArgumentException>{AccessHost(w,null,"nas").invoke("rpc",withToken())}.message)
        assertFalse(w.calls.any{it.third})
    }
    @Test fun badCredentialsAndExtraFieldsFailLocallyWithNoEcho()=runTest {
        val w=Wire();val bridge=MiniBridge("access","nas:user",{"nas:user"},w.host())
        val invalid=listOf("not-a-tunnel-api-token","cloudflared service install "+encoded(sample)," "+encoded(sample),"a".repeat(16388))+
            listOf(sample.replace("a1","a:1"),sample.replace("4000-8000-000000000001","0000-0000-000000000000"),
                sample.replace("AQI=","bad!"),sample.replace("AQI=",""),sample.replace("a1",""),
                sample.replace("{","""{"a":"dup","""),sample.replace("{","""{"e":"region","""),
                sample.replace("{","""{"extra":1,""")).map(::encoded)
        for(token in invalid){
            val response=bridge.handle(fields("id" to "test","operation" to "rpc","params" to withToken(token)).toString())
            assertFalse(response.contains(token))
            assertEquals("invalid_request",Json.parseToJsonElement(response).jsonObject.getValue("error").jsonObject.getValue("code").jsonPrimitive.content)
        }
        for(extra in listOf(fields("address" to "injected"),fields("retryBinding" to false),fields("cloudflareToken" to "injected")))
            assertFailsWith<IllegalArgumentException>{w.host().invoke("rpc",JsonObject(withToken()+extra))}
        assertFalse(w.calls.any{it.third})
    }
    @Test fun challengeFailureOrClosedSessionCannotFallBackToPlaintextOrRetry()=runTest {
        val w=Wire();val host=w.host()
        for(reason in listOf("session_closed","permission_denied","synthetic unavailable")){
            w.keyFailure=IllegalStateException(reason)
            val error=assertFailsWith<IllegalStateException>{host.invoke("rpc",withToken())}
            assertEquals(if(reason.startsWith("synthetic"))"service_unavailable" else reason,error.message)
        }
        assertEquals(3,w.calls.count{it.third})
        assertTrue(w.calls.filter{it.third}.all{it.first=="remoteAccessor.cloudflareKey"})
        assertEquals(0,w.writes)
    }
    @Test fun onlyVerifiedPublicCloudflareOriginsCanBeDisplayed()=runTest {
        val w=Wire();w.selected="cloudflare"
        for(url in listOf("http://nas.invalid","https://nas.invalid/path","https://nas.invalid?token=x","https://who@nas.invalid","https://127.0.0.1")){
            w.activeUrl=url
            assertEquals("invalid_response",assertFailsWith<IllegalStateException>{w.host().invoke("rpc",req("remote.view"))}.message)
        }
        w.activeUrl="https://nas.invalid";w.activeDevice="different"
        assertEquals("identity_mismatch",assertFailsWith<IllegalStateException>{w.host().invoke("rpc",req("remote.view"))}.message)
    }
    @Test fun savedCustomAddressSurvivesNoActiveConnectionWithoutExposingSecrets()=runTest {
        val w=Wire();w.customAddress="https://nas.invalid/prefix/"
        val view=w.host().invoke("rpc",req("remote.view")).jsonObject
        assertEquals(w.customAddress,view["customAddress"]?.jsonPrimitive?.content)
        assertEquals(JsonNull,view["active"]);assertFalse(view.toString().contains("SECRET"))
    }
    @Test fun remotePreparationPreflightFailureIsRetryableWithoutAnyWrite()=runTest {
        val w=Wire();w.installed=false;var apply=0
        val api=ServerUpdatesApi("nas"){method,_,_->
            if(method=="mgmt.updates.apply")apply++
            throw ClientException("unavailable")
        }
        val h=w.host(api)
        w.readFailure=ClientException("unavailable")
        assertEquals("failed",h.invoke("rpc",req("remote.prepare","cloudflare")).jsonObject["phase"]?.jsonPrimitive?.content)
        w.readFailure=null
        assertEquals("failed",h.invoke("rpc",req("remote.prepare","cloudflare")).jsonObject["phase"]?.jsonPrimitive?.content)
        assertEquals(0,apply);assertEquals(0,w.writes)
        w.pending="ngrok"
        assertEquals("operation_pending",assertFailsWith<IllegalStateException>{h.invoke("rpc",req("remote.prepare","cloudflare"))}.message)
        w.pending=null;w.admin=false
        assertEquals("permission_denied",assertFailsWith<IllegalStateException>{h.invoke("rpc",req("remote.prepare","cloudflare"))}.message)
    }
    @Test fun tailcatStateHasNoPublicUrlAndNeverExposesCapabilities()=runTest {
        val w=Wire();w.selected="tailcat";w.activeUrl=null
        val value=w.host().invoke("rpc",req("remote.view")).jsonObject
        assertEquals(JsonNull,value.getValue("active").jsonObject["url"])
        assertFalse(value.toString().contains("SECRET"));assertEquals(0,w.writes)
        w.activeUrl="secret-capability"
        assertEquals("invalid_response",assertFailsWith<IllegalStateException>{w.host().invoke("rpc",req("remote.view"))}.message)
        w.selected="cloudflare";w.activeUrl=null
        assertEquals("invalid_response",assertFailsWith<IllegalStateException>{w.host().invoke("rpc",req("remote.view"))}.message)
        w.selected="tailcat";w.activeDevice="another-nas"
        assertEquals("identity_mismatch",assertFailsWith<IllegalStateException>{w.host().invoke("rpc",req("remote.view"))}.message)
    }
    @Test fun sanitizedReadsNeverStartOrDownload()=runTest{
        val w=Wire();val h=w.host();repeat(3){assertFalse(h.invoke("rpc",req("remote.view")).toString().contains("SECRET"))}
        assertEquals(0,w.writes);assertTrue(w.calls.all{it.first=="remoteAccessor.view"&&!it.third})
    }
    @Test fun commonActionsReflectPermissionInstallationAndPendingWithoutInstalling()=runTest{
        val w=Wire();var installations=0
        val api=ServerUpdatesApi("nas"){_,_,_->installations++;error("unexpected_installation")}
        val h=w.host(api)
        suspend fun view()=h.invoke("rpc",req("remote.view")).jsonObject
        fun JsonObject.row(id:String)=getValue("providers").jsonArray.single{it.jsonObject["provider"]!!.jsonPrimitive.content==id}.jsonObject
        fun JsonObject.flag(key:String)=getValue(key).jsonPrimitive.boolean
        var v=view();assertTrue(v.row("cloudflare").flag("canConfigure"));assertFalse(v.row("tailcat").flag("canConfigure"));assertFalse(v.flag("canDisable"))
        w.installed=false;v=view();assertTrue(v.row("cloudflare").flag("canPrepare"));assertFalse(v.row("cloudflare").flag("canConfigure"));assertTrue(v.row("custom").flag("canConfigure"));assertFalse(v.row("custom").flag("canPrepare"))
        w.selected="custom";v=view();assertTrue(v.flag("canDisable"))
        w.pending="cloudflare";v=view();assertFalse(v.flag("canDisable"));assertFalse(v.row("cloudflare").flag("canPrepare"));assertFalse(v.row("custom").flag("canConfigure"))
        w.pending=null;w.admin=false;v=view();assertFalse(v.flag("canDisable"));assertFalse(v.row("cloudflare").flag("canPrepare"))
        w.admin=true;view();w.readFailure=IllegalStateException("offline");v=view();assertFalse(v.flag("canDisable"));assertFalse(v.row("custom").flag("canConfigure"));assertFalse(v.row("cloudflare").flag("canPrepare"))
        assertEquals(0,installations);assertEquals(0,w.writes)
    }
    @Test fun providerCooldownBlocksOnlyThatControlAndDoesNotInstallOrReplay()=runTest{
        val w=Wire();val h=w.host();w.cooldown=1000
        val rows=h.invoke("rpc",req("remote.view")).jsonObject.getValue("providers").jsonArray.map{it.jsonObject}
        assertFalse(rows.single{it["provider"]!!.jsonPrimitive.content=="ngrok"}["canConfigure"]!!.jsonPrimitive.boolean)
        assertTrue(rows.single{it["provider"]!!.jsonPrimitive.content=="custom"}["canConfigure"]!!.jsonPrimitive.boolean)
        assertEquals("rate_limited",assertFailsWith<IllegalStateException>{h.invoke("rpc",configure("ngrok"))}.message)
        assertEquals(0,w.writes);w.cooldown=0;h.invoke("rpc",configure("ngrok"));assertEquals(1,w.writes)
    }
    @Test fun cooldownRejectionKeepsItsSafeCodeAcrossTheMiniBridge()=runTest{
        val w=Wire();w.cooldown=1000
        val bridge=MiniBridge("access","nas:user",{"nas:user"},AccessHost(w,null,"nas"))
        val response=Json.parseToJsonElement(bridge.handle(fields("id" to "cooldown", "operation" to "rpc", "params" to configure("ngrok")).toString())).jsonObject
        assertEquals("rate_limited",response.getValue("error").jsonObject.getValue("code").jsonPrimitive.content)
        assertEquals(0,w.writes)
    }
    @Test fun memberUnsupportedAndMissingComponentsNeverStart()=runTest{
        val w=Wire();val h=w.host();w.admin=false
        assertFalse(h.invoke("rpc",req("remote.view")).jsonObject["canManage"]!!.jsonPrimitive.boolean)
        for(p in listOf(configure(),req("remote.disable","ngrok")))assertFailsWith<IllegalStateException>{h.invoke("rpc",p)}
        w.admin=true;w.installed=false
        assertEquals("component_required",assertFailsWith<IllegalStateException>{h.invoke("rpc",configure())}.message)
        assertEquals("service_unavailable",assertFailsWith<IllegalStateException>{h.invoke("rpc",configure("tailcat"))}.message)
        assertEquals(0,w.writes)
    }
    @Test fun configurationIsOneNonReplayableWriteAndSecretsAreNotReturned()=runTest{
        val w=Wire();val h=w.host();val response=h.invoke("rpc",JsonObject(configure("ngrok")+fields("token" to "fixture-secret")))
        assertEquals(1,w.writes);val sent=w.calls.single{it.third};assertEquals("remoteAccessor.configure",sent.first)
        assertEquals("fixture-secret",sent.second["token"]!!.jsonPrimitive.content)
        assertFalse(response.toString().contains("secret"));assertFalse(response.toString().contains("SECRET"))
        h.invoke("rpc",req("remote.disable","ngrok"));assertEquals("remoteAccessor.disable",w.calls.last().first)
    }
    @Test fun customAddressAndSavedAuthorizationAreSupported()=runTest{
        val w=Wire();val h=w.host();h.invoke("rpc",JsonObject(configure("custom")+fields("address" to "https://nas.invalid/prefix/")))
        assertEquals("https://nas.invalid/prefix/",w.calls.single{it.third}.second["address"]!!.jsonPrimitive.content)
        h.invoke("rpc",configure("zeronews"));assertEquals(JsonNull,w.calls.last().second["token"])
    }
    @Test fun pageCannotChoosePackagesIdentitiesOrArbitraryRpc()=runTest{
        val w=Wire();val h=w.host()
        for(key in listOf("componentId","deviceId","userId","url","platform","tag"))assertFailsWith<IllegalArgumentException>{h.invoke("rpc",JsonObject(configure()+fields(key to "injected")))}
        for(p in listOf(JsonObject(configure()+fields("token" to "secret")),configure("unknown"),JsonObject(configure("ngrok")+fields("retryBinding" to true))))assertFailsWith<IllegalArgumentException>{h.invoke("rpc",p)}
        assertFailsWith<IllegalArgumentException>{h.invoke("rpc",req("remoteAccessor.configure"))};assertEquals(0,w.writes)
    }
    @Test fun lostReplyReadsFinishedStateWithoutReplay()=runTest{
        val w=Wire();w.writeFailure=IllegalStateException("SECRET_RESPONSE");val result=w.host().invoke("rpc",configure()).jsonObject
        assertEquals(1,w.writes);assertEquals("remoteAccessor.view",w.calls.last().first)
        assertFalse(result["uncertain"]!!.jsonPrimitive.boolean);assertTrue(result["operationFailed"]!!.jsonPrimitive.boolean)
        assertEquals("cloudflare",result["selected"]!!.jsonPrimitive.content);assertFalse(result.toString().contains("SECRET"))
    }
    @Test fun lostStopReplyIsReconciledOnlyFromTheTargetChannel()=runTest {
        val w=Wire()
        w.selected="tailcat";w.activeUrl=null;w.commit=false
        w.extraChannels["zeronews"]=fields("enabled" to true,"autoStart" to true,
            "active" to fields("provider" to "zeronews","deviceId" to "nas","url" to "https://example.invalid"))
        w.writeFailure=IllegalStateException("lost")
        val host=w.host()
        suspend fun read()=host.invoke("rpc",req("remote.view")).jsonObject
        fun JsonObject.flag(key:String)=getValue(key).jsonPrimitive.boolean
        assertTrue(host.invoke("rpc",req("remote.disable","zeronews")).jsonObject.flag("uncertain"))
        w.operation="other-provider-operation"
        assertTrue(read().flag("uncertain"))
        w.readFailure=IllegalStateException("offline")
        assertFalse(read().flag("reachable"))
        w.readFailure=null
        w.extraChannels["zeronews"]=fields("enabled" to false,"autoStart" to true,"active" to null)
        assertTrue(read().flag("uncertain"))
        w.extraChannels["zeronews"]=fields("enabled" to false,"autoStart" to false,"active" to null)
        val result=read()
        assertFalse(result.flag("uncertain"));assertFalse(result.flag("operationFailed"))
        assertTrue(result.getValue("channels").jsonObject.getValue("tailcat").jsonObject.flag("enabled"))
        assertEquals(1,w.writes)
    }
    @Test fun stoppedChannelReadAfterLostReplyIsSuccess()=runTest {
        val w=Wire()
        w.selected="zeronews"
        w.extraChannels["zeronews"]=fields("enabled" to false,"autoStart" to false,"active" to null)
        w.writeFailure=IllegalStateException("lost")
        val response=w.host().invoke("rpc",req("remote.disable","zeronews")).jsonObject
        assertFalse(response.getValue("uncertain").jsonPrimitive.boolean)
        assertFalse(response.getValue("operationFailed").jsonPrimitive.boolean)
        assertEquals(1,w.writes)
    }
    @Test fun explicitPermissionDenialDoesNotLeaveAWritePending()=runTest {
        val w=Wire();val host=w.host()
        w.writeFailure=ClientException("permission_denied");w.commit=false
        assertFailsWith<ClientException>{host.invoke("rpc",req("remote.disable","zeronews"))}
        assertFalse(host.invoke("rpc",req("remote.view")).jsonObject.getValue("uncertain").jsonPrimitive.boolean)
        assertEquals(1,w.writes)
    }
    @Test fun unresolvedWriteBlocksAnotherWriteUntilNewTerminalObservation()=runTest{
        val w=Wire();w.commit=false;w.writeFailure=IllegalStateException("lost");val h=w.host()
        assertTrue(h.invoke("rpc",configure()).jsonObject["uncertain"]!!.jsonPrimitive.boolean)
        assertEquals("operation_pending",assertFailsWith<IllegalStateException>{h.invoke("rpc",configure())}.message)
        w.operation="new";w.pending="cloudflare";assertTrue(h.invoke("rpc",req("remote.view")).jsonObject["uncertain"]!!.jsonPrimitive.boolean)
        w.pending=null;w.selected="cloudflare";assertFalse(h.invoke("rpc",req("remote.view")).jsonObject["uncertain"]!!.jsonPrimitive.boolean)
        assertEquals(1,w.writes)
    }
    @Test fun definiteRejectionAllowsExplicitRetryAndOfflineCacheIsReadOnly()=runTest{
        val w=Wire();w.commit=false;w.writeFailure=RemoteAccessRejected();val h=w.host()
        assertFalse(h.invoke("rpc",configure()).jsonObject["uncertain"]!!.jsonPrimitive.boolean)
        w.writeFailure=null;w.commit=true;h.invoke("rpc",configure());assertEquals(2,w.writes)
        w.readFailure=IllegalStateException("NETWORK_SECRET");val offline=h.invoke("rpc",req("remote.view")).jsonObject
        assertFalse(offline["reachable"]!!.jsonPrimitive.boolean);assertFalse(offline["canManage"]!!.jsonPrimitive.boolean)
        assertFalse(offline.toString().contains("NETWORK_SECRET"))
    }
    @Test fun identityAndComponentMappingAreChecked()=runTest{
        val w=Wire();w.selected="custom";w.activeDevice="other"
        assertEquals("identity_mismatch",assertFailsWith<IllegalStateException>{w.host().invoke("rpc",req("remote.view"))}.message)
        w.activeDevice="nas";w.component="arbitrary"
        assertEquals("invalid_response",assertFailsWith<IllegalStateException>{w.host().invoke("rpc",req("remote.view"))}.message)
    }
    @Test fun cancellationAndClosedSessionNeverReadAgain()=runTest{
        for(error in listOf(CancellationException("closed"),ClientException("session_closed"))){val w=Wire();w.writeFailure=error
            assertSame(error,try{w.host().invoke("rpc",configure());null}catch(e:Exception){e});assertEquals(2,w.calls.size);assertEquals(1,w.writes)}
    }
    @Test fun preparationIsExplicitScopedAndNeverEnables()=runTest{
        val w=Wire();w.installed=false;var target:String?=null;var applies=0;var cancelled:String?=null
        var listing = "noMatchingComponent"; var checks=0
        val api=ServerUpdatesApi("nas"){method,p,replay->when(method){
            "mgmt.updates.check"->{
                checks++
                assertEquals(ReplaySafety.READ_ONLY,replay)
                assertEquals(JsonPrimitive("tailcat"),p["componentId"])
                fields("deviceId" to "nas","request" to p,"assignment" to "test",
                    "items" to if(listing=="ready") JsonArray(listOf(fields("componentId" to "tailcat",
                        "installedVersion" to null, "targetVersion" to "1.0", "sizeBytes" to 100))) else JsonArray(emptyList()),
                    "restart" to "none","reason" to listing)
            }
            "mgmt.updates.apply"->{assertEquals(ReplaySafety.NON_REPLAYABLE,replay);target=p["componentId"]!!.jsonPrimitive.content;applies++;fields("deviceId" to "nas","state" to "accepted","operationId" to "download-$applies","restart" to "none")}
            "mgmt.updates.cancel"->{cancelled=p["operationId"]!!.jsonPrimitive.content;fields("state" to "requested")}
            else->fields("phase" to if(target==null)"idle" else "preparing","operationId" to target?.let{"download-$applies"},"request" to target?.let{fields("scope" to "component","componentId" to it)},"canCancel" to (target!=null),"component" to null)
        }}
        val h=w.host(api);repeat(2){h.invoke("rpc",req("remote.preparation","cloudflare"))};assertEquals(0,applies)
        h.invoke("rpc",req("remote.prepare","cloudflare"));assertEquals("cloudflared",target);h.invoke("rpc",req("remote.preparation","cloudflare"))
        assertFailsWith<ClientException>{h.invoke("rpc",req("remote.cancelPreparation","ngrok"))};assertNull(cancelled)
        h.invoke("rpc",req("remote.cancelPreparation","cloudflare"));assertEquals("download-1",cancelled)
        w.installed=true;target=null;assertEquals("ready",h.invoke("rpc",req("remote.preparation","cloudflare")).jsonObject["phase"]!!.jsonPrimitive.content)
        assertEquals(0,w.writes);assertEquals(1,applies)
        assertEquals("failed",h.invoke("rpc",req("remote.prepare","tailcat")).jsonObject["phase"]!!.jsonPrimitive.content)
        assertFailsWith<IllegalArgumentException>{h.invoke("rpc",req("remote.prepare","custom"))}
        assertEquals(1,applies)
        w.tailcatAvailable=true;w.installed=false
        target="cloudflared"
        val other=h.invoke("rpc",req("remote.prepare","tailcat")).jsonObject
        assertEquals(JsonPrimitive("failed"),other["phase"])
        assertEquals(JsonPrimitive(false),other["canCancel"])
        assertEquals(0,checks);assertEquals(1,applies)
        target=null
        assertEquals(JsonPrimitive("idle"),h.invoke("rpc",req("remote.preparation","tailcat")).jsonObject["phase"])
        val missing = h.invoke("rpc",req("remote.prepare","tailcat")).jsonObject
        assertEquals(JsonPrimitive("failed"),missing["phase"])
        assertEquals(JsonPrimitive("noMatchingComponent"),missing["reason"])
        assertEquals(missing,h.invoke("rpc",req("remote.preparation","tailcat")))
        assertEquals(2,checks);assertEquals(1,applies);assertEquals(0,w.writes)
        listing="ready"
        assertEquals(JsonPrimitive("idle"),h.invoke("rpc",req("remote.preparation","tailcat")).jsonObject["phase"])
        assertEquals(1,applies)
        h.invoke("rpc",req("remote.prepare","tailcat"));assertEquals("tailcat",target);assertEquals(2,applies);assertEquals(0,w.writes)
        assertEquals(JsonPrimitive("preparing"),h.invoke("rpc",req("remote.preparation","tailcat")).jsonObject["phase"])
        assertEquals(4,checks);assertEquals(2,applies)
        assertFailsWith<IllegalArgumentException>{h.invoke("rpc",JsonObject(req("remote.prepare","ngrok")+fields("componentId" to "other")))}
    }
    @Test fun independentChannelsAreCheckedAndFailedStopCanBeRetried()=runTest {
        val w=Wire();w.selected="cloudflare"
        w.extraChannels["tailcat"]=fields("enabled" to false,"autoStart" to false,"connectionFailure" to "stopFailed",
            "active" to fields("provider" to "tailcat","deviceId" to "nas","url" to null,"capability" to "CHANNEL_SECRET"))
        val h=w.host();val view=h.invoke("rpc",req("remote.view")).jsonObject
        val rows=view.getValue("providers").jsonArray.map { it.jsonObject }
        assertTrue(rows.single { it["provider"]!!.jsonPrimitive.content=="tailcat" }["canDisable"]!!.jsonPrimitive.boolean)
        assertTrue(rows.single { it["provider"]!!.jsonPrimitive.content=="cloudflare" }["canDisable"]!!.jsonPrimitive.boolean)
        assertFalse(view.toString().contains("SECRET"))
        h.invoke("rpc",req("remote.disable","tailcat"))
        assertEquals("tailcat",w.calls.last { it.third }.second["provider"]!!.jsonPrimitive.content)
        assertFailsWith<IllegalStateException> { h.invoke("rpc",req("remote.disable")) }
        w.extraChannels["tailcat"]=fields("enabled" to true,"autoStart" to true,
            "active" to fields("provider" to "tailcat","deviceId" to "other","url" to null))
        assertEquals("identity_mismatch",assertFailsWith<IllegalStateException>{h.invoke("rpc",req("remote.view"))}.message)
    }
    @Test fun miniBridgeRejectsLateResultsAfterAccountSwitch()=runTest{
        val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>();var scope="nas:user";val w=Wire()
        val bridge=MiniBridge("access",scope,{scope},AccessHost(AccessWire{m,p,write->entered.complete(Unit);release.await();w.call(m,p,write)},null,"nas"))
        val pending=async{bridge.handle(fields("id" to "remote-1","operation" to "rpc","params" to req("remote.view")).toString())}
        entered.await();scope="other:user";release.complete(Unit);assertTrue(pending.await().contains("session_closed"));assertEquals(0,w.writes)
    }
}
