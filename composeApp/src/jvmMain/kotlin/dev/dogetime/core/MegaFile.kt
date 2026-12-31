package dev.dogetime.core

import io.ktor.client.HttpClient
import io.ktor.client.plugins.expectSuccess
import io.ktor.client.plugins.timeout
import io.ktor.client.request.post
import io.ktor.client.request.prepareGet
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.content.TextContent
import io.ktor.http.isSuccess
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random

/** Mega won't give the file, for the reason in [message], which is shown to the user. */
internal class MegaException(message: String, val isOverLimit: Boolean = false) : Exception(message)

private const val API_URL = "https://g.api.mega.co.nz/cs"
private const val BLOCK_BYTES = 16
private const val CHUNK_BYTES = 64 * 1024
private const val MAX_FAILURES = 4

/** What Mega answers with once an address has given all it will for now. */
private const val STATUS_OVER_LIMIT = 509

/** Mega's error numbers. */
private const val TRY_AGAIN = -3
private const val OVER_LIMIT = -17

/** Mega wants each request numbered. */
private val requestNumber = AtomicLong(Random.nextLong(1_000_000_000))

/** Reads the file of [link], decrypted, from anywhere in it. */
internal class MegaFile(private val client: HttpClient, private val link: MegaLink, private val retryDelayMs: Long = 500) {
    private class Source(val url: String, val size: Long)

    private val mutex = Mutex()
    private var source: Source? = null

    suspend fun size(): Long = source().size

    /** Where to download it: an address that works for a few hours. */
    private suspend fun source(): Source = mutex.withLock { source ?: askForSource().also { source = it } }

    /** The next one to ask gets a new address, unless another request already did. */
    private suspend fun giveUp(old: Source) = mutex.withLock { if (source === old) source = null }

    private suspend fun askForSource(): Source {
        repeat(MAX_FAILURES) { attempt ->
            val response = client.post("$API_URL?id=${requestNumber.incrementAndGet()}") {
                expectSuccess = false
                setBody(TextContent("""[{"a":"g","g":1,"ssl":2,"p":"${link.id}"}]""", ContentType.Application.Json))
            }
            if (!response.status.isSuccess()) throw IOException("Mega answered ${response.status.value}")
            val answer = parse(response.bodyAsText())
            // An error is a bare number, in or out of the list, or next to what is known of the file.
            val error = (answer as? JsonPrimitive)?.intOrNull ?: (answer as? JsonObject)?.int("e")?.takeIf { it != 0 }
            val url = (answer as? JsonObject)?.text("g")
            val size = (answer as? JsonObject)?.get("s")?.let { it as? JsonPrimitive }?.longOrNull
            when {
                error == TRY_AGAIN -> delay(retryDelayMs shl attempt)
                error == OVER_LIMIT -> throw overLimit()
                error != null -> throw MegaException("This file is no longer on Mega, or can't be shared right now. Try another stream.")
                url == null || size == null || size <= 0 -> throw IOException("Mega's answer has no file")
                else -> return Source(url, size)
            }
        }
        throw IOException("Mega is busy")
    }

    private fun parse(text: String): JsonElement? {
        val json = runCatching { Json.parseToJsonElement(text) }.getOrNull()
        return if (json is JsonArray) json.firstOrNull() else json
    }

    private fun JsonObject.text(name: String) = (get(name) as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.int(name: String) = (get(name) as? JsonPrimitive)?.intOrNull

    /**
     * Gives the bytes [from] to [to] (included) to [emit], in order. When the address expires or the connection
     * is lost, it carries on from there with a new address.
     */
    suspend fun read(from: Long, to: Long, emit: suspend (ByteArray) -> Unit) {
        var position = from
        var failures = 0
        while (position <= to) {
            val before = position
            var used: Source? = null
            try {
                val current = source().also { used = it }
                // Only whole blocks can be decrypted, so it starts at the one [position] is in.
                val block = position / BLOCK_BYTES
                val start = block * BLOCK_BYTES
                client.prepareGet("${current.url}/$start-$to") {
                    expectSuccess = false
                    timeout { connectTimeoutMillis = 15_000; socketTimeoutMillis = 30_000 }
                }.execute { response ->
                    if (response.status.value == STATUS_OVER_LIMIT) throw overLimit()
                    if (!response.status.isSuccess()) throw IOException("Mega refused the file (${response.status.value})")
                    val cipher = decryptFrom(block)
                    var extra = (position - start).toInt()
                    val channel = response.bodyAsChannel()
                    val buffer = ByteArray(CHUNK_BYTES)
                    while (position <= to) {
                        val read = channel.readAvailable(buffer)
                        if (read < 0) break
                        val plain = cipher.update(buffer, 0, read) ?: continue
                        val skipped = minOf(extra, plain.size)
                        extra -= skipped
                        val count = minOf((plain.size - skipped).toLong(), to - position + 1).toInt()
                        if (count == 0) continue
                        emit(if (count == plain.size) plain else plain.copyOfRange(skipped, skipped + count))
                        position += count
                    }
                }
                if (position <= to) throw IOException("The connection to Mega was lost")
            } catch (e: IOException) {
                if (position > before) failures = 0
                if (++failures >= MAX_FAILURES) throw e
                used?.let { giveUp(it) }
                delay(retryDelayMs * (failures - 1))
            }
        }
    }

    private fun decryptFrom(block: Long): Cipher {
        val counter = ByteBuffer.allocate(BLOCK_BYTES).put(link.nonce).putLong(block).array()
        return Cipher.getInstance("AES/CTR/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(link.aesKey, "AES"), IvParameterSpec(counter))
        }
    }

    private fun overLimit() =
        MegaException("You've reached Mega's free download limit. Try another stream, or this one again in a few hours.", isOverLimit = true)
}
