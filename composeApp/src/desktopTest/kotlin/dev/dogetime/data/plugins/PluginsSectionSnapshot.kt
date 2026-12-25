package dev.dogetime.data.plugins

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.use
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.dogetime.AppTheme
import dev.dogetime.ChofoTheme
import dev.dogetime.plugins.PluginEnvironment
import dev.dogetime.plugins.PluginManager
import dev.dogetime.plugins.PluginStorage
import dev.dogetime.plugins.createPluginEngine
import dev.dogetime.ui.settings.plugins.PluginsSection
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import kotlin.test.Test

/**
 * Renders Settings → Plugins, collapsed and expanded, to PNG files. Only runs with SNAPSHOT_DIR set:
 * `SNAPSHOT_DIR=/tmp/shots ./gradlew :composeApp:desktopTest --tests '*PluginsSectionSnapshot*'`.
 */
class PluginsSectionSnapshot {
    private val outDir = System.getenv("SNAPSHOT_DIR")?.let(::File)

    private val http = HttpClient(
        MockEngine { request ->
            val url = request.url.toString()
            when {
                url.endsWith("/eclipsia/manifest.json") -> respond(
                    """{"name":"Eclipsia","version":"12.7.0","scrapers":[
                       {"id":"durnel","name":"Durnel","version":"3.2.0","filename":"durnel.js","contentLanguage":["en"]},
                       {"id":"fyndra","name":"Fyndra","version":"1.4.0","filename":"fyndra.js","supportedTypes":["movie"]},
                       {"id":"hexion","name":"Hexion","version":"1.5.0","filename":"hexion.js","enabled":false},
                       {"id":"broken","name":"Brellor","version":"1.1.0","filename":"missing.js"}]}""",
                )
                url.endsWith("/asura/manifest.json") -> respond(
                    """{"name":"Asura Synthesis","version":"1.0.3","scrapers":[
                       {"id":"kisskh","name":"KissKH","version":"1.0.0","filename":"kisskh.js"},
                       {"id":"animetsu","name":"Animetsu","version":"1.0.0","filename":"animetsu.js"}]}""",
                )
                url.endsWith(".js") && "missing" !in url -> respond("module.exports = { getStreams: async () => [] };")
                else -> respond("missing", HttpStatusCode.NotFound)
            }
        },
    )

    private val storage = object : PluginStorage {
        val values = mutableMapOf<String, String>()
        override suspend fun read(key: String) = values[key]
        override suspend fun write(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
    }

    @Test
    fun section() {
        val dir = outDir ?: return println("SNAPSHOT_DIR is not set; skipping.")
        dir.mkdirs()
        val manager = PluginManager(http, storage, createPluginEngine(http, PluginEnvironment()), CoroutineScope(SupervisorJob() + Dispatchers.Default))
        runBlocking {
            manager.addRepository("https://codeberg.example/eclipsia/manifest.json")
            manager.addRepository("https://raw.example/asura/manifest.json")
            manager.setScraperEnabled(manager.state.value.scrapers.first { it.id == "fyndra" }.key, false)
            manager.setRepositoryEnabled("https://raw.example/asura/manifest.json", false)
        }
        for ((name, expanded) in listOf("collapsed" to false, "expanded" to true)) {
            ImageComposeScene(width = 412 * 2, height = 900 * 2, density = Density(2f)) {
                ChofoTheme(AppTheme.Midnight) {
                    Surface(color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground) {
                        Column(Modifier.padding(16.dp)) { PluginsSection(manager, startExpanded = expanded) }
                    }
                }
            }.use { scene ->
                scene.render(0)
                Thread.sleep(300)
                val image = scene.render(500_000_000)
                File(dir, "plugins-$name.png").writeBytes(image.encodeToData(EncodedImageFormat.PNG)!!.bytes)
            }
        }
    }
}
