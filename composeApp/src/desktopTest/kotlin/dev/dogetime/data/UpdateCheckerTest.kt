package dev.dogetime.data

import dev.dogetime.core.UpdateFile
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class UpdateCheckerTest {
    private val files = listOf(
        "chofo-android-all-devices-release.apk", "chofo-android-arm64-v8a-release.apk",
        "chofo-android-old-phone-or-tv-armeabi-v7a-release.apk", "Chofo-linux-0.1.6-x86_64.AppImage",
        "Chofo-windows-0.1.6.msi", "chofo-x86_64-release.apk",
    )

    /** What the button opens on a device, when every release so far is a pre-release. */
    private fun download(file: UpdateFile, names: List<String> = files): String = runBlocking {
        val client = HttpClient(MockEngine) {
            expectSuccess = true
            install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
            engine {
                addHandler { request ->
                    val assets = names.joinToString(",") { """{"name":"$it","browser_download_url":"$it"}""" }
                    if (request.url.encodedPath.endsWith("/latest")) respond("{}", HttpStatusCode.NotFound)
                    else respond("""[{"tag_name":"v9.0.0-alpha","html_url":"page","prerelease":true,"assets":[$assets]}]""", headers = headersOf("Content-Type", "application/json"))
                }
            }
        }
        assertIs<UpdateStatus.UpdateAvailable>(UpdateChecker(client, file).checkForUpdates("0.1.6")).downloadUrl
    }

    @Test
    fun eachSystemGetsItsOwnFile() {
        assertEquals("Chofo-windows-0.1.6.msi", download(UpdateFile(".msi")))
        assertEquals("Chofo-linux-0.1.6-x86_64.AppImage", download(UpdateFile(".AppImage")))
        assertEquals("chofo-android-arm64-v8a-release.apk", download(UpdateFile(".apk", listOf("arm64-v8a", "armeabi-v7a", "armeabi"))))
        assertEquals("chofo-android-old-phone-or-tv-armeabi-v7a-release.apk", download(UpdateFile(".apk", listOf("armeabi-v7a", "armeabi"))))
        assertEquals("chofo-android-all-devices-release.apk", download(UpdateFile(".apk", listOf("x86"))))
    }

    @Test
    fun withoutAFileForItTheReleasesPageOpens() {
        assertEquals("page", download(UpdateFile(".dmg")))
        assertEquals("page", download(UpdateFile(".msi"), files.filter { it.endsWith(".apk") }))
    }
}
