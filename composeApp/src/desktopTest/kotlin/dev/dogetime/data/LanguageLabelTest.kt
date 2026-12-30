package dev.dogetime.data

import dev.dogetime.data.plugins.toOption
import dev.dogetime.plugins.PluginStream
import dev.dogetime.domain.SubtitleLanguage
import dev.dogetime.domain.TorrentOption
import dev.dogetime.domain.languageLabel
import kotlin.test.Test
import kotlin.test.assertEquals

class LanguageLabelTest {
    private fun languageLabel(stream: String?, plugin: List<String>) = languageLabel(streamLanguages(stream, plugin))
    private val TorrentOption.language get() = languageLabel(languages)

    @Test
    fun aStreamsOwnLanguageWinsOverItsPlugins() {
        assertEquals("HI", languageLabel("Hindi", listOf("en", "hi")))
        assertEquals("EN, HI", languageLabel(null, listOf("en", "hi")))
        assertEquals("AR", languageLabel("Unknown", listOf("ar")))
    }

    @Test
    fun differentSpellingsShowTheSameCode() {
        assertEquals("JA, KO", languageLabel(null, listOf("jp", "ja", "kr")))
        assertEquals("EN", languageLabel("en-US", emptyList()))
        assertEquals("HI, EN", languageLabel("Hindi-English", emptyList()))
        assertEquals("Multi", languageLabel("Multi Audio", listOf("en")))
        assertEquals("EN", languageLabel("Multi (English)", emptyList()))
    }

    @Test
    fun longListsAreCutAndUnknownOnesLeftOut() {
        assertEquals("EN, HI, TA +2", languageLabel(null, listOf("en", "hi", "ta", "te", "bn")))
        assertEquals(null, languageLabel(null, listOf("ALL")))
        assertEquals(null, languageLabel("", emptyList()))
    }

    @Test
    fun optionsCarryTheLabel() {
        val stream = PluginStream(url = "https://cdn.example.com/a.mp4", name = "A 1080p", title = null)
        assertEquals("AR", stream.toOption("A", listOf("ar"))?.language)
        assertEquals("EN", stream.copy(language = "eng").toOption("A", listOf("ar"))?.language)
        val torrent = stream.copy(url = "magnet:?xt=urn:btih:aaaa", name = "Film 2020 1080p WEB Hindi")
        assertEquals("HI", torrent.toOption("A", listOf("ar"))?.language)
        assertEquals("AR", torrent.copy(name = "Film 2020 1080p WEB").toOption("A", listOf("ar"))?.language)
    }

    @Test
    fun theChosenLanguageIsNeverHiddenInTheRest() {
        val codes = listOf("EN", "HI", "TA", "TE", "AR")
        assertEquals("AR, EN, HI +2", languageLabel(codes, first = SubtitleLanguage.Arabic))
        assertEquals("EN, HI, TA +2", languageLabel(codes, first = SubtitleLanguage.French))
    }
}
