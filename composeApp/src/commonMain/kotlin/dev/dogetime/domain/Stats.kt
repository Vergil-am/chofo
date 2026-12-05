package dev.dogetime.domain

/** A movie or episode the user finished, from the watch log. */
data class FinishedItem(
    val type: MediaType,
    val id: Int,
    val title: String,
    val posterUrl: String?,
    val season: Int?,
    val episode: Int?,
    val durationMs: Long,
    val finishedAt: Long,
) {
    val isEpisode: Boolean get() = season != null && episode != null
}

/** The daily streak: consecutive days with the app opened, on any of the user's devices. */
data class Streak(
    /** Days in a row up to today, or up to yesterday while today isn't counted yet. */
    val current: Int,
    val best: Int,
    val totalDays: Int,
    val openedToday: Boolean,
)

/** A show (or anime) and how many of its episodes the user finished. */
data class TopShow(val type: MediaType, val id: Int, val title: String, val posterUrl: String?, val episodes: Int)

data class WatchStats(
    /** Movies, and anime films. */
    val movies: Int,
    val episodes: Int,
    /** Shows with at least one finished episode. */
    val shows: Int,
    /** The running time of everything finished. */
    val watchedMs: Long,
    /** Movies and episodes finished in the last 7 days. */
    val lastSevenDays: Int,
    val topShows: List<TopShow>,
)

data class DayActivity(val day: String, val opened: Boolean)

data class StatsSummary(val streak: Streak, val watch: WatchStats, val recentDays: List<DayActivity>)

/** The streak from the days the app was opened ("YYYY-MM-DD"), seen from [today]. */
fun streakOf(days: Collection<String>, today: String): Streak {
    val opened = days.mapNotNull(::epochDayOf).toSortedSet()
    val todayN = epochDayOf(today) ?: return Streak(0, 0, opened.size, false)
    var best = 0
    var run = 0
    var previous: Long? = null
    for (day in opened) {
        run = if (previous != null && day == previous + 1) run + 1 else 1
        best = maxOf(best, run)
        previous = day
    }
    // Today isn't over: a streak that reached yesterday is still alive.
    var day = when {
        todayN in opened -> todayN
        todayN - 1 in opened -> todayN - 1
        else -> return Streak(0, best, opened.size, false)
    }
    var current = 0
    while (day in opened) {
        current++
        day--
    }
    return Streak(current, best, opened.size, todayN in opened)
}

/** The last [count] days up to [today], oldest first, with whether the app was opened on each. */
fun recentDays(days: Collection<String>, today: String, count: Int): List<DayActivity> {
    val todayN = epochDayOf(today) ?: return emptyList()
    val opened = days.toSet()
    return (count - 1 downTo 0).map { back ->
        val day = isoDay(todayN - back)
        DayActivity(day, day in opened)
    }
}

/** What the user has finished, as of [now]. */
fun watchStatsOf(items: List<FinishedItem>, now: Long, topCount: Int = 5): WatchStats {
    val episodes = items.filter { it.isEpisode }
    val byShow = episodes.groupBy { it.type to it.id }
    val topShows = byShow.values
        .sortedWith(compareByDescending<List<FinishedItem>> { it.size }.thenByDescending { list -> list.maxOf { it.finishedAt } })
        .take(topCount)
        .map { list ->
            val latest = list.maxBy { it.finishedAt }
            TopShow(latest.type, latest.id, latest.title, latest.posterUrl, list.size)
        }
    return WatchStats(
        movies = items.count { !it.isEpisode },
        episodes = episodes.size,
        shows = byShow.size,
        watchedMs = items.sumOf { it.durationMs },
        lastSevenDays = items.count { it.finishedAt >= now - 7 * DAY_MS },
        topShows = topShows,
    )
}

private const val DAY_MS = 86_400_000L

/** Days since 1970-01-01 for "YYYY-MM-DD", or null if it isn't one. */
fun epochDayOf(iso: String): Long? {
    if (iso.length != 10 || iso[4] != '-' || iso[7] != '-') return null
    val y = iso.substring(0, 4).toLongOrNull() ?: return null
    val m = iso.substring(5, 7).toLongOrNull() ?: return null
    val d = iso.substring(8, 10).toLongOrNull() ?: return null
    if (m !in 1..12 || d !in 1..31) return null
    // Howard Hinnant's days_from_civil.
    val year = if (m <= 2) y - 1 else y
    val era = year.floorDiv(400)
    val yoe = year - era * 400
    val doy = (153 * (if (m > 2) m - 3 else m + 9) + 2) / 5 + d - 1
    val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
    return era * 146_097 + doe - 719_468
}

/** "YYYY-MM-DD" for a day number since 1970-01-01. */
fun isoDay(epochDay: Long): String = dev.dogetime.data.isoDate(epochDay * DAY_MS)
