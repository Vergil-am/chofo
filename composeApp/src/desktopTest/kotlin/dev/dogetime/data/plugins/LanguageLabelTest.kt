package dev.dogetime.data.plugins

import dev.dogetime.plugins.PluginStream
import kotlin.test.Test
import kotlin.test.assertEquals

class LanguageLabelTest {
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
    }
}
