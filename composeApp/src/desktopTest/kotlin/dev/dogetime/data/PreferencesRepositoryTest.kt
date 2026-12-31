package dev.dogetime.data

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import dev.dogetime.data.local.AppDatabase
import dev.dogetime.data.local.PreferenceEntity
import dev.dogetime.domain.SubtitleLanguage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class PreferencesRepositoryTest {
    private val db = Room.inMemoryDatabaseBuilder<AppDatabase>().setDriver(BundledSQLiteDriver()).setQueryCoroutineContext(Dispatchers.IO).build()
    private val preferences = PreferencesRepository(db.preferenceDao(), CoroutineScope(SupervisorJob() + Dispatchers.IO))

    @AfterTest
    fun tearDown() = db.close()

    @Test
    fun torrentBufferIsFifteenSecondsUntilSet() = runBlocking {
        assertEquals(15, preferences.observeTorrentBufferSeconds().first())
        preferences.setTorrentBufferSeconds(30)
        // Saved on the app scope, so wait for it to land.
        withTimeout(5_000) { preferences.observeTorrentBufferSeconds().first { it == 30 } }
        preferences.setTorrentBufferSeconds(0)
        withTimeout(5_000) { preferences.observeTorrentBufferSeconds().first { it == 0 } }
        Unit
    }

    @Test
    fun unknownSavedBufferIsTheDefault() = runBlocking {
        db.preferenceDao().upsert(PreferenceEntity("torrent_buffer_seconds", "33"))
        assertEquals(15, preferences.observeTorrentBufferSeconds().first())
        db.preferenceDao().upsert(PreferenceEntity("torrent_buffer_seconds", "lots"))
        assertEquals(15, preferences.observeTorrentBufferSeconds().first())
    }

    @Test
    fun theFirstLaunchAsksOnceAndKeepsTheAnswers() = runBlocking {
        assertEquals(false, preferences.observeSetupDone().first())
        preferences.finishSetup(720, SubtitleLanguage.Arabic, torrents = false)
        assertEquals(true, preferences.observeSetupDone().first())
        assertEquals(720, preferences.observePreferredQuality().first())
        assertEquals(SubtitleLanguage.Arabic, preferences.observeSubtitleLanguage().first())
        assertEquals(false, preferences.observeTorrentsEnabled().first())
    }

    @Test
    fun anInstallAlreadyInUseIsNotAskedAndKeepsTorrents() = runBlocking {
        db.preferenceDao().upsert(PreferenceEntity("onboarding", "done"))
        assertEquals(true, preferences.observeSetupDone().first())
        assertEquals(true, preferences.observeTorrentsEnabled().first())
    }

    @Test
    fun streamPreferencesHaveDefaultsAndAreKept() = runBlocking {
        assertEquals(true, preferences.observeAutoPlayEnabled().first())
        assertEquals(1080, preferences.observePreferredQuality().first())
        assertEquals(null, preferences.observeSubtitleLanguage().first())
        preferences.setAutoPlayEnabled(false)
        preferences.setPreferredQuality(720)
        preferences.setSubtitleLanguage(SubtitleLanguage.Arabic)
        withTimeout(5_000) {
            preferences.observeAutoPlayEnabled().first { !it }
            preferences.observePreferredQuality().first { it == 720 }
            preferences.observeSubtitleLanguage().first { it == SubtitleLanguage.Arabic }
        }
        preferences.setSubtitleLanguage(null)
        withTimeout(5_000) { preferences.observeSubtitleLanguage().first { it == null } }
        Unit
    }
}
