package com.hea.cli.mobile.backup

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import com.hea.cli.mobile.network.AndroidNetworkMonitor
import com.hea.cli.mobile.task.NetworkRequirement

/** Runs before scanning/probing as well as worker checks before streaming. */
class AndroidBackupConditions(context: Context, private val networks: AndroidNetworkMonitor, private val logger: com.hea.cli.common.logging.Logger? = null) {
    private val context = context.applicationContext
    private var lastDecision: String? = null
    suspend fun allows(policy: BackupPolicy): Boolean {
        val reason = blockReason(policy)
        synchronized(this) {
            if (reason != lastDecision) {
                lastDecision = reason
                logger?.info("backup.conditions", mapOf("code" to reason, "allowed" to (reason == "allowed").toString()))
            }
        }
        return reason == "allowed"
    }
    private suspend fun blockReason(policy: BackupPolicy): String {
        val condition = policy.conditions
        val state = networks.current()
        if (!state.internetAvailable && !state.localNetworkAvailable) return "network_unavailable"
        if (condition.network == NetworkRequirement.WIFI_ONLY && !networks.hasWifi()) return "wifi_required"
        val unmetered = !networks.isMetered(false) || state.localNetworkAvailable && !networks.isMetered(true)
        if ((condition.network == NetworkRequirement.UNMETERED || !policy.transferLimits.allowMeteredNetwork) && !unmetered) return "unmetered_required"
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        if (condition.chargingOnly && (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) == 0) return "charging_required"
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        if (condition.minimumBatteryPercent?.let { level < 0 || scale <= 0 || level * 100 / scale < it } == true) return "battery_required"
        return if (!condition.onlyWhenIdle || context.getSystemService(PowerManager::class.java).isDeviceIdleMode) "allowed" else "idle_required"
    }
}
