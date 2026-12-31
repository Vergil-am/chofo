package dev.dogetime.ui.watch

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.dogetime.core.CrashReports
import dev.dogetime.core.CapturedStream
import dev.dogetime.core.ExternalPlayer
import dev.dogetime.core.TorrentProgress
import dev.dogetime.core.TorrentStream
import dev.dogetime.core.Torrents
import dev.dogetime.core.isMegaLink
import dev.dogetime.core.playableUrl
import dev.dogetime.domain.MediaItem
import dev.dogetime.domain.RememberedStream
import dev.dogetime.domain.Subtitle
import dev.dogetime.domain.TorrentOption
import dev.dogetime.domain.extractInfoHash
import dev.dogetime.domain.WatchTarget
import dev.dogetime.ui.player.PlaybackSource
import dev.dogetime.ui.player.PlayerSidePanel
import dev.dogetime.ui.player.PlayerViewModelFactory
import dev.dogetime.ui.player.StartWatch
import dev.dogetime.ui.player.VideoPlayerScreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

private const val MESSAGE_DURATION_MS = 4_000L

/** How long a stream opened by itself gets before the next one is tried. */
private const val LINK_START_MS = 20_000L
private const val TORRENT_START_MS = 45_000L
private const val TORRENT_OPEN_MS = 20_000L
private const val TORRENT_STALL_MS = 25_000L

/**
 * A stream to play: a torrent's magnet link and which of its files to play (see [Torrents.open]),
 * or a direct link from a stream add-on ([directUrl], with its [headers]).
 */
data class TorrentPick(
    val magnet: String,
    val fileName: String?,
    val fileIndex: Int?,
    val season: Int? = null,
    val episode: Int? = null,
    val directUrl: String? = null,
    val headers: Map<String, String> = emptyMap(),
    /** See [CapturedStream.hidesSeeking]. */
    val hidesSeeking: Boolean = false,
    /** How to open it again later, saved with the watch progress. */
    val remembered: RememberedStream? = null,
    /** The subtitle files that come with it. */
    val subtitles: List<Subtitle> = emptyList(),
)

/** Whether [option] is the stream this pick plays: the same file of the same torrent, or the same link. */
internal fun TorrentPick.isSameStream(option: TorrentOption): Boolean {
    val direct = directUrl
    if (direct != null || option.directUrl != null) {
        if (direct == option.directUrl) return true
        // Direct links are often fetched again (they expire), so the file name tells them apart.
        val name = option.fileName ?: option.release
        return direct != null && option.directUrl != null && name == (fileName ?: remembered?.fileName)
    }
    return extractInfoHash(magnet).equals(extractInfoHash(option.magnet), ignoreCase = true) &&
        (fileIndex == option.fileIndex || (fileIndex == null && fileName != null && fileName == option.fileName))
}

/**
 * Plays [pick]: the torrent's video file is downloaded in order while it plays, and streamed to
 * the app's player from a local server. Leaving the screen stops the download and deletes it.
 * With a [bufferSeconds] above 0, that much of the video is downloaded before the player opens,
 * sized from the file's size over [runtimeMinutes] (a typical runtime when it's unknown).
 * With [onFailed], a stream that doesn't get going is reported there soon, and [onStarted] says it did.
 */
