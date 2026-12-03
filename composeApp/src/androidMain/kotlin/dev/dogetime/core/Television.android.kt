package dev.dogetime.core

import android.app.UiModeManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import dev.dogetime.AndroidApp

actual fun isTelevision(): Boolean {
    val context = AndroidApp.context
    val uiMode = context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
    if (uiMode?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION) return true
    if (context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)) return true
    // Debug builds: `adb shell setprop debug.chofo.tv 1` tries the TV interface on a phone.
    val debuggable = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    return debuggable && systemProperty("debug.chofo.tv") == "1"
}

private fun systemProperty(name: String): String? = try {
    Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, name) as? String
} catch (_: Exception) {
    null
}
