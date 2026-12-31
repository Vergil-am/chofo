package dev.dogetime.ui.setup

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.intl.Locale
import androidx.compose.ui.unit.dp
import dev.dogetime.core.PlatformBackHandler
import dev.dogetime.data.addons.StreamAddon
import dev.dogetime.data.plugins.BuiltInRepositories
import dev.dogetime.data.plugins.FirstRunPluginRepositories
import dev.dogetime.domain.DEFAULT_PREFERRED_QUALITY
import dev.dogetime.domain.SubtitleLanguage
import dev.dogetime.domain.qualityName
import dev.dogetime.ui.components.ChoicePill
import dev.dogetime.ui.components.focusRing
import dev.dogetime.ui.components.initialFocus

/** The first launch's answers. */
data class SetupChoices(
    val quality: Int,
    val subtitles: SubtitleLanguage?,
    val torrents: Boolean,
    /** Links of the built-in plugin repositories to use. */
    val repositories: Set<String>,
    /** Ids of the preinstalled torrent add-ons to use. */
    val torrentAddons: Set<String>,
)

private const val STEPS = 3

/** First launch: the quality, the subtitle language, and where streams come from. All of it is in Settings too. */
@Composable
fun SetupScreen(
    /** The qualities the screen can show, best first. */
    qualities: List<Int>,
    onDone: (SetupChoices) -> Unit,
    modifier: Modifier = Modifier,
    hasPlugins: Boolean = true,
    startStep: Int = 0,
    startWithTorrents: Boolean = false,
    deviceLanguage: String = Locale.current.language,
) {
    var step by rememberSaveable { mutableIntStateOf(startStep) }
    var quality by rememberSaveable { mutableIntStateOf(DEFAULT_PREFERRED_QUALITY.takeIf { it in qualities } ?: qualities.first()) }
    var subtitles by rememberSaveable { mutableStateOf(SubtitleLanguage.ofCode(deviceLanguage)) }
    var torrents by rememberSaveable { mutableStateOf(startWithTorrents) }
    // Lists, as those can be saved. The torrent ones only count with torrents on.
    var repositories by rememberSaveable {
        mutableStateOf(if (hasPlugins) FirstRunPluginRepositories + BuiltInRepositories.filter { it.hasTorrents }.map { it.url } else emptyList())
    }
    var torrentAddons by rememberSaveable { mutableStateOf(StreamAddon.Defaults.map { it.id }) }
    // Not saved: if the app is closed before the answers are, the button must work again.
    var isDone by remember { mutableStateOf(false) }

    val chosenRepositories = BuiltInRepositories.filter { it.url in repositories && (torrents || !it.hasTorrents) }.map { it.url }.toSet()
    val hasNoSource = chosenRepositories.isEmpty() && !(torrents && torrentAddons.isNotEmpty())
    val finish = {
        if (!isDone) {
            isDone = true
            onDone(
                SetupChoices(
                    quality, subtitles, torrents, chosenRepositories,
                    // Kept for when torrents are turned on later.
                    if (torrents) torrentAddons.toSet() else StreamAddon.Defaults.map { it.id }.toSet(),
                ),
            )
        }
    }
    PlatformBackHandler(enabled = step > 0) { step-- }

    Box(
        modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).systemBarsPadding(),
        contentAlignment = Alignment.Center,
    ) {
        Column(Modifier.widthIn(max = 560.dp).fillMaxSize().padding(horizontal = 24.dp, vertical = 20.dp)) {
            StepDots(step)
            // Keyed, so each step starts at its top.
            key(step) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    Spacer(Modifier.height(28.dp))
                    when (step) {
                        0 -> QualityStep(qualities, quality) { quality = it }
                        1 -> SubtitlesStep(subtitles) { subtitles = it }
                        else -> SourcesStep(
                            hasPlugins = hasPlugins,
                            repositories = repositories,
                            onRepository = { url, on -> repositories = if (on) repositories + url else repositories - url },
                            torrents = torrents,
                            onTorrents = { torrents = it },
                            torrentAddons = torrentAddons,
                            onTorrentAddon = { id, on -> torrentAddons = if (on) torrentAddons + id else torrentAddons - id },
                        )
                    }
                    Spacer(Modifier.height(20.dp))
                }
                if (step == STEPS - 1 && hasNoSource) {
                    Text(
                        "With everything off, there's nothing to play from until you turn something on in Settings.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(bottom = 10.dp),
                    )
                }
                Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (step > 0) {
                        TextButton(onClick = { step-- }, modifier = Modifier.focusRing(RoundedCornerShape(50))) { Text("Back") }
                    }
                    Spacer(Modifier.weight(1f))
                    Button(
                        onClick = { if (step < STEPS - 1) step++ else finish() },
                        enabled = !isDone,
                        shape = RoundedCornerShape(14.dp),
                        // TV: the remote starts here, as the defaults suit most.
                        modifier = Modifier.height(48.dp).widthIn(min = 140.dp).focusRing(RoundedCornerShape(14.dp)).initialFocus(),
                    ) { Text(if (step < STEPS - 1) "Next" else "Done") }
                }
            }
        }
    }
}

