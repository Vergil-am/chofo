package dev.dogetime.ui.sitecheck

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.dogetime.data.plugins.PluginWarning
import dev.dogetime.ui.components.ChoicePill
import dev.dogetime.ui.components.GlassCard

/** One line on the home screen about the plugins held up by their site's check; opened, it lists the sites. */
@Composable
internal fun PluginWarningBanner(
    warnings: List<PluginWarning>,
    onUnlock: (PluginWarning) -> Unit,
    onTurnOff: (PluginWarning) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var isOpen by rememberSaveable { mutableStateOf(false) }
    val names = warnings.flatMap { it.plugins.values }.distinct()
    GlassCard(modifier = modifier.fillMaxWidth()) {
        Column(
            Modifier.animateContentSize().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(
                        if (warnings.size == 1) "A site needs a quick check" else "${warnings.size} sites need a quick check",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        names.joinToString(", "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                ChoicePill(if (isOpen) "Close" else "Show", selected = !isOpen, onClick = { isOpen = !isOpen })
                ChoicePill("Hide", selected = false, onClick = onDismiss)
            }
            if (isOpen) {
                Text(
                    "These sites want to know you're human (Cloudflare). Until you pass, their plugins can't find streams.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                warnings.forEach { warning ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                warning.plugins.values.joinToString(", "),
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                warning.site.site,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        ChoicePill("Turn off", selected = false, onClick = { onTurnOff(warning) })
                        ChoicePill("Unlock", selected = true, onClick = { onUnlock(warning) })
                    }
                }
            }
        }
    }
}
