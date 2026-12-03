package dev.dogetime.core

import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import dev.dogetime.AndroidApp

/**
 * Android 12+ phones and tablets show the system splash screen, which plays the logo's animation
 * (`splash_icon.xml`). TVs don't: Google TV starts apps without a splash screen, so the app plays
 * it itself there. (A real TV only: the `debug.chofo.tv` switch doesn't change the system's splash.)
 */
actual val systemPlaysStartupAnimation: Boolean
    get() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        val context = AndroidApp.context
        val uiMode = context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
        val tv = uiMode?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
        return !tv
    }
