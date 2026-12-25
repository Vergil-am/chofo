package dev.dogetime.core

import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** A speed all running torrents together kept up for some seconds while [torrent] (its info hash) ran. */
data class SpeedSample(val torrent: String, val bytesPerSecond: Long)

/** A torrent stopped, or has everything it was after. [lastBytesPerSecond] is null when it barely ran. */
data class TorrentEnded(val lastBytesPerSecond: Long?)

/** Speeds the torrent engine measures while playing and downloading, for `ConnectionSpeedRepository` to keep. */
val torrentSpeedSamples = MutableSharedFlow<SpeedSample>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)

/** For `ConnectionSpeedTest`, which checks the connection after a slow torrent. */
val torrentsEnded = MutableSharedFlow<TorrentEnded>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)

/** What's playing or downloading now, which a speed test must not disturb (nor be slowed by). */
object NetworkUse {
    private val _count = MutableStateFlow(0)
    val count: StateFlow<Int> = _count

    fun begin() = _count.update { it + 1 }
    fun end() = _count.update { it - 1 }

    /** In use until [job] ends. */
    fun until(job: Job) {
        begin()
        job.invokeOnCompletion { end() }
    }
}

/** Averages the last [window] readings, so a short burst doesn't count as the speed. */
internal class SustainedSpeed(private val window: Int = 5) {
    private val readings = ArrayDeque<Long>()
    private var best = 0L

    /** The average now, or null before there are enough readings. */
    val current: Long? get() = if (readings.size < window) null else readings.sum() / window

    /** Adds a reading. Returns the average when it's clearly (a tenth) better than the best so far. */
    fun add(bytesPerSecond: Long): Long? {
        readings.addLast(bytesPerSecond)
        if (readings.size > window) readings.removeFirst()
        val average = current ?: return null
        if (average <= best + best / 10) return null
        best = average
        return average
    }
}
