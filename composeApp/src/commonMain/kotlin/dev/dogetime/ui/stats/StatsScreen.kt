package dev.dogetime.ui.stats

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import dev.dogetime.Mocha
import dev.dogetime.domain.DayActivity
import dev.dogetime.domain.MediaItem
import dev.dogetime.domain.StatsSummary
import dev.dogetime.domain.Streak
import dev.dogetime.domain.TopShow
import dev.dogetime.ui.components.GlassCard
import dev.dogetime.ui.components.focusRing
import dev.dogetime.ui.components.initialFocus
import dev.dogetime.ui.components.restorableFocus
import dev.dogetime.ui.details.BackArrow

/**
 * The user's stats: the daily streak (days the app was opened, on any of their devices), the
 * last weeks of activity, and what they finished (movies, episodes, shows, time, top shows).
 */
@Composable
fun StatsScreen(
    summary: StatsSummary?,
    onBack: () -> Unit,
    onOpen: (MediaItem) -> Unit,
    modifier: Modifier = Modifier,
    bottomInset: Dp = 0.dp,
) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = bottomInset + 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onBack,
                    colors = IconButtonDefaults.iconButtonColors(contentColor = Mocha.Text),
                    modifier = Modifier.focusRing(CircleShape).restorableFocus("stats/back").initialFocus(),
                ) { Icon(BackArrow, contentDescription = "Back") }
                Spacer(Modifier.width(4.dp))
                Text("Your stats", style = MaterialTheme.typography.headlineMedium)
            }
        }
        if (summary == null) return@LazyColumn
        item { StreakCard(summary.streak) }
        item { ActivityGrid(summary.recentDays) }
        item { Totals(summary) }
        val top = summary.watch.topShows
        if (top.isNotEmpty()) {
            item {
                Text("Most watched shows", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 8.dp))
            }
            itemsIndexed(top, key = { _, show -> "${show.type}-${show.id}" }) { index, show ->
                TopShowRow(index + 1, show, onClick = {
                    onOpen(MediaItem(show.id, show.type, show.title, "", show.posterUrl, null, 0.0, null))
                })
            }
        }
    }
}

/** The streak in a card at the top of Library, which opens the stats. */
@Composable
fun StatsCard(summary: StatsSummary?, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val streak = summary?.streak?.current ?: 0
    val watch = summary?.watch
    GlassCard(modifier = modifier.fillMaxWidth().restorableFocus("library/stats"), onClick = onClick) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            FlameBadge(lit = streak > 0, size = 44.dp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = if (streak == 1) "1-day streak" else "$streak-day streak",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = watch?.let { "${plural(it.episodes, "episode")}  ·  ${plural(it.movies, "movie")}" } ?: " ",
                    style = MaterialTheme.typography.bodySmall,
                    color = Mocha.Subtext0,
                )
            }
            Text("Stats  ›", style = MaterialTheme.typography.labelLarge, color = Mocha.Mauve)
        }
    }
}

@Composable
private fun StreakCard(streak: Streak) {
    val shape = RoundedCornerShape(20.dp)
    Box(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Brush.linearGradient(listOf(Mocha.Mauve.copy(alpha = 0.28f), Mocha.Pink.copy(alpha = 0.12f))))
            .border(1.dp, Mocha.Mauve.copy(alpha = 0.35f), shape)
            .padding(20.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FlameBadge(lit = streak.current > 0, size = 72.dp)
            Spacer(Modifier.width(18.dp))
            Column {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text("${streak.current}", style = MaterialTheme.typography.displayMedium, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "day streak",
                        style = MaterialTheme.typography.titleMedium,
                        color = Mocha.Subtext0,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                }
                Text(
                    text = "Best ${plural(streak.best, "day")}  ·  ${plural(streak.totalDays, "day")} in all",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Mocha.Subtext0,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = when {
                        !streak.openedToday && streak.current > 0 -> "Open Chofo today to keep it going."
                        streak.current == 0 -> "Open Chofo each day to build a streak."
                        else -> "Come back tomorrow to keep it going."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = Mocha.Text.copy(alpha = 0.8f),
                )
            }
        }
    }
}

