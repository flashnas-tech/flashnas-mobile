package com.hea.cli.mobile.client

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** A page-scoped trigger and wait. NAS owns execution, this object owns no install job. */
class ServerUpdateController(
    private val api: ServerUpdatesApi,
    val administrator: Boolean,
    private val runningVersion: suspend () -> String,
    private val pause: suspend () -> Unit = { delay(2000) },
) {
    private val lock = Mutex()
    private var observedPlan: NasTestPlan? = null

    @Throws(Exception::class)
    suspend fun readPlan(): NasTestPlan = lock.withLock {
        if (!administrator) fail("permission_denied")
        observedPlan = null
        api.readPlan().also { observedPlan = it }
    }

    /** A single user action can write once. A lost reply is resolved only by an authenticated read. */
    @Throws(Exception::class)
    suspend fun setPlan(current: NasTestPlan, enabled: Boolean): NasTestPlan = lock.withLock {
        if (!administrator) fail("permission_denied")
        if (observedPlan != current) fail("identity_mismatch")
        observedPlan = null
        val confirmed = try {
            api.setPlan(current, enabled)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (error is ClientException && error.code in setOf(
                    "permission_denied", "unauthenticated", "session_closed", "identity_mismatch",
                    "authentication_required", "password_change_required", "invalid_params", "invalid_response"
                )) throw error
            val latest = api.readPlan()
            if (latest.revision < current.revision ||
                (latest.test != current.test && latest.revision == current.revision)) fail("invalid_response")
            latest
        }
        confirmed.also { observedPlan = it }
    }

    var selection: NasUpdateCheck? = null
        private set
    var waiting: Boolean = false
        private set
    private var triggered = false
    @Throws(Exception::class)
    suspend fun check(releaseId: String? = null): NasUpdateCheck = lock.withLock {
        if(waiting) fail("update_waiting")
        selection = if(releaseId == null) api.checkServer() else api.checkMiniApp(releaseId)
        triggered = false
        requireNotNull(selection)
    }
    @Throws(Exception::class)
    suspend fun start() = lock.withLock {
        if(!administrator) fail("permission_denied")
        val selected=selection ?: fail("invalid_params")
        if(triggered) return@withLock
        if(selected.reason != "ready" || selected.items.isEmpty()) fail("invalid_params")
        triggered=true;waiting=true
        try {
            val result=selected.miniAppReleaseId?.let { api.applyMiniApp(it) } ?: api.applyServer()
            if(result.state==NasUpdateAcceptance.UP_TO_DATE) waiting=false
        } catch(error:CancellationException) {throw error}
        catch(error:ClientException) {
            if(error.code in setOf("permission_denied","invalid_params","conflict","session_closed","identity_mismatch","unauthenticated","authentication_required","password_change_required")) {
                triggered=false;waiting=false;throw error
            }
            // A transport failure can be a lost acceptance response. Only probe from here.
        } catch(_:Exception) {
            // Native network adapters may report IOException/NSError rather than RPC errors.
        }
    }
    /** Timeout preserves waiting; Retry calls waitForReady again, never apply. */
    @Throws(Exception::class)
    suspend fun waitForReady(attempts: Int = 150): Boolean = lock.withLock {
        require(attempts>0)
        val selected=selection ?: fail("invalid_params")
        if(!waiting) return@withLock true
        repeat(attempts) {
            try {
                val host=selected.items.firstOrNull { item -> item.componentId in setOf("server","server-desktop") }
                val version=runningVersion() // Also probes the selected authenticated NAS.
                val modules=api.modules()
                val modulesReady=selected.items.filter { item -> item.componentId in setOf("nvr","remote-downloader") }.all { item ->
                    modules.any { m -> m.id==item.componentId && m.activeVersion==m.installedVersion && m.activeVersion?.let { atLeast(it,item.targetVersion) }==true && m.state in setOf("running","available") }
                }
                val hubReady=selected.restart != NasRestartScope.HUB || modules.filter { it.installedVersion != null && it.state != "disabled" }.all {
                    it.activeVersion==it.installedVersion && it.state in setOf("running","available")
                }
                val fresh=selected.miniAppReleaseId?.let { id->api.checkMiniApp(id) } ?: api.checkServer()
                if((host==null || atLeast(version,host.targetVersion)) && modulesReady && hubReady && fresh.items.none { item -> selected.items.any { target -> target.componentId==item.componentId && (item.installedVersion==null || !atLeast(item.installedVersion,target.targetVersion)) } } && fresh.reason in setOf("ready","noCompatibleRelease")) {
                    waiting=false;return@withLock true
                }
            }catch(error:CancellationException){throw error}
            catch(error:ClientException){if(error.code in setOf("session_closed","identity_mismatch","unauthenticated","permission_denied","authentication_required","password_change_required")) throw error}
            catch(_:Exception) { /* Transport is unavailable during normal restart. */ }
            pause()
        }
        false
    }
}