@Composable
private fun StepDots(step: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        repeat(STEPS) { index ->
            Box(
                Modifier.weight(1f).height(4.dp).clip(RoundedCornerShape(50))
                    .background(if (index <= step) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.12f)),
            )
        }
    }
}

@Composable
private fun StepHeader(title: String, text: String) {
    Text(title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onBackground)
    Spacer(Modifier.height(8.dp))
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(24.dp))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QualityStep(qualities: List<Int>, selected: Int, onSelect: (Int) -> Unit) {
    StepHeader("Which quality do you want?", "Chofo looks for this one first, and takes the next best when it isn't there. Higher quality needs a faster connection.")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        qualities.forEach { height -> ChoicePill(qualityName(height), selected = height == selected, onClick = { onSelect(height) }) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SubtitlesStep(selected: SubtitleLanguage?, onSelect: (SubtitleLanguage?) -> Unit) {
    StepHeader("Subtitles in which language?", "They turn on by themselves when a video has them, and streams in this language are listed first.")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        (listOf(null) + SubtitleLanguage.entries).forEach { language ->
            ChoicePill(language?.displayName ?: "None", selected = language == selected, onClick = { onSelect(language) })
        }
    }
}

@Composable
private fun SourcesStep(
    hasPlugins: Boolean,
    repositories: List<String>,
    onRepository: (String, Boolean) -> Unit,
    torrents: Boolean,
    onTorrents: (Boolean) -> Unit,
    torrentAddons: List<String>,
    onTorrentAddon: (String, Boolean) -> Unit,
) {
    StepHeader("Where should streams come from?", "More sources find more, but take longer to search. Only turn on community plugins if you trust the people who made them.")
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (hasPlugins) {
            BuiltInRepositories.filterNot { it.hasTorrents }.forEach { repo ->
                SourceRow(repo.name, repo.description, repo.url in repositories) { onRepository(repo.url, it) }
            }
            Spacer(Modifier.height(12.dp))
        }
        SourceRow("Torrents", "More choice and quality. While one plays, others sharing it can see your IP address", torrents, onTorrents)
        if (torrents) {
            Column(Modifier.padding(start = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                StreamAddon.Defaults.forEach { addon ->
                    SourceRow(addon.name, null, addon.id in torrentAddons) { onTorrentAddon(addon.id, it) }
                }
                if (hasPlugins) BuiltInRepositories.filter { it.hasTorrents }.forEach { repo ->
                    SourceRow(repo.name, repo.description, repo.url in repositories) { onRepository(repo.url, it) }
                }
            }
        }
    }
}

/** The whole row is the switch. */
@Composable
private fun SourceRow(name: String, description: String?, isOn: Boolean, onChange: (Boolean) -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Color.White.copy(alpha = 0.06f))
            .focusRing(shape)
            .toggleable(value = isOn, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onBackground)
            if (description != null) {
                Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Switch(checked = isOn, onCheckedChange = null)
    }
}
