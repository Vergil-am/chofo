package dev.dogetime.ui.player

import androidx.compose.foundation.focusGroup
import androidx.compose.runtime.withFrameNanos
import dev.dogetime.core.PlatformBackHandler
import dev.dogetime.ui.components.LocalIsTv
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.draw.clip
import dev.chrisbanes.haze.ExperimentalHazeApi
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import dev.dogetime.ui.components.GlassPanelShape
import dev.dogetime.ui.components.glassOrSolid
import dev.dogetime.ui.components.rememberGlassPanelStyle
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import dev.dogetime.core.CapturedStream
import dev.dogetime.core.rememberViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

private const val CONTROLS_HIDE_DELAY_MS = 3_500L
private const val FEEDBACK_DURATION_MS = 700L
internal const val DOUBLE_TAP_SEEK_MS = 10_000L
private const val KEY_SEEK_MS = 5_000L
private const val PROGRESS_SAVE_INTERVAL_MS = 5_000L
private const val TRACKS_WAIT_MS = 1_500L

/** Builds the [PlayerViewModel] for a [PlaybackSource]. Provided by the app's container. */
typealias PlayerViewModelFactory = (PlaybackSource) -> PlayerViewModel

/**
 * A panel the player slides in from the side, over the video, e.g. other sources or episodes.
 * [label] and [icon] make its button in the top bar; [content] gets a callback that closes it.
 */
class PlayerSidePanel(
    val label: String,
    val icon: ImageVector,
    val content: @Composable (onClose: () -> Unit) -> Unit,
)

/**
 * Tells whoever opened a stream whether it starts: [onFailed] when it can't be played or hasn't
 * begun after [timeoutMs], else [onStarted].
 */
class StartWatch(val timeoutMs: Long, val onStarted: () -> Unit, val onFailed: () -> Unit)

/**
 * Full-screen player for [source] with auto-hiding controls: a top bar (back, title, speed,
 * external player), large center buttons, and a seek bar. On touch screens a tap shows or hides
 * the controls and a double tap on either side seeks; with a mouse a click pauses and a double
 * click toggles fullscreen. [onOpenExternal] adds a button that hands the stream to another app.
 * [status] is shown under the top bar with the controls, and under the spinner while the video
 * stalls (for a torrent: its peers, speed and progress).
 */
@Composable
fun VideoPlayerScreen(
    source: PlaybackSource,
    createViewModel: PlayerViewModelFactory,
    onBack: () -> Unit,
    onOpenExternal: (() -> Unit)?,
    modifier: Modifier = Modifier,
    status: (@Composable () -> Unit)? = null,
    sidePanels: List<PlayerSidePanel> = emptyList(),
    startWatch: StartWatch? = null,
) {
    // Sources are data classes, so an equal source on recomposition keeps the same ViewModel.
    val viewModel = rememberViewModel(source) { createViewModel(source) }
    val state by viewModel.state.collectAsState()

    PlayerSystemUiEffect()
    val playback = state.playback
    if (playback == null) {
        // A download's files are still being looked up, or turned out to be missing.
        Box(modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            val error = state.loadError
            if (error != null) {
                ErrorPanel(message = error, actionLabel = "Back", onAction = onBack, onOpenExternal = null)
            } else {
                CircularProgressIndicator(color = ControlTint)
            }
        }
        return
    }

    // "Try again" starts a fresh player.
    var attempt by remember(playback.stream) { mutableIntStateOf(0) }
    key(playback.stream, attempt) {
        PlayerContent(
            viewModel = viewModel,
            state = state,
            stream = playback.stream,
            title = playback.title,
            onBack = onBack,
            onOpenExternal = onOpenExternal,
            onRetry = { attempt++ },
            modifier = modifier,
            status = status,
            sidePanels = sidePanels,
            startWatch = startWatch,
        )
    }
}

/** Transient label shown over the video: a double-tap seek, or the new fit mode. */
internal data class Feedback(val text: String, val alignment: Alignment, val id: Int, val seekMs: Long = 0L)

