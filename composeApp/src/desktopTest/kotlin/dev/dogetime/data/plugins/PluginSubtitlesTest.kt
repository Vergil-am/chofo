package dev.dogetime.data.plugins

import dev.dogetime.domain.SubtitleLanguage
import dev.dogetime.domain.SubtitleProvider
import dev.dogetime.plugins.PluginStream
import dev.dogetime.plugins.PluginSubtitle
import dev.dogetime.ui.player.inLanguage
import kotlin.test.Test
import kotlin.test.assertEquals

class PluginSubtitlesTest {
    private fun option(vararg subtitles: PluginSubtitle) =
        PluginStream(url = "https://cdn.example/a.mp4", name = "Kawaii Anime", title = null, subtitles = subtitles.toList()).toOption("Kawaii Anime")!!

    private fun sub(language: String, name: String? = null, url: String = "https://subs.example/$language-$name.vtt") =
        PluginSubtitle(url, language, name, headers = mapOf("Referer" to "https://site.example/"))

    @Test
    fun aPluginsSubtitlesStayWithItsStream() {
        val arabic = option(sub("ar", "Arabic"), sub("en", "English")).subtitles.first()
        assertEquals("Arabic", arabic.language)
        assertEquals("Kawaii Anime · Arabic", arabic.releaseName)
        assertEquals(SubtitleProvider.Stream, arabic.provider)
        assertEquals(mapOf("Referer" to "https://site.example/"), arabic.headers)
    }

    @Test
    fun languagesAreNamedAsTheSubtitleSitesDo() {
        val names = option(sub("eng"), sub("en-US"), sub("Arabic"), sub("English [CC]"), sub("Unknown", "Français"), sub("Klingon"), sub("fr", url = "blob:x")).subtitles
        assertEquals(listOf("English", "English", "Arabic", "English", "French", "Klingon"), names.map { it.language })
    }

    @Test
    fun aWholeSubtitleIsPicked() {
        val subtitles = option(sub("en", "English Signs & Songs"), sub("en", "English [CC]"), sub("en", "English")).subtitles
        assertEquals("Kawaii Anime · English", subtitles.inLanguage(SubtitleLanguage.English)?.releaseName)
        assertEquals(null, subtitles.inLanguage(SubtitleLanguage.Arabic))
    }
}
