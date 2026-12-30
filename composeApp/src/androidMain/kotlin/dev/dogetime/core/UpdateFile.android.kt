package dev.dogetime.core

import android.os.Build

actual fun updateFile(): UpdateFile = UpdateFile(".apk", Build.SUPPORTED_ABIS.toList())