@Composable
private fun PlayerContent(
    viewModel: PlayerViewModel,
    state: PlayerUiState,
    stream: CapturedStream,
    title: String,
    onBack: () -> Unit,
    onOpenExternal: (() -> Unit)?,
    onRetry: () -> Unit,
    modifier: Modifier,
    status: (@Composable () -> Unit)?,
    sidePanels: List<PlayerSidePanel>,
    startWatch: StartWatch?,
) {
    val controller = rememberVideoPlayerController(stream, title)
    LaunchedEffect(controller) {
        val watch = startWatch ?: return@LaunchedEffect
        val started = withTimeoutOrNull(watch.timeoutMs) {
            snapshotFlow {
                when {
                    // Android's player reports a stream it can't open as one that ended at once.
                    controller.error != null || (controller.isEnded && controller.durationMs <= 0) -> false
                    !controller.isBuffering -> true
                    else -> null
                }
            }.filterNotNull().first()
        }
        if (started == true) watch.onStarted() else watch.onFailed()
    }
    val fullscreen = rememberFullscreenController()
    var fit by remember { mutableStateOf(VideoFit.Fit) }

    var controlsVisible by remember { mutableStateOf(true) }
    var interactions by remember { mutableIntStateOf(0) }
    var scrubbing by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    // Index into sidePanels of the open panel, or -1.
    var openPanel by remember { mutableIntStateOf(-1) }
    val panelOpen = openPanel in sidePanels.indices
    val hazeState = rememberHazeState()
    fun showControls() {
        controlsVisible = true
        interactions++
    }
    // Controls fade out while playing, unless the user is using them.
    LaunchedEffect(controlsVisible, controller.isPlaying, interactions, scrubbing, menuOpen, panelOpen) {
        if (controlsVisible && controller.isPlaying && !scrubbing && !menuOpen && !panelOpen) {
            delay(CONTROLS_HIDE_DELAY_MS)
            controlsVisible = false
        }
    }

    var feedback by remember { mutableStateOf<Feedback?>(null) }
    LaunchedEffect(feedback) {
        if (feedback != null) {
            delay(FEEDBACK_DURATION_MS)
            feedback = null
        }
    }

    val isReady = controller.durationMs > 0L

    // Load the ViewModel's subtitle file once the video is ready. A fresh controller (after
    // "Try again") starts at -1, so it loads the current file again.
    val subtitleFile = state.subtitleFile
    var loadedSubtitleId by remember { mutableIntStateOf(-1) }
    LaunchedEffect(subtitleFile, isReady) {
        if (subtitleFile != null && isReady && subtitleFile.id != loadedSubtitleId) {
            loadedSubtitleId = subtitleFile.id
            controller.addExternalSubtitle(subtitleFile.path, subtitleFile.language, subtitleFile.language)
            if (subtitleFile.announce) {
                feedback = Feedback(subtitleFile.language, Alignment.Center, (feedback?.id ?: 0) + 1)
            }
        }
    }

    // Turn on subtitles in the preferred language: the video's own, else the first one found online.
    LaunchedEffect(isReady) {
        if (!isReady) return@LaunchedEffect
        val language = viewModel.preferredSubtitleLanguage() ?: return@LaunchedEffect
        // The tracks may be listed a moment after the duration is known.
        withTimeoutOrNull(TRACKS_WAIT_MS) { snapshotFlow { controller.subtitleTracks }.first { it.isNotEmpty() } }
        if (!viewModel.mayChooseSubtitles) return@LaunchedEffect
        val track = controller.subtitleTracks.inLanguage(language)
        if (track != null) {
            if (track != controller.selectedSubtitleTrack) controller.selectSubtitleTrack(track)
            return@LaunchedEffect
        }
        val before = controller.selectedSubtitleTrack
        val found = viewModel.findSubtitle(language) ?: return@LaunchedEffect
        // Unless the user chose meanwhile.
        if (viewModel.mayChooseSubtitles && controller.selectedSubtitleTrack == before) viewModel.pickSubtitle(found)
    }

    // Resume from the saved position once the duration is known.
    LaunchedEffect(isReady) {
        if (isReady) {
            viewModel.resumePosition(controller.durationMs)?.let(controller::seekTo)
        }
    }

    fun currentPosition(): Long {
        val dur = controller.durationMs
        return if (controller.isEnded && dur > 0) dur else controller.positionMs
    }

    // Save the position every few seconds while the player is open.
    LaunchedEffect(controller) {
        while (true) {
            delay(PROGRESS_SAVE_INTERVAL_MS)
            viewModel.saveProgress(currentPosition(), controller.durationMs)
        }
    }

    // Mark the video finished as soon as it ends, and sync it.
    LaunchedEffect(controller.isEnded) {
        val dur = controller.durationMs
        if (controller.isEnded && dur > 0) viewModel.saveProgress(dur, dur, urgent = true)
    }

    // Play and pause save the position and sync it to the account (a few seconds later, so a
    // quick pause and resume is one request).
    LaunchedEffect(controller.isPlaying) {
        val dur = controller.durationMs
        if (dur > 0 && !controller.isEnded) viewModel.saveProgress(currentPosition(), dur, urgent = true)
    }

    // Save the final position on exit. It is read now, before the controller is released, and
    // saved on the app scope, since the ViewModel is being cleared too.
    DisposableEffect(controller) {
        onDispose { viewModel.saveFinalProgress(currentPosition(), controller.durationMs) }
    }

    fun onTurnOffSubtitles() {
        controller.selectSubtitleTrack(null)
        viewModel.onSubtitlesOff()
    }
    fun seekWithFeedback(deltaMs: Long) {
        val previous = feedback
        val forward = deltaMs > 0
        // Repeated taps on the same side add up, like in most mobile players.
        val total = if (previous != null && previous.seekMs != 0L && (previous.seekMs > 0) == forward) {
            previous.seekMs + deltaMs
        } else {
            deltaMs
        }
        controller.seekBy(deltaMs)
        feedback = Feedback(
            text = if (forward) "+${total / 1000}s" else "−${-total / 1000}s",
            alignment = if (forward) Alignment.CenterEnd else Alignment.CenterStart,
            id = (previous?.id ?: 0) + 1,
            seekMs = total,
        )
    }
    fun cycleFit() {
        fit = VideoFit.entries[(fit.ordinal + 1) % VideoFit.entries.size]
        feedback = Feedback(fit.label, Alignment.Center, (feedback?.id ?: 0) + 1)
        showControls()
    }

    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    // TV: where the remote's focus goes when the controls come up, and back to the video (whose
    // key handler then gets the remote's keys) when they go.
    val isTv = LocalIsTv.current
    val playRequester = remember { FocusRequester() }
    val seekBarRequester = remember { FocusRequester() }
    var focusOnShow by remember { mutableStateOf<FocusRequester?>(if (isTv) playRequester else null) }
    val controlsShown = controlsVisible || controller.error != null
    LaunchedEffect(controlsShown, focusOnShow) {
        if (!isTv) return@LaunchedEffect
        withFrameNanos { } // the controls' first frame, so the buttons can take focus
        val target = focusOnShow
        when {
            !controlsShown -> focusRequester.requestFocus()
            target != null && controller.error == null -> {
                focusOnShow = null
                runCatching { target.requestFocus() }
            }
        }
    }
    fun showControlsFocusing(target: FocusRequester) {
        if (!controlsVisible) focusOnShow = target
        showControls()
    }
    // A closing side panel had the focus: it goes back to the controls.
    fun closePanel() {
        openPanel = -1
        if (isTv) focusOnShow = playRequester
        showControls()
    }
    // Back closes a side panel, then the controls, then the player. Not before the video starts: a loading
    // screen may cover the controls.
    PlatformBackHandler(enabled = isTv && controlsVisible && !panelOpen && !menuOpen && startWatch == null) { controlsVisible = false }
    PlatformBackHandler(enabled = panelOpen) { closePanel() }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(focusRequester)
            .focusable()
            .onPreviewKeyEvent { event ->
                if (panelOpen && event.type == KeyEventType.KeyDown && event.key == Key.Escape) {
                    closePanel()
                    return@onPreviewKeyEvent true
                }
                if (isTv) {
                    return@onPreviewKeyEvent handleRemoteKey(
                        event = event,
                        controller = controller,
                        controlsShown = controlsShown,
                        busy = panelOpen || menuOpen,
                        onSeek = ::seekWithFeedback,
                        onShowControls = { seekBar -> showControlsFocusing(if (seekBar) seekBarRequester else playRequester) },
                        onInteraction = ::showControls,
                    )
                }
                handleKey(
                    event = event,
                    controller = controller,
                    fullscreen = fullscreen,
                    onBack = onBack,
                    onCycleFit = ::cycleFit,
                    onInteraction = ::showControls,
                )
            }
            .pointerInput(Unit) {
                // Any mouse movement brings the controls back.
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (playerUsesMouse && event.type == PointerEventType.Move) showControls()
                    }
                }
            },
    ) {
        // The side panels' frosted glass blurs the video behind them.
        VideoSurface(controller = controller, fit = fit, modifier = Modifier.fillMaxSize().hazeSource(hazeState))

        // Gestures on the video itself, below the controls.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(fullscreen) {
                    detectTapGestures(
                        onTap = {
                            if (playerUsesMouse) {
                                controller.togglePlay()
                                showControls()
                            } else if (controlsVisible) {
                                controlsVisible = false
                            } else {
                                showControls()
                            }
                        },
                        onDoubleTap = { offset ->
                            when {
                                playerUsesMouse -> fullscreen?.toggle?.invoke()
                                offset.x < size.width / 3f -> seekWithFeedback(-DOUBLE_TAP_SEEK_MS)
                                offset.x > size.width * 2f / 3f -> seekWithFeedback(DOUBLE_TAP_SEEK_MS)
                                else -> controller.togglePlay()
                            }
                        },
                    )
                },
        )

        if (controller.isBuffering && controller.error == null && !controlsVisible) {
            Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                CircularProgressIndicator(color = ControlTint, modifier = Modifier.size(48.dp))
                status?.invoke()
            }
        }

        feedback?.let { FeedbackBubble(it) }

        AnimatedVisibility(
            visible = controlsVisible || controller.error != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(Modifier.fillMaxSize()) {
                Box(
                    Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .height(140.dp)
                        .background(Brush.verticalGradient(listOf(Scrim, Color.Transparent))),
                )
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(170.dp)
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Scrim))),
                )

                Column(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
                ) {
                    TopBar(
                        title = title,
                        controller = controller,
                        subtitles = state,
                        onSearchSubdl = viewModel::searchSubdl,
                        onSearchOpenSubtitles = viewModel::searchOpenSubtitles,
                        onSearchYtsSubs = viewModel::searchYtsSubs,
                        onPickSubtitle = viewModel::pickSubtitle,
                        onTurnOffSubtitles = ::onTurnOffSubtitles,
                        onMenuOpenChange = { menuOpen = it; showControls() },
                        onBack = onBack,
                        onOpenExternal = onOpenExternal?.let { open -> { controller.pause(); open() } },
                        panels = sidePanels.map { it.label to it.icon },
                        onOpenPanel = { openPanel = it; showControls() },
                    )
                    if (status != null) {
                        Box(Modifier.padding(start = 16.dp)) { status() }
                    }
                }

                val error = controller.error
                if (error != null) {
                    ErrorPanel(
                        message = error,
                        onAction = onRetry,
                        onOpenExternal = onOpenExternal,
                        modifier = Modifier.align(Alignment.Center),
                    )
                } else {
                    CenterControls(
                        controller = controller,
                        onSeek = { controller.seekBy(it); showControls() },
                        onTogglePlay = { controller.togglePlay(); showControls() },
                        playFocusRequester = playRequester,
                        seekBarFocusRequester = seekBarRequester,
                        modifier = Modifier.align(Alignment.Center),
                    )
                }

                BottomBar(
                    controller = controller,
                    fit = fit,
                    fullscreen = fullscreen,
                    onScrubbingChange = { scrubbing = it; showControls() },
                    onCycleFit = ::cycleFit,
                    onInteraction = ::showControls,
                    seekBarFocusRequester = seekBarRequester,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)),
                )
            }
        }

        if (sidePanels.isNotEmpty()) {
            // Kept while the panel slides out, so its content doesn't vanish mid-animation.
            var shownPanel by remember { mutableIntStateOf(-1) }
            if (panelOpen) shownPanel = openPanel
            sidePanels.getOrNull(shownPanel)?.let { panel ->
                SidePanelOverlay(
                    open = panelOpen,
                    hazeState = hazeState,
                    onClose = ::closePanel,
                    content = panel.content,
                )
            }
        }
    }
}

