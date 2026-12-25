package com.hea.cli

import com.hea.cli.mobile.client.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class ServerUpdateControllerTest {
    private class Fixture(val hub:Boolean=false, val firstInstall:Boolean=false) {
        var calls=0;var ready=false;var lost=false;var closed=false;var active=false;var transportFailure=false
        val api=ServerUpdatesApi("nas") {method,params,_->
            if(closed) throw ClientException("session_closed")
            if(transportFailure) throw IllegalStateException("native transport unavailable")
            when(method){
                "mgmt.updates.apply"->{calls++;if(lost) throw ClientException("unavailable");fields("deviceId" to "nas","state" to "accepted","operationId" to "operation","restart" to if(hub) "hub" else "server")}
                "mgmt.modules.list"->fields("items" to JsonArray(if(!hub) emptyList() else listOf(fields("id" to "nvr","installedVersion" to "1.0.1","activeVersion" to if(active) "1.0.1" else "1.0.0","businessApiVersions" to JsonArray(listOf(JsonPrimitive(1))),"state" to "available","businessAllowed" to false))))
                else->fields("deviceId" to "nas","request" to params,"assignment" to "stable","restart" to if(ready) "none" else if(hub) "hub" else "server","reason" to "ready","items" to JsonArray(if(ready) emptyList() else listOf(fields("componentId" to if(hub) "nvr" else "server","installedVersion" to (if(firstInstall) JsonNull else JsonPrimitive("1.0.0")),"targetVersion" to "1.0.1","sizeBytes" to 1))))
            }
        }
        fun controller(admin:Boolean=true)=ServerUpdateController(api,admin,{if(closed) throw ClientException("session_closed");if(active) "1.0.1" else "1.0.0"},{})
    }
    @Test fun lostResponseAndRepeatedClicksOnlySendOnceAndWaitForActualHost()=runTest {
        val f=Fixture();val c=f.controller();c.check();f.lost=true;c.start();c.start();assertEquals(1,f.calls)
        f.ready=true;assertFalse(c.waitForReady(2));assertTrue(c.waiting);assertEquals(1,f.calls)
        f.active=true;assertTrue(c.waitForReady(2));assertFalse(c.waiting);assertEquals(1,f.calls)
    }
    @Test fun miniAppCannotUpgradeAnInstalledServerComponent()=runTest {
        val f=Fixture(hub=true)
        val c=f.controller()
        val check=c.check("release")
        assertEquals("serverUpgradeRequired",check.reason)
        assertTrue(check.items.isEmpty())
        assertFailsWith<ClientException>{c.start()}
        assertEquals(0,f.calls)
    }
    @Test fun hubFilesOnDiskAreNotLoadedModuleSuccess()=runTest {
        val f=Fixture(true, firstInstall=true);val c=f.controller();c.check("release");c.start();f.ready=true
        assertFalse(c.waitForReady(1));f.active=true;assertTrue(c.waitForReady(1));assertEquals(1,f.calls)
    }
    @Test fun nativeTransportFailuresKeepPollingAndNeverReplayTrigger()=runTest {
        val f=Fixture();val c=f.controller();c.check();c.start();f.transportFailure=true
        assertFalse(c.waitForReady(2));assertEquals(1,f.calls)
        f.transportFailure=false;f.active=true;f.ready=true
        assertTrue(c.waitForReady(2));assertEquals(1,f.calls)
    }
    @Test fun ordinaryUserMayCheckButCannotTrigger()=runTest {
        val f=Fixture();val c=f.controller(false);c.check()
        assertEquals("permission_denied",assertFailsWith<ClientException>{c.start()}.code);assertEquals(0,f.calls)
    }
    @Test fun accountSwitchStopsWaitingWithoutTriggeringAnotherAccount()=runTest {
        val f=Fixture();val c=f.controller();c.check();c.start();f.closed=true
        assertEquals("session_closed",assertFailsWith<ClientException>{c.waitForReady(2)}.code);assertEquals(1,f.calls)
    }
}
