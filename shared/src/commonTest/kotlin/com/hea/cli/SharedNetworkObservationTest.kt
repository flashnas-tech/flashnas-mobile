package com.hea.cli
import com.hea.cli.common.routing.*
import com.hea.cli.mobile.client.SharedNetworkObservation
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import kotlin.test.*
@OptIn(ExperimentalCoroutinesApi::class)
class SharedNetworkObservationTest {
 @Test fun concurrentConsumersShareAndReleaseObservation()=runTest {
  val initial=NetworkState("one",NetworkTransport.WIFI,true,false,true)
  val source=MutableStateFlow(initial);var opened=0;var active=0;var events=0
  val monitor=SharedNetworkObservation(backgroundScope,flow {opened++;active++;try {emitAll(source)} finally {active--}}){events++}
  val seen=List(16){mutableListOf<NetworkState>()}
  val jobs=seen.map {list->backgroundScope.launch {monitor.observe {list+=it}}};runCurrent()
  assertEquals(1,opened);assertEquals(1,active);assertTrue(seen.all {it==listOf(initial)})
  repeat(30){source.value=initial};runCurrent();assertEquals(1,events)
  source.value=initial.copy(generation="two");runCurrent();assertEquals(2,events);assertTrue(seen.all{it.size==2})
  jobs.forEach{it.cancel()};runCurrent();assertEquals(0,active)
  source.value=initial.copy(generation="three")
  val fresh=mutableListOf<NetworkState>();val job=backgroundScope.launch {monitor.observe{fresh+=it}};runCurrent()
  assertEquals(2,opened);assertEquals(listOf(source.value),fresh);job.cancel();runCurrent();assertEquals(0,active)
 }
}