@Composable
internal fun MagnetPlayer(
    pick: TorrentPick,
    title: String,
    onBack: () -> Unit,
    onChangeSource: () -> Unit,
    modifier: Modifier = Modifier,
    backdropUrl: String? = null,
    target: WatchTarget? = null,
    mediaItem: MediaItem? = null,
    createPlayerViewModel: PlayerViewModelFactory,
    bufferSeconds: Int = 0,
    runtimeMinutes: Int? = null,
    logoUrl: String? = null,
    sidePanels: List<PlayerSidePanel> = emptyList(),
    onStarted: () -> Unit = {},
    onFailed: (() -> Unit)? = null,
    /** How much of the wait before the player opens is done, 0 to 1. */
    onBuffering: (Float) -> Unit = {},
) {
    // A direct link needs no torrent: play it straight away.
    val direct = pick.directUrl
    if (direct != null) {
        DirectStreamPlayer(
            stream = CapturedStream(direct, pick.headers, pick.hidesSeeking),
            remembered = pick.remembered,
            subtitles = pick.subtitles,
            title = title,
            target = target,
            mediaItem = mediaItem,
            onBack = onBack,
            createPlayerViewModel = createPlayerViewModel,
            modifier = modifier,
            sidePanels = sidePanels,
            startWatch = onFailed?.let { StartWatch(LINK_START_MS, onStarted, it) },
            backdropUrl = backdropUrl,
            onChangeSource = onChangeSource,
        )
        return
    }

    var torrent by remember { mutableStateOf<TorrentStream?>(null) }
    var progress by remember { mutableStateOf(TorrentProgress()) }
    var error by remember { mutableStateOf<String?>(null) }
    // "Try again" bumps this to open the magnet link again.
    var attempt by remember { mutableIntStateOf(0) }

    LaunchedEffect(attempt) {
        error = null
        progress = TorrentProgress()
        torrent = try {
            Torrents.open(
                magnet = pick.magnet,
                fileName = pick.fileName,
                fileIndex = pick.fileIndex,
                season = pick.season,
                episode = pick.episode,
            ) { progress = it }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CrashReports.recordError(e, "torrent", oncePerDay = true)
            error = e.message ?: "The magnet link couldn't be opened."
            null
        }
    }
    val opened = torrent
    if (onFailed != null && opened == null) {
        LaunchedEffect(Unit) {
            withTimeoutOrNull(TORRENT_OPEN_MS) { snapshotFlow { error }.first { it != null } }
            onFailed()
        }
    }
    DisposableEffect(opened) {
        onDispose { opened?.close() }
    }

    var message by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(message) {
        if (message != null) {
            delay(MESSAGE_DURATION_MS)
            message = null
        }
    }

    if (opened != null) {
        val live by opened.progress.collectAsState()
        // Read once per opened torrent: changing the setting mid-way doesn't pause playback.
        var buffered by remember(opened) { mutableStateOf(bufferSeconds <= 0) }
        // The runtime may arrive while buffering: the wait reads the latest.
        val minutes = runtimeMinutes ?: if (target is WatchTarget.Episode) FALLBACK_EPISODE_MINUTES else FALLBACK_MOVIE_MINUTES
        val currentMinutes by rememberUpdatedState(minutes)
        LaunchedEffect(opened) {
            if (!buffered) {
                opened.progress.first { it.size > 0 && it.bufferedBytes >= bufferTarget(bufferSeconds, currentMinutes, it.size) }
                buffered = true
            }
        }
        if (onFailed != null && !buffered) {
            LaunchedEffect(opened) {
                var before = -1L
                while (opened.progress.value.bufferedBytes > before) {
                    before = opened.progress.value.bufferedBytes
                    delay(TORRENT_STALL_MS)
                }
                onFailed()
            }
        }
        if (!buffered) {
            val wanted = bufferTarget(bufferSeconds, minutes, live.size)
            LaunchedEffect(live.bufferedBytes, wanted) { onBuffering((live.bufferedBytes.toFloat() / wanted).coerceIn(0f, 1f)) }
            Box(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                if (backdropUrl != null) BlurredBackdrop(backdropUrl, Modifier.fillMaxSize())
                WatchPage(title = title, pageShown = false, onBack = onBack, onChangeSource = onChangeSource) {
                    TorrentBuffering(
                        progress = live,
                        bufferSeconds = bufferSeconds,
                        runtimeMinutes = minutes,
                        title = title,
                        logoUrl = logoUrl,
                        onPlayNow = { buffered = true },
                    )
                }
            }
            return
        }
        Box(modifier.fillMaxSize()) {
            VideoPlayerScreen(
                source = PlaybackSource.Stream(opened.stream, title, target, mediaItem, pick.remembered, pick.subtitles),
                createViewModel = createPlayerViewModel,
                onBack = onBack,
                onOpenExternal = ExternalPlayer.name?.let {
                    { message = ExternalPlayer.play(opened.stream, title) ?: "Opening in $it…" }
                },
                status = { TorrentStatsChip(live) },
                sidePanels = sidePanels,
                startWatch = onFailed?.let { StartWatch(TORRENT_START_MS, onStarted, it) },
            )
            message?.let { MessageChip(it, Modifier.align(Alignment.BottomCenter).padding(bottom = 96.dp)) }
        }
        return
    }

    Box(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        if (backdropUrl != null) BlurredBackdrop(backdropUrl, Modifier.fillMaxSize())
        WatchPage(title = title, pageShown = false, onBack = onBack, onChangeSource = onChangeSource) {
            Column(
                modifier = Modifier.fillMaxSize().padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
            ) {
                val failed = error
                if (failed != null) {
                    Text(failed, textAlign = TextAlign.Center, modifier = Modifier.widthIn(max = 360.dp))
                    Button(onClick = { attempt++ }) {
                        Text("Try again")
                    }
                } else {
                    // The logo waits in grey, to fill once the download starts.
                    if (bufferSeconds > 0) FillingTitleLogo(logoUrl = logoUrl, title = title, progress = 0f) else CircularProgressIndicator()
                    Text(
                        when {
                            progress.peers == 0 -> "Looking for peers…"
                            progress.peers == 1 -> "Connected to 1 peer, getting the file list…"
                            else -> "Connected to ${progress.peers} peers, getting the file list…"
                        },
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

@Composable
private fun DirectStreamPlayer(
    stream: CapturedStream,
    remembered: RememberedStream?,
    subtitles: List<Subtitle>,
    title: String,
    target: WatchTarget?,
    mediaItem: MediaItem?,
    onBack: () -> Unit,
    createPlayerViewModel: PlayerViewModelFactory,
    modifier: Modifier,
    sidePanels: List<PlayerSidePanel>,
    startWatch: StartWatch?,
    backdropUrl: String?,
    onChangeSource: () -> Unit,
) {
    // Mega's files are opened through a local address, which has to be asked for first.
    var playable by remember(stream) { mutableStateOf(stream.takeUnless { isMegaLink(it.url) }) }
    var error by remember(stream) { mutableStateOf<String?>(null) }
    var attempt by remember(stream) { mutableIntStateOf(0) }
    val opened = playable
    if (opened == null) {
        LaunchedEffect(stream, attempt) {
            error = null
            try {
                playable = withTimeoutOrNull(LINK_START_MS) { stream.copy(url = playableUrl(stream.url)) }
                if (playable == null) error = "Mega isn't answering. Try again, or another stream."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "The link couldn't be opened."
            }
            if (error != null) startWatch?.onFailed?.invoke()
        }
        Box(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            if (backdropUrl != null) BlurredBackdrop(backdropUrl, Modifier.fillMaxSize())
            WatchPage(title = title, pageShown = false, onBack = onBack, onChangeSource = onChangeSource) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                ) {
                    val failed = error
                    if (failed != null) {
                        Text(failed, textAlign = TextAlign.Center, modifier = Modifier.widthIn(max = 360.dp))
                        Button(onClick = { attempt++ }) { Text("Try again") }
                    } else {
                        CircularProgressIndicator()
                    }
                }
            }
        }
        return
    }
    var message by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(message) {
        if (message != null) {
            delay(MESSAGE_DURATION_MS)
            message = null
        }
    }
    Box(modifier.fillMaxSize()) {
        VideoPlayerScreen(
            source = PlaybackSource.Stream(opened, title, target, mediaItem, remembered, subtitles),
            createViewModel = createPlayerViewModel,
            onBack = onBack,
            onOpenExternal = ExternalPlayer.name?.let {
                { message = ExternalPlayer.play(opened, title) ?: "Opening in $it…" }
            },
            sidePanels = sidePanels,
            startWatch = startWatch,
        )
        message?.let { MessageChip(it, Modifier.align(Alignment.BottomCenter).padding(bottom = 96.dp)) }
    }
}
