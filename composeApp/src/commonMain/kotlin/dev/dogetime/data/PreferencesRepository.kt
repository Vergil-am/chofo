package dev.dogetime.data

import dev.dogetime.data.local.PreferenceDao
import dev.dogetime.data.local.PreferenceEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** App preferences that are kept between launches. */
class PreferencesRepository(
    private val dao: PreferenceDao,
    private val appScope: CoroutineScope,
) {
    /** The id of the selected theme, or null if none was ever picked. */
    fun observeThemeId(): Flow<String?> = dao.observe(KEY_THEME)

    /** Saves the selected theme. */
    fun setThemeId(id: String) = save(KEY_THEME, id, "the theme")

    /** How many seconds of a torrent's video to download before playback starts; 0 starts straight away. */
    fun observeTorrentBufferSeconds(): Flow<Int> = dao.observe(KEY_TORRENT_BUFFER).map {
        it?.toIntOrNull()?.takeIf { s -> s in TORRENT_BUFFER_OPTIONS_SECONDS } ?: DEFAULT_TORRENT_BUFFER_SECONDS
    }

    fun setTorrentBufferSeconds(seconds: Int) = save(KEY_TORRENT_BUFFER, seconds.toString(), "the torrent buffer")

    /** Whether the connection's speed is tested in the background (see `ConnectionSpeedTest`); on unless turned off. */
    fun observeSpeedTestEnabled(): Flow<Boolean> = dao.observe(KEY_SPEED_TEST).map { it != "false" }

    fun setSpeedTestEnabled(enabled: Boolean) = save(KEY_SPEED_TEST, enabled.toString(), "the speed test setting")

    /** Runs on the app scope, so it finishes even if the screen closes. */
    private fun save(key: String, value: String, what: String) {
        appScope.launch {
            try {
                dao.upsert(PreferenceEntity(key, value))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                println("Saving $what failed: ${e.message}")
            }
        }
    }

    companion object {
        private const val KEY_THEME = "theme"
        // A new key: the old MB setting ("torrent_buffer_mb") doesn't carry over.
        private const val KEY_TORRENT_BUFFER = "torrent_buffer_seconds"
        private const val KEY_SPEED_TEST = "speed_test_enabled"

        const val DEFAULT_TORRENT_BUFFER_SECONDS = 15

        /** The buffer lengths offered in Settings, in seconds of video; 0 is off. */
        val TORRENT_BUFFER_OPTIONS_SECONDS = listOf(0, 10, 15, 30, 60)
    }
}
