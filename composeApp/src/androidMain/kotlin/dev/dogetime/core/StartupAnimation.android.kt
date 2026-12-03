package dev.dogetime.core

import android.os.Build

actual val systemPlaysStartupAnimation: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
