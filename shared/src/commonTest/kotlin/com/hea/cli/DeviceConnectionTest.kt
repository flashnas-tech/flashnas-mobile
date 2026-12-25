package com.hea.cli

import com.hea.cli.mobile.client.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class DeviceConnectionTest {
    private fun setup(c: ClientEndpoint) = ClientConnectionSetup(c,
        ClientServerInfo(c.expectedDeviceId!!, "PC", "brand", "1", "test"), ClientConnectionStep.LOGIN)
    @Test fun consentAndDebounceDoNotResolveEarly() = runTest {
        var calls = 0
        val flow = DeviceConnection(backgroundScope, { n, _ -> calls++; listOf(ClientEndpoint("https://$n", false, n)) }, { setup(it.first()) })
        flow.edit("first", "code", false)
        advanceTimeBy(1000); runCurrent(); assertEquals(0, calls)
        flow.edit("first", "code", true); advanceTimeBy(200)
        flow.edit("second", "code", true); advanceTimeBy(400); runCurrent()
        assertEquals(1, calls); assertEquals("second", flow.state.value.setup?.server?.deviceId)
    }
    @Test fun concurrentLoginAndCheckReuseResolve() = runTest {
        var calls = 0
        val flow = DeviceConnection(backgroundScope, { n, _ -> calls++; delay(100); listOf(ClientEndpoint("https://$n", false, n)) }, { setup(it.first()) })
        flow.edit("nas", "code", false)
        val a = async { flow.ready() }; val b = async { flow.ready() }
        assertEquals(a.await(), b.await()); assertEquals(1, calls)
    }
    @Test fun failureRetainsCandidatesAndRetryWorks() = runTest {
        var fail = true
        val flow = DeviceConnection(backgroundScope, { _, _ -> listOf(ClientEndpoint("https://nas", false, "nas")) }, {
            if (fail) throw ClientException("no_reachable_candidates") else setup(it.first())
        })
        flow.edit("nas", "code", false)
        assertFailsWith<ClientException> { flow.ready() }
        assertEquals(1, flow.state.value.candidates.size)
        assertEquals("no_reachable_candidates", flow.state.value.error)
        fail = false
        assertEquals("nas", flow.ready().server.deviceId)
    }
    @Test fun cancellationPreventsLateSelection() = runTest {
        val flow = DeviceConnection(backgroundScope, { _, _ -> delay(1000); listOf(ClientEndpoint("https://nas", false, "nas")) }, { setup(it.first()) })
        flow.edit("nas", "code", true)
        advanceTimeBy(500); flow.cancel(); advanceTimeBy(2000); runCurrent()
        assertNull(flow.state.value.setup); assertFalse(flow.state.value.resolving)
    }
    @Test fun refreshReplacesRegistrationDecisionAndFailureCannotReuseIt() = runTest {
        var step=ClientConnectionStep.REGISTER
        var fail=false
        var calls=0
        val flow=DeviceConnection(backgroundScope,{_,_->listOf(ClientEndpoint("https://nas",false,"nas"))},{
            calls++
            if(fail) throw ClientException("connection_failed")
            setup(it.first()).copy(step=step)
        })
        flow.edit("nas","",false)
        assertEquals(ClientConnectionStep.REGISTER,flow.ready().step)
        step=ClientConnectionStep.LOGIN
        assertEquals(ClientConnectionStep.LOGIN,flow.refresh().step)
        assertEquals(2,calls)
        fail=true
        assertFailsWith<ClientException>{flow.refresh()}
        assertNull(flow.state.value.setup)
        fail=false;step=ClientConnectionStep.SETUP_UNAVAILABLE
        assertEquals(ClientConnectionStep.SETUP_UNAVAILABLE,flow.ready().step)
    }
}
