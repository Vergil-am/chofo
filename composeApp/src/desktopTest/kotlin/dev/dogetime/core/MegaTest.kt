package dev.dogetime.core

import dev.dogetime.data.directLinkSize
import dev.dogetime.data.testDirectLink
import dev.dogetime.domain.TorrentOption
import dev.dogetime.data.createHttpClient
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.plugins.HttpTimeout
import io.ktor.http.HttpStatusCode
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import java.net.HttpURLConnection
import java.net.URI
import java.nio.ByteBuffer
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Files on Mega: reading their links, and serving them decrypted at a local address. */
class MegaTest {
    private val keyInts = intArrayOf(0x01020304, -0x5a5a5a5b, 0x7fffffff, 42, 0x11111111, 0x22222222, -1, 0x0badcafe)
    private val key = Base64.getUrlEncoder().withoutPadding()
        .encodeToString(ByteBuffer.allocate(32).apply { keyInts.forEach(::putInt) }.array())
    private val link = "https://mega.nz/file/AbCd_-12#$key"

    private val aesKey = ByteBuffer.allocate(16).apply { repeat(4) { putInt(keyInts[it] xor keyInts[it + 4]) } }.array()
    private val video = Random(7).nextBytes(2_500_003)
    private val encrypted = Cipher.getInstance("AES/CTR/NoPadding").run {
        val iv = ByteBuffer.allocate(16).putInt(keyInts[4]).putInt(keyInts[5]).putLong(0).array()
        init(Cipher.ENCRYPT_MODE, SecretKeySpec(aesKey, "AES"), IvParameterSpec(iv))
        doFinal(video)
    }

    // --- A pretend Mega ---

    private val asked = CopyOnWriteArrayList<String>()
    private val ranges = CopyOnWriteArrayList<String>()
    private val addresses = AtomicInteger()
    @Volatile private var apiAnswer: String? = null

    /** The newest address that expired: only later ones work. */
    @Volatile private var expired = 0

    /** Cuts each answer short after this many bytes. */
    @Volatile private var cutAfter = Int.MAX_VALUE
    @Volatile private var overLimit = false

    private val mega = HttpClient(MockEngine { request ->
        val url = request.url.toString()
        if (request.url.host == "g.api.mega.co.nz") {
            asked += request.body.toByteArray().decodeToString()
            return@MockEngine respond(apiAnswer ?: """[{"s":${video.size},"at":"x","msd":1,"g":"https://gfs.example/dl/${addresses.incrementAndGet()}"}]""")
        }
        val (address, range) = url.substringAfter("/dl/").split('/')
        ranges += range
        when {
            overLimit -> respond("", HttpStatusCode(509, "Bandwidth Limit Exceeded"))
            address.toInt() <= expired -> respond("", HttpStatusCode.Forbidden)
            else -> {
                val (from, to) = range.split('-').map { it.toInt() }
                respond(ByteReadChannel(encrypted.copyOfRange(from, minOf(to + 1, from + cutAfter.coerceAtMost(video.size)))))
            }
        }
    }) { install(HttpTimeout) }

    private val server = MegaStreamServer(mega, retryDelayMs = 1)

    @AfterTest
    fun tearDown() {
        server.stop()
        mega.close()
    }

    private class Reply(val status: Int, val body: ByteArray, val headers: Map<String?, List<String>>)

    private fun get(url: String, range: String? = null): Reply = (URI(url).toURL().openConnection() as HttpURLConnection).run {
        range?.let { setRequestProperty("Range", it) }
        val status = responseCode
        Reply(status, (if (status < 400) inputStream else errorStream)?.use { it.readBytes() } ?: ByteArray(0), headerFields).also { disconnect() }
    }

    private fun Reply.header(name: String) = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.single()

    // --- Links ---

    @Test
    fun everyKindOfLinkIsRead() {
        for (url in listOf(
            link, "https://mega.nz/embed/AbCd_-12#$key", "https://mega.nz/#!AbCd_-12!$key", "https://mega.nz/embed#!AbCd_-12!$key",
            "http://www.mega.co.nz/#!AbCd_-12!$key", "https://mega.nz/embed/AbCd_-12#$key!120s",
        )) {
            val read = assertNotNull(MegaLink.parse(url), url)
            assertEquals("AbCd_-12", read.id, url)
            assertContentEquals(aesKey, read.aesKey, url)
            assertContentEquals(ByteBuffer.allocate(8).putInt(keyInts[4]).putInt(keyInts[5]).array(), read.nonce, url)
        }
    }

    @Test
    fun otherLinksAreNot() {
        for (url in listOf(
            "https://mega.nz/file/AbCd_-12", "https://mega.nz/file/AbCd_-12#${key.dropLast(1)}", "https://mega.nz/file/AbCd_-12#${key}A",
            "https://mega.nz/file/short#$key", "https://mega.nz/folder/AbCd_-12#$key", "https://mega.nz/",
        )) {
            assertNull(MegaLink.parse(url), url)
            assertTrue(isMegaLink(url), url)
        }
        for (url in listOf("https://omega.nz/file/AbCd_-12#$key", "https://mega.nz.example.com/file/AbCd_-12#$key", "https://a.b/?u=https://mega.nz/file/AbCd_-12#$key")) {
            assertTrue(!isMegaLink(url), url)
            assertNull(MegaLink.parse(url), url)
        }
    }

