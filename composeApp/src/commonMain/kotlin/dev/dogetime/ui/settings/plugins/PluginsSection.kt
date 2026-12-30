package dev.dogetime.ui.settings.plugins

import dev.dogetime.ui.components.TvTextField
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import dev.dogetime.ui.sitecheck.SiteAccess
import kotlinx.coroutines.launch
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.dogetime.plugins.PluginManager
import dev.dogetime.plugins.PluginScraper
import dev.dogetime.ui.components.ChoicePill

/**
 * Settings → Plugins: Nuvio plugin repositories and their plugins. The enabled plugins' streams
 * are listed together under one "Direct links" provider, next to "Torrents".
 */
@Composable
fun PluginsSection(
    manager: PluginManager,
    /** Repositories open on first show (used by the snapshot test); they start collapsed in the app. */
    startExpanded: Boolean = false,
    siteAccess: SiteAccess? = null,
) {
    val viewModel = remember(manager) { PluginsViewModel(manager) }
    DisposableEffect(viewModel) { onDispose { viewModel.clear() } }
    val plugins by viewModel.plugins.collectAsState()
    val ui by viewModel.ui.collectAsState()
    var url by rememberSaveable { mutableStateOf("") }

    Text(
        text = "Plugins",
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
    )
    Spacer(Modifier.height(4.dp))
    Text(
        text = "Nuvio plugins find streams on websites. Paste a plugin repository's link to add its plugins; " +
            "their streams are listed together under \"Direct links\" when you watch something. " +
            "Hayase extension links (index.json) work too: they search torrents for anime, listed under \"Torrents\". " +
            "Plugins are code written by other people: only add repositories you trust.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(14.dp))

    Column(
        modifier = Modifier
            .widthIn(max = 680.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.6f))
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (!viewModel.isSupported) {
            Text("Plugins aren't available on this device yet.", style = MaterialTheme.typography.bodyMedium)
            return@Column
        }

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Use plugins", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            ChoicePill("On", selected = plugins.enabled, onClick = { viewModel.setEnabled(true) })
            ChoicePill("Off", selected = !plugins.enabled, onClick = { viewModel.setEnabled(false) })
        }

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TvTextField(Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) { fieldModifier ->
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    placeholder = { Text("https://…/manifest.json") },
                    singleLine = true,
                    enabled = !ui.isAdding,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { viewModel.add(url) { url = "" } }),
                    modifier = fieldModifier,
                    shape = RoundedCornerShape(12.dp),
                )
            }
            Button(
                onClick = { viewModel.add(url) { url = "" } },
                enabled = !ui.isAdding && url.isNotBlank(),
                shape = RoundedCornerShape(12.dp),
            ) {
                if (ui.isAdding) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                } else {
                    Text("Add")
                }
            }
        }
        ui.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        ui.notice?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }

        if (plugins.repositories.isEmpty()) {
            Text("No plugin repositories added.", style = MaterialTheme.typography.bodyMedium)
        }
        if (plugins.repositories.size > 1) {
            Text(
                text = "Repositories higher up start first, and their direct links are listed first.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        // Keyed, so a repository keeps its open state and the focus (TV remotes) when it moves.
        plugins.repositories.forEachIndexed { index, repo -> key(repo.manifestUrl) {
            if (index > 0) HorizontalDivider(color = Color.White.copy(alpha = 0.06f))
            // Collapsed to one row per repository; tap it to see and manage its providers.
            var expanded by rememberSaveable(repo.manifestUrl) { mutableStateOf(startExpanded) }
            val providers = plugins.scrapers.filter { it.repositoryUrl == repo.manifestUrl }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(onClickLabel = if (expanded) "Hide providers" else "Show providers") { expanded = !expanded }
                        .padding(vertical = 4.dp)
                        .alpha(if (repo.enabled) 1f else 0.5f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = if (expanded) "▾" else "▸",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Column(Modifier.weight(1f)) {
                        Text(repo.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = "${providers.size} provider${if (providers.size == 1) "" else "s"} · " +
                                if (repo.enabled) "${providers.count { it.enabled }} on" else "repository off",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = listOfNotNull(repo.version?.let { "v$it" }, repo.manifestUrl.substringAfter("://").substringBefore('/'))
                                .joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (repo.failedPlugins.isNotEmpty()) {
                            Text(
                                text = "Couldn't download: ${repo.failedPlugins.joinToString(", ")}. Refresh to try again.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ChoicePill(
                        text = if (repo.enabled) "On" else "Off",
                        selected = repo.enabled,
                        onClick = { viewModel.setRepositoryEnabled(repo, !repo.enabled) },
                        modifier = Modifier.semantics { contentDescription = "${repo.name}: ${if (repo.enabled) "on" else "off"}" },
                    )
                    if (plugins.repositories.size > 1) {
                        MoveButton("↑", "Move ${repo.name} up", enabled = index > 0) { viewModel.move(repo, -1) }
                        MoveButton("↓", "Move ${repo.name} down", enabled = index < plugins.repositories.lastIndex) { viewModel.move(repo, 1) }
                    }
                    Spacer(Modifier.weight(1f))
                    if (repo.manifestUrl in ui.refreshing) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        TextButton(onClick = { viewModel.refresh(repo) }) { Text("Refresh") }
                    }
                    TextButton(onClick = { viewModel.remove(repo) }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
                }
                if (expanded) providers.forEach { scraper ->
                    ScraperRow(
                        scraper = scraper,
                        test = ui.tests[scraper.key],
                        isTesting = ui.tests.containsKey(scraper.key) && ui.tests[scraper.key] == null,
                        onToggle = { viewModel.setScraperEnabled(scraper, it) },
                        onTest = { viewModel.test(scraper) },
                    )
                }
            }
        } }
        siteAccess?.let { SiteChecksList(it) }
        if (viewModel.hasMissingDefaults(plugins)) {
            TextButton(onClick = viewModel::restoreDefaults, enabled = !ui.isAdding) { Text("Restore the built-in repositories") }
        }
    }
    Spacer(Modifier.height(36.dp))
}

/** The plugins' sites that check for humans, to unlock ahead of time. Nothing until a plugin has met one. */
@Composable
private fun SiteChecksList(access: SiteAccess) {
    val blocked by remember(access) { access.blocked }.collectAsState(emptyList())
    val unlocked by remember(access) { access.unlocked }.collectAsState(emptySet())
    if (blocked.isEmpty() && unlocked.isEmpty()) return
    val scope = rememberCoroutineScope()
    HorizontalDivider(color = Color.White.copy(alpha = 0.06f))
    Text("Sites that check you're human", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
    blocked.forEach { site ->
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(site.site, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            ChoicePill("Unlock", selected = false, onClick = { scope.launch { access.unlock(site) } })
        }
    }
    (unlocked - blocked.map { it.site }.toSet()).forEach { site ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(site, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Text("Unlocked", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun MoveButton(arrow: String, description: String, enabled: Boolean, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        contentPadding = PaddingValues(0.dp),
        modifier = Modifier.size(40.dp).semantics { contentDescription = description },
    ) {
        Text(arrow, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun ScraperRow(
    scraper: PluginScraper,
    test: String?,
    isTesting: Boolean,
    onToggle: (Boolean) -> Unit,
    onTest: () -> Unit,
) {
    Column(Modifier.padding(start = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) {
                Text(scraper.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                Text(
                    text = listOfNotNull(
                        "v${scraper.version}",
                        if (scraper.isHayase) "Hayase · anime torrents"
                        else scraper.supportedTypes.joinToString(", ") { if (it == "tv") "TV" else "movies" },
                        scraper.contentLanguage.takeIf { it.isNotEmpty() }?.joinToString(", ")?.uppercase(),
                        "turned off by its author".takeIf { !scraper.manifestEnabled },
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (isTesting) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            } else if (scraper.manifestEnabled) {
                ChoicePill("Test", selected = false, onClick = onTest)
            }
            if (scraper.manifestEnabled) {
                ChoicePill(if (scraper.enabled) "On" else "Off", selected = scraper.enabled, onClick = { onToggle(!scraper.enabled) })
            }
        }
        if (test != null) {
            Text(test, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
