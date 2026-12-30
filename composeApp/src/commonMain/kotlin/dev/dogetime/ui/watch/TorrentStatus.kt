package dev.dogetime.ui.watch

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import dev.dogetime.core.MAX_COUNTED_BUFFER_BYTES
import dev.dogetime.core.TorrentProgress
import dev.dogetime.Mocha
import dev.dogetime.ui.components.formatBytes
import dev.dogetime.ui.components.formatSpeed

/** "12 peers · 2.5 MB/s · 37%": how the torrent is doing, over the video. */
@Composable
internal fun TorrentStatsChip(progress: TorrentProgress, modifier: Modifier = Modifier) {
    Text(
        text = torrentStats(progress),
        style = MaterialTheme.typography.labelMedium,
        color = Color.White,
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(Color.Black.copy(alpha = 0.55f))
            .padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

internal fun torrentStats(progress: TorrentProgress): String {
    val peers = if (progress.peers == 1) "1 peer" else "${progress.peers} peers"
    val percent = (progress.progress * 100).toInt().coerceIn(0, 100)
    return "$peers · ${formatSpeed(progress.downloadRate)} · $percent%"
}

/** Runtimes assumed when the title's isn't known, in minutes. */
internal const val FALLBACK_MOVIE_MINUTES = 120
internal const val FALLBACK_EPISODE_MINUTES = 45

/** The least a buffer waits for, so a small file doesn't start after a few KB. */
internal const val MIN_BUFFER_BYTES = 5L * 1024 * 1024

/**
 * How many bytes hold the first [bufferSeconds] of video: the file's average bitrate (its size
 * over [runtimeMinutes]) times the seconds, kept between [MIN_BUFFER_BYTES] and what the torrent
 * counts ([MAX_COUNTED_BUFFER_BYTES]), and never more than the file.
 */
internal fun bufferTarget(bufferSeconds: Int, runtimeMinutes: Int, size: Long): Long {
    if (size <= 0) return MIN_BUFFER_BYTES
    val bytesPerSecond = size.toDouble() / (runtimeMinutes.coerceAtLeast(1) * 60)
    val wanted = (bytesPerSecond * bufferSeconds).toLong().coerceIn(MIN_BUFFER_BYTES, MAX_COUNTED_BUFFER_BYTES)
    return minOf(wanted, size)
}

/**
 * Waiting for the first [bufferSeconds] of video before the player opens: the title's logo, in
 * grey, fills with color as it downloads. [onPlayNow] skips the wait.
 */
@Composable
internal fun TorrentBuffering(
    progress: TorrentProgress,
    bufferSeconds: Int,
    runtimeMinutes: Int,
    title: String,
    logoUrl: String?,
    onPlayNow: () -> Unit,
) {
    val target = bufferTarget(bufferSeconds, runtimeMinutes, progress.size)
    val buffered = progress.bufferedBytes.coerceAtMost(target)
    val fraction = if (target > 0) buffered.toFloat() / target else 0f
    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    ) {
        FillingTitleLogo(logoUrl = logoUrl, title = title, progress = fraction)
        Spacer(Modifier.height(4.dp))
        Text(
            "Getting the first $bufferSeconds s ready · ${(fraction * 100).toInt()}%",
            textAlign = TextAlign.Center,
        )
        Text(
            listOf(
                "${formatBytes(buffered)} of ${formatBytes(target)}",
                if (progress.peers == 1) "1 peer" else "${progress.peers} peers",
                formatSpeed(progress.downloadRate),
            ).joinToString(" · "),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Button(onClick = onPlayNow) { Text("Play now") }
    }
}

private val LOGO_MAX_WIDTH = 360.dp
private val LOGO_MAX_HEIGHT = 140.dp

/**
 * The title's logo (or its name, without one) in grey, filling with its colors from left to right
 * as [progress] goes from 0 to 1. The fill covers the logo's own bounds, not empty space around it.
 */
@Composable
internal fun FillingTitleLogo(
    logoUrl: String?,
    title: String,
    progress: Float,
    modifier: Modifier = Modifier,
    /** Moves smoothly between values. Off for a [progress] that already does. */
    animated: Boolean = true,
) {
    val smooth by animateFloatAsState(progress.coerceIn(0f, 1f), animationSpec = tween(500), label = "logo fill")
    val fill = if (animated) smooth else progress.coerceIn(0f, 1f)
    val grey = remember {
        Paint().apply {
            colorFilter = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) })
            alpha = 0.4f
        }
    }
    val filling = Modifier.drawWithContent {
        drawIntoCanvas { it.saveLayer(Rect(Offset.Zero, size), grey) }
        drawContent()
        drawIntoCanvas { it.restore() }
        clipRect(right = size.width * fill) { this@drawWithContent.drawContent() }
    }
    var failed by remember(logoUrl) { mutableStateOf(false) }
    // The logo's width over its height, once loaded: the image is sized to it so the fill tracks the art.
    var ratio by remember(logoUrl) { mutableStateOf<Float?>(null) }
    if (logoUrl != null && !failed) {
        val maxRatio = LOGO_MAX_WIDTH / LOGO_MAX_HEIGHT
        AsyncImage(
            model = logoUrl,
            contentDescription = title,
            contentScale = ContentScale.Fit,
            onSuccess = { loaded ->
                val size = loaded.painter.intrinsicSize
                if (size.isSpecified && size.width > 0f && size.height > 0f) ratio = size.width / size.height
            },
            onError = { failed = true },
            modifier = modifier
                .widthIn(max = LOGO_MAX_WIDTH)
                .heightIn(max = LOGO_MAX_HEIGHT)
                .then(
                    ratio?.let { Modifier.aspectRatio(it, matchHeightConstraintsFirst = it < maxRatio) }
                        ?: Modifier.size(LOGO_MAX_WIDTH, LOGO_MAX_HEIGHT),
                )
                .then(filling),
        )
    } else {
        Text(
            text = title,
            style = MaterialTheme.typography.displaySmall,
            fontWeight = FontWeight.Bold,
            color = Mocha.Text,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = modifier.widthIn(max = LOGO_MAX_WIDTH).then(filling),
        )
    }
}
