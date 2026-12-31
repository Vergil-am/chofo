package dev.dogetime.core

import io.sentry.SentryEvent
import io.sentry.protocol.Message
import io.sentry.protocol.SentryException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class CrashReportsTest {
    @Test
    fun linksQuotesAndPathsAreRemoved() {
        assertEquals("Client request(GET [link] invalid: 404", "Client request(GET https://site.tv/watch/some-show?t=1) invalid: 404".withoutPrivateText())
        assertEquals("Can't open [link]", "Can't open magnet:?xt=urn:btih:abc&dn=Some.Movie".withoutPrivateText())
        assertEquals("No results for [text] today", "No results for \"Some Movie\" today".withoutPrivateText())
        assertEquals("No results for [text] today", "No results for 'Some Movie' today".withoutPrivateText())
        assertEquals("[path] (No such file)", "/home/someone/Videos/Movie.mkv (No such file)".withoutPrivateText())
        assertEquals("[path] is locked", "C:\\Users\\someone\\Movie.mkv is locked".withoutPrivateText())
        assertEquals("Bad token\nJSON input: [removed]", "Bad token\nJSON input: {\"title\":\"Some Movie\"}\nmore".withoutPrivateText())
    }

    @Test
    fun plainMessagesStay() {
        val message = "The plugin couldn't finish, and didn't say why (code 5/6)."
        assertEquals(message, message.withoutPrivateText())
    }

    @Test
    fun eventsAreCleaned() {
        val event = SentryEvent().apply {
            message = Message().apply { formatted = "Opening https://site.tv/some-show"; params = listOf("Some Show") }
            exceptions = listOf(SentryException().apply { value = "HTTP 500 for https://site.tv/some-show" })
        }
        val cleaned = CrashReports.clean(event)
        assertEquals("Opening [link]", cleaned.message?.formatted)
        assertNull(cleaned.message?.params)
        assertEquals("HTTP 500 for [link]", cleaned.exceptions?.single()?.value)
        assertFalse("site.tv" in cleaned.exceptions.toString())
    }

    @Test
    fun streamKinds() {
        assertEquals("torrent", streamKind("http://127.0.0.1:4000/video.mkv"))
        assertEquals("mega", streamKind("http://127.0.0.1:4000/mega/0a1b2c/video"))
        assertEquals("mega", streamKind("https://mega.nz/file/AbCdEf12#key"))
        assertEquals("hls", streamKind("https://a.b/master.m3u8?x=1"))
        assertEquals("file", streamKind("/home/a/b.mkv"))
    }
}
