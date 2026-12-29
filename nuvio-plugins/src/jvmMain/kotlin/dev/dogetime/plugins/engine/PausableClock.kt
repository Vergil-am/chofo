package dev.dogetime.plugins.engine

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

/**
 * The time a plugin run has used. It stands still while the user is busy with a site's check, so
 * neither the run's limit nor the timers plugins put on their own requests end while they do it.
 */
internal class PausableClock(private val nanoTime: () -> Long = System::nanoTime) {
    private val start = nanoTime()
    private var pausedNanos = 0L
    private var pausedAt = 0L
    private val pauses = MutableStateFlow(0)

    private fun elapsedMs(): Long = synchronized(this) {
        val now = if (pauses.value > 0) pausedAt else nanoTime()
        (now - start - pausedNanos) / 1_000_000
    }

    suspend fun <T> paused(block: suspend () -> T): T {
        synchronized(this) { if (pauses.value++ == 0) pausedAt = nanoTime() }
        try {
            return block()
        } finally {
            synchronized(this) { if (--pauses.value == 0) pausedNanos += nanoTime() - pausedAt }
        }
    }

    suspend fun sleep(ms: Long) {
        if (ms <= 0) return
        val end = elapsedMs() + ms
        while (true) {
            pauses.first { it == 0 }
            val left = end - elapsedMs()
            if (left <= 0) return
            delay(left)
        }
    }
}