/**
 * [content] on a frosted-glass panel sliding in from the end edge, blurring the video behind it
 * like the episodes panel on the details screen. A tap beside it closes it.
 */
@OptIn(ExperimentalHazeApi::class)
@Composable
private fun SidePanelOverlay(
    open: Boolean,
    hazeState: HazeState,
    onClose: () -> Unit,
    content: @Composable (onClose: () -> Unit) -> Unit,
) {
    AnimatedVisibility(visible = open, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.3f))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClose),
        )
    }
    // TV: the remote goes into the panel as it opens.
    val isTv = LocalIsTv.current
    val panelRequester = remember { FocusRequester() }
    LaunchedEffect(open) {
        if (open && isTv) {
            withFrameNanos { }
            runCatching { panelRequester.requestFocus() }
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.CenterEnd) {
        // Room for the episode cards, but not most of a big screen.
        val width = minOf(maxWidth * 0.92f, 480.dp)
        AnimatedVisibility(
            visible = open,
            enter = slideInHorizontally { it } + fadeIn(),
            exit = slideOutHorizontally { it } + fadeOut(),
        ) {
            Box(
                Modifier
                    .width(width)
                    .fillMaxHeight()
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.End))
                    .padding(12.dp)
                    .clip(GlassPanelShape)
                    .glassOrSolid(hazeState, rememberGlassPanelStyle(), GlassPanelShape)
                    // Taps on empty parts of the panel mustn't reach the scrim or the video.
                    .pointerInput(Unit) { detectTapGestures { } }
                    .focusRequester(panelRequester)
                    .focusGroup(),
            ) {
                content(onClose)
            }
        }
    }
}

