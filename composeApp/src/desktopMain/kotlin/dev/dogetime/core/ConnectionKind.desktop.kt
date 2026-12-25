package dev.dogetime.core

actual fun connectionKind(): ConnectionKind = ConnectionKind.Other

actual fun isMeteredConnection(): Boolean = false
