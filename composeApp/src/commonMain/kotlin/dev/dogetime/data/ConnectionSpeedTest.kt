package dev.dogetime.data

import dev.dogetime.core.NetworkUse
import dev.dogetime.core.TorrentEnded
import dev.dogetime.core.isMeteredConnection
import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Clock
import kotlin.time.TimeSource

/**
 * Measures the connection in the background with a small download, so stream lists can say what
 * will play well: when the app starts, and again after a torrent, sooner if that one was slow
 * (was it the torrent, or the connection?). Never on metered connections such as mobile data,
 * while something plays or downloads, or when turned off in Settings.
 */
class ConnectionSpeedTest(
    private val speeds: ConnectionSpeedRepository,
    private val enabled: Flow<Boolean>,
    private val measure: suspend () -> Long?,
    private val inUse: StateFlow<Int> = NetworkUse.count,
    private val metered: () -> Boolean = ::isMeteredConnection,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    /** How long nothing must be playing before a test starts: switching streams is no pause. */
    private val quietMs: Long = 1_000,
) {
    private val oneAtATime = Mutex()

    /** Tests now, unless it was done moments ago (Android may restart the interface at any time). */
    suspend fun onLaunch() = test(MIN_GAP_MS)

    /** Tests after torrents that ended. Never returns while they keep coming. */
    suspend fun afterTorrents(ended: Flow<TorrentEnded>) = ended.collectLatest { torrent ->
        val expected = speeds.observe().first()?.bytesPerSecond
        val last = torrent.lastBytesPerSecond
        val wasSlow = expected != null && last != null && last < minOf(expected, PLENTY) / 2
        test(if (wasSlow) MIN_GAP_AFTER_SLOW_MS else MIN_GAP_MS)
    }

    private suspend fun test(minGapMs: Long) = oneAtATime.withLock {
        try {
            var done = false
            while (!done) {
                inUse.first { it == 0 }
                delay(quietMs)
                if (inUse.value > 0) continue
                val last = speeds.lastTestAt()
                if (!enabled.first() || metered() || (last != null && now() - last in 0 until minGapMs)) return@withLock
                done = measureUnlessDisturbed()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Offline, most likely: the estimate goes on with what's known.
            println("The connection speed test failed: ${e.message}")
        }
    }

    /** Returns false if something started playing meanwhile, which makes room for it and drops the test. */
    private suspend fun measureUnlessDisturbed(): Boolean = coroutineScope {
        val measuring = async { measure() }
        val disturbed = async { inUse.first { it > 0 } }
        val finished = select {
            measuring.onAwait { result ->
                result?.takeIf { it > 0 && !metered() }?.let { speeds.recordTest(it) }
                true
            }
            disturbed.onAwait { false }
        }
        measuring.cancel()
        disturbed.cancel()
        finished
    }

    private companion object {
        /** 48 Mbit/s, enough for nearly any video: on faster connections, a torrent at half of this isn't slow. */
        const val PLENTY = 6_000_000L
        const val MIN_GAP_MS = 10 * 60_000L
        const val MIN_GAP_AFTER_SLOW_MS = 60_000L
    }
}

/** Cloudflare's public speed test. It refuses many sizes above 10 MB. */
private const val TEST_BYTES = 10_000_000
private const val TEST_URL = "https://speed.cloudflare.com/__down?bytes=$TEST_BYTES"
private const val TEST_MS = 3_000L

/** Downloads up to 10 MB for at most 3 seconds. Returns the speed in bytes per second, or null if too little came. */
internal suspend fun measureDownloadSpeed(client: HttpClient): Long? =
    client.prepareGet(TEST_URL) {
        header(HttpHeaders.AcceptEncoding, "identity") // the file is all zeros, which would compress to nothing
        timeout { connectTimeoutMillis = 10_000; socketTimeoutMillis = 10_000 }
    }.execute { response ->
        val channel = response.bodyAsChannel()
        val start = TimeSource.Monotonic.markNow()
        val arrived = mutableListOf<Arrived>()
        withTimeoutOrNull(TEST_MS) {
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val read = channel.readAvailable(buffer)
                if (read < 0) break
                total += read
                arrived += Arrived(start.elapsedNow().inWholeMicroseconds, total)
            }
        }
        speedOf(arrived)
    }

/** [total] bytes had arrived after [micros]. */
internal data class Arrived(val micros: Long, val total: Long)

/** The speed of the second half when that's faster than all of it: connections take a moment to get going. */
internal fun speedOf(arrived: List<Arrived>): Long? {
    val first = arrived.firstOrNull() ?: return null
    val last = arrived.last()
    fun since(from: Arrived): Long? {
        val micros = last.micros - from.micros
        return if (micros <= 0 || last.total == from.total) null else (last.total - from.total) * 1_000_000 / micros
    }
    val half = arrived.first { it.total - first.total >= (last.total - first.total) / 2 }
    return listOfNotNull(since(first), since(half)).maxOrNull()
}
