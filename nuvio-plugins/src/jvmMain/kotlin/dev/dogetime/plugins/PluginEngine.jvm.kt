package dev.dogetime.plugins

import dev.dogetime.plugins.engine.QuickJsPluginEngine
import io.ktor.client.HttpClient

actual fun createPluginEngine(http: HttpClient, environment: PluginEnvironment): PluginEngine? =
    QuickJsPluginEngine(http, environment)
