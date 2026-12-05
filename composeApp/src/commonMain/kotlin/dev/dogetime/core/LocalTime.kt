package dev.dogetime.core

/** How far the device's time zone is ahead of UTC at [epochMs] (negative when behind), daylight saving included. */
expect fun localUtcOffsetMs(epochMs: Long): Long
