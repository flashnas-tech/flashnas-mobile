package com.hea.cli.mobile.app

import android.app.Application
import androidx.work.Configuration
import com.hea.cli.mobile.media.AndroidMediaHost
import com.hea.cli.mobile.task.AndroidTaskNotifications
import com.hea.cli.mobile.task.AndroidTaskWorkerFactory

/** Brand shells subclass this and install wire adapters after constructing the runtime. */
open class AndroidClientApplication : Application(), Configuration.Provider, AndroidMediaHost {
    /** SDK hosts without a legal flow retain responsibility for their own network policy. */
    protected open val legalRequirements: List<LegalRequirement>? = null
    protected open val legalConfiguration: AndroidLegalConfiguration? = null
    val client: AndroidClientRuntime by lazy { AndroidClientRuntime(this, legalRequirements, legalConfiguration) }
    override val workManagerConfiguration: Configuration get() = Configuration.Builder().setWorkerFactory(AndroidTaskWorkerFactory(client)).build()
    override fun activePlayback() = client.activePlayback()
    override fun onLowMemory() { super.onLowMemory(); client.storagePressure() }
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL || level >= android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
            client.storagePressure()
    }
    override fun onCreate() {
        super.onCreate()
        // At process creation there is no live in-process owner of a previous execution card.
        // Do this once, never on Activity recreation or when another account resource opens.
        getSystemService(android.app.NotificationManager::class.java)
            ?.let { AndroidTaskNotifications.clearPreviousProcess(it) }
        androidx.core.content.ContextCompat.registerReceiver(this, object : android.content.BroadcastReceiver() {
            override fun onReceive(context: android.content.Context, intent: android.content.Intent) { client.storagePressure() }
        }, android.content.IntentFilter(android.content.Intent.ACTION_DEVICE_STORAGE_LOW), androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            private val started = mutableSetOf<android.app.Activity>()
            override fun onActivityStarted(activity: android.app.Activity) { started.add(activity); client.foreground(true) }
            override fun onActivityStopped(activity: android.app.Activity) {
                started.remove(activity)
                if (started.isEmpty()) client.foreground(false)
            }
            override fun onActivityCreated(activity: android.app.Activity, state: android.os.Bundle?) { }
            override fun onActivityResumed(activity: android.app.Activity) { }
            override fun onActivityPaused(activity: android.app.Activity) { }
            override fun onActivitySaveInstanceState(activity: android.app.Activity, state: android.os.Bundle) { }
            override fun onActivityDestroyed(activity: android.app.Activity) { started.remove(activity) }
        })
    }
}
