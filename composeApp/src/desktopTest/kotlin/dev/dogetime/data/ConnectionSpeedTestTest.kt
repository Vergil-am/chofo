package dev.dogetime.data

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import dev.dogetime.core.ConnectionKind
import dev.dogetime.core.TorrentEnded
import dev.dogetime.data.local.AppDatabase
import dev.dogetime.domain.ConnectionSpeed
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpTimeout
import io.ktor.utils.io.writeFully
import io.ktor.utils.io.writer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConnectionSpeedTestTest {
    private val db = Room.inMemoryDatabaseBuilder<AppDatabase>().setDriver(BundledSQLiteDriver()).setQueryCoroutineContext(Dispatchers.IO).build()
    private var now = 1_000_000_000L
    private val speeds = ConnectionSpeedRepository(db.preferenceDao(), { ConnectionKind.Other }, { now })
    private val enabled = MutableStateFlow(true)
    private val inUse = MutableStateFlow(0)
    private var metered = false
    private var runs = 0
    private var measure: suspend () -> Long? = { 1_000 }
    private val test = ConnectionSpeedTest(speeds, enabled, { runs++; measure() }, inUse, { metered }, { now }, quietMs = 10)

    @AfterTest
    fun tearDown() = db.close()

    @Test
    fun testsAtLaunchButNotAgainRightAway() = runBlocking {
        test.onLaunch()
        assertEquals(ConnectionSpeed(1_000, true), speeds.observe().first())
        now += 9 * 60_000
        test.onLaunch()
        assertEquals(1, runs)
        now += 2 * 60_000
        measure = { 300 }
        test.onLaunch()
        assertEquals(ConnectionSpeed(300, true), speeds.observe().first(), "it has slowed down")
    }

    @Test
    fun notWhenTurnedOffOrMetered() = runBlocking {
        enabled.value = false
        test.onLaunch()
        enabled.value = true
        metered = true
        test.onLaunch()
        assertEquals(0, runs)
    }

    @Test
    fun aSlowTorrentIsCheckedSooner() = runBlocking {
        test.onLaunch()
        now += 2 * 60_000
        test.afterTorrents(flowOf(TorrentEnded(900)))
        test.afterTorrents(flowOf(TorrentEnded(null)))
        assertEquals(1, runs)
        test.afterTorrents(flowOf(TorrentEnded(100)))
        assertEquals(2, runs)
        now += 30_000
        test.afterTorrents(flowOf(TorrentEnded(100)))
        assertEquals(2, runs)
    }

    @Test
    fun onAFastConnectionOrdinaryTorrentsArentSlow() = runBlocking {
        measure = { 60_000_000 }
        test.onLaunch()
        now += 2 * 60_000
        test.afterTorrents(flowOf(TorrentEnded(4_000_000)))
        assertEquals(1, runs)
        test.afterTorrents(flowOf(TorrentEnded(1_000_000)))
        assertEquals(2, runs)
    }

    @Test
    fun aSlowDownloadIsStoppedAfterThreeSeconds() = runBlocking {
        val client = HttpClient(MockEngine {
            respond(
                CoroutineScope(Dispatchers.IO).writer {
                    while (true) {
                        channel.writeFully(ByteArray(20_000))
                        channel.flush()
                        delay(50)
                    }
                }.channel,
            )
        }) { install(HttpTimeout) }
        val start = System.nanoTime()
        val speed = measureDownloadSpeed(client)!!
        val seconds = (System.nanoTime() - start) / 1e9
        assertTrue(seconds in 2.5..6.0, "$seconds s")
        assertTrue(speed in 200_000..450_000, "$speed B/s, sent at 400,000 at most")
        client.close()
    }

    @Test
    fun waitsWhileSomethingPlaysAndMakesRoomForIt() = runBlocking {
        inUse.value = 1
        measure = { if (runs == 1) CompletableDeferred<Long>().await() else 1_000 }
        val job = launch(Dispatchers.Default) { test.onLaunch() }
        delay(100)
        assertEquals(0, runs)
        inUse.value = 0
        withTimeout(5_000) { while (runs == 0) delay(5) }
        inUse.value = 1 // dropped...
        delay(100)
        assertNull(speeds.observe().first())
        inUse.value = 0 // ...and done again after.
        withTimeout(5_000) { job.join() }
        assertEquals(2, runs)
        assertEquals(ConnectionSpeed(1_000, true), speeds.observe().first())
    }

    @Test
    fun aFailedTestChangesNothing() = runBlocking {
        measure = { error("offline") }
        test.onLaunch()
        assertNull(speeds.observe().first())
    }

    @Test
    fun aSlowStartDoesntCount() {
        assertNull(speedOf(emptyList()))
        assertNull(speedOf(listOf(Arrived(5, 100))))
        // 500 bytes in the first two seconds, 500 in the third.
        assertEquals(500, speedOf(listOf(Arrived(0, 0), Arrived(2_000_000, 500), Arrived(3_000_000, 1_000))))
    }
}
