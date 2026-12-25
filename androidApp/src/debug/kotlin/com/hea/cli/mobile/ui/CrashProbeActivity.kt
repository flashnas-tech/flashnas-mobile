package com.hea.cli.mobile.ui

/** Debug-only fault injection. Never included in release; emulator devices only. */
class CrashProbeActivity : android.app.Activity() {
    override fun onCreate(state: android.os.Bundle?) {
        super.onCreate(state)
        if (!(android.os.Build.FINGERPRINT.contains("generic") || android.os.Build.MODEL.contains("sdk"))) { finish(); return }
        val fault = { throw IllegalStateException("CRASH_PRIVATE_SENTINEL phone=15500001111 token=secret https://private.invalid/file") }
        when(intent.getStringExtra("mode")) {
            "main" -> android.os.Handler(mainLooper).post { fault() }
            "worker" -> Thread({ fault() }, "CRASH_PRIVATE_SENTINEL").start()
            "handled" -> { try { fault() } catch (_: IllegalStateException) { }; finish() }
            "native" -> android.os.Process.sendSignal(android.os.Process.myPid(), 11)
            else -> finish()
        }
    }
}
