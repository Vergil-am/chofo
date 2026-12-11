package dev.dogetime.ui.watch

import dev.dogetime.core.MAX_COUNTED_BUFFER_BYTES
import dev.dogetime.core.TorrentProgress
import kotlin.test.Test
import kotlin.test.assertEquals

class TorrentStatusTest {
    private val mb = 1024L * 1024L

    @Test
    fun bufferIsSecondsOfVideoAtTheFilesBitrate() {
        // 2 GB over 2 h is ~291 KB/s: 15 s is ~4.3 MB, so the 5 MB floor applies.
        assertEquals(MIN_BUFFER_BYTES, bufferTarget(15, 120, 2_048 * mb))
        // 15 GB over 2 h is ~2.1 MB/s: 30 s is 64 MB.
        assertEquals(64 * mb, bufferTarget(30, 120, 15_360 * mb))
        // 60 GB over 1 h would want 1 GB: capped at what the torrent counts.
        assertEquals(MAX_COUNTED_BUFFER_BYTES, bufferTarget(60, 60, 61_440 * mb))
    }

    @Test
    fun bufferIsNeverMoreThanTheFile() {
        assertEquals(3 * mb, bufferTarget(15, 120, 3 * mb))
        assertEquals(MIN_BUFFER_BYTES, bufferTarget(15, 120, 0))
    }

    @Test
    fun runtimeIsReadFromTheDetailsText() {
        assertEquals(118, runtimeMinutes("118 min"))
        assertEquals(45, runtimeMinutes("45 min per episode"))
        assertEquals(null, runtimeMinutes(null))
        assertEquals(null, runtimeMinutes("0 min"))
        assertEquals(null, runtimeMinutes("unknown"))
    }

    @Test
    fun stats() {
        assertEquals("1 peer · 512 KB/s · 37%", torrentStats(TorrentProgress(peers = 1, downloadRate = 512 * 1024, progress = 0.374f)))
        assertEquals("12 peers · 2.5 MB/s · 100%", torrentStats(TorrentProgress(peers = 12, downloadRate = (2.5 * mb).toLong(), progress = 1f)))
        assertEquals("0 peers · 0 KB/s · 0%", torrentStats(TorrentProgress()))
    }
}
