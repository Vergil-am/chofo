package dev.dogetime.core

import java.util.concurrent.ConcurrentHashMap

/**
 * Measures while [torrent] (its info hash) plays or downloads: [report] its speed every second,
 * then [stop], also once it has everything (its speed then says nothing). Reports after are ignored.
 */
internal class TorrentSpeedMeter(private val torrent: String) {
    private enum class State { New, Running, Stopped }

    private val sustained = SustainedSpeed()
    private var state = State.New

    @Synchronized
    fun report(bytesPerSecond: Long) {
        if (state == State.Stopped) return
        if (state == State.New) {
            state = State.Running
            NetworkUse.begin()
        }
        running[torrent] = bytesPerSecond
        // Torrents running side by side share the connection, so its speed is what they get together.
        sustained.add(running.values.sum())?.let { torrentSpeedSamples.tryEmit(SpeedSample(torrent, it)) }
    }

    @Synchronized
    fun stop() {
        val wasRunning = state == State.Running
        state = State.Stopped
        if (!wasRunning) return
        running.remove(torrent)
        NetworkUse.end()
        torrentsEnded.tryEmit(TorrentEnded(sustained.current))
    }

    private companion object {
        /** The latest speed of every running torrent. */
        val running = ConcurrentHashMap<String, Long>()
    }
}
