package dev.dogetime.ui.watch

import dev.dogetime.core.parseSizeBytes
import dev.dogetime.core.streamingSpaceBytes
import dev.dogetime.ui.components.focusRing
import dev.dogetime.ui.components.initialFocus
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.ButtonDefaults
import dev.dogetime.domain.RememberedStream
import dev.dogetime.plugins.BlockedSite
import dev.dogetime.ui.sitecheck.BlockedSitesRow
import dev.dogetime.Mocha
import androidx.compose.ui.text.font.FontWeight
import dev.dogetime.ui.components.GlassCard
import dev.dogetime.ui.components.ChoicePill
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.dogetime.core.UiState
import dev.dogetime.data.addons.StreamAddon
import dev.dogetime.domain.LanguageMatch
import dev.dogetime.domain.StreamRating
import dev.dogetime.domain.SubtitleLanguage
import dev.dogetime.domain.languageLabel
import dev.dogetime.domain.languageMatch
import dev.dogetime.domain.Subtitle
import dev.dogetime.domain.TorrentOption
import dev.dogetime.domain.bestFirst
import dev.dogetime.ui.components.dragToScroll
import dev.dogetime.ui.player.PlayerIcons

/** The quality groups the torrent list is filtered by. */
internal enum class QualityGroup(val label: String) {
    UltraHd("4K"),
    FullHd("Full HD"),
    Hd("HD"),
    Sd("SD"),
    Unknown("Unknown"),
}

/** Groups quality labels: "4k HDR" is 4K, "720p" is HD, "480p" is SD, and "DVDRip" or no label is Unknown. */
internal val TorrentOption.group: QualityGroup
    get() = when (quality.substringBefore(' ').lowercase()) {
        "4k", "2160p" -> QualityGroup.UltraHd
        "1080p" -> QualityGroup.FullHd
        "720p" -> QualityGroup.Hd
        "576p", "480p", "360p", "240p" -> QualityGroup.Sd
        else -> QualityGroup.Unknown
    }

/**
 * The [torrents] [provider] lists for the title, best first (see [bestFirst]), filtered by [QualityGroup]
 * (Full HD at first); picking one plays it. With [toDownload] picking one is for downloading it, which
 * the download dialog for [downloadChoice] confirms.
 */
@Composable
internal fun TorrentPicker(
    title: String,
    backdropUrl: String?,
    addons: List<StreamAddon>,
    provider: StreamAddon?,
    torrents: UiState<List<TorrentOption>>,
    downloadChoice: DownloadChoice?,
    onSelectProvider: (StreamAddon) -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    onPick: (TorrentOption) -> Unit,
    onDismissDownload: () -> Unit,
    onDownload: (TorrentOption, Subtitle?) -> Unit,
    modifier: Modifier = Modifier,
    toDownload: Boolean = false,
    /** Adds the size to a direct link that came without one, once [onFindSize] found it. */
    withSize: (TorrentOption) -> TorrentOption = { it },
    onFindSize: suspend (TorrentOption) -> Unit = {},
    /** Free space, in bytes, for what's picked, or null if unknown. */
    freeSpace: () -> Long? = ::streamingSpaceBytes,
    /** The stream last played for this title, offered at the top to carry on with. */
    remembered: RememberedStream? = null,
    isResuming: Boolean = false,
    onResume: () -> Unit = {},
    /** More streams are on their way (plugins still answering). */
    loadingMore: Boolean = false,
    /** How well a stream should play on this connection, or null if that can't be told. */
    rate: (TorrentOption) -> StreamRating? = { null },
    /** The user's language: streams in it are listed first. */
    language: SubtitleLanguage? = null,
    blockedSites: List<BlockedSite> = emptyList(),
    onUnlockSite: (BlockedSite) -> Unit = {},
) {
    var group by remember(provider) { mutableStateOf(QualityGroup.FullHd) }
    // Read once: streams bigger than this can't be played from start to end, or saved, on this device.
    val space = remember { freeSpace() }
    // How smoothly a stream plays doesn't matter for a download: just torrents nobody has go last.
    val shownRating: (TorrentOption) -> StreamRating? =
        if (toDownload) { option -> rate(option).takeIf { it == StreamRating.WontPlay } } else rate
    val providerName = provider?.name ?: "this add-on"

    Box(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        if (backdropUrl != null) BlurredBackdrop(backdropUrl, Modifier.fillMaxSize())
        WatchPage(title = if (toDownload) "Download $title" else title, pageShown = false, onBack = onBack) {
            Column(Modifier.fillMaxSize()) {
                if (remembered != null) ContinueRow(remembered, isResuming, onResume)
                ProviderChips(addons = addons, selected = provider, onSelect = onSelectProvider)
                BlockedSitesRow(blockedSites, onUnlockSite)
                when (val state = torrents) {
                    UiState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                    is UiState.Error -> Message(state.message, onRetry = onRetry)
                    is UiState.Success -> if (state.data.isEmpty()) {
                        Message("No streams found on $providerName for this title.", onRetry = onRetry)
                    } else {
                        val shown = remember(state.data, group, rate, language, toDownload) { state.data.filter { it.group == group }.bestFirst(language, shownRating) }
                        QualityChips(selected = group, onSelect = { group = it })
                        if (shown.isEmpty() && !loadingMore) {
                            Text(
                                text = "No ${group.label} streams on $providerName for this title.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth().padding(24.dp),
                            )
                        }
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            val mixed = state.data.isFromSeveralSources()
                            streamItems(shown, loadingMore = loadingMore) { option ->
                                LaunchedEffect(option) { onFindSize(option) }
                                val sized = withSize(option)
                                TorrentRow(
                                    option = sized,
                                    showSource = mixed,
                                    freeSpace = space,
                                    toDownload = toDownload,
                                    rating = shownRating(option),
                                    language = language,
                                    // TV: the remote starts on the best stream, unless there's one to resume.
                                    modifier = if (remembered == null && option === shown.first()) Modifier.initialFocus() else Modifier,
                                    onClick = { onPick(sized) },
                                )
                            }
                        }
                    }
                }
            }
        }

        downloadChoice?.let { choice ->
            DownloadTorrentDialog(
                choice = choice,
                title = title,
                onDismissRequest = onDismissDownload,
                onConfirm = onDownload,
            )
        }
    }
}

