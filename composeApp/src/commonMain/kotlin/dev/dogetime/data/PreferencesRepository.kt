package dev.dogetime.data

import dev.dogetime.data.local.PreferenceDao
import dev.dogetime.data.local.PreferenceEntity
import dev.dogetime.data.sync.AccountRepository
import dev.dogetime.domain.DEFAULT_PREFERRED_QUALITY
import dev.dogetime.domain.PREFERRED_QUALITIES
import dev.dogetime.domain.SubtitleLanguage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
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

    /** Whether Play picks a stream by itself instead of listing them; on unless turned off. */
    fun observeAutoPlayEnabled(): Flow<Boolean> = dao.observe(KEY_AUTO_PLAY).map { it != "false" }

    fun setAutoPlayEnabled(enabled: Boolean) = save(KEY_AUTO_PLAY, enabled.toString(), "the autoplay setting")

    /** The height of the quality autoplay looks for first, one of [PREFERRED_QUALITIES]. */
    fun observePreferredQuality(): Flow<Int> = dao.observe(KEY_QUALITY).map {
        it?.toIntOrNull()?.takeIf { height -> height in PREFERRED_QUALITIES } ?: DEFAULT_PREFERRED_QUALITY
    }

    fun setPreferredQuality(height: Int) = save(KEY_QUALITY, height.toString(), "the preferred quality")

    /** Whether torrents are listed and played. On for installs from before this could be chosen. */
    fun observeTorrentsEnabled(): Flow<Boolean> = dao.observe(KEY_TORRENTS).map { it != "false" }

    fun setTorrentsEnabled(enabled: Boolean) = save(KEY_TORRENTS, enabled.toString(), "the torrents setting")

    /** Whether the first launch's questions were answered, or the app was already in use before they existed. */
    fun observeSetupDone(): Flow<Boolean> =
        combine(dao.observe(KEY_SETUP), dao.observe(AccountRepository.KEY_ONBOARDING)) { setup, account -> setup == "done" || account == "done" }

    /** Saves the first launch's answers. [quality] is one of [PREFERRED_QUALITIES]. */
    suspend fun finishSetup(quality: Int, subtitles: SubtitleLanguage?, torrents: Boolean) {
        dao.upsert(PreferenceEntity(KEY_QUALITY, quality.toString()))
        dao.upsert(PreferenceEntity(KEY_SUBTITLE_LANGUAGE, subtitles?.code.orEmpty()))
        dao.upsert(PreferenceEntity(KEY_TORRENTS, torrents.toString()))
        dao.upsert(PreferenceEntity(KEY_SETUP, "done"))
    }

    /** The language subtitles are turned on in by themselves, or null to leave them alone. */
    fun observeSubtitleLanguage(): Flow<SubtitleLanguage?> = dao.observe(KEY_SUBTITLE_LANGUAGE).map(SubtitleLanguage::ofCode)

    fun setSubtitleLanguage(language: SubtitleLanguage?) = save(KEY_SUBTITLE_LANGUAGE, language?.code.orEmpty(), "the subtitle language")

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
        private const val KEY_AUTO_PLAY = "auto_play_enabled"
        private const val KEY_QUALITY = "preferred_quality"
        private const val KEY_TORRENTS = "torrents_enabled"
        private const val KEY_SETUP = "setup"
        private const val KEY_SUBTITLE_LANGUAGE = "subtitle_language"

        const val DEFAULT_TORRENT_BUFFER_SECONDS = 15

        /** The buffer lengths offered in Settings, in seconds of video; 0 is off. */
        val TORRENT_BUFFER_OPTIONS_SECONDS = listOf(0, 10, 15, 30, 60)
    }
}
