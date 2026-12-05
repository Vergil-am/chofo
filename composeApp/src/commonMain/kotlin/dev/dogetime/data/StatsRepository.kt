package dev.dogetime.data

import dev.dogetime.core.localUtcOffsetMs
import dev.dogetime.data.local.ActivityDayDao
import dev.dogetime.data.local.ActivityDayEntity
import dev.dogetime.data.local.WatchLogDao
import dev.dogetime.data.local.WatchLogEntity
import dev.dogetime.domain.FinishedItem
import dev.dogetime.domain.MediaType
import dev.dogetime.domain.StatsSummary
import dev.dogetime.domain.recentDays
import dev.dogetime.domain.streakOf
import dev.dogetime.domain.watchStatsOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlin.time.Clock

/** The user's local calendar day at [epochMs], "YYYY-MM-DD". */
fun localIsoDate(epochMs: Long): String = isoDate(epochMs + localUtcOffsetMs(epochMs))

/**
 * The stats screen's data: what the user finished (the watch log) and the days they opened the
 * app (the streak). Days the account hasn't got yet are marked pending for sync.
 */
class StatsRepository(
    private val log: WatchLogDao,
    private val days: ActivityDayDao,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val today: (Long) -> String = ::localIsoDate,
) {
    /** Called when a day is counted for the first time, to send it to the account. */
    var onNewDay: () -> Unit = {}

    /** Counts today for the streak. True when today wasn't counted yet. */
    suspend fun recordToday(): Boolean {
        val added = days.insert(ActivityDayEntity(today(now()), pending = true)) != -1L
        if (added) onNewDay()
        return added
    }

    fun observe(): Flow<StatsSummary> = combine(log.observeAll(), days.observeDays()) { finished, opened ->
        val now = now()
        val today = today(now)
        StatsSummary(
            streak = streakOf(opened, today),
            watch = watchStatsOf(finished.mapNotNull { it.toDomain() }, now),
            recentDays = recentDays(opened, today, count = RECENT_DAYS),
        )
    }

    companion object {
        /** The activity grid: five weeks. */
        const val RECENT_DAYS = 35
    }
}

private fun WatchLogEntity.toDomain(): FinishedItem? {
    val mediaType = MediaType.entries.firstOrNull { it.name == type } ?: return null
    return FinishedItem(mediaType, id, title, posterUrl, season, episode, durationMs, finishedAt)
}
