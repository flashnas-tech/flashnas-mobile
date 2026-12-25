package com.hea.cli.mobile.diagnostics

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Process
import java.io.*
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.serialization.json.*

/** Own files only. No network, account dependency, exception message or raw system trace. */
class AndroidCrashDiagnostics private constructor(context: Context, brand: String, buildMode: String) {
    private val root = File(context.noBackupFilesDir, "mobile-client/app/diagnostics/crashes")
    private val entered = AtomicBoolean(false)
    private val info = context.packageManager.getPackageInfo(context.packageName, 0)
    private val metadata = listOf("android", info.versionName ?: "unknown",
        (if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()).toString(),
        brand, buildMode, Build.MANUFACTURER, Build.MODEL, Build.VERSION.RELEASE, Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown")
    private var emergency: DataOutputStream? = null
    private var emergencyFile: FileOutputStream? = null
    private val captureId = UUID.randomUUID().toString()
    private val installedAt = System.currentTimeMillis()

    private fun start(context: Context) {
        check(root.isDirectory || root.mkdirs())
        val pending = File(root, "pending.bin")
        if (pending.exists()) check(pending.renameTo(File(root, "import-${UUID.randomUUID()}.bin")))
        emergencyFile = FileOutputStream(pending)
        emergency = DataOutputStream(emergencyFile).also { out ->
            out.writeInt(1); out.writeUTF(captureId)
            metadata.forEach { out.writeUTF(it.take(160)) }; out.flush()
        }
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                if (entered.compareAndSet(false, true)) {
                    emergency?.let { out ->
                        out.writeLong(System.currentTimeMillis())
                        out.writeUTF(error.javaClass.name.take(160))
                        // No recursive cause/message/thread name. JVM handler is best effort, not signal safe.
                        val stack = error.stackTrace
                        out.writeInt(minOf(stack.size, CrashPolicy.maxFrames))
                        for (i in 0 until minOf(stack.size, CrashPolicy.maxFrames)) {
                            val frame = stack[i]
                            out.writeUTF(frame.className.take(160)); out.writeUTF(frame.methodName.take(160))
                            out.writeUTF(frame.fileName?.substringAfterLast('/')?.substringAfterLast('\\')?.take(160) ?: "")
                            out.writeInt(frame.lineNumber)
                        }
                        out.flush(); emergencyFile?.fd?.sync()
                    }
                }
            } catch (_: Throwable) {
                // Do not use the normal logger or recursively log a failure in crash handling.
            } finally {
                if (previous != null) previous.uncaughtException(thread, error)
                else { Process.killProcess(Process.myPid()); kotlin.system.exitProcess(10) }
            }
        }
        Thread({
            try {
                root.listFiles().orEmpty().filter { it.name.startsWith("import-") && it.extension == "bin" }.forEach { file ->
                    try { importEmergency(file) } catch (_: Exception) { /* torn record */ }
                    finally { file.delete() }
                }
                if (Build.VERSION.SDK_INT >= 30) importExits(context)
                prune()
            } catch (_: Exception) { /* diagnosis must not crash startup */ }
        }, "local-crash-import").start()
    }

    private fun importEmergency(file: File) {
        DataInputStream(FileInputStream(file)).use { input ->
            require(input.readInt() == 1)
            val id = input.readUTF(); val values = List(9) { input.readUTF() }
            val time = input.readLong(); val type = input.readUTF(); val count = input.readInt()
            require(count in 0..CrashPolicy.maxFrames)
            val frames = List(count) { buildJsonObject {
                put("class", input.readUTF()); put("method", input.readUTF()); put("file", input.readUTF())
                put("line", input.readInt())
            } }
            publish(buildJsonObject {
                listOf("platform", "appVersion", "build", "brand", "buildMode", "manufacturer", "model", "osVersion", "architecture").zip(values).forEach { (k,v) -> put(k,v) }
                put("reportId", id); put("source", "android_handler"); put("kind", "jvm_uncaught")
                put("occurredAtMs", time); put("receivedAtMs", System.currentTimeMillis())
                put("errorType", type); put("frames", JsonArray(frames))
            }.toString())
        }
    }

    @androidx.annotation.RequiresApi(30)
    private fun importExits(context: Context) {
        // Start boundary excludes historical records from before collection was installed.
        val boundary = File(root, "collection-start.txt")
        val since = boundary.takeIf { it.exists() }?.readText()?.toLongOrNull() ?: installedAt.also { boundary.writeText(it.toString()) }
        val cursorFile = File(root, "exits-through.txt")
        val cursor = cursorFile.takeIf { it.exists() }?.readText()?.toLongOrNull() ?: since
        var latest = cursor
        val manager = context.getSystemService(ActivityManager::class.java)
        val existing = root.listFiles().orEmpty().filter { it.extension == "json" }.mapNotNull {
            runCatching { Json.parseToJsonElement(it.readText()).jsonObject }.getOrNull()
        }
        for (exit in manager.getHistoricalProcessExitReasons(context.packageName, 0, 20)) {
            latest = maxOf(latest, exit.timestamp)
            if (exit.timestamp <= cursor || exit.timestamp < maxOf(since, System.currentTimeMillis() - CrashPolicy.retentionMillis)) continue
            val kind = when(exit.reason) {
                ApplicationExitInfo.REASON_CRASH -> "system_crash"
                ApplicationExitInfo.REASON_CRASH_NATIVE -> "native_crash"
                ApplicationExitInfo.REASON_ANR -> "anr"
                else -> continue
            }
            // Exit info lacks the historic app/OS version: never stamp current values onto it.
            if (exit.reason == ApplicationExitInfo.REASON_CRASH && existing.any {
                it["source"]?.jsonPrimitive?.content == "android_handler" &&
                    kotlin.math.abs((it["occurredAtMs"]?.jsonPrimitive?.longOrNull ?: 0) - exit.timestamp) < 2000
            }) continue
            val id = MessageDigest.getInstance("SHA-256").digest("${exit.timestamp}:${exit.reason}:${exit.pid}".toByteArray()).joinToString("") { "%02x".format(it) }
            publish(buildJsonObject {
                put("reportId", id); put("platform", "android"); put("source", "android_exit_info"); put("kind", kind)
                put("occurredAtMs", exit.timestamp); put("receivedAtMs", System.currentTimeMillis())
                put("manufacturer", metadata[5]); put("model", metadata[6]); put("architecture", metadata[8])
                put("errorType", "exit_${exit.reason}"); put("frames", JsonArray(emptyList()))
            }.toString())
        }
        val temporary = File(root, "exits-through.partial")
        temporary.writeText(latest.toString())
        check(temporary.renameTo(cursorFile))
    }

    private fun publish(raw: String) {
        val safe = CrashPolicy.normalize(raw) ?: return
        val id = Json.parseToJsonElement(safe).jsonObject["reportId"]!!.jsonPrimitive.content
        val target = File(root, "$id.json")
        if (target.exists()) return
        val temporary = File(root, "$id.partial")
        FileOutputStream(temporary).use { it.write(safe.toByteArray()); it.fd.sync() }
        check(temporary.renameTo(target))
    }

    private fun prune() {
        val files = root.listFiles().orEmpty().filter { it.extension == "json" }
        val rows = files.mapNotNull { file -> runCatching {
            val safe = CrashPolicy.normalize(file.readText()) ?: return@runCatching null
            CrashFile(file.name, file.length(), Json.parseToJsonElement(safe).jsonObject["receivedAtMs"]!!.jsonPrimitive.long)
        }.getOrNull() }
        val keep = CrashPolicy.keep(rows, System.currentTimeMillis()).toSet()
        files.filter { it.name !in keep }.forEach { it.delete() }
    }

    companion object {
        @Volatile private var instance: AndroidCrashDiagnostics? = null
        @Synchronized fun install(context: Context, brand: String, buildMode: String) {
            if (instance != null) return
            try { instance = AndroidCrashDiagnostics(context.applicationContext, brand, buildMode).also { it.start(context.applicationContext) } }
            catch (_: Exception) { /* local diagnostic unavailable; product continues */ }
        }
    }
}