/** Whether the list mixes streams from several sources (the Plugins list), so each row names its source. */
internal fun List<TorrentOption>.isFromSeveralSources(): Boolean = mapNotNull { it.addonName }.distinct().size > 1

/** The stream rows, in one list. While [loadingMore], a last row says more is coming. */
internal fun LazyListScope.streamItems(
    options: List<TorrentOption>,
    loadingMore: Boolean,
    row: @Composable (TorrentOption) -> Unit,
) {
    items(options) { row(it) }
    if (loadingMore) item(key = "loading-more") { StillSearchingRow() }
}

@Composable
private fun StillSearchingRow() {
    Row(
        modifier = Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
    ) {
        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
        Text("Still searching…", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun ProviderChips(addons: List<StreamAddon>, selected: StreamAddon?, onSelect: (StreamAddon) -> Unit) {
    val rowState = rememberLazyListState()
    LazyRow(
        state = rowState,
        modifier = Modifier.fillMaxWidth().dragToScroll(rowState),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        items(addons, key = { it.id }) { provider ->
            ChoicePill(provider.name, selected = provider.id == selected?.id, onClick = { onSelect(provider) })
        }
    }
}

@Composable
internal fun QualityChips(selected: QualityGroup, onSelect: (QualityGroup) -> Unit) {
    val rowState = rememberLazyListState()
    LazyRow(
        state = rowState,
        modifier = Modifier.fillMaxWidth().dragToScroll(rowState),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        items(QualityGroup.entries) { group ->
            ChoicePill(group.label, selected = group == selected, onClick = { onSelect(group) })
        }
    }
}

/** One stream of the list. [isPlaying] marks the one the player has open. */
@Composable
internal fun TorrentRow(
    option: TorrentOption,
    onClick: () -> Unit,
    isPlaying: Boolean = false,
    modifier: Modifier = Modifier,
    /** Free space for streaming (see [streamingSpaceBytes]): a torrent bigger than it gets a warning. */
    freeSpace: Long? = null,
    /** Picking it downloads it: [freeSpace] is then for downloads. */
    toDownload: Boolean = false,
    /** Name the source that found it (when the list mixes several). */
    showSource: Boolean = false,
    /** How well it should play on this connection, shown as a label. */
    rating: StreamRating? = null,
    /** The user's language: only labels with it are filled in. Without one, they all are. */
    language: SubtitleLanguage? = null,
) {
    val tooBig = freeSpace != null && (option.isTorrent || toDownload) &&
        (option.size?.let(::parseSizeBytes) ?: 0L) > freeSpace
    GlassCard(onClick = onClick, modifier = modifier.widthIn(max = 640.dp).fillMaxWidth()) {
    Row(
        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            // On a phone, the labels can fill the line: the seeders and size then go below them.
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = option.quality,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = Mocha.Crust,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (option.group == QualityGroup.UltraHd) Mocha.Peach else Mocha.Text)
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                )
                languageLabel(option.languages, first = language)?.let {
                    val color = MaterialTheme.colorScheme.secondary
                    val isMatch = option.languageMatch(language) == LanguageMatch.Same
                    Text(
                        text = it,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = if (isMatch) Mocha.Crust else color,
                        maxLines = 1,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (isMatch) color else color.copy(alpha = 0.16f))
                            .padding(horizontal = 7.dp, vertical = 2.dp),
                    )
                }
                if (isPlaying) {
                    Text(
                        text = "Playing",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = Mocha.Crust,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(Mocha.Green)
                            .padding(horizontal = 7.dp, vertical = 2.dp),
                    )
                }
                rating?.let { RatingLabel(it) }
                Text(
                    text = listOfNotNull(
                        if (option.isTorrent) null else "Direct link",
                        option.seeders?.let { if (it == 1) "1 seeder" else "$it seeders" },
                        option.size?.takeIf { it.isNotBlank() },
                        option.site,
                        // Plugin rows already name their plugin in `site`.
                        option.addonName?.takeIf { showSource && option.site?.contains(it) != true },
                    ).joinToString("  •  "),
                    style = MaterialTheme.typography.labelMedium,
                    color = Mocha.Subtext0,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = option.release,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (tooBig && freeSpace != null) {
                Text(
                    text = "Bigger than the free space on this device (${formatGigabytes(freeSpace)})" +
                        if (toDownload) "" else ": it will stop part way",
                    style = MaterialTheme.typography.labelMedium,
                    color = Mocha.Red,
                )
            }
            // A season pack: say which file in it is this episode.
            option.fileName?.takeIf { it.substringBeforeLast('.') != option.release.substringBeforeLast('.') }?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (toDownload) Icon(PlayerIcons.Download, contentDescription = "Download", tint = Mocha.Subtext0, modifier = Modifier.size(20.dp))
    }
    }
}

/** Tinted rather than filled, to stand apart from the quality and "Playing" labels. */
@Composable
private fun RatingLabel(rating: StreamRating) {
    val (text, color) = when (rating) {
        StreamRating.Smooth -> "Smooth" to Mocha.Green
        StreamRating.MayBuffer -> "May buffer" to Mocha.Peach
        StreamRating.WillBuffer -> "Will buffer" to Mocha.Red
        StreamRating.TooHeavy -> "Too heavy" to Mocha.Red
        StreamRating.WontPlay -> "Won't play" to Mocha.Subtext0
    }
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.Bold,
        color = color,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(color.copy(alpha = 0.16f))
            .padding(horizontal = 7.dp, vertical = 2.dp),
    )
}

