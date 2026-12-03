package dev.dogetime.ui.home

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import coil3.compose.AsyncImage
import dev.dogetime.Mocha
import dev.dogetime.domain.LatestEpisode
import dev.dogetime.ui.components.SectionHeader
import dev.dogetime.ui.components.dragToScroll
import dev.dogetime.ui.player.PlayerIcons
import kotlin.time.Clock
import androidx.compose.ui.focus.focusRestorer
import dev.dogetime.ui.components.collectIsFocusVisible
import dev.dogetime.ui.components.restorableFocus
import dev.dogetime.ui.components.tvFocusBorder

/**
 * A row of recently aired episodes. A tap plays the episode; a long press or right click opens
 * the show's page.
 */
@Composable
fun LatestEpisodesRow(
    title: String,
    episodes: List<LatestEpisode>,
    onPlay: (LatestEpisode) -> Unit,
    onOpenShow: (LatestEpisode) -> Unit,
    modifier: Modifier = Modifier,
) {
    // Worked out once per row, not per card.
    val today = remember { dev.dogetime.data.isoDate(Clock.System.now().toEpochMilliseconds()) }
    val yesterday = remember { dev.dogetime.data.isoDate(Clock.System.now().toEpochMilliseconds() - 86_400_000L) }
    Column(modifier = modifier) {
        SectionHeader(title)
        Spacer(Modifier.height(4.dp))
        val rowState = rememberLazyListState()
        LazyRow(
            state = rowState,
            modifier = Modifier.dragToScroll(rowState).focusRestorer(),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(episodes, key = { "${it.show.type}-${it.show.id}" }) { episode ->
                LatestEpisodeCard(
                    episode = episode,
                    dateLabel = airDateLabel(episode.airDate, today, yesterday),
                    isNew = episode.airDate == today,
                    onClick = { onPlay(episode) },
                    onLongClick = { onOpenShow(episode) },
                    focusKey = "$title/${episode.show.type}-${episode.show.id}",
                )
            }
        }
    }
}

@Composable
private fun LatestEpisodeCard(
    episode: LatestEpisode,
    dateLabel: String,
    isNew: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    focusKey: String,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    val isFocused = interactionSource.collectIsFocusVisible()
    val raised = isHovered || isFocused
    val scale by animateFloatAsState(
        targetValue = if (raised) 1.04f else 1f,
        animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
    )
    Column(
        modifier = Modifier
            .width(272.dp)
            .zIndex(if (raised) 1f else 0f)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .hoverable(interactionSource)
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                            event.changes.forEach { it.consume() }
                            onLongClick()
                        }
                    }
                }
            }
            .restorableFocus(focusKey)
            .combinedClickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick,
                onLongClick = onLongClick,
            ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .tvFocusBorder(isFocused, RoundedCornerShape(14.dp))
                .clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            episode.imageUrl?.let { url ->
                AsyncImage(
                    model = url,
                    contentDescription = episode.show.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(0.4f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.85f)),
                ),
            )
            Box(
                Modifier
                    .align(Alignment.Center)
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.45f))
                    .border(1.dp, Color.White.copy(alpha = 0.35f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(PlayerIcons.Play, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
            }
            if (isNew) {
                Text(
                    text = "NEW",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = Mocha.Crust,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Mocha.Mauve)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
            Column(
                Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Text(
                    text = episode.show.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "S${episode.season} · E${episode.episode}  •  $dateLabel",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.75f),
                    maxLines = 1,
                )
            }
        }
        episode.name?.let { name ->
            Spacer(Modifier.height(6.dp))
            Text(
                text = name,
                style = MaterialTheme.typography.bodySmall,
                color = Mocha.Subtext0,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
    }
}

private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

/** "Today", "Yesterday", or e.g. "Nov 29" for an ISO [airDate]. */
private fun airDateLabel(airDate: String, today: String, yesterday: String): String = when (airDate) {
    today -> "Today"
    yesterday -> "Yesterday"
    else -> {
        val month = airDate.substring(5, 7).toIntOrNull()?.let { MONTHS.getOrNull(it - 1) }
        val day = airDate.substring(8, 10).toIntOrNull()
        if (month != null && day != null) "$month $day" else airDate
    }
}
