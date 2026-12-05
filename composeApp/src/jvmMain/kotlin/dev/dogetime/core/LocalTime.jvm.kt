package dev.dogetime.core

import java.util.TimeZone

actual fun localUtcOffsetMs(epochMs: Long): Long = TimeZone.getDefault().getOffset(epochMs).toLong()
