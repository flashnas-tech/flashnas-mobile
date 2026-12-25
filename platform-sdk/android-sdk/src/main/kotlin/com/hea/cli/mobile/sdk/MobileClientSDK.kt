package com.hea.cli.mobile.sdk

import android.content.Context
import com.hea.cli.mobile.app.AndroidClientRuntime

/** Platform SDK entry; retain one instance per application, then use runtime lifecycle APIs. */
class MobileClientSDK(context: Context) {
    val runtime = AndroidClientRuntime(context.applicationContext)
}
