package dev.dogetime.core

/**
 * The height of the best picture the device's screen can show, in pixels: 1080 for a 1920x1080
 * monitor or a 1080x2400 phone (held sideways). The biggest screen counts when there are several.
 * Null when it can't be told.
 */
expect fun screenHeightPixels(): Int?
