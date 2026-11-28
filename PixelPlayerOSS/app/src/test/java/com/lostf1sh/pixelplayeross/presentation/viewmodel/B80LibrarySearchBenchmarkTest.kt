package com.lostf1sh.pixelplayeross.presentation.viewmodel

import android.app.Application
import androidx.paging.AsyncPagingDataDiffer
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.map
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListUpdateCallback
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.lostf1sh.pixelplayeross.data.database.AlbumEntity
import com.lostf1sh.pixelplayeross.data.database.ArtistEntity
import com.lostf1sh.pixelplayeross.data.database.PixelPlayerDatabase
import com.lostf1sh.pixelplayeross.data.database.SongEntity
import com.lostf1sh.pixelplayeross.data.database.toAlbum
import com.lostf1sh.pixelplayeross.data.database.toArtist
import com.lostf1sh.pixelplayeross.data.database.toSong
import com.lostf1sh.pixelplayeross.data.library.folderRelativePath
import com.lostf1sh.pixelplayeross.data.library.sortMusicFoldersByOption
import com.lostf1sh.pixelplayeross.data.library.sortSongsForFolderView
import com.lostf1sh.pixelplayeross.presentation.screens.flattenFolders
import com.lostf1sh.pixelplayeross.data.model.Album
import com.lostf1sh.pixelplayeross.data.model.Artist
import com.lostf1sh.pixelplayeross.data.model.Genre
import com.lostf1sh.pixelplayeross.data.model.LibraryTabId
import com.lostf1sh.pixelplayeross.data.model.MusicFolder
import com.lostf1sh.pixelplayeross.data.model.Playlist
import com.lostf1sh.pixelplayeross.data.model.Song
import com.lostf1sh.pixelplayeross.data.model.SortOption
import com.lostf1sh.pixelplayeross.data.model.StorageFilter
import com.lostf1sh.pixelplayeross.data.preferences.UserPreferencesRepository
import com.lostf1sh.pixelplayeross.data.repository.MediaStoreSongRepository
import com.lostf1sh.pixelplayeross.data.repository.MusicRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class B80LibrarySearchBenchmarkTest {

    private lateinit var db: PixelPlayerDatabase
    private lateinit var songs5k: List<Song>
    private lateinit var albums500: List<Album>
    private lateinit var artists250: List<Artist>
    private lateinit var playlists200: List<Playlist>
    private lateinit var folders200: List<MusicFolder>
    private lateinit var genres100: List<Genre>

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        db = Room.inMemoryDatabaseBuilder(context, PixelPlayerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val dao = db.musicDao()

        val artistEntities = (1..250).map { id ->
            val name = if (id == 240) "Arcángel" else "Artist $id"
            ArtistEntity(id.toLong(), name, 20)
        }
        val albumEntities = (1..500).map { id ->
            val artistId = ((id - 1) % 250) + 1
            val artistName = if (artistId == 240) "Arcángel" else "Artist $artistId"
            val title = if (id == 480) "La Canción de Arcángel" else "Album $id"
            AlbumEntity(id.toLong(), title, artistName, artistId.toLong(), null, 10, 0L, 2024)
        }
        val songEntities = (1..5_000).map { id ->
            val artistId = if (id == 4_500 || id == 4_501) 240 else ((id - 1) % 239) + 1
            val artistName = if (artistId == 240) "Arcángel" else "Artist $artistId"
            val albumId = if (id == 4_500 || id == 4_501) 480 else ((id - 1) % 479) + 1
            val albumName = if (albumId == 480) "La Canción de Arcángel" else "Album $albumId"
            val title = if (id == 4_500) "Pa Que La Pases Bien" else if (id == 4_501) "Me Prefieres a Mí" else "Track ${id.toString().padStart(4, '0')}"
            SongEntity(
                id = id.toLong(),
                title = title,
                artistName = artistName,
                artistId = artistId.toLong(),
                albumName = albumName,
                albumId = albumId.toLong(),
                contentUriString = "content://media/$id",
                albumArtUriString = null,
                duration = 210_000L,
                genre = "Genre ${(id % 100) + 1}",
                filePath = "/storage/Music/Folder${id % 200}/track_$id.flac",
                parentDirectoryPath = "/storage/Music/Folder${id % 200}",
                trackNumber = id,
                year = 2024,
                dateAdded = 1700000000L + id,
                mimeType = "audio/flac",
                bitrate = 1000,
                sampleRate = 44100,
            )
        }
        runBlocking {
            dao.insertArtists(artistEntities)
            dao.insertAlbums(albumEntities)
            dao.insertSongs(songEntities)
        }

        songs5k = songEntities.map { it.toSong() }
        albums500 = albumEntities.map { it.toAlbum() }
        artists250 = artistEntities.map { it.toArtist() }
        playlists200 = (1..200).map { i ->
            Playlist(
                id = "pl-$i",
                name = if (i == 190) "Éxitos de Arcángel" else "Playlist $i",
                songIds = emptyList(),
            )
        }
        val groupedSongs = songs5k.groupBy { it.path.substringBeforeLast('/') }
        folders200 = groupedSongs.entries.mapIndexed { idx, (path, list) ->
            MusicFolder(
                path = path,
                name = if (idx == 190) "Arcángel" else "Folder $idx",
                songs = list.toImmutableList(),
                subFolders = persistentFolderList(),
            )
        }
        genres100 = (1..100).map { i ->
            Genre(
                id = "g-$i",
                name = if (i == 95) "Urbano Arcángel" else "Genre $i",
                lightColorHex = "#000000",
                onLightColorHex = "#FFFFFF",
                darkColorHex = "#000000",
                onDarkColorHex = "#FFFFFF",
                songCount = 50,
            )
        }
    }

    private fun persistentFolderList() = kotlinx.collections.immutable.persistentListOf<MusicFolder>()

    @After
    fun tearDown() {
        db.close()
    }

    private fun buildHolder(scope: kotlinx.coroutines.CoroutineScope): LibraryStateHolder {
        val dao = db.musicDao()
        val prefs = mockk<UserPreferencesRepository>(relaxed = true)
        every { prefs.allowedDirectoriesFlow } returns flowOf(emptySet())
        every { prefs.blockedDirectoriesFlow } returns flowOf(emptySet())
        every { prefs.minTracksPerAlbumFlow } returns flowOf(1)
        every { prefs.songsSortOptionFlow } returns flowOf(SortOption.SongTitleAZ.storageKey)
        every { prefs.albumsSortOptionFlow } returns flowOf(SortOption.AlbumTitleAZ.storageKey)
        every { prefs.artistsSortOptionFlow } returns flowOf(SortOption.ArtistNameAZ.storageKey)
        every { prefs.foldersSortOptionFlow } returns flowOf(SortOption.FolderNameAZ.storageKey)
        every { prefs.likedSongsSortOptionFlow } returns flowOf(SortOption.LikedSongDateLiked.storageKey)
        every { prefs.lastStorageFilterFlow } returns flowOf(StorageFilter.ALL)

        val repo = mockk<MusicRepository>(relaxed = true)
        every { repo.getGenres() } returns flowOf(genres100)
        every { repo.getAudioFiles() } returns flowOf(songs5k)
        every { repo.getAlbums(any(), any()) } returns flowOf(albums500)
        every { repo.getArtists(any()) } returns flowOf(artists250)
        every { repo.getMusicFolders(any()) } returns flowOf(folders200)
        every { repo.getPaginatedSongs(any(), any()) } answers {
            val sort = firstArg<SortOption>()
            val filter = secondArg<StorageFilter>()
            Pager(MediaStoreSongRepository.LIBRARY_SONGS_PAGING_CONFIG) {
                dao.getSongsPaginated(emptyList(), false, sort.storageKey, filter.value)
            }.flow.map { pd -> pd.map { it.toSong() } }
        }
        every { repo.getPaginatedAlbums(any(), any(), any()) } answers {
            val sort = firstArg<SortOption>()
            val filter = secondArg<StorageFilter>()
            val minTracks = thirdArg<Int>()
            Pager(PagingConfig(pageSize = 50, enablePlaceholders = true, maxSize = 250)) {
                dao.getAlbumsPaginated(emptyList(), false, filter.value, sort.storageKey, minTracks)
            }.flow.map { pd -> pd.map { it.toAlbum() } }
        }
        every { repo.getPaginatedArtists(any(), any()) } answers {
            val sort = firstArg<SortOption>()
            val filter = secondArg<StorageFilter>()
            Pager(PagingConfig(pageSize = 50, enablePlaceholders = true, maxSize = 250)) {
                dao.getArtistsPaginated(emptyList(), false, filter.value, sort.storageKey)
            }.flow.map { pd -> pd.map { it.toArtist() } }
        }
        coEvery { repo.getSongsPage(any(), any(), any(), any()) } coAnswers {
            val limit = arg<Int>(0)
            val offset = arg<Int>(1)
            val sort = arg<SortOption>(2)
            val filter = arg<StorageFilter>(3)
            dao.getSongsPage(emptyList(), false, sort.storageKey, filter.value, limit, offset).map { it.toSong() }
        }
        coEvery { repo.getAlbumsPage(any(), any(), any(), any(), any()) } coAnswers {
            val limit = arg<Int>(0)
            val offset = arg<Int>(1)
            val sort = arg<SortOption>(2)
            val filter = arg<StorageFilter>(3)
            val minTracks = arg<Int>(4)
            dao.getAlbumsPage(emptyList(), false, filter.value, sort.storageKey, minTracks, limit, offset).map { it.toAlbum() }
        }
        coEvery { repo.getArtistsPage(any(), any(), any(), any()) } coAnswers {
            val limit = arg<Int>(0)
            val offset = arg<Int>(1)
            val sort = arg<SortOption>(2)
            val filter = arg<StorageFilter>(3)
            dao.getArtistsPage(emptyList(), false, filter.value, sort.storageKey, limit, offset).map { it.toArtist() }
        }
        return LibraryStateHolder(repo, prefs, emptyGenreImagery(), scope)
    }

    private val noopCallback = object : ListUpdateCallback {
        override fun onInserted(position: Int, count: Int) {}
        override fun onRemoved(position: Int, count: Int) {}
        override fun onMoved(fromPosition: Int, toPosition: Int) {}
        override fun onChanged(position: Int, count: Int, payload: Any?) {}
    }

    private fun <T : Any> measurePagingTab(
        holder: LibraryStateHolder,
        tab: LibraryTabId,
        flow: Flow<PagingData<T>>,
        diffCb: DiffUtil.ItemCallback<T>,
        queries: List<String>,
    ): Map<String, Pair<Double, Int>> = runBlocking {
        val differ = AsyncPagingDataDiffer(
            diffCallback = diffCb,
            updateCallback = noopCallback,
            mainDispatcher = Dispatchers.Default,
            workerDispatcher = Dispatchers.Default,
        )
        var latestStates: androidx.paging.CombinedLoadStates? = null
        val emittedGen = java.util.concurrent.atomic.AtomicInteger(0)
        val latestSubmittedGen = java.util.concurrent.atomic.AtomicInteger(0)
        val committedGen = java.util.concurrent.atomic.AtomicInteger(0)
        differ.addLoadStateListener { latestStates = it }
        differ.addOnPagesUpdatedListener { committedGen.set(latestSubmittedGen.get()) }
        val job = launch(Dispatchers.Default) {
            flow.collectLatest { pd ->
                val g = emittedGen.incrementAndGet()
                latestSubmittedGen.set(g)
                differ.submitData(pd)
            }
        }
        // Wait for initial unfiltered page
        val deadlineInit = System.nanoTime() + 5_000_000_000L
        while (differ.itemCount == 0 && System.nanoTime() < deadlineInit) {
            kotlinx.coroutines.delay(5)
        }

        val out = linkedMapOf<String, Pair<Double, Int>>()
        for (q in queries) {
            val baseGen = committedGen.get()
            val t0 = System.nanoTime()
            holder.tabSearch.set(tab, q)
            val deadline = System.nanoTime() + 5_000_000_000L
            while (System.nanoTime() < deadline) {
                val refreshIdle = latestStates?.refresh is androidx.paging.LoadState.NotLoading
                if (committedGen.get() > baseGen && refreshIdle) {
                    if (q.isEmpty() || latestStates?.append?.endOfPaginationReached == true) break
                }
                kotlinx.coroutines.delay(2)
            }
            val ms = (System.nanoTime() - t0) / 1e6
            out[q] = ms to differ.snapshot().items.size
        }
        job.cancel()
        out
    }

    @Test
    fun benchmark_and_verify_library_search_across_tabs_5000_songs() = runBlocking {
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Default)
        val holder = buildHolder(scope)
        holder.initialize()
        holder.awaitSelectionLoaded()
        holder.startObservingLibraryData()

        val queries = listOf("a", "arc", "arcangel")

        val songDiff = object : DiffUtil.ItemCallback<Song>() {
            override fun areItemsTheSame(a: Song, b: Song) = a.id == b.id
            override fun areContentsTheSame(a: Song, b: Song) = a == b
        }
        val albumDiff = object : DiffUtil.ItemCallback<Album>() {
            override fun areItemsTheSame(a: Album, b: Album) = a.id == b.id
            override fun areContentsTheSame(a: Album, b: Album) = a == b
        }
        val artistDiff = object : DiffUtil.ItemCallback<Artist>() {
            override fun areItemsTheSame(a: Artist, b: Artist) = a.id == b.id
            override fun areContentsTheSame(a: Artist, b: Artist) = a == b
        }

        val songsTimings = measurePagingTab(holder, LibraryTabId.SONGS, holder.songsPagingFlow, songDiff, queries)
        val albumsTimings = measurePagingTab(holder, LibraryTabId.ALBUMS, holder.albumsPagingFlow, albumDiff, queries)
        val artistsTimings = measurePagingTab(holder, LibraryTabId.ARTISTS, holder.artistsPagingFlow, artistDiff, queries)

        val playlistsTimings = linkedMapOf<String, Pair<Double, Int>>()
        val genresTimings = linkedMapOf<String, Pair<Double, Int>>()
        val foldersTimings = linkedMapOf<String, Pair<Double, Int>>()

        for (q in queries) {
            val tP = System.nanoTime()
            val pRes = withContext(Dispatchers.Default) {
                LibraryTabSearch.filter(playlists200, q) { it.name }
            }
            playlistsTimings[q] = ((System.nanoTime() - tP) / 1e6) to pRes.size

            val tG = System.nanoTime()
            val gRes = withContext(Dispatchers.Default) {
                LibraryTabSearch.filter(genres100, q) { it.name }
            }
            genresTimings[q] = ((System.nanoTime() - tG) / 1e6) to gRes.size

            val tF = System.nanoTime()
            val fRes = withContext(Dispatchers.Default) {
                val needle = LibraryTabSearch.foldQuery(q)
                val fFolders = sortMusicFoldersByOption(
                    flattenFolders(folders200).map { it.copy(name = java.io.File(it.path).name) },
                    SortOption.FolderNameAZ,
                ).filter { LibraryTabSearch.matchesFolded(needle, it.name, folderRelativePath(it)) }
                val fSongs = LibraryTabSearch.filterSongs(
                    sortSongsForFolderView(songs5k, SortOption.FolderNameAZ),
                    q,
                )
                fFolders.size + fSongs.size
            }
            foldersTimings[q] = ((System.nanoTime() - tF) / 1e6) to fRes
        }

        println("BENCH_SONGS=$songsTimings")
        println("BENCH_ALBUMS=$albumsTimings")
        println("BENCH_ARTISTS=$artistsTimings")
        println("BENCH_PLAYLISTS=$playlistsTimings")
        println("BENCH_GENRES=$genresTimings")
        println("BENCH_FOLDERS=$foldersTimings")

        assertThat(songsTimings["a"]!!.second).isEqualTo(5_000)
        assertThat(songsTimings["arcangel"]!!.second).isAtLeast(2)
        assertThat(albumsTimings["arcangel"]!!.second).isAtLeast(1)
        assertThat(artistsTimings["arcangel"]!!.second).isAtLeast(1)
        assertThat(playlistsTimings["arcangel"]!!.second).isAtLeast(1)
        assertThat(genresTimings["arcangel"]!!.second).isAtLeast(1)

        // Verify sort order preserved & case/accent blind & empty query restores full list
        val upperRes = measurePagingTab(holder, LibraryTabId.SONGS, holder.songsPagingFlow, songDiff, listOf("ARCÁNGEL", "zzzz_nope", ""))
        assertThat(upperRes["ARCÁNGEL"]!!.second).isEqualTo(2)
        assertThat(upperRes["zzzz_nope"]!!.second).isEqualTo(0)
    }
}
