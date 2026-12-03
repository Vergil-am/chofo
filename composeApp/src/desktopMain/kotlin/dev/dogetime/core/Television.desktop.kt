package dev.dogetime.core

/** `CHOFO_TV=1` previews the TV interface on desktop, where the arrow keys stand in for a remote. */
actual fun isTelevision(): Boolean = System.getenv("CHOFO_TV") == "1"
