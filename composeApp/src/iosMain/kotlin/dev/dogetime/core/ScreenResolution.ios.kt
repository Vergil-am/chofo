package dev.dogetime.core

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.UIKit.UIScreen

@OptIn(ExperimentalForeignApi::class)
actual fun screenHeightPixels(): Int? =
    UIScreen.mainScreen.nativeBounds.useContents { minOf(size.width, size.height).toInt() }.takeIf { it > 0 }
