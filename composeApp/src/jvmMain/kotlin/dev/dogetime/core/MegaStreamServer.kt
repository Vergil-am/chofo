package dev.dogetime.core

import io.ktor.client.HttpClient
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.ranges
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytesWriter
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.produce
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/** Read ahead of the player, in [MegaFile]'s pieces of up to 64 KB. */
private const val PIECES_AHEAD = 8

/**
 * Serves files on Mega, decrypted, at local addresses that players and downloads can open and seek in. Each file's
 * address holds a random token, so other apps on the device can't guess it. Starts with the first link, and stays.
 */
internal class MegaStreamServer(private val client: HttpClient, private val retryDelayMs: Long = 500) {
    private val files = ConcurrentHashMap<String, MegaFile>()
    private val tokens = mutableMapOf<String, String>()
    private val mutex = Mutex()
    private var port: Int? = null

    private val server = embeddedServer(CIO, host = "127.0.0.1", port = 0) {
        routing {
            get("/$MEGA_PATH/{token}/video") {
                val file = files[call.parameters["token"]]
                if (file == null) call.respond(HttpStatusCode.NotFound) else call.respondFile(file)
            }
        }
    }

    /**
     * The local address of the Mega link [url], the same one each time. Asks Mega for the file first, so a link
     * that doesn't work throws here, with a message for the user.
     */
    suspend fun addressOf(url: String): String {
        val link = MegaLink.parse(url) ?: throw MegaException("This Mega link is incomplete. Try another stream.")
        // By the whole key too: the same file with a wrong key is another link.
        val name = link.id + link.aesKey.toHexString() + link.nonce.toHexString()
        val (token, file) = mutex.withLock {
            val token = tokens.getOrPut(name) { newToken() }
            token to files.getOrPut(token) { MegaFile(client, link, retryDelayMs) }
        }
        try {
            file.size()
        } catch (_: IOException) {
            throw MegaException("Mega isn't answering. Check your connection, or try another stream.")
        }
        val port = mutex.withLock {
            port ?: run {
                server.startSuspend(wait = false)
                server.engine.resolvedConnectors().first().port.also { port = it }
            }
        }
        return "http://127.0.0.1:$port/$MEGA_PATH/$token/video"
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun ApplicationCall.respondFile(file: MegaFile) {
        val size = try {
            file.size()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return respond(statusFor(e))
        }
        val requested = request.ranges()
        val range = requested?.merge(size)?.firstOrNull()
        if (requested != null && range == null) {
            response.header(HttpHeaders.ContentRange, "bytes */$size")
            return respond(HttpStatusCode.RequestedRangeNotSatisfiable)
        }
        val from = range?.first ?: 0L
        val to = range?.last ?: (size - 1)

        // Supervised, so a failed download is only seen here, as the channel's.
        supervisorScope {
            val pieces = produce(capacity = PIECES_AHEAD) { file.read(from, to) { send(it) } }
            try {
                // Once the answer has started it can't become an error any more, so the first piece is waited for.
                val first = try {
                    pieces.receive()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    respond(statusFor(e))
                    return@supervisorScope
                }
                response.header(HttpHeaders.AcceptRanges, "bytes")
                if (range != null) response.header(HttpHeaders.ContentRange, "bytes $from-$to/$size")
                // A player that seeks closes this connection, which ends the loop with an exception.
                respondBytesWriter(
                    contentType = ContentType.Application.OctetStream,
                    status = if (range != null) HttpStatusCode.PartialContent else HttpStatusCode.OK,
                    contentLength = to - from + 1,
                ) {
                    writeFully(first)
                    for (piece in pieces) writeFully(piece)
                }
            } finally {
                pieces.cancel()
            }
        }
    }

    private fun statusFor(e: Exception): HttpStatusCode = when {
        e is MegaException && e.isOverLimit -> HttpStatusCode(509, "Over Limit")
        e is MegaException -> HttpStatusCode.Gone
        else -> HttpStatusCode.BadGateway
    }

    fun stop() = server.stop(gracePeriodMillis = 0, timeoutMillis = 1_000)

    private fun newToken(): String = ByteArray(16).also(SecureRandom()::nextBytes).toHexString()
}
