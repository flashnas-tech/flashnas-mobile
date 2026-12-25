package com.hea.cli

import com.hea.cli.mobile.client.*
import com.hea.cli.mobile.miniapp.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class ComponentPreparationControllerTest {
    private class Fixture(val component:String="syncthing") {
        var present=false; var applies=0; var cancels=0
        var loss=false; var accept=true; var currentId:String?=null; var phase="idle"
        var currentTarget=component; var canCancel=false; var upToDate=false
        var cancelResult="requested"; var lastCancel:String?=null
        var failure:Exception?=null
        var rejectApply:(()->Unit)?=null
        val api=ServerUpdatesApi("nas") { method,params,replay ->
            failure?.let { throw it }
            when(method) {
                "mgmt.updates.apply" -> {
                    applies++; assertEquals(component,params["componentId"]?.jsonPrimitive?.content)
                    rejectApply?.invoke()
                    if(accept) {currentId="op-$applies";phase="preparing";canCancel=true;currentTarget=component}
                    if(loss) throw ClientException("unavailable")
                    fields("deviceId" to "nas","state" to if(upToDate) "upToDate" else "accepted",
                        "operationId" to if(upToDate) null else currentId,"restart" to "none")
                }
                "mgmt.updates.status" -> fields("phase" to phase,"operationId" to currentId,
                    "request" to if(phase=="idle") null else fields("scope" to "component","componentId" to currentTarget),
                    "canCancel" to canCancel,"component" to null)
                "mgmt.updates.cancel" -> {
                    cancels++;lastCancel=params["operationId"]?.jsonPrimitive?.content
                    assertEquals(com.hea.cli.common.routing.ReplaySafety.NON_REPLAYABLE,replay)
                    fields("state" to cancelResult)
                }
                else -> error("unexpected $method")
            }
        }
        fun controller()=ComponentPreparationController(api,component) { present }
        fun terminal(value:String) {phase=value;canCancel=false}
    }

    @Test fun failedPreflightHasNoSubmissionAndClearsTerminalIdentity()=runTest {
        val f=Fixture();val c=f.controller()
        c.prepare();f.terminal("cancelled");c.refresh()
        f.failure=ClientException("unavailable")
        assertFailsWith<ClientException>{c.prepare()}
        assertEquals(ComponentPreparationPhase.FAILED,c.state.phase)
        assertNull(c.state.operationId);assertFalse(c.state.canCancel);assertEquals(1,f.applies)
        f.failure=null
        assertEquals(ComponentPreparationPhase.IDLE,c.refresh().phase)
        c.prepare();assertEquals(2,f.applies);assertEquals("op-2",c.state.operationId)
    }
    @Test fun installedProbeFailureDoesNotSubmitAndCanBeExplicitlyRetried()=runTest {
        val f=Fixture();var fail=true
        val c=ComponentPreparationController(f.api,f.component){if(fail)throw ClientException("unavailable");false}
        assertFailsWith<ClientException>{c.prepare()};assertEquals(0,f.applies)
        assertEquals(ComponentPreparationPhase.FAILED,c.state.phase)
        fail=false;c.prepare();assertEquals(1,f.applies)
    }
    @Test fun lostApplyThenFailedReadCannotBeRetriedAsNewInstallation()=runTest {
        val f=Fixture();f.loss=true;val c=f.controller()
        assertFailsWith<ClientException>{c.prepare()};f.failure=ClientException("unavailable")
        repeat(3){assertFailsWith<ClientException>{c.prepare()}}
        assertEquals(1,f.applies);assertEquals(ComponentPreparationPhase.UNCERTAIN,c.state.phase)
        f.failure=null;assertEquals("op-1",c.refresh().operationId)
    }
    @Test fun sharedPreparationBridgeReturnsRetryableFailureOnlyBeforeSubmission()=runTest {
        val f=Fixture();var capabilityFailure:Exception?=null
        val host=SyncHost(AccessWire{_,_,_->
            capabilityFailure?.let{throw it}
            fields("enabled" to true,"installed" to false,"canPrepare" to true)
        },UnavailableSyncDevice,f.api)
        suspend fun prepare()=host.invoke("rpc",fields("method" to "sync.prepare")).jsonObject
        capabilityFailure=ClientException("unavailable")
        assertEquals("failed",prepare()["phase"]?.jsonPrimitive?.content);assertEquals(0,f.applies)
        capabilityFailure=null;f.failure=ClientException("unavailable")
        assertEquals("failed",prepare()["phase"]?.jsonPrimitive?.content);assertEquals(0,f.applies)
        for(e in listOf(ClientException("session_closed"),ClientException("identity_mismatch"),
            ClientException("invalid_response"),ClientException("permission_denied"),CancellationException("cancelled"))) {
            f.failure=e;assertSame(e,try{prepare();null}catch(error:Exception){error})
        }
        f.failure=null;assertEquals("preparing",prepare()["phase"]?.jsonPrimitive?.content)
        capabilityFailure=ClientException("unavailable")
        assertFailsWith<ClientException>{prepare()};assertEquals(1,f.applies)
    }

    @Test fun readAndPreflightExposeOnlyOccupationUntilSlotIsFree()=runTest {
        for (component in listOf("syncthing", "ngrok", "tailcat", "cloudflared")) {
            val f=Fixture(component)
            f.phase="preparing"; f.currentId="foreign"; f.currentTarget="other"; f.canCancel=true
            val host=ComponentPreparationHost(f.api){ PreparationCapability(component, f.present) }
            suspend fun call(action:PreparationAction)=host.invoke(action,fields("method" to "preparation"))
            for(action in listOf(PreparationAction.OBSERVE,PreparationAction.PREPARE,PreparationAction.OBSERVE)){
                val row=call(action)
                assertEquals(JsonPrimitive("otherOperation"),row["reason"])
                assertEquals(JsonPrimitive(if(component=="tailcat")"failed" else "uncertain"),row["phase"])
                assertEquals(JsonPrimitive(false),row["canCancel"])
                assertEquals(JsonNull,row["progress"])
                assertFalse(row.containsKey("operationId"));assertFalse(row.containsKey("request"))
            }
            assertFailsWith<ClientException>{call(PreparationAction.CANCEL)}
            assertEquals(0,f.applies);assertEquals(0,f.cancels)
            f.failure=ClientException("unavailable")
            assertFailsWith<ClientException>{call(PreparationAction.OBSERVE)}
            f.failure=null;f.terminal("completed")
            val free=call(PreparationAction.OBSERVE)
            assertEquals(JsonPrimitive("idle"),free["phase"]);assertFalse(free.containsKey("reason"))
            assertEquals(0,f.applies)
            if(component!="tailcat"){
                assertEquals(JsonPrimitive("preparing"),call(PreparationAction.PREPARE)["phase"])
                assertEquals(1,f.applies)
            }
        }
    }
    @Test fun preflightAttachesOnlyMatchingLiveTaskAndNeverAppliesAgain()=runTest {
        val f=Fixture("ngrok");val c=f.controller()
        f.currentId="existing";f.phase="preparing";f.canCancel=true
        val live=c.prepare()
        assertTrue(live.canCancel);assertFalse(live.otherOperation);assertEquals("existing",live.operationId)
        assertEquals(0,f.applies);c.cancel();assertEquals("existing",f.lastCancel)
        f.terminal("cancelled");assertEquals(ComponentPreparationPhase.CANCELLED,c.refresh().phase)
        f.currentId="next";f.phase="preparing";f.currentTarget="cloudflared"
        assertTrue(c.refresh().otherOperation)
        f.terminal("failed");assertEquals(ComponentPreparationPhase.IDLE,c.refresh().phase)
        assertEquals(0,f.applies)
    }
    @Test fun explicitConflictRechecksWithoutReplayOrAssumingAnotherTask()=runTest {
        for(other in listOf(true,false)){
            val f=Fixture("ngrok");val c=f.controller()
            f.rejectApply={
                if(other){f.currentId="foreign";f.phase="preparing";f.currentTarget="cloudflared";f.canCancel=true}
                throw ClientException("conflict","1005")
            }
            val result=c.prepare()
            assertEquals(other,result.otherOperation);assertFalse(result.canCancel);assertNull(result.operationId)
            if(!other)assertEquals(ComponentPreparationPhase.FAILED,result.phase)
            assertEquals(1,f.applies)
            f.currentId=null;f.phase="idle";f.canCancel=false
            assertEquals(ComponentPreparationPhase.IDLE,c.refresh().phase);assertEquals(1,f.applies)
            f.rejectApply=null;c.prepare();assertEquals(2,f.applies)
        }
    }
    @Test fun lostAcceptanceAndForeignTaskNeverPermitReplayOrCancellation()=runTest {
        val f=Fixture("ngrok");val c=f.controller();f.loss=true;f.accept=false
        assertFailsWith<ClientException>{c.prepare()}
        f.phase="preparing";f.currentTarget="cloudflared";f.currentId="foreign";f.canCancel=true
        repeat(2){
            val pending=c.prepare()
            assertEquals(ComponentPreparationPhase.UNCERTAIN,pending.phase);assertFalse(pending.otherOperation)
            assertNull(pending.operationId);assertNull(pending.execution);assertFalse(pending.canCancel)
            assertFailsWith<ClientException>{c.cancel()}
        }
        f.terminal("completed");assertEquals(ComponentPreparationPhase.UNCERTAIN,c.refresh().phase)
        assertEquals(1,f.applies);assertEquals(0,f.cancels)
    }
    @Test fun installedCapabilityNeverChecksCloudOrTriggersInstallation()=runTest {
        val f=Fixture();f.present=true;f.failure=ClientException("cloud_offline")
        assertEquals(ComponentPreparationPhase.READY,f.controller().prepare().phase);assertEquals(0,f.applies)
    }
    @Test fun concurrentClicksSubmitOnceAndCompletionRequiresInstalledFacts()=runTest {
        val f=Fixture();val c=f.controller()
        coroutineScope { List(8) { async { c.prepare() } }.awaitAll() }
        assertEquals(1,f.applies);assertEquals(ComponentPreparationPhase.PREPARING,c.state.phase)
        f.terminal("completed")
        assertEquals(ComponentPreparationPhase.FAILED,c.refresh().phase)
        f.present=true
        assertEquals(ComponentPreparationPhase.READY,c.refresh().phase)
    }
    @Test fun lostAcceptanceAdoptsOnlyNewTaskAndNeverReplays()=runTest {
        val f=Fixture();f.currentId="old";f.terminal("completed");f.loss=true
        val c=f.controller();assertFailsWith<ClientException>{c.prepare()}
        assertEquals(ComponentPreparationPhase.UNCERTAIN,c.state.phase)
        assertEquals("op-1",c.refresh().operationId)
        c.prepare();assertEquals(1,f.applies)
        f.present=true;f.terminal("completed")
        assertEquals(ComponentPreparationPhase.READY,c.refresh().phase)
    }
    @Test fun oldTerminalIsNotTheResultOfALostNewRequest()=runTest {
        for(terminal in listOf("completed","failed","cancelled")) {
            val f=Fixture();f.currentId="old";f.terminal(terminal);f.loss=true;f.accept=false
            val c=f.controller();assertFailsWith<ClientException>{c.prepare()}
            assertEquals(ComponentPreparationPhase.UNCERTAIN,c.refresh().phase)
            c.prepare();assertEquals(1,f.applies);assertFalse(c.state.canCancel)
        }
    }
    @Test fun reopeningAttachesLiveMatchingTaskButNeverCancelsAnUnrelatedOne()=runTest {
        val f=Fixture();f.currentId="existing";f.phase="preparing";f.canCancel=true
        val c=f.controller();assertEquals("existing",c.refresh().operationId)
        c.prepare();assertEquals(0,f.applies)
        f.currentId="foreign";f.currentTarget="ngrok"
        assertEquals(ComponentPreparationPhase.UNCERTAIN,c.refresh().phase)
        assertFailsWith<ClientException>{c.cancel()};assertEquals(0,f.cancels)
    }
    @Test fun unopenedAttemptIgnoresOldTerminalAndAllowsExplicitStart()=runTest {
        for(terminal in listOf("completed","failed","cancelled")) {
            val f=Fixture();f.currentId="old";f.terminal(terminal)
            val c=f.controller();assertEquals(ComponentPreparationPhase.IDLE,c.refresh().phase)
            assertEquals(0,f.applies);assertNull(c.state.operationId)
            c.prepare();assertEquals(1,f.applies);assertEquals("op-1",c.state.operationId)
        }
    }
    @Test fun cancellationWaitsForWorkerAndExplicitRetryGetsNewIdentity()=runTest {
        val f=Fixture();val c=f.controller();c.prepare();c.refresh()
        assertEquals(NasCancelState.REQUESTED,c.cancel())
        assertEquals(ComponentPreparationPhase.PREPARING,c.state.phase);assertFalse(c.state.canCancel)
        assertEquals("op-1",f.lastCancel)
        f.terminal("cancelled");assertEquals(ComponentPreparationPhase.CANCELLED,c.refresh().phase)
        c.prepare();assertEquals(2,f.applies);assertEquals("op-2",c.state.operationId)
    }
    @Test fun tooLateCannotBecomeCancelledAndIdleCannotBecomeSuccess()=runTest {
        val f=Fixture();val c=f.controller();c.prepare();c.refresh();f.cancelResult="tooLate"
        assertEquals(NasCancelState.TOO_LATE,c.cancel());assertEquals(ComponentPreparationPhase.PREPARING,c.state.phase)
        f.currentId=null;f.phase="idle";f.canCancel=false
        assertEquals(ComponentPreparationPhase.UNCERTAIN,c.refresh().phase)
        f.present=true;assertEquals(ComponentPreparationPhase.READY,c.refresh().phase)
    }
    @Test fun upToDateWithoutInstalledFilesDoesNotEnableAnything()=runTest {
        val f=Fixture();f.upToDate=true
        assertEquals(ComponentPreparationPhase.FAILED,f.controller().prepare().phase)
    }
    @Test fun sessionClosureAndCoroutineCancellationPropagateWithoutNewSubmission()=runTest {
        val f=Fixture();val c=f.controller();c.prepare();c.refresh()
        for(e in listOf(ClientException("session_closed"),CancellationException("closed"))) {
            f.failure=e
            assertSame(e,try {c.refresh();null}catch(error:Exception){error})
            assertEquals(1,f.applies)
        }
    }
    @Test fun accessBridgeSelectsNasSupplierAndDoesNotExposeSecretsOrTaskIds()=runTest {
        val f=Fixture("zeronews-recalquera");val calls=mutableListOf<String>()
        val host=AccessHost(AccessWire { method,_,mutation ->
            calls+=method;assertFalse(mutation)
            fields("componentId" to f.component,"installed" to f.present,"token" to "server-secret")
        },f.api)
        repeat(3){host.invoke("rpc",fields("method" to "relay.preparation"))}
        assertEquals(0,f.applies,"opening or refreshing a missing component must never download it")
        val begin=host.invoke("rpc",fields("method" to "relay.prepare")).jsonObject
        assertEquals("preparing",begin["phase"]?.jsonPrimitive?.content);assertEquals(1,f.applies)
        val observed=host.invoke("rpc",fields("method" to "relay.preparation"))
        assertFalse(observed.toString().contains("op-1"));assertFalse(observed.toString().contains("server-secret"))
        host.invoke("rpc",fields("method" to "relay.cancelPreparation"));assertEquals("op-1",f.lastCancel)
        assertTrue(calls.all{it=="remoteAccessor.status"})
        for(key in listOf("componentId","url","test","token")) {
            assertFailsWith<IllegalArgumentException>{host.invoke("rpc",fields("method" to "relay.prepare",key to "arbitrary"))}
        }
        assertEquals(1,f.applies)
    }
    @Test fun missingComponentBlocksBindWithoutSubmittingTheToken()=runTest {
        var mutations=0
        val host=AccessHost(AccessWire { _,_,mutation ->
            if(mutation)mutations++
            fields("installed" to false,"hasToken" to false,"bindingState" to "unbound")
        })
        assertEquals("component_required",assertFailsWith<IllegalStateException>{
            host.invoke("rpc",fields("method" to "relay.save","token" to "secret"))
        }.message)
        assertEquals(0,mutations)
    }
    @Test fun syncPreparationIsFixedNasOnlyAndNeverChangesFoldersOrPhone()=runTest {
        val f=Fixture();val calls=mutableListOf<String>()
        val host=SyncHost(AccessWire{method,_,mutation->
            calls+=method;assertEquals("sync.capability",method);assertFalse(mutation)
            fields("enabled" to true,"installed" to f.present,"canPrepare" to true)
        },UnavailableSyncDevice,f.api)
        val bridge=MiniBridge("sync","account-a",{"account-a"},host)
        repeat(3){host.invoke("rpc",fields("method" to "sync.capability"));host.invoke("rpc",fields("method" to "sync.preparation"))}
        assertEquals(0,f.applies,"sync discovery must never download a missing component")
        val reply=bridge.handle("""{"id":"prepare","operation":"rpc","params":{"method":"sync.prepare"}}""")
        assertEquals("preparing",Json.parseToJsonElement(reply).jsonObject["result"]?.jsonObject?.get("phase")?.jsonPrimitive?.content)
        assertEquals(1,f.applies)
        for(key in listOf("componentId","url","owner","folderId")){
            assertFailsWith<IllegalArgumentException>{host.invoke("rpc",fields("method" to "sync.prepare",key to "injected"))}
        }
        f.present=true;f.terminal("completed")
        assertEquals("ready",host.invoke("rpc",fields("method" to "sync.preparation")).jsonObject["phase"]?.jsonPrimitive?.content)
        assertTrue(calls.all{it=="sync.capability"});assertFalse(reply.contains("op-1"))
    }
    @Test fun syncMemberCannotInstallOrCancelButInstalledCapabilityIsUsable()=runTest {
        val f=Fixture();var admin=false
        val host=SyncHost(AccessWire{_,_,_->fields("enabled" to true,"installed" to f.present,"canPrepare" to admin)},UnavailableSyncDevice,f.api)
        assertEquals("permission_denied",assertFailsWith<IllegalStateException>{host.invoke("rpc",fields("method" to "sync.prepare"))}.message)
        assertEquals(0,f.applies)
        admin=true;host.invoke("rpc",fields("method" to "sync.prepare"));admin=false
        val observed=host.invoke("rpc",fields("method" to "sync.preparation")).jsonObject
        assertFalse(observed.getValue("canCancel").jsonPrimitive.boolean)
        assertFailsWith<IllegalStateException>{host.invoke("rpc",fields("method" to "sync.cancelPreparation"))};assertEquals(0,f.cancels)
        f.present=true;f.terminal("completed");host.invoke("rpc",fields("method" to "sync.preparation"))
        assertEquals("ready",host.invoke("rpc",fields("method" to "sync.prepare")).jsonObject["phase"]?.jsonPrimitive?.content)
        assertEquals(1,f.applies)
    }
}
