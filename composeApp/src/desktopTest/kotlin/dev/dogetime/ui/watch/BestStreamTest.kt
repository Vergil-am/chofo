package dev.dogetime.ui.watch

import dev.dogetime.data.LinkTest
import dev.dogetime.domain.StreamRating
import dev.dogetime.domain.SubtitleLanguage
import dev.dogetime.domain.TorrentOption
import dev.dogetime.domain.qualitiesFor
import dev.dogetime.ui.player.SubtitleTrack
import dev.dogetime.ui.player.inLanguage
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BestStreamTest {
    private fun link(name: String, quality: String = "1080p") =
        FoundStream(TorrentOption(quality, name, null, null, null, "", null, null, directUrl = "https://a.b/$name"), "links")

    private fun torrent(name: String, quality: String = "1080p", seeders: Int = 10, size: String? = "2 GB") =
        FoundStream(TorrentOption(quality, name, seeders, size, null, "magnet:?xt=urn:btih:$name", 0, null), "torrents")

    private fun race(
        streams: List<FoundStream>, wish: QualityWish = QualityWish(1080, 1080), maxTests: Int = 8, waitMs: Long = 3_000,
        test: suspend (String) -> LinkTest?,
    ) = runBlocking {
        fastestDirectLinks(MutableStateFlow(StreamSearch(streams, finished = true)), wish, maxTests, { 100 }, { test(it.release) }, waitMs, settleMs = 100)
            .map { it.stream.option.release }
    }

    @Test
    fun theFastestWorkingLinkInThePreferredQualityIsFirst() {
        val speeds = mapOf("slow" to 2L, "fast" to 9L, "sd" to 50L)
        val order = race(listOf(link("sd", "480p"), link("slow"), link("dead"), link("fast"), link("uhd", "4K"))) {
            assertTrue(it != "uhd", "bigger than the screen")
            speeds[it]?.let { speed -> LinkTest(speed * 1_000_000, totalBytes = 60_000_000_000) } // needs 10 MB/s: none is good enough to stop early
        }
        assertEquals(listOf("fast", "slow", "sd"), order)
    }

    @Test
    fun thePlaylistsQualityCountsMoreThanTheLabel() {
        val order = race(listOf(link("lies"), link("auto", "Auto"), link("huge", "Auto"))) {
            LinkTest(if (it == "lies") 9 else 5, height = mapOf("lies" to 480, "auto" to 1080, "huge" to 2160)[it], streamBytesPerSecond = 100)
        }
        assertEquals(listOf("auto", "lies"), order)
    }

    @Test
    fun aHangingLinkDoesntHoldUpAGoodOne() {
        val start = System.currentTimeMillis()
        assertEquals(listOf("good"), race(listOf(link("hangs"), link("good")), waitMs = 20_000) { if (it == "hangs") awaitCancellation() else LinkTest(5_000_000) })
        assertTrue(System.currentTimeMillis() - start < 5_000)
        // And with none, the wait ends.
        assertEquals(emptyList(), race(listOf(link("hangs")), waitMs = 200) { awaitCancellation() })
    }

    @Test
    fun testsNoMoreThanAllowedAndTakesLinksAsTheyCome() = runBlocking {
        val search = MutableStateFlow(StreamSearch())
        launch { delay(100); search.value = StreamSearch(listOf(link("a"), link("b"), link("c")), finished = false) }
        var tests = 0
        val found = fastestDirectLinks(search, QualityWish(1080, null), 2, { null }, { tests++; LinkTest(1, streamBytesPerSecond = 5) }, 3_000, 100)
        assertEquals(2, tests)
        assertEquals(2, found.size)
    }

    @Test
    fun torrentsSmoothestFirstWithoutHopelessOnes() {
        val ratings = mapOf("smooth720" to StreamRating.Smooth, "smooth1080" to StreamRating.Smooth, "smooth4k" to StreamRating.Smooth, "dead" to StreamRating.WontPlay, "heavy" to StreamRating.TooHeavy)
        val all = listOf(
            torrent("dead"), torrent("heavy"), torrent("maybe"), torrent("smooth4k", "4k HDR"), torrent("smooth720", "720p"), torrent("smooth1080"),
            torrent("big", size = "90 GB"), torrent("Film 2026 HDCAM"), link("link"),
        )
        fun best(screen: Int?) = all.bestTorrents(QualityWish(1080, screen), freeSpace = 50L shl 30) { ratings[it.release] }.map { it.stream.option.release }
        assertEquals(listOf("smooth1080", "smooth720", "maybe"), best(1080))
        assertEquals(listOf("smooth1080", "smooth720", "maybe", "smooth4k"), best(2160))
    }

    @Test
    fun theScreenLimitsTheQuality() {
        assertEquals(listOf(1080, 720, 480), qualitiesFor(1080))
        assertEquals(listOf(2160, 1080, 720, 480), qualitiesFor(2160))
        assertEquals(listOf(720, 480), qualitiesFor(768))
        assertEquals(listOf(2160, 1080, 720, 480), qualitiesFor(null))
        // 4K preferred on a Full HD screen: Full HD.
        assertTrue(QualityWish(2160, 1080).isPreferred(1080))
        val wish = QualityWish(1080, 2160)
        assertEquals(listOf(1080, 720, null, 480, 1440, 2160), listOf(2160, 1440, 480, null, 720, 1080).sortedBy(wish::rank))
    }

    @Test
    fun tellsCinemaRecordings() {
        for (name in listOf("Film.2026.HDCAM.x264", "Film 2026 1080p TS", "Film CAMRip", "Film.2026.CAM"))
            assertTrue(torrent(name).option.isCinemaRecording, name)
        for (name in listOf("CAM.2018.1080p.WEB-DL", "Film.2026.1080p.BluRay.DTS", "Camelot 2024"))
            assertFalse(torrent(name).option.isCinemaRecording, name)
    }

    @Test
    fun findsTheTrackInALanguage() {
        val tracks = listOf(SubtitleTrack(1, "Signs & Songs", "eng"), SubtitleTrack(2, "", "ara"), SubtitleTrack(3, "Full", "en-US"), SubtitleTrack(4, "French", null))
        assertEquals(3, tracks.inLanguage(SubtitleLanguage.English)?.id)
        assertEquals(2, tracks.inLanguage(SubtitleLanguage.Arabic)?.id)
        assertEquals(4, tracks.inLanguage(SubtitleLanguage.French)?.id)
        assertEquals(null, tracks.inLanguage(SubtitleLanguage.German))
        assertTrue(SubtitleLanguage.Portuguese.matchesName("Portuguese (BR)"))
    }

    private fun FoundStream.speaking(vararg languages: String) = copy(option = option.copy(languages = languages.toList()))

    @Test
    fun linksInTheChosenLanguageGoFirst() = runBlocking {
        val links = listOf(link("english").speaking("EN"), link("plain"), link("arabicSd", "480p").speaking("AR"))
        suspend fun order(language: SubtitleLanguage?) = fastestDirectLinks(
            MutableStateFlow(StreamSearch(links, finished = true)), QualityWish(1080, 1080), 8, { 100 },
            { LinkTest(if (it.release == "english") 9 else 5, streamBytesPerSecond = 100) }, 3_000, 100, language,
        ).map { it.stream.option.release }
        assertEquals(listOf("arabicSd", "plain", "english"), order(SubtitleLanguage.Arabic))
        assertEquals(listOf("english", "plain", "arabicSd"), order(null))
    }

    @Test
    fun torrentsInTheChosenLanguageGoFirstUnlessTheyWillBuffer() {
        val all = listOf(torrent("english").speaking("EN"), torrent("plain"), torrent("arabic", "720p").speaking("AR"), torrent("slowArabic").speaking("AR"))
        fun best(language: SubtitleLanguage?) = all.bestTorrents(QualityWish(1080, null), null, language) {
            if (it.release == "slowArabic") StreamRating.WillBuffer else StreamRating.Smooth
        }.map { it.stream.option.release }
        assertEquals(listOf("arabic", "plain", "english", "slowArabic"), best(SubtitleLanguage.Arabic))
        assertEquals(listOf("english", "plain", "arabic", "slowArabic"), best(null))
    }
}
