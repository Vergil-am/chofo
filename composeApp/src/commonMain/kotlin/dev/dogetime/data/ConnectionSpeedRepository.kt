package dev.dogetime.data

import dev.dogetime.core.ConnectionKind
import dev.dogetime.core.SpeedSample
import dev.dogetime.core.connectionKind
import dev.dogetime.data.local.PreferenceDao
import dev.dogetime.data.local.PreferenceEntity
import dev.dogetime.domain.ConnectionSpeed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.time.Clock

/** A speed measured [at] a time, in epoch milliseconds: a torrent's (its info hash), or a speed test's. */
@Serializable
internal data class MeasuredSpeed(val bytesPerSecond: Long, val at: Long, val torrent: String? = null)

/**
 * Remembers the last speed test and how fast the last few torrents ran, apart for mobile data and
 * other connections, and estimates from them how fast torrents can run now (see [estimateSpeed]).
 */
class ConnectionSpeedRepository(
    private val dao: PreferenceDao,
    private val kind: () -> ConnectionKind = ::connectionKind,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    /** The speed of the connection in use when collection starts, or null before anything was measured on it. */
    fun observe(): Flow<ConnectionSpeed?> = flow {
        val kind = kind()
        emitAll(
            combine(dao.observe(testKey(kind)), dao.observe(torrentsKey(kind))) { test, torrents ->
                estimateSpeed(parseTest(test), parseTorrents(torrents), now())
            }.distinctUntilChanged(),
        )
    }

    /** When this connection was last tested, or null if never. */
    internal suspend fun lastTestAt(): Long? = parseTest(dao.observe(testKey(kind())).first())?.at

    internal suspend fun recordTest(bytesPerSecond: Long) =
        dao.upsert(PreferenceEntity(testKey(kind()), Json.encodeToString(MeasuredSpeed(bytesPerSecond, now()))))

    /** Saves each of [samples]. Never returns while they keep coming. */
    suspend fun keep(samples: Flow<SpeedSample>) = samples.collect { sample ->
        try {
            record(sample)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            println("Saving the connection speed failed: ${e.message}")
        }
    }

    /** One entry per torrent, newest last: playing one again replaces its speed, which may be lower now. */
    internal suspend fun record(sample: SpeedSample) {
        if (sample.bytesPerSecond <= 0) return
        val key = torrentsKey(kind())
        val others = parseTorrents(dao.observe(key).first()).filter { it.torrent != sample.torrent }
        val kept = (others + MeasuredSpeed(sample.bytesPerSecond, now(), sample.torrent)).takeLast(MAX_TORRENTS)
        dao.upsert(PreferenceEntity(key, Json.encodeToString(kept)))
    }

    private fun parseTest(saved: String?): MeasuredSpeed? =
        saved?.let { runCatching { Json.decodeFromString<MeasuredSpeed>(it) }.getOrNull() }

    private fun parseTorrents(saved: String?): List<MeasuredSpeed> =
        saved?.let { runCatching { Json.decodeFromString<List<MeasuredSpeed>>(it) }.getOrNull() }.orEmpty()

    private fun testKey(kind: ConnectionKind) = "speed_test_${kind.name.lowercase()}"

    private fun torrentsKey(kind: ConnectionKind) = "torrent_speeds_${kind.name.lowercase()}"

    private companion object {
        const val MAX_TORRENTS = 10
    }
}

private const val DAY_MS = 24L * 60 * 60 * 1000
private const val TORRENT_MAX_AGE_MS = 30 * DAY_MS

/** This many torrents say something about the connection, not only about themselves. */
private const val ENOUGH_TORRENTS = 3

/**
 * How fast torrents can run now, from the last [test] and the last [torrents] (newest last).
 *
 * A test of the last day sets the level, so that an earlier, faster time doesn't hide a slowdown;
 * a torrent that did better since raises it. When enough torrents were measured and none came near
 * the test, the provider may be slowing torrents down: then it's at most twice the best of them.
 *
 * Without such a test, it's the best of the last few torrents: one slow torrent says little, a
 * row of them does.
 */
internal fun estimateSpeed(test: MeasuredSpeed?, torrents: List<MeasuredSpeed>, now: Long): ConnectionSpeed? {
    val recent = torrents.filter { now - it.at < TORRENT_MAX_AGE_MS }
    val enough = recent.size >= ENOUGH_TORRENTS
    if (test == null || now - test.at >= DAY_MS) {
        val best = recent.takeLast(ENOUGH_TORRENTS).maxOfOrNull { it.bytesPerSecond } ?: return null
        return ConnectionSpeed(best, isCertain = enough)
    }
    val since = recent.filter { it.at >= test.at }.maxOfOrNull { it.bytesPerSecond } ?: 0
    val speed = maxOf(test.bytesPerSecond, since)
    val limit = if (enough) recent.maxOf { it.bytesPerSecond } * 2 else Long.MAX_VALUE
    return ConnectionSpeed(minOf(speed, limit), isCertain = true)
}
