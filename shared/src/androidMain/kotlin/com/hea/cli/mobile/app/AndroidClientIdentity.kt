package com.hea.cli.mobile.app

import android.content.Context
import java.util.UUID

/** Installation identity, distinct from the remote NAS deviceId and Android hardware identifiers. */
internal object AndroidClientIdentity {
    @Synchronized fun get(context: Context): String {
        val preferences = context.getSharedPreferences("mobile-device", Context.MODE_PRIVATE)
        return preferences.getString("deviceId", null) ?: UUID.randomUUID().toString().also {
            check(preferences.edit().putString("deviceId", it).commit()) { "device_identity_save_failed" }
        }
    }
}
