package com.lostf1sh.pixelplayeross

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.lostf1sh.pixelplayeross.data.database.LyricsDao
import com.lostf1sh.pixelplayeross.data.database.LyricsEntity
import com.lostf1sh.pixelplayeross.data.historyimport.ImportInputSource
import com.lostf1sh.pixelplayeross.data.historyimport.ImportedHistoryStore
import com.lostf1sh.pixelplayeross.data.model.LyricsSourcePreference
import com.lostf1sh.pixelplayeross.data.model.Song
import com.lostf1sh.pixelplayeross.data.preferences.UserPreferencesRepository
import com.lostf1sh.pixelplayeross.data.repository.LyricsRepositoryImpl
import com.lostf1sh.pixelplayeross.data.model.ArtistRef
import com.lostf1sh.pixelplayeross.data.stats.CatalogSource
import com.lostf1sh.pixelplayeross.data.stats.Kit
import com.lostf1sh.pixelplayeross.data.stats.LibraryChangeSignal
import com.lostf1sh.pixelplayeross.utils.MultiLangRomanizer
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.io.ByteArrayInputStream
import java.io.File
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class B83TrimMemoryTest {
    @get:Rule
    val tempDir = TemporaryFolder()

    private fun testContext(): Context {
        val dir = tempDir.newFolder("files")
        val base = ApplicationProvider.getApplicationContext<Context>()
        return object : ContextWrapper(base) {
            override fun getFilesDir(): File = dir
        }
    }

    @Test
    fun importedHistoryStore_trimMemory_clearsCacheAndReloadsIdentically() = runBlocking {
        val ctx = testContext()
        val songs = listOf(
            Kit.song(1, title = "Harbor Mist", artist = "Sora Linn", album = "Coast", durationMs = 200_000L)
                .copy(artists = listOf(ArtistRef(1, "Sora Linn", true))),
        )
        val catalog = Kit.catalog(songs)
        val prefs = mockk<UserPreferencesRepository>(relaxed = true).apply {
            every { artistDelimitersFlow } returns flowOf(UserPreferencesRepository.DEFAULT_ARTIST_DELIMITERS)
        }
        val store = ImportedHistoryStore(
            context = ctx,
            catalogSource = object : CatalogSource { override suspend fun load() = catalog },
            librarySignal = LibraryChangeSignal(),
            preferences = prefs,
        )
        val spotifyJson = """
            [
              {"ts":"2022-04-10T12:00:00Z","ms_played":180000,"master_metadata_track_name":"Harbor Mist","master_metadata_album_artist_name":"Sora Linn"}
            ]
        """.trimIndent().toByteArray()
        val preview = store.prepareImportWithCatalog(
            sources = listOf(ImportInputSource("Streaming_History_Audio_2022.json") { ByteArrayInputStream(spotifyJson) }),
            catalog = catalog,
        )
        store.commitImport(preview, importedAtMs = Kit.at(2026, 6, 15, 18))

        val first = store.statsInput(catalog)
        assertThat(store.hasCachedSnapshotForTest()).isTrue()
        assertThat(first.timestampsMs).hasLength(1)

        @Suppress("DEPRECATION")
        store.trimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        assertThat(store.hasCachedSnapshotForTest()).isFalse()

        val reloaded = store.statsInput(catalog)
        assertThat(store.hasCachedSnapshotForTest()).isTrue()
        assertThat(reloaded.timestampsMs.toList()).isEqualTo(first.timestampsMs.toList())
        assertThat(reloaded.listenedMs.toList()).isEqualTo(first.listenedMs.toList())
    }

    @Test
    fun multiLangRomanizer_trimMemory_clearsTokenizerAndReinitializesCleanly() {
        val first = MultiLangRomanizer.romanizeJapanese("桜")
        assertThat(first).isNotNull()
        assertThat(MultiLangRomanizer.isKuromojiLoadedForTest()).isTrue()

        @Suppress("DEPRECATION")
        MultiLangRomanizer.trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        assertThat(MultiLangRomanizer.isKuromojiLoadedForTest()).isFalse()

        val second = MultiLangRomanizer.romanizeJapanese("桜")
        assertThat(second).isEqualTo(first)
        assertThat(MultiLangRomanizer.isKuromojiLoadedForTest()).isTrue()
    }

    @Test
    fun lyricsRepositoryImpl_trimMemory_evictsCacheWithoutBreakingSubsequentLoads() = runBlocking {
        val ctx = testContext()
        val dao = mockk<LyricsDao>(relaxed = true)
        coEvery { dao.getLyrics(1L) } returns LyricsEntity(
            songId = 1L,
            content = "[00:01.00]Hello world",
            isSynced = true,
            source = "local"
        )
        val prefs = mockk<UserPreferencesRepository>(relaxed = true).apply {
            every { externalLyricsEnabledFlow } returns flowOf(false)
        }
        val repo = LyricsRepositoryImpl(
            context = ctx,
            lrcLibApiService = mockk(relaxed = true),
            lyricsDao = dao,
            okHttpClient = mockk(relaxed = true),
            userPreferencesRepository = prefs,
        )
        val song = Song(
            id = "1", title = "Song", artist = "Artist", artistId = 1L, album = "Album", albumId = 1L,
            path = "/music/1.flac", contentUriString = "content://1", albumArtUriString = null,
            duration = 120_000L, lyrics = "[00:01.00]Hello world",
            mimeType = "audio/flac", bitrate = 1000, sampleRate = 44100
        )

        val loaded = repo.getLyrics(song, LyricsSourcePreference.EMBEDDED_FIRST)
        assertThat(loaded).isNotNull()
        assertThat(repo.cacheSizeForTest()).isEqualTo(1)

        @Suppress("DEPRECATION")
        repo.trimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        assertThat(repo.cacheSizeForTest()).isEqualTo(0)

        val reloaded = repo.getLyrics(song, LyricsSourcePreference.EMBEDDED_FIRST)
        assertThat(reloaded).isEqualTo(loaded)
        assertThat(repo.cacheSizeForTest()).isEqualTo(1)
    }
}
