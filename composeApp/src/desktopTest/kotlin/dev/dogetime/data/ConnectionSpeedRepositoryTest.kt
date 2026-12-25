package dev.dogetime.data

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import dev.dogetime.core.ConnectionKind
import dev.dogetime.core.SpeedSample
import dev.dogetime.core.SustainedSpeed
import dev.dogetime.core.TorrentSpeedMeter
import dev.dogetime.core.torrentSpeedSamples
import dev.dogetime.data.local.AppDatabase
import dev.dogetime.data.local.PreferenceEntity
import dev.dogetime.domain.ConnectionSpeed
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ConnectionSpeedRepositoryTest {
    private val db = Room.inMemoryDatabaseBuilder<AppDatabase>().setDriver(BundledSQLiteDriver()).setQueryCoroutineContext(Dispatchers.IO).build()
    private var kind = ConnectionKind.Other
    private var now = 0L
    private val speeds = ConnectionSpeedRepository(db.preferenceDao(), { kind }, { now })
    private val day = 24L * 60 * 60 * 1000

    @AfterTest
    fun tearDown() = db.close()

    private fun estimate(test: MeasuredSpeed?, vararg torrents: Pair<Long, Long>, now: Long = 20 * day) =
        estimateSpeed(test, torrents.map { (speed, at) -> MeasuredSpeed(speed, at, "t") }, now)

    @Test
    fun withoutATestTheLastTorrentsCount() {
        assertNull(estimate(null))
        assertEquals(ConnectionSpeed(900, isCertain = false), estimate(null, 100L to 1L, 900L to 2L))
        // The fast one came before a row of slow ones: the connection has slowed down.
        assertEquals(ConnectionSpeed(200, isCertain = true), estimate(null, 900L to 1L, 100L to 2L, 200L to 3L, 100L to 4L))
        assertNull(estimate(null, 900L to 1L, now = 31 * day))
    }

    @Test
    fun aTestSetsTheLevel() {
        val test = MeasuredSpeed(1_000, 20 * day)
        assertEquals(ConnectionSpeed(1_000, true), estimate(test))
        // Faster before the test: it has slowed down since. Faster after it: it can do that.
        assertEquals(ConnectionSpeed(1_000, true), estimate(test, 5_000L to 19 * day))
        assertEquals(ConnectionSpeed(5_000, true), estimate(test, 5_000L to 20 * day))
        // One slow torrent changes nothing, but torrents that never come near the test do.
        assertEquals(ConnectionSpeed(1_000, true), estimate(test, 100L to 19 * day))
        assertEquals(ConnectionSpeed(400, true), estimate(test, 100L to 17 * day, 200L to 18 * day, 100L to 19 * day))
        // An old test no longer counts.
        assertEquals(ConnectionSpeed(100, false), estimate(test, 100L to 19 * day, now = 21 * day))
    }

    @Test
    fun aTorrentPlayedAgainReplacesItsSpeed() = runBlocking {
        speeds.record(SpeedSample("a", 5_000))
        speeds.record(SpeedSample("a", 700))
        assertEquals(ConnectionSpeed(700, false), speeds.observe().first())
        speeds.recordTest(2_000)
        assertEquals(ConnectionSpeed(2_000, true), speeds.observe().first())
    }

    @Test
    fun mobileDataIsApart() = runBlocking {
        speeds.record(SpeedSample("a", 5_000))
        kind = ConnectionKind.Mobile
        assertNull(speeds.observe().first())
        speeds.record(SpeedSample("a", 700))
        assertEquals(ConnectionSpeed(700, false), speeds.observe().first())
    }

    @Test
    fun unreadableSavedSpeedsAreIgnored() = runBlocking {
        db.preferenceDao().upsert(PreferenceEntity("torrent_speeds_other", "?"))
        db.preferenceDao().upsert(PreferenceEntity("speed_test_other", "?"))
        assertNull(speeds.observe().first())
        speeds.record(SpeedSample("a", 700))
        assertEquals(ConnectionSpeed(700, false), speeds.observe().first())
    }

    @Test
    fun aBurstIsNotTheSpeed() {
        val sustained = SustainedSpeed(window = 3)
        assertEquals(listOf(null, null, 300L, null, null, 600L), listOf(0L, 900L, 0L, 0L, 900L, 900L).map(sustained::add))
    }

    @Test
    fun torrentsSideBySideCountTogetherAndAreSaved() = runBlocking {
        val keeping = launch(start = CoroutineStart.UNDISPATCHED) { speeds.keep(torrentSpeedSamples) }
        val a = TorrentSpeedMeter("a")
        val b = TorrentSpeedMeter("b")
        b.report(400)
        repeat(5) { a.report(1_000) }
        a.stop()
        b.stop()
        assertEquals(1_400, withTimeout(5_000) { speeds.observe().first { it != null } }?.bytesPerSecond)
        keeping.cancel()
    }
}
