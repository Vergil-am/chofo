package dev.dogetime

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import dev.dogetime.core.AppShutdown
import dev.dogetime.core.CrashReports
import dev.dogetime.core.DesktopWebEngine
import dev.dogetime.core.endCrashReportSession
import dev.dogetime.core.startCrashReports
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import dev.dogetime.ui.player.LocalWindowState

fun main() {
    startCrashReports()
    runApp()
}

private fun runApp() = application {
    val windowState = rememberWindowState(size = DpSize(420.dp, 720.dp))
    Window(
        onCloseRequest = {
            // Give unsynced watch progress a few seconds to reach the account before exiting.
            runBlocking { withTimeoutOrNull(3_000) { AppShutdown.run() } }
            DesktopWebEngine.dispose()
            endCrashReportSession()
            exitApplication()
        },
        title = "Chofo",
        icon = remember { appIcon() },
        state = windowState,
    ) {
        LaunchedEffect(Unit) {
            ProcessHandle.current().info().startInstant().ifPresent { start ->
                CrashReports.recordDuration("app.start", "Desktop start", System.currentTimeMillis() - start.toEpochMilli())
            }
        }
        CompositionLocalProvider(LocalWindowState provides windowState) {
            App()
        }
    }
}

private fun appIcon(): BitmapPainter? {
    val bytes = Thread.currentThread().contextClassLoader.getResourceAsStream("icon.png")?.use { it.readBytes() } ?: return null
    return BitmapPainter(org.jetbrains.skia.Image.makeFromEncoded(bytes).toComposeImageBitmap())
}
