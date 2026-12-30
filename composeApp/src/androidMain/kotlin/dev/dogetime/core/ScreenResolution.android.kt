package dev.dogetime.core

import android.content.Context
import android.hardware.display.DisplayManager
import android.view.Display
import dev.dogetime.AndroidApp

/** From the display's modes, not its current size: TV boxes draw apps in 1080p on a 4K screen. */
actual fun screenHeightPixels(): Int? = runCatching {
    val manager = AndroidApp.context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
    manager.getDisplay(Display.DEFAULT_DISPLAY).supportedModes.maxOfOrNull { minOf(it.physicalWidth, it.physicalHeight) }
}.getOrNull()?.takeIf { it > 0 }