    @Test
    fun otherLinksStayAsTheyAre() = runBlocking {
        assertEquals("https://a.b/video.mp4", playableUrl("https://a.b/video.mp4"))
    }

    // --- Serving ---

    @Test
    fun theWholeFileIsServedDecrypted() = runBlocking {
        val reply = get(server.addressOf(link))
        assertEquals(200, reply.status)
        assertEquals("bytes", reply.header("Accept-Ranges"))
        assertContentEquals(video, reply.body)
        assertEquals(listOf("""[{"a":"g","g":1,"ssl":2,"p":"AbCd_-12"}]"""), asked.toList())
    }

    @Test
    fun rangesCanStartAndEndAnywhere() = runBlocking {
        val address = server.addressOf(link)
        for ((from, to) in listOf(0 to 0, 5 to 5, 15 to 16, 16 to 40, 1_000_007 to 1_300_001, video.lastIndex to video.lastIndex)) {
            val reply = get(address, "bytes=$from-$to")
            assertEquals(206, reply.status)
            assertEquals("bytes $from-$to/${video.size}", reply.header("Content-Range"))
            assertContentEquals(video.copyOfRange(from, to + 1), reply.body, "$from-$to")
            assertEquals("${from / 16 * 16}-$to", ranges.last(), "from the start of its block")
        }
        assertContentEquals(video.copyOfRange(2_400_001, video.size), get(address, "bytes=2400001-").body)
        assertContentEquals(video.copyOfRange(video.size - 33, video.size), get(address, "bytes=-33").body)
        val beyond = get(address, "bytes=${video.size}-")
        assertEquals(416, beyond.status)
        assertEquals("bytes */${video.size}", beyond.header("Content-Range"))
        assertEquals(1, asked.size, "the address is kept")
    }

    @Test
    fun anExpiredAddressIsReplaced() = runBlocking {
        val address = server.addressOf(link)
        expired = 1
        assertContentEquals(video.copyOfRange(100, 200), get(address, "bytes=100-199").body)
        assertEquals(2, asked.size)
    }

    @Test
    fun aLostConnectionIsCarriedOnWith() = runBlocking {
        val address = server.addressOf(link)
        cutAfter = 300_001 // in the middle of a block
        assertContentEquals(video.copyOfRange(3, video.size), get(address, "bytes=3-").body)
        assertTrue(ranges.size > 5, ranges.toString())
    }

    @Test
    fun severalAreReadAtOnce() = runBlocking {
        val address = server.addressOf(link)
        List(6) { i ->
            async(kotlinx.coroutines.Dispatchers.IO) {
                val from = i * 300_007
                assertContentEquals(video.copyOfRange(from, from + 200_000), get(address, "bytes=$from-${from + 199_999}").body)
            }
        }.awaitAll()
        Unit
    }

    @Test
    fun addressesCantBeGuessed() = runBlocking {
        val address = server.addressOf(link)
        assertEquals(address, server.addressOf("https://mega.nz/#!AbCd_-12!$key"), "the same file")
        val token = address.removeSuffix("/video").substringAfterLast('/')
        assertTrue(Regex("[0-9a-f]{32}").matches(token), address)
        assertEquals(404, get(address.replace(token, "0".repeat(32))).status)
        assertNotEquals(address, server.addressOf("https://mega.nz/file/Another1#$key"))
        assertEquals("mega", streamKind(address))
    }

    // --- What goes wrong ---

    @Test
    fun badLinksSaySo() = runBlocking {
        assertFailsWith<MegaException> { server.addressOf("https://mega.nz/file/AbCd_-12") }
        assertEquals(0, asked.size)
        for (answer in listOf("[-9]", "-9", """[{"e":-16}]""")) {
            apiAnswer = answer
            assertTrue("no longer on Mega" in assertFailsWith<MegaException> { server.addressOf(link) }.message!!, answer)
        }
        for (answer in listOf("[-3]", "<html>", "[]", "[{}]")) {
            apiAnswer = answer
            assertTrue("isn't answering" in assertFailsWith<MegaException> { server.addressOf(link) }.message!!, answer)
        }
        // It may be back later.
        apiAnswer = null
        assertEquals(200, get(server.addressOf(link)).status)
    }

    @Test
    fun theDownloadLimitIsPassedOn() = runBlocking {
        val address = server.addressOf(link)
        overLimit = true
        assertEquals(509, get(address, "bytes=0-99").status)
        assertEquals(1, ranges.size, "asking again wouldn't help")
        overLimit = false
        expired = Int.MAX_VALUE
        assertEquals(502, get(address, "bytes=0-99").status)
    }

    // --- Where links are opened ---

    @Test
    fun aMegaLinkIsTestedAndMeasuredThroughItsAddress() = runBlocking {
        val before = Mega.server
        Mega.server = server
        val client = createHttpClient()
        try {
            val option = TorrentOption(quality = "1080p", release = "x", seeders = null, size = null, site = null, magnet = "", fileIndex = null, fileName = null, directUrl = link)
            assertEquals(video.size.toLong(), testDirectLink(client, option)?.totalBytes)
            assertEquals(video.size.toLong(), directLinkSize(client, option)?.bytes)
            apiAnswer = "[-9]"
            assertNull(testDirectLink(client, option.copy(directUrl = link.replace("AbCd", "Gone"))))
        } finally {
            Mega.server = before
            client.close()
        }
    }
}
