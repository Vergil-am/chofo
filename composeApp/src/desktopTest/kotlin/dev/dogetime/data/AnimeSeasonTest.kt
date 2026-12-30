package dev.dogetime.data

import kotlin.test.Test
import kotlin.test.assertEquals

class AnimeSeasonTest {
    @Test
    fun seasonsAreTheQuartersOfTheYear() {
        assertEquals(AnimeSeason("winter", 2027), AnimeSeason.of("2027-01-01"))
        assertEquals(AnimeSeason("winter", 2027), AnimeSeason.of("2027-03-31"))
        assertEquals(AnimeSeason("spring", 2027), AnimeSeason.of("2027-04-01"))
        assertEquals(AnimeSeason("summer", 2026), AnimeSeason.of("2026-09-30"))
        assertEquals(AnimeSeason("fall", 2026), AnimeSeason.of("2026-12-31"))
    }
}
