package dev.dogetime.data

import dev.dogetime.domain.languageLabel
import kotlin.test.Test
import kotlin.test.assertEquals

/** Most of these are what Torrentio really answered. */
class TorrentLanguageTest {
    private fun label(vararg lines: String) = languageLabel(torrentLanguages(lines.toList()))

    @Test
    fun flagsAreRead() {
        assertEquals("EN, IT", label("Inception (2010) AC3 5.1 ITA.ENG 2160p sub NUita.eng", "👤 27 💾 3.77 GB ⚙️ ilCorSaRoNeRo", "🇬🇧 / 🇮🇹"))
        assertEquals("EN, IT, ES +2", label("Inception 2010", "🇬🇧 / 🇮🇹 / 🇪🇸 / 🇫🇷 / 🇩🇪"))
        assertEquals("EN, ES, ZH", label("One Piece", "Multi Subs / 🇬🇧 / 🇲🇽 / 🇨🇳 / 🇹🇼"))
        assertEquals("EN, HI", label("Film", "🌐 English + Hindi"))
    }

    @Test
    fun severalLanguagesWithOneNamed() {
        assertEquals("Multi, FR", label("Inception.2010.MULTi.VFF.2160p.BluRay", "Multi Audio / 🇫🇷"))
        assertEquals("Dual, EN", label("[Judas] One Piece 001-574 [1080p][Dual-Audio][Eng-Subs]", "Dubbed / Dual Audio / 🇬🇧"))
        assertEquals("Dual", label("Spirited Away (2001) [1080p Dual Audio AAC 5.1]"))
        assertEquals(null, label("One Piece [1080p][Multi-Subs]", "Multi Subs"))
        assertEquals(null, label("Dual 2022 1080p WEB"))
    }

    @Test
    fun indiasLanguagesComeFromTheName() {
        assertEquals("TE", label("RRR (2022) IMAX (2160p Atmos 7.1 Telugu r00t) [QxR]", "🇮🇳"))
        assertEquals("TA, TE, ML", label("RRR (2022) Multi (TAM TEL MAL) (2160p ESub)", "Multi Audio / 🇮🇳"))
        assertEquals("EN, HI", label("Inception (2010) 2160p [Hindi DDP 5.1 + English DTS-HD MA 5.1]", "🇬🇧 / 🇮🇳"))
        assertEquals(null, label("RRR [2022] 2160p IMAX", "🇮🇳"))
    }

    @Test
    fun withoutFlagsTheReleaseNameIsRead() {
        assertEquals("JA, EN", label("Spirited Away (2001) RM (1080p BluRay x265 Japanese + English Garshasp)"))
        assertEquals("HI", label("Film.2020.1080p.Hindi.ESub"))
        assertEquals("FR", label("Show.S01E02.The.Spanish.Job.1080p.FRENCH.WEB"))
    }

    @Test
    fun titlesAndSubtitlesArentLanguages() {
        assertEquals(null, label("The.Italian.Job.2003.1080p.BluRay"))
        assertEquals(null, label("The English Patient 1996 1080p BluRay"))
        assertEquals(null, label("Show S01E02 The French Job 1080p WEB"))
        assertEquals("JA", label("Film 2020 1080p Japanese [Eng Subs]"))
        assertEquals(null, label("Film 2020 1080p Sub Ita Eng"))
        assertEquals(null, label(""))
    }
}