@Composable
private fun Message(text: String, onRetry: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    ) {
        Text(text, textAlign = TextAlign.Center, modifier = Modifier.widthIn(max = 360.dp))
        Button(onClick = onRetry) {
            Text("Try again")
        }
    }
}

/** "Continue with the same stream": the one last played for this title, here or on another device. */
@Composable
private fun ContinueRow(remembered: RememberedStream, isResuming: Boolean, onResume: () -> Unit) {
    Box(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp), contentAlignment = Alignment.Center) {
        Button(
            onClick = onResume,
            enabled = !isResuming,
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Mocha.Text, contentColor = Mocha.Crust),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            modifier = Modifier
                .widthIn(max = 640.dp)
                .fillMaxWidth()
                .focusRing(RoundedCornerShape(16.dp))
                .initialFocus(),
        ) {
            if (isResuming) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Mocha.Crust)
            } else {
                Icon(PlayerIcons.Play, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Continue with the same stream", style = MaterialTheme.typography.titleSmall, maxLines = 1)
                    Text(
                        text = listOfNotNull(remembered.label?.takeIf { it.isNotBlank() }, remembered.fileName).joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/** "3.2 GB" (as add-ons count them, in 1024s). */
private fun formatGigabytes(bytes: Long): String {
    val tenths = (bytes * 10 / (1024L * 1024 * 1024))
    return "${tenths / 10}.${tenths % 10} GB"
}
