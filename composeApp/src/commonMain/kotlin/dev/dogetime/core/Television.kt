package dev.dogetime.core

/**
 * Whether the app runs on a TV (Android TV, Google TV), driven by a remote instead of touch.
 * Read once at startup.
 */
expect fun isTelevision(): Boolean