/**
 * The remote on TV. With the controls hidden, OK plays or pauses, Left and Right seek, and Up or
 * Down bring the controls up; with them showing, the D-pad moves between the buttons and OK
 * presses one (each key keeps them up). The media keys work either way. [busy]: a menu or side
 * panel is open and gets the keys. Returns whether the key was used up here.
 */
private fun handleRemoteKey(
    event: KeyEvent,
    controller: VideoPlayerController,
    controlsShown: Boolean,
    busy: Boolean,
    onSeek: (Long) -> Unit,
    onShowControls: (focusSeekBar: Boolean) -> Unit,
    onInteraction: () -> Unit,
): Boolean {
    if (event.type != KeyEventType.KeyDown) return false
    when (event.key) {
        Key.MediaPlayPause -> controller.togglePlay()
        Key.MediaPlay -> if (!controller.isPlaying) controller.togglePlay()
        Key.MediaPause -> if (controller.isPlaying) controller.togglePlay()
        Key.MediaFastForward -> onSeek(DOUBLE_TAP_SEEK_MS)
        Key.MediaRewind -> onSeek(-DOUBLE_TAP_SEEK_MS)
        else -> {
            if (busy) return false
            if (controlsShown) {
                onInteraction()
                return false
            }
            when (event.key) {
                Key.DirectionLeft -> onSeek(-DOUBLE_TAP_SEEK_MS)
                Key.DirectionRight -> onSeek(DOUBLE_TAP_SEEK_MS)
                Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                    controller.togglePlay()
                    onShowControls(false)
                }
                Key.DirectionUp, Key.DirectionDown -> onShowControls(false)
                else -> return false
            }
            return true
        }
    }
    if (!busy) onInteraction()
    return true
}