/** The last weeks, oldest first, a week per row: a square per day, filled when the app was opened. */
@Composable
private fun ActivityGrid(days: List<DayActivity>) {
    if (days.isEmpty()) return
    GlassCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text("Last ${days.size / 7} weeks", style = MaterialTheme.typography.titleSmall, color = Mocha.Subtext0)
            Spacer(Modifier.height(12.dp))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                days.chunked(7).forEach { week ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        week.forEachIndexed { index, day ->
                            val isToday = day == days.last()
                            Box(
                                Modifier
                                    .weight(1f)
                                    .widthIn(max = 40.dp)
                                    .aspectRatio(1f)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (day.opened) Mocha.Mauve else Color.White.copy(alpha = 0.07f))
                                    .then(if (isToday) Modifier.border(2.dp, Mocha.Text, RoundedCornerShape(6.dp)) else Modifier),
                            )
                            if (index == week.lastIndex && week.size < 7) Spacer(Modifier.weight((7 - week.size).toFloat()))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Totals(summary: StatsSummary) {
    val watch = summary.watch
    val hours = watch.watchedMs / 3_600_000
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            StatTile("${watch.episodes}", if (watch.episodes == 1) "Episode" else "Episodes", Modifier.weight(1f))
            StatTile("${watch.movies}", if (watch.movies == 1) "Movie" else "Movies", Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            StatTile("${watch.shows}", if (watch.shows == 1) "Show" else "Shows", Modifier.weight(1f))
            StatTile(if (hours < 1 && watch.watchedMs > 0) "<1 h" else "$hours h", "Watched", Modifier.weight(1f))
        }
        Text(
            text = if (watch.episodes + watch.movies == 0) {
                "Finish a movie or an episode and it counts here."
            } else {
                "${plural(watch.lastSevenDays, "title")} finished in the last 7 days."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = Mocha.Subtext0,
        )
    }
}

@Composable
private fun StatTile(value: String, label: String, modifier: Modifier = Modifier) {
    GlassCard(modifier) {
        Column(Modifier.padding(16.dp)) {
            Text(value, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Text(label, style = MaterialTheme.typography.bodyMedium, color = Mocha.Subtext0)
        }
    }
}

@Composable
private fun TopShowRow(rank: Int, show: TopShow, onClick: () -> Unit) {
    GlassCard(Modifier.fillMaxWidth().restorableFocus("stats/${show.type}-${show.id}"), onClick = onClick) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "$rank",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = Mocha.Mauve,
                modifier = Modifier.width(32.dp).padding(start = 6.dp),
            )
            Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.width(46.dp).aspectRatio(2f / 3f)) {
                show.posterUrl?.let { AsyncImage(model = it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(show.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(plural(show.episodes, "episode"), style = MaterialTheme.typography.bodySmall, color = Mocha.Subtext0)
            }
        }
    }
}

/** A flame in a round badge: lit while the streak runs. */
@Composable
private fun FlameBadge(lit: Boolean, size: Dp) {
    Box(
        Modifier
            .size(size)
            .clip(CircleShape)
            .background(if (lit) Mocha.Peach.copy(alpha = 0.18f) else Color.White.copy(alpha = 0.06f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            Flame,
            contentDescription = null,
            tint = if (lit) Mocha.Peach else Mocha.Overlay0,
            modifier = Modifier.size(size * 0.58f),
        )
    }
}

private fun plural(count: Int, word: String) = if (count == 1) "1 $word" else "$count ${word}s"

private val Flame = ImageVector.Builder(
    name = "Flame",
    defaultWidth = 24.dp,
    defaultHeight = 24.dp,
    viewportWidth = 24f,
    viewportHeight = 24f,
).path(fill = SolidColor(Color.White)) {
    moveTo(12.6f, 2f)
    curveTo(13.1f, 5.2f, 11.3f, 7.1f, 9.6f, 9f)
    curveTo(8f, 10.8f, 6.5f, 12.6f, 6.5f, 15.2f)
    curveTo(6.5f, 18.9f, 9f, 22f, 12f, 22f)
    curveTo(15.3f, 22f, 17.7f, 19.3f, 17.7f, 15.6f)
    curveTo(17.7f, 12.8f, 16.4f, 10.9f, 15.4f, 9.4f)
    curveTo(15.1f, 11f, 14.4f, 12f, 13.4f, 12.4f)
    curveTo(14.3f, 9.2f, 14.2f, 5.2f, 12.6f, 2f)
    close()
}.build()
