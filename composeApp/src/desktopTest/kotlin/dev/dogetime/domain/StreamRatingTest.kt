package dev.dogetime.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StreamRatingTest {
    private val movie = WatchTarget.Movie(1)
    private val episode = WatchTarget.Episode(1, 1, 5)
    private fun mbit(n: Int, certain: Boolean = true) = ConnectionSpeed(n * 125_000L, certain)

    private fun torrent(size: String?, seeders: Int?, release: String = "Movie.1080p", fileName: String? = "movie.mkv") =
        TorrentOption("1080p", release, seeders, size, null, "magnet:?xt=urn:btih:aa", null, fileName)

    // 8 GB over 2 hours is about 9.5 Mbit/s, or 14.3 with headroom.
    private fun rate(option: TorrentOption, speed: ConnectionSpeed?, minutes: Int? = 120) = rateStream(option, movie, minutes, speed)

    @Test
    fun ratesByTheSpeedTheVideoNeeds() {
        val option = torrent("8 GB", 200)
        assertEquals(StreamRating.Smooth, rate(option, mbit(20)))
        assertEquals(StreamRating.MayBuffer, rate(option, mbit(12)))
        assertEquals(StreamRating.TooHeavy, rate(option, mbit(5)))
    }

    @Test
    fun anUncertainSpeedDoesntMakeATorrentTooHeavy() =
        assertEquals(StreamRating.MayBuffer, rate(torrent("8 GB", 200), mbit(5, certain = false)))

    @Test
    fun fewSeedersLowerTheRating() {
        assertEquals(StreamRating.MayBuffer, rate(torrent("8 GB", 8), mbit(100)))
        assertEquals(StreamRating.WillBuffer, rate(torrent("8 GB", 3), mbit(100)))
        assertEquals(StreamRating.WillBuffer, rate(torrent("8 GB", 3), null), "whatever the connection")
        assertEquals(StreamRating.TooHeavy, rate(torrent("8 GB", 3), mbit(5)))
        assertEquals(StreamRating.Smooth, rate(torrent("1 GB", 3), mbit(100)))
    }

    @Test
    fun wontPlayWithoutSeeders() {
        assertEquals(StreamRating.WontPlay, rate(torrent("8 GB", 0), mbit(100)))
        assertEquals(StreamRating.WontPlay, rate(torrent(null, 0), null, minutes = null))
    }

    @Test
    fun unratedWhenSomethingIsUnknown() {
        assertNull(rate(torrent("8 GB", 200), null))
        assertNull(rate(torrent("8 GB", 200), mbit(100), minutes = null))
        assertNull(rate(torrent(null, 200), mbit(100)))
        assertNull(rate(torrent("8 GB", null), mbit(100)))
        assertNull(rate(torrent("8 GB", 200).copy(directUrl = "https://a.b/c.mp4"), mbit(100)))
        // Too heavy whoever seeds it.
        assertEquals(StreamRating.TooHeavy, rate(torrent("8 GB", null), mbit(5)))
    }

    @Test
    fun aPacksSizeIsNotTheEpisodes() {
        fun rate(release: String) = rateStream(torrent("1 GB", 200, release, fileName = null), episode, 24, mbit(100))
        assertNull(rate("[Group] Show (Season 1) [1080p]"))
        assertEquals(StreamRating.Smooth, rate("[Group] Show - 05 (1080p)"))
    }

    @Test
    fun tellsSingleEpisodesFromPacks() {
        for (name in listOf("[SubsPlease] Show - 05 (1080p) [ABCD]", "Show - 05v2 [1080p]", "Show S01E05 1080p", "Show.S01E05.WEB", "Show Episode 5"))
            assertTrue(isNamedForEpisode(name, 5), name)
        for (name in listOf("Show - 05 ~ 12", "Show S01E05-E08", "Show - 01-12", "Show - 15", "Show - 05.5", "Show - 50", "Show - 05 [Batch]", "Show S05 1080p"))
            assertFalse(isNamedForEpisode(name, 5), name)
    }

    @Test
    fun smoothFirstThenMostSeeders() {
        val heavy = torrent("60 GB", 900, "heavy")
        val few = torrent("8 GB", 1, "few")
        val some = torrent("8 GB", 50, "some")
        val many = torrent("8 GB", 100, "many")
        val unknown = torrent(null, 300, "unknown")
        val dead = torrent("1 GB", 0, "dead")
        val all = listOf(dead, heavy, few, some, many, unknown)
        assertEquals(listOf(many, some, unknown, few, heavy, dead), all.bestFirst { rate(it, mbit(20)) })
        // Without a known speed: by seeders, but for the ones with too few.
        assertEquals(listOf(heavy, unknown, many, some, few, dead), all.bestFirst { rate(it, null) })
    }

    @Test
    fun theChosenLanguageFirstThenTheUnlabelled() {
        fun option(name: String, seeders: Int, vararg languages: String) = torrent("8 GB", seeders, name).copy(languages = languages.toList())
        val english = option("english", 100, "EN")
        val plain = option("plain", 60)
        val dual = option("dual", 50, "Dual", "EN")
        val arabic = option("arabic", 40, "EN", "FR", "ES", "AR")
        val slowArabic = option("slow arabic", 1, "AR")
        val deadArabic = option("dead arabic", 0, "AR")
        val all = listOf(deadArabic, english, plain, slowArabic, dual, arabic)
        assertEquals(listOf(arabic, slowArabic, plain, dual, english, deadArabic), all.bestFirst(SubtitleLanguage.Arabic) { rate(it, mbit(20)) })
        // None chosen: by how well they play, as before.
        assertEquals(listOf(english, plain, dual, arabic, slowArabic, deadArabic), all.bestFirst { rate(it, mbit(20)) })
    }
}
