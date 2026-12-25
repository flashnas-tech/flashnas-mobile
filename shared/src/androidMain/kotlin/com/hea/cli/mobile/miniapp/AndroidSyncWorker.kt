package com.hea.cli.mobile.miniapp

import android.content.Context
import androidx.work.*
import com.hea.cli.common.scope.*
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.task.AndroidTaskScheduler
import kotlinx.coroutines.sync.Mutex
import java.util.concurrent.TimeUnit

/** A single foreground/worker handoff. A group can own an engine under a different scope. */
internal object AndroidSyncWindows {
    val window = Mutex()
    fun schedule(context:Context,scope:AccountScope) {
        val data=workDataOf("device" to scope.server.deviceId,"user" to scope.userId)
        val periodic=PeriodicWorkRequestBuilder<AndroidSyncWorker>(15,TimeUnit.MINUTES)
            .setInputData(data).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            AndroidTaskScheduler.scopeTag(scope)+"-sync",ExistingPeriodicWorkPolicy.KEEP,periodic)
    }
}
/** Short system-scheduled windows. No promise of a fixed background wake time. */
class AndroidSyncWorker(context:Context,parameters:WorkerParameters):CoroutineWorker(context,parameters) {
    override suspend fun doWork():Result {
        val scope=try{AccountScope(ServerIdentity(requireNotNull(inputData.getString("device"))),requireNotNull(inputData.getString("user")))}catch(_:Exception){return Result.failure()}
        val runtime=(applicationContext as? AndroidClientApplication)?.client ?: return Result.failure()
        return if(runtime.runSyncWindow(scope))Result.success() else Result.retry()
    }
}
