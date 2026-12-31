package dev.dogetime.ui.watch

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import dev.dogetime.ui.components.ChoicePill
import dev.dogetime.ui.components.GlassIconButton
import dev.dogetime.ui.components.LocalIsTv
import dev.dogetime.ui.player.PlayerIcons
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/** How far a video is from playing. The logo fills up to [fill], taking about [millis] to get there. */
internal enum class LoadingStage(val fill: Float, val millis: Int) {
    /** Picking a stream: how long that takes isn't known, so the fill slows down as it goes. */
    Finding(0.6f, 10_000),
    Opening(0.9f, 10_000),

    /** It plays: the rest fills at once. */
    Ready(1f, 350),
}

/** How full the logo gets: a torrent's buffer ([buffered], 0 to 1) is measured, the rest is estimated. */
internal fun loadingFill(stage: LoadingStage, buffered: Float?): Float =
    if (stage == LoadingStage.Opening && buffered != null) {
        LoadingStage.Finding.fill + (stage.fill - LoadingStage.Finding.fill) * buffered.coerceIn(0f, 1f)
    } else {
        stage.fill
    }

/**
 * Covers the player until the video starts, with a way back and to the sources, and the title's logo (its name, without one)
 * filling with color. It goes away once [stage] is [LoadingStage.Ready] and the logo is full, or right away when
 * [stage] is null. The fill never goes back, so moving on to another stream doesn't show.
 */
@Composable
internal fun TitleLoading(
    stage: LoadingStage?,
    buffered: Float?,
    title: String,
    art: TitleArt?,
    backdropUrl: String?,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    /** Lets the user pick the stream instead of waiting for this one. */
    onChooseSource: (() -> Unit)? = null,
) {
    var shown by remember { mutableStateOf(stage != null && stage != LoadingStage.Ready) }
    val fill = remember { Animatable(0f) }
    val goal = stage?.let { loadingFill(it, buffered) }
    LaunchedEffect(stage, goal) {
        if (stage == null || goal == null) {
            shown = false
            fill.snapTo(0f)
            return@LaunchedEffect
        }
        if (stage != LoadingStage.Ready) shown = true
        if (goal > fill.value) {
            fill.animateTo(goal, tween(if (stage == LoadingStage.Opening && buffered != null) 500 else stage.millis, easing = LinearOutSlowInEasing))
        }
        if (stage == LoadingStage.Ready) shown = false
    }
    // The logo is usually known within a moment: the name isn't shown first, only to be replaced.
    var lookedUp by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(LOGO_WAIT_MS)
        lookedUp = true
    }

    if (stage == null) return
    AnimatedVisibility(visible = shown, enter = EnterTransition.None, exit = fadeOut(tween(300)), modifier = modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                // The player underneath gets no taps.
                .pointerInput(Unit) {
                    awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } }
                },
            contentAlignment = Alignment.Center,
        ) {
            if (backdropUrl != null) BlurredBackdrop(backdropUrl, Modifier.fillMaxSize())
            if (art != null || lookedUp) {
                FillingTitleLogo(logoUrl = art?.logoUrl, title = title, progress = fill.value, animated = false, modifier = Modifier.padding(24.dp))
            }
            Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 16.dp, vertical = 10.dp)) {
                GlassIconButton(icon = PlayerIcons.Back, contentDescription = "Back", onClick = onBack, size = 42.dp)
                // Not once it plays, while this fades away.
                if (onChooseSource != null && stage != LoadingStage.Ready) {
                    ChooseSourceButton(onChooseSource, Modifier.align(Alignment.TopEnd))
                }
            }
        }
    }
}

@Composable
private fun ChooseSourceButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val requester = remember { FocusRequester() }
    var hasFocus by remember { mutableStateOf(false) }
    if (LocalIsTv.current) {
        // The player underneath takes the remote's focus as it opens, to buttons that can't be seen yet.
        LaunchedEffect(Unit) {
            snapshotFlow { hasFocus }.collectLatest { focused ->
                while (!focused) {
                    withFrameNanos { }
                    runCatching { requester.requestFocus() }
                    delay(100)
                }
            }
        }
    }
    ChoicePill("Choose source", selected = false, onClick = onClick, modifier = modifier.focusRequester(requester).onFocusChanged { hasFocus = it.hasFocus })
}

private const val LOGO_WAIT_MS = 2_500L
