package dev.dogetime.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class StatsTest {

    @Test
    fun dayNumbersRoundTrip() {
        assertEquals(0L, epochDayOf("1970-01-01"))
        assertEquals("2024-02-29", isoDay(epochDayOf("2024-02-29")!!))
        assertEquals(epochDayOf("2026-03-01")!! - 1, epochDayOf("2026-02-28"))
        assertNull(epochDayOf("2026-13-01"))
        assertNull(epochDayOf("26-1-1"))
    }

    @Test
    fun streakCountsDaysInARowUpToToday() {
        val streak = streakOf(listOf("2026-12-01", "2026-12-03", "2026-12-04", "2026-12-05"), today = "2026-12-05")
        assertEquals(Streak(current = 3, best = 3, totalDays = 4, openedToday = true), streak)
    }

    @Test
    fun aStreakThatReachedYesterdayIsStillAliveToday() {
        val streak = streakOf(listOf("2026-12-03", "2026-12-04"), today = "2026-12-05")
        assertEquals(2, streak.current)
        assertEquals(false, streak.openedToday)
    }

    @Test
    fun aMissedDayEndsTheStreakButKeepsTheBest() {
        val streak = streakOf(listOf("2026-11-01", "2026-11-02", "2026-11-03", "2026-12-03"), today = "2026-12-05")
        assertEquals(0, streak.current)
        assertEquals(3, streak.best)
    }

    @Test
    fun streaksRunAcrossMonthsAndLeapDays() {
        val streak = streakOf(listOf("2024-02-28", "2024-02-29", "2024-03-01"), today = "2024-03-01")
        assertEquals(3, streak.current)
        assertEquals(0, streakOf(emptyList(), "2024-03-01").current)
    }

    @Test
    fun recentDaysEndOnToday() {
        val days = recentDays(listOf("2026-12-04"), today = "2026-12-05", count = 3)
        assertEquals(
            listOf(DayActivity("2026-12-03", false), DayActivity("2026-12-04", true), DayActivity("2026-12-05", false)),
            days,
        )
    }

    @Test
    fun watchStatsCountMoviesEpisodesShowsAndTime() {
        val day = 86_400_000L
        val now = 100 * day
        fun episode(id: Int, title: String, ep: Int, at: Long) =
            FinishedItem(MediaType.Tv, id, title, null, 1, ep, 2_400_000, at)
        val items = listOf(
            FinishedItem(MediaType.Movie, 550, "Fight Club", null, null, null, 8_340_000, now - 30 * day),
            FinishedItem(MediaType.Anime, 7, "An anime film", null, null, null, 6_000_000, now - day),
            episode(1, "Show A", 1, now - 20 * day),
            episode(1, "Show A", 2, now - 2 * day),
            episode(2, "Show B", 1, now - 40 * day),
            episode(2, "Show B", 2, now - 39 * day),
            episode(2, "Show B", 3, now - 38 * day),
        )
        val stats = watchStatsOf(items, now)
        assertEquals(2, stats.movies)
        assertEquals(5, stats.episodes)
        assertEquals(2, stats.shows)
        assertEquals(8_340_000L + 6_000_000 + 5 * 2_400_000, stats.watchedMs)
        assertEquals(2, stats.lastSevenDays)
        assertEquals(listOf("Show B" to 3, "Show A" to 2), stats.topShows.map { it.title to it.episodes })
    }
}
