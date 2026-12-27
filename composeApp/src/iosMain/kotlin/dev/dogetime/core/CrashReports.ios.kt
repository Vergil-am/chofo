package dev.dogetime.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

// Not set up on iOS.
actual object CrashReports {
    actual val isAvailable: Boolean = false
    actual val enabled: StateFlow<Boolean> = MutableStateFlow(false)
    actual fun setEnabled(enabled: Boolean) = Unit
    actual fun recordError(error: Throwable, area: String, kind: String?, oncePerDay: Boolean) = Unit
    actual fun recordDuration(operation: String, name: String, millis: Long, succeeded: Boolean) = Unit
    actual fun step(name: String) = Unit
}
