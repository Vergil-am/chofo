package dev.dogetime.core

import dev.dogetime.ui.player.HlsVariant
import dev.dogetime.ui.player.bestFor
import dev.dogetime.ui.player.parseHlsVariants
import dev.dogetime.ui.player.resolveUrl
import io.ktor.client.HttpClient
import io.ktor.client.plugins.ResponseException
import io.ktor.client.plugins.timeout
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.request
import io.ktor.http.HttpHeaders
import io.ktor.http.contentLength
import io.ktor.http.contentType
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** The download can't go on, for the reason in [message], which is shown to the user. */
internal class DirectDownloadException(message: String) : Exception(message)

/** How far a direct download is. [totalBytes] is 0 while unknown, and a guess for HLS. */
internal class DirectProgress {
    @Volatile var totalBytes = 0L
    @Volatile var fraction = 0f
    val doneBytes = AtomicLong()
}

/**
 * Downloads a direct link: a video file as it is, or an HLS stream as its pieces with a playlist to play them by.
 * What's there from an earlier try is carried on with, also under a new link to the same video.
 */
internal class DirectDownloader(
    private val client: HttpClient,
    private val retryDelayMs: Long = 2_000,
    /** Anything smaller is a "this video was removed" clip or an error page. */
    private val minVideoBytes: Long = 1_000_000,
) {
    /** Downloads [url] into [dir] as "[name].…". [height] is the wanted quality, for links with several. Returns the file to play. */
    suspend fun download(url: String, headers: Map<String, String>, dir: File, name: String, height: Int?, progress: DirectProgress): File {
        dir.mkdirs()
        return when (val answer = downloadFile(url, headers, dir, name, progress)) {
            is Answer.Video -> answer.file
            is Answer.Playlist -> downloadHls(answer, headers, dir, name, height, progress)
        }
    }

    private sealed interface Answer {
        class Video(val file: File) : Answer
        class Playlist(val url: String, val text: String) : Answer
    }

    // --- One file ---

    private suspend fun downloadFile(url: String, headers: Map<String, String>, dir: File, name: String, progress: DirectProgress): Answer {
        val part = File(dir, "video.part")
        val sizeFile = File(dir, "video.size")
        return retrying(progressOf = { part.length() }) {
            val have = part.length()
            client.prepareGet(url) { videoRequest(headers, "bytes=$have-") }.execute { response ->
                val from = response.rangeStart()
                val total = response.wholeSize()
                val sameVideo = from == have && (have == 0L || total == null || total == sizeFile.readLong())
                if (have > 0 && !sameVideo) {
                    part.delete()
                    // Whatever comes now, unless it's from the start, isn't what's needed.
                    if (from != 0L) throw IOException("The file changed")
                }
                val channel = response.bodyAsChannel()
                val first = channel.readStart()
                if (from == 0L) {
                    if (first.isPlaylist()) return@execute Answer.Playlist(response.request.url.toString(), (first + channel.readRest(MAX_PLAYLIST_BYTES)).decodeToString())
                    val type = response.contentType()?.toString().orEmpty().lowercase()
                    if (type.startsWith("text/") || "json" in type || (total != null && total < minVideoBytes)) {
                        throw DirectDownloadException("This link doesn't lead to a video any more. Try another one.")
                    }
                }
                if (total != null) {
                    sizeFile.writeText(total.toString())
                    checkSpace(dir, total - part.length())
                }
                progress.totalBytes = total ?: 0
                progress.doneBytes.set(part.length())
                FileOutputStream(part, true).use { out ->
                    channel.copy(first, out) { count ->
                        val done = progress.doneBytes.addAndGet(count.toLong())
                        if (total != null) progress.fraction = done.toFloat() / total
                    }
                }
                if (total != null && part.length() < total) throw IOException("The connection was lost")
                val video = File(dir, "$name.${videoExtension(part, url)}")
                if (!part.renameTo(video)) {
                    video.delete()
                    if (!part.renameTo(video)) throw DirectDownloadException("The finished video couldn't be saved.")
                }
                sizeFile.delete()
                Answer.Video(video)
            }
        }
    }

    // --- HLS ---

    /** One of the playlist's pieces, saved as [file]. [range] is set for a part of a bigger file. */
    private class Piece(val url: String, val file: File, val range: LongRange?)

    /** A playlist of pieces, rewritten to play from disk. [resources] (keys, headers) are fetched each time, before [segments]. */
    private class MediaPlaylist(val text: String, val resources: List<Piece>, val segments: List<Piece>, val outline: String)

    private suspend fun downloadHls(start: Answer.Playlist, headers: Map<String, String>, dir: File, name: String, height: Int?, progress: DirectProgress): File {
        val variant = parseHlsVariants(start.text, start.url).bestFor(height)
        val video = if (variant == null) start else fetchPlaylist(variant.url, headers)
        val videoList = localPlaylist(video, dir, "video")
        val audio = if (variant == null) emptyList() else audioTracks(start, variant)
        val audioLists = audio.mapIndexed { index, track -> localPlaylist(fetchPlaylist(track.url, headers), dir, "audio$index") }
        val lists = listOf(videoList) + audioLists

        // Pieces of another version of the video can't be mixed with these.
        val outlineFile = File(dir, "pieces.txt")
        val outline = lists.joinToString("\n") { it.outline }.hashCode().toString()
        val folders = lists.indices.map { File(dir, if (it == 0) "video" else "audio${it - 1}") }
        if (outlineFile.isFile && outlineFile.readText() != outline) folders.forEach { it.deleteRecursively() }
        folders.forEach { it.mkdirs() }
        outlineFile.writeText(outline)
        lists.zip(folders).forEach { (list, folder) ->
            list.resources.forEach { resource ->
                val before = resource.file.takeIf { it.isFile }?.readBytes()
                resource.file.delete()
                fetchPiece(resource, headers)
                // Under a new key, the pieces are other bytes too.
                if (before != null && !before.contentEquals(resource.file.readBytes())) {
                    folder.listFiles()?.filter { file -> list.segments.any { it.file == file } }?.forEach { it.delete() }
                }
            }
        }

        val pieces = lists.flatMap { it.segments }
        val done = AtomicInteger()
        fun finished(piece: Piece) {
            val bytes = progress.doneBytes.addAndGet(piece.file.length())
            val count = done.incrementAndGet()
            progress.totalBytes = if (count == pieces.size) bytes else bytes * pieces.size / count
            progress.fraction = count.toFloat() / pieces.size
        }
        progress.doneBytes.set(0)
        val (there, missing) = pieces.partition { it.file.isFile }
        there.forEach(::finished)
        val slots = Semaphore(PIECES_AT_ONCE)
        coroutineScope {
            missing.forEach { piece ->
                launch {
                    slots.withPermit {
                        fetchPiece(piece, headers)
                        finished(piece)
                        if (done.get() % 50 == 1) checkSpace(dir, progress.totalBytes - progress.doneBytes.get())
                    }
                }
            }
        }
        if (progress.doneBytes.get() < minVideoBytes) throw DirectDownloadException("This link doesn't lead to a video any more. Try another one.")

        val playable = File(dir, "$name.m3u8")
        if (audio.isEmpty()) {
            playable.writeText(videoList.text)
        } else {
            File(dir, "video.m3u8").writeText(videoList.text)
            audioLists.forEachIndexed { index, list -> File(dir, "audio$index.m3u8").writeText(list.text) }
            playable.writeText(
                buildString {
                    appendLine("#EXTM3U")
                    audio.forEachIndexed { index, track -> appendLine(track.line.replace(URI) { "URI=\"audio$index.m3u8\"" }) }
                    appendLine("#EXT-X-STREAM-INF:BANDWIDTH=${maxOf(variant!!.bitrate, 1)},AUDIO=\"${audio.first().group}\"")
                    appendLine("video.m3u8")
                },
            )
        }
        return playable
    }

    private class AudioTrack(val line: String, val url: String, val group: String)

    /** The audio kept apart from [variant]'s video, if it is. */
    private fun audioTracks(master: Answer.Playlist, variant: HlsVariant): List<AudioTrack> {
        val lines = master.text.lines().map { it.trim() }
        val group = lines.withIndex().firstNotNullOfOrNull { (index, line) ->
            if (!line.startsWith("#EXT-X-STREAM-INF:")) return@firstNotNullOfOrNull null
            val uri = lines.drop(index + 1).firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
            if (uri != null && resolveUrl(master.url, uri) == variant.url) AUDIO.find(line)?.groupValues?.get(1) else null
        } ?: return emptyList()
        return lines.filter { it.startsWith("#EXT-X-MEDIA:") && "TYPE=AUDIO" in it && "GROUP-ID=\"$group\"" in it }
            .mapNotNull { line -> URI.find(line)?.let { AudioTrack(line, resolveUrl(master.url, it.groupValues[1]), group) } }
    }

    private suspend fun fetchPlaylist(url: String, headers: Map<String, String>): Answer.Playlist = retrying({ 0 }) {
        client.prepareGet(url) { videoRequest(headers, null) }.execute { response ->
            val bytes = response.bodyAsChannel().readRest(MAX_PLAYLIST_BYTES)
            if (!bytes.isPlaylist()) throw DirectDownloadException("This link's playlist can't be read. Try another one.")
            Answer.Playlist(response.request.url.toString(), bytes.decodeToString())
        }
    }

    /** [playlist] with its pieces in [folder] of [dir]. */
    private fun localPlaylist(playlist: Answer.Playlist, dir: File, folder: String): MediaPlaylist {
        val lines = playlist.text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.none { it == "#EXT-X-ENDLIST" || it == "#EXT-X-PLAYLIST-TYPE:VOD" }) {
            throw DirectDownloadException("Live streams can't be downloaded.")
        }
        val resources = linkedMapOf<String, Piece>()
        val segments = mutableListOf<Piece>()
        var range: LongRange? = null
        var rangeEnd = 0L // of the last range, where one without a start goes on
        var isFragmented = false

        /** [line] with its URI on disk. The player only opens files that are named like media, keys included. */
        fun withLocalUri(line: String, extension: String): String {
            val uri = URI.find(line)?.groupValues?.get(1) ?: return line
            val part = BYTERANGE_ATTRIBUTE.find(line)?.let { rangeOf(it.groupValues[1], 0) }
            val piece = resources.getOrPut("$uri $part") {
                Piece(resolveUrl(playlist.url, uri), File(dir, "$folder/r${resources.size}.$extension"), part)
            }
            return line.replace(URI) { "URI=\"$folder/${piece.file.name}\"" }.replace(BYTERANGE_ATTRIBUTE, "")
        }

        val local = lines.mapNotNull { line ->
            when {
                line.startsWith("#EXT-X-KEY:") -> {
                    val method = METHOD.find(line)?.groupValues?.get(1)
                    val format = KEYFORMAT.find(line)?.groupValues?.get(1)
                    if (method !in setOf("NONE", "AES-128") || (format != null && format != "identity")) {
                        throw DirectDownloadException("This video is copy-protected, so it can't be downloaded.")
                    }
                    withLocalUri(line, "ts")
                }
                line.startsWith("#EXT-X-MAP:") -> withLocalUri(line, "mp4").also { isFragmented = true }
                line.startsWith("#EXT-X-BYTERANGE:") -> {
                    range = rangeOf(line.substringAfter(':'), rangeEnd)?.also { rangeEnd = it.last + 1 }
                    null
                }
                line.startsWith("#") -> line
                else -> {
                    val extension = line.substringBefore('?').substringAfterLast('/').substringAfterLast('.', "").lowercase()
                        .takeIf { it in PIECE_EXTENSIONS } ?: if (isFragmented) "m4s" else "ts"
                    val piece = Piece(resolveUrl(playlist.url, line), File(dir, "$folder/${segments.size}.$extension"), range)
                    segments += piece
                    range = null
                    "$folder/${piece.file.name}"
                }
            }
        }
        if (segments.isEmpty()) throw DirectDownloadException("This link's playlist is empty. Try another one.")
        val outline = lines.filter { it.startsWith("#EXTINF:") || it.startsWith("#EXT-X-BYTERANGE:") }.joinToString("\n")
        val ended = if ("#EXT-X-ENDLIST" in local) local else local + "#EXT-X-ENDLIST"
        return MediaPlaylist(ended.joinToString("\n", postfix = "\n"), resources.values.toList(), segments, outline)
    }

    /** "length@start", or "length" to go on at [next]. */
    private fun rangeOf(text: String, next: Long): LongRange? {
        val length = text.substringBefore('@').trim().toLongOrNull() ?: return null
        val start = text.substringAfter('@', "").trim().toLongOrNull() ?: next
        return start until start + length
    }

    private suspend fun fetchPiece(piece: Piece, headers: Map<String, String>) = retrying({ 0 }) {
        val temp = File(piece.file.path + ".tmp")
        client.prepareGet(piece.url) { videoRequest(headers, piece.range?.let { "bytes=${it.first}-${it.last}" }) }.execute { response ->
            if (piece.range != null && response.status.value != 206) throw DirectDownloadException("This link's server can't send parts of a file. Try another one.")
            val length = response.contentLength()
            FileOutputStream(temp).use { out -> response.bodyAsChannel().copy(ByteArray(0), out) {} }
            if (length != null && temp.length() < length) throw IOException("The connection was lost")
        }
        if (!temp.renameTo(piece.file)) throw IOException("A piece couldn't be saved")
    }

    // --- Requests ---

    /** Runs [block] again when the connection fails, until it has failed [MAX_FAILURES] times without [progressOf] growing. */
    private suspend fun <T> retrying(progressOf: () -> Long, block: suspend () -> T): T {
        var failures = 0
        var best = progressOf()
        while (true) {
            try {
                return block()
            } catch (e: ResponseException) {
                val status = e.response.status.value
                val isPassing = status == 408 || status == 429 || status >= 500
                if (!isPassing && status != 416) {
                    throw DirectDownloadException("The link has expired or was refused ($status). Pick the same stream again to carry on.")
                }
                if (++failures >= MAX_FAILURES) throw DirectDownloadException("The video's server isn't answering ($status). Try again later.")
            } catch (e: IOException) {
                if (progressOf() > best) failures = 0
                best = maxOf(best, progressOf())
                if (++failures >= MAX_FAILURES) throw DirectDownloadException("The connection was lost. Retry to carry on from here.")
            }
            delay(retryDelayMs * failures)
        }
    }

    private fun HttpRequestBuilder.videoRequest(headers: Map<String, String>, range: String?) {
        headers.forEach { (name, value) -> if (name.lowercase() !in SKIPPED_HEADERS) header(name, value) }
        range?.let { header(HttpHeaders.Range, it) }
        header(HttpHeaders.AcceptEncoding, "identity")
        timeout { connectTimeoutMillis = 15_000; socketTimeoutMillis = 30_000 }
    }

    private fun checkSpace(dir: File, needed: Long) {
        if (needed > dir.usableSpace) throw DirectDownloadException("There isn't enough free space for this video.")
    }

    private companion object {
        const val PIECES_AT_ONCE = 4
        const val MAX_FAILURES = 5
        const val MAX_PLAYLIST_BYTES = 8 * 1024 * 1024

        /** They'd contradict the request's own. */
        val SKIPPED_HEADERS = setOf("range", "host", "content-length", "content-type", "accept-encoding")
        val PIECE_EXTENSIONS = setOf("ts", "m4s", "mp4", "m4a", "m4v", "aac", "mp3", "ac3", "ec3")
        val URI = Regex("""URI="([^"]*)"""")
        val AUDIO = Regex("""[:,]AUDIO="([^"]*)"""")
        val METHOD = Regex("""METHOD=([^,]+)""")
        val KEYFORMAT = Regex("""KEYFORMAT="([^"]*)"""")
        val BYTERANGE_ATTRIBUTE = Regex(""",BYTERANGE="([^"]*)"""")
    }
}

private fun File.readLong(): Long? = takeIf { it.isFile }?.readText()?.trim()?.toLongOrNull()

/** Where in the file the answer starts: at 0 when the server ignored the range. */
private fun HttpResponse.rangeStart(): Long =
    if (status.value != 206) 0 else headers[HttpHeaders.ContentRange]?.substringAfter("bytes ")?.substringBefore('-')?.trim()?.toLongOrNull() ?: 0

/** The whole file's size, when the server says. */
private fun HttpResponse.wholeSize(): Long? =
    if (status.value == 206) headers[HttpHeaders.ContentRange]?.substringAfterLast('/')?.toLongOrNull() else contentLength()

private fun ByteArray.isPlaylist() = decodeToString(0, minOf(size, 16)).removePrefix("\uFEFF").startsWith("#EXTM3U")

/** The first few bytes, to tell what it is. */
private suspend fun ByteReadChannel.readStart(): ByteArray {
    val start = ByteArray(16)
    var count = 0
    while (count < start.size) {
        val read = readAvailable(start, count, start.size - count)
        if (read < 0) break
        count += read
    }
    return start.copyOf(count)
}

private suspend fun ByteReadChannel.readRest(max: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(64 * 1024)
    while (true) {
        val read = readAvailable(buffer)
        if (read < 0) return out.toByteArray()
        out.write(buffer, 0, read)
        if (out.size() > max) throw DirectDownloadException("This link's playlist can't be read. Try another one.")
    }
}

private suspend fun ByteReadChannel.copy(first: ByteArray, out: FileOutputStream, onBytes: (Int) -> Unit) {
    out.write(first)
    onBytes(first.size)
    val buffer = ByteArray(256 * 1024)
    while (true) {
        val read = readAvailable(buffer)
        if (read < 0) return
        out.write(buffer, 0, read)
        onBytes(read)
    }
}

/** By what the file is, as links often don't say, else by the link. */
internal fun videoExtension(file: File, url: String): String {
    val start = ByteArray(12)
    file.inputStream().use { it.read(start) }
    return when {
        start.decodeToString(4, 8) == "ftyp" -> "mp4"
        start[0] == 0x1A.toByte() && start[1] == 0x45.toByte() -> "mkv"
        start[0] == 0x47.toByte() -> "ts"
        else -> url.substringBefore('?').substringBefore('#').substringAfterLast('/').substringAfterLast('.', "").lowercase()
            .takeIf { it in setOf("mp4", "mkv", "webm", "avi", "mov", "ts", "m4v") } ?: "mp4"
    }
}

/** [title] as a file name on every system. */
internal fun safeFileName(title: String): String =
    title.replace(Regex("[^\\p{L}\\p{M}\\p{N} ._()-]"), " ").replace(Regex("\\s+"), " ").trim(' ', '.').take(80).trim(' ', '.').ifEmpty { "video" }
