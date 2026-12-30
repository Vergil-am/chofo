package dev.dogetime.ui.sitecheck

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.dogetime.plugins.BlockedSite
import dev.dogetime.ui.components.ChoicePill
import dev.dogetime.ui.components.dragToScroll

/** A line over the stream list with the sites that need the user before their streams can be listed. */
@Composable
internal fun BlockedSitesRow(sites: List<BlockedSite>, onUnlock: (BlockedSite) -> Unit, modifier: Modifier = Modifier) {
    if (sites.isEmpty()) return
    val rowState = rememberLazyListState()
    Column(modifier.fillMaxWidth().padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = "More streams after a quick \u201care you human\u201d check:",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        )
        LazyRow(
            state = rowState,
            modifier = Modifier.fillMaxWidth().dragToScroll(rowState),
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        ) {
            items(sites, key = { it.site }) { ChoicePill("Unlock ${it.site}", selected = false, onClick = { onUnlock(it) }) }
        }
    }
}
