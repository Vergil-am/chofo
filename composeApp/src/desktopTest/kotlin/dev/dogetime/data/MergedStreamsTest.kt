package dev.dogetime.data

import dev.dogetime.domain.TorrentOption
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class MergedStreamsTest {
    private fun stream(name: String) = TorrentOption(
        quality = "1080p", release = name, seeders = null, size = null, site = null, magnet = "",
        fileIndex = null, fileName = null, addonName = "Test", directUrl = "https://cdn.example.com/$name",
    )

    private fun updates(vararg parts: StreamPart, timeoutMs: Long? = null) =
        runBlocking { mergedStreams(parts.toList(), timeoutMs).toList().map { list -> list.map { it.release } } }

    @Test
    fun showsEachStreamAsItIsFound() {
        val part = StreamPart("A") { onFound ->
            onFound(listOf(stream("1")))
            delay(50)
            onFound(listOf(stream("2")))
            delay(50)
            listOf(stream("1"), stream("2"))
        }
        assertEquals(listOf(listOf("1"), listOf("1", "2"), listOf("1", "2")), updates(part))
    }

    @Test
    fun keepsAPartsStreamsTogether() {
        val other = CompletableDeferred<Unit>()
        val a = StreamPart("A") { onFound ->
            onFound(listOf(stream("a1")))
            other.await()
            listOf(stream("a1"), stream("a2"))
        }
        val b = StreamPart("B") {
            delay(50)
            other.complete(Unit)
            listOf(stream("b1"))
        }
        assertEquals(listOf("a1", "a2", "b1"), updates(a, b).last())
    }

    @Test
    fun listsLowerRanksFirstWhoeverAnswersFirst() {
        val late = StreamPart("Late", rank = 0) {
            delay(50)
            listOf(stream("late"))
        }
        val early = StreamPart("Early", rank = 1) { listOf(stream("early")) }
        assertEquals(listOf(listOf("early"), listOf("late", "early")), updates(early, late))
    }

    @Test
    fun aPartThatFailsKeepsWhatItFound() {
        val broken = StreamPart("A") { onFound ->
            onFound(listOf(stream("1")))
            error("broke")
        }
        assertEquals(listOf("1"), updates(broken).last())
        val slow = StreamPart("A") { onFound ->
            onFound(listOf(stream("1")))
            delay(5_000)
            emptyList()
        }
        assertEquals(listOf("1"), updates(slow, timeoutMs = 100).last())
    }

    @Test
    fun failsWhenNothingWasFound() {
        assertFailsWith<Exception> { updates(StreamPart("A") { error("broke") }) }
    }
}