private fun handleKey(
    event: KeyEvent,
    controller: VideoPlayerController,
    fullscreen: FullscreenController?,
    onBack: () -> Unit,
    onCycleFit: () -> Unit,
    onInteraction: () -> Unit,
): Boolean {
    if (event.type != KeyEventType.KeyDown) return false
    when (event.key) {
        Key.Spacebar, Key.K, Key.MediaPlayPause -> controller.togglePlay()
        Key.DirectionLeft -> controller.seekBy(-KEY_SEEK_MS)
        Key.DirectionRight -> controller.seekBy(KEY_SEEK_MS)
        Key.J -> controller.seekBy(-DOUBLE_TAP_SEEK_MS)
        Key.L -> controller.seekBy(DOUBLE_TAP_SEEK_MS)
        Key.M -> controller.setVolumeMuted(!controller.isMuted)
        Key.F -> fullscreen?.toggle?.invoke() ?: return false
        Key.A -> onCycleFit()
        Key.S, Key.C -> {
            if (controller.subtitleTracks.isNotEmpty()) {
                val currentIndex = controller.subtitleTracks.indexOf(controller.selectedSubtitleTrack)
                val next = if (currentIndex == controller.subtitleTracks.lastIndex) {
                    null
                } else {
                    controller.subtitleTracks[currentIndex + 1]
                }
                controller.selectSubtitleTrack(next)
            }
        }
        Key.Escape -> if (fullscreen?.isFullscreen == true) fullscreen.toggle() else onBack()
        else -> return false
    }
    onInteraction()
    return true
}
