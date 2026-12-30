package dev.dogetime.core

import java.awt.GraphicsEnvironment

actual fun screenHeightPixels(): Int? = runCatching {
    GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices
        .mapNotNull { it.displayMode }
        .maxOfOrNull { minOf(it.width, it.height) }
}.getOrNull()?.takeIf { it > 0 }
