package dev.dogetime.ui.settings

import dev.dogetime.ui.details.BackArrow
import dev.dogetime.ui.components.restorableFocus
import dev.dogetime.ui.components.focusRing
import androidx.compose.ui.Alignment
import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.dogetime.AppTheme

@Composable
fun SettingsScreen(
    currentTheme: AppTheme,
    onThemeSelect: (AppTheme) -> Unit,
    torrentBufferSeconds: Int,
    onTorrentBufferChange: (Int) -> Unit,
    speedTestEnabled: Boolean = true,
    onSpeedTestChange: (Boolean) -> Unit = {},
    streams: StreamPreferences = StreamPreferences(),
    viewModel: SettingsViewModel,
    accountViewModel: dev.dogetime.ui.account.AccountViewModel,
    onSignIn: () -> Unit,
    streamAddonsViewModel: StreamAddonsViewModel,
    plugins: dev.dogetime.plugins.PluginManager? = null, // nuvio-plugins
    siteAccess: dev.dogetime.ui.sitecheck.SiteAccess? = null, // nuvio-plugins
    modifier: Modifier = Modifier,
    bottomInset: Dp = 0.dp,
    /** Settings opens on top of a tab (from its gear button): back to it. */
    onBack: (() -> Unit)? = null,
) {
    val scrollState = rememberScrollState()
    val updateStatus by viewModel.updateStatus.collectAsState()

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(horizontal = 24.dp)
            .padding(bottom = bottomInset + 32.dp),
    ) {
        Spacer(Modifier.height(20.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.offset(x = (-12).dp).focusRing(CircleShape).restorableFocus("settings/back"),
                ) { Icon(BackArrow, contentDescription = "Back", tint = MaterialTheme.colorScheme.onBackground) }
            }
            Text(
                text = "Settings",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = if (onBack != null) Modifier.offset(x = (-8).dp) else Modifier,
            )
        }
        Text(
            text = "Preferences and application customization",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Spacer(Modifier.height(28.dp))

        AccountSection(viewModel = accountViewModel, onSignIn = onSignIn)

        StreamAddonsSection(viewModel = streamAddonsViewModel)
        plugins?.let { dev.dogetime.ui.settings.plugins.PluginsSection(it, siteAccess = siteAccess) } // nuvio-plugins

        TorrentsSection(streams)
        Spacer(Modifier.height(36.dp))
        AutoPlaySection(streams)
        Spacer(Modifier.height(36.dp))
        SubtitleLanguageSection(streams.subtitleLanguage, streams.onSubtitleLanguageChange)
        Spacer(Modifier.height(36.dp))
        PlaybackSection(torrentBufferSeconds, onTorrentBufferChange)
        Spacer(Modifier.height(36.dp))
        SpeedTestSection(speedTestEnabled, onSpeedTestChange)
        if (dev.dogetime.core.CrashReports.isAvailable) {
            Spacer(Modifier.height(36.dp))
            CrashReportsSection()
        }
        Spacer(Modifier.height(36.dp))
        ThemeSection(currentTheme, onThemeSelect)
        Spacer(Modifier.height(36.dp))
        SocialsSection()
        Spacer(Modifier.height(36.dp))
        UpdatesSection(updateStatus, onCheckForUpdates = viewModel::checkForUpdates)
        Spacer(Modifier.height(36.dp))
        LegalSection()
        Spacer(Modifier.height(36.dp))
        AboutSection()
    }
}
