package dev.dogetime.plugins

import io.ktor.client.HttpClient

// iOS isn't supported yet: the crypto and HTML bridges are JVM code.
actual fun createPluginEngine(http: HttpClient, environment: PluginEnvironment): PluginEngine? = null

internal actual val currentPlatform: String = "ios"
