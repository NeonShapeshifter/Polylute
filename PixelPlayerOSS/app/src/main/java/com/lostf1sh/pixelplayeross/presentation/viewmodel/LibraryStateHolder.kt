package com.lostf1sh.pixelplayeross.presentation.viewmodel

import android.content.ComponentCallbacks2
import android.os.Trace
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import androidx.paging.PagingData
import androidx.compose.ui.graphics.toArgb
import com.lostf1sh.pixelplayeross.data.model.Album
import com.lostf1sh.pixelplayeross.data.model.Artist
import com.lostf1sh.pixelplayeross.data.model.LibraryTabId
import com.lostf1sh.pixelplayeross.data.model.MusicFolder
import com.lostf1sh.pixelplayeross.data.model.Song
import com.lostf1sh.pixelplayeross.data.model.SortOption
import com.lostf1sh.pixelplayeross.data.preferences.UserPreferencesRepository
import com.lostf1sh.pixelplayeross.data.repository.MusicRepository
import com.lostf1sh.pixelplayeross.di.MainAppScope
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

private const val ENABLE_FOLDERS_STORAGE_FILTER = false
private data class GenreSeed(
    val id: String,
    val name: String,
    val songCount: Int,
    val imagePath: String?,
)

/**
 * Manages the data state of the music library: Songs, Albums, Artists, Folders.
 * Handles loading from Repository and applying SortOptions.
 */
@Singleton
class LibraryStateHolder @Inject constructor(
    private val musicRepository: MusicRepository,
    private val userPreferencesRepository: UserPreferencesRepository,
    genreImagery: GenreImagery,
    // MainActivity and ExternalPlayerActivity each have a player ViewModel and share this library.
    @MainAppScope private val scope: CoroutineScope,
) {

    val tabSearch = LibraryTabSearch()

    private val _allSongs = MutableStateFlow<ImmutableList<Song>>(persistentListOf())
    val allSongs = _allSongs.asStateFlow()

    private val _allSongsById = MutableStateFlow<Map<String, Song>>(emptyMap())
    val allSongsById = _allSongsById.asStateFlow()

    private val _albums = MutableStateFlow<ImmutableList<Album>>(persistentListOf())
    val albums = _albums.asStateFlow()

    private val _artists = MutableStateFlow<ImmutableList<Artist>>(persistentListOf())
    val artists = _artists.asStateFlow()

    private val _musicFolders = MutableStateFlow<ImmutableList<MusicFolder>>(persistentListOf())
    val musicFolders = _musicFolders.asStateFlow()

    private val _isLoadingLibrary = MutableStateFlow(false)
    val isLoadingLibrary = _isLoadingLibrary.asStateFlow()

    private val _isLoadingCategories = MutableStateFlow(false)
    val isLoadingCategories = _isLoadingCategories.asStateFlow()

    private val _currentSongSortOption = MutableStateFlow<SortOption>(SortOption.SongDefaultOrder)
    val currentSongSortOption = _currentSongSortOption.asStateFlow()

    private val _currentStorageFilter = MutableStateFlow(com.lostf1sh.pixelplayeross.data.model.StorageFilter.ALL)
    val currentStorageFilter = _currentStorageFilter.asStateFlow()

    private val effectiveStorageFilter: kotlinx.coroutines.flow.Flow<com.lostf1sh.pixelplayeross.data.model.StorageFilter> =
        _currentStorageFilter

    private fun effectiveFoldersStorageFilter(
        selectedFilter: com.lostf1sh.pixelplayeross.data.model.StorageFilter
    ): com.lostf1sh.pixelplayeross.data.model.StorageFilter {
        return if (ENABLE_FOLDERS_STORAGE_FILTER) {
            selectedFilter
        } else {
            com.lostf1sh.pixelplayeross.data.model.StorageFilter.OFFLINE
        }
    }

    /**
     * B80-C / B82-D: When not searching, keep the cold Room Pager directly. When searching, load the sorted list
     * once per sort/filter combination on IO, pre-fold each row's searchable fields once on Default, and on every
     * keystroke filter and rank directly against the pre-folded strings with zero per-row TextFold.fold calls.
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun <P, T : Any> pagedOrFiltered(
        tab: LibraryTabId,
        paramsFlow: kotlinx.coroutines.flow.Flow<P>,
        pagedFlow: (P) -> kotlinx.coroutines.flow.Flow<PagingData<T>>,
        loadAllSorted: suspend (P) -> List<T>,
        fieldsOf: (T) -> Array<String>,
    ): kotlinx.coroutines.flow.Flow<PagingData<T>> {
        val queryFlow = tabSearch.queries.map { it[tab].orEmpty() }.distinctUntilChanged()
        val searchingFlow = queryFlow.map { it.isNotBlank() }.distinctUntilChanged()
        return searchingFlow.flatMapLatest { searching ->
            if (!searching) {
                paramsFlow.flatMapLatest { params -> pagedFlow(params) }.flowOn(Dispatchers.IO)
            } else {
                paramsFlow.flatMapLatest { params ->
                    flow {
                        val sorted = withContext(Dispatchers.IO) { loadAllSorted(params) }
                        emit(withContext(Dispatchers.Default) { PreFoldedLibraryRows(sorted, fieldsOf) })
                    }.flatMapLatest { prefolded ->
                        queryFlow.map { query ->
                            val needle = LibraryTabSearch.foldQuery(query)
                            if (needle.isEmpty()) {
                                LibraryTabSearch.staticPagingData(prefolded.items)
                            } else {
                                withContext(Dispatchers.Default) {
                                    LibraryTabSearch.staticPagingData(prefolded.filterAndRank(needle))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    val songsPagingFlow: kotlinx.coroutines.flow.Flow<PagingData<Song>> = pagedOrFiltered(
        tab = LibraryTabId.SONGS,
        paramsFlow = kotlinx.coroutines.flow.combine(_currentSongSortOption, effectiveStorageFilter) { sort, filter ->
            sort to filter
        },
        pagedFlow = { (sortOption, filter) -> musicRepository.getPaginatedSongs(sortOption, filter) },
        loadAllSorted = { (sortOption, filter) ->
            musicRepository.getSongsPage(
                limit = Int.MAX_VALUE,
                offset = 0,
                sortOption = sortOption,
                storageFilter = filter,
            ).ifEmpty { _allSongs.value }
        },
        fieldsOf = LibraryTabSearch::songFields,
    )

    private val _currentAlbumSortOption = MutableStateFlow<SortOption>(SortOption.AlbumTitleAZ)
    val currentAlbumSortOption = _currentAlbumSortOption.asStateFlow()

    private val _currentArtistSortOption = MutableStateFlow<SortOption>(SortOption.ArtistNameAZ)
    val currentArtistSortOption = _currentArtistSortOption.asStateFlow()

    private val _currentFolderSortOption = MutableStateFlow<SortOption>(SortOption.FolderNameAZ)
    val currentFolderSortOption = _currentFolderSortOption.asStateFlow()

    private val _currentFavoriteSortOption = MutableStateFlow<SortOption>(SortOption.LikedSongDateLiked)
    val currentFavoriteSortOption = _currentFavoriteSortOption.asStateFlow()

    val albumsPagingFlow: kotlinx.coroutines.flow.Flow<PagingData<Album>> = pagedOrFiltered(
        tab = LibraryTabId.ALBUMS,
        paramsFlow = kotlinx.coroutines.flow.combine(
            _currentAlbumSortOption,
            effectiveStorageFilter,
            userPreferencesRepository.minTracksPerAlbumFlow,
        ) { sort, filter, minTracks ->
            Triple(sort, filter, minTracks)
        },
        pagedFlow = { (sortOption, filter, minTracks) -> musicRepository.getPaginatedAlbums(sortOption, filter, minTracks) },
        loadAllSorted = { (sortOption, filter, minTracks) ->
            musicRepository.getAlbumsPage(
                limit = Int.MAX_VALUE,
                offset = 0,
                sortOption = sortOption,
                storageFilter = filter,
                minTracks = minTracks,
            ).ifEmpty { _albums.value }
        },
        fieldsOf = { row -> arrayOf(row.title, row.artist) },
    )

    val artistsPagingFlow: kotlinx.coroutines.flow.Flow<PagingData<Artist>> = pagedOrFiltered(
        tab = LibraryTabId.ARTISTS,
        paramsFlow = kotlinx.coroutines.flow.combine(_currentArtistSortOption, effectiveStorageFilter) { sort, filter ->
            sort to filter
        },
        pagedFlow = { (sortOption, filter) -> musicRepository.getPaginatedArtists(sortOption, filter) },
        loadAllSorted = { (sortOption, filter) ->
            musicRepository.getArtistsPage(
                limit = Int.MAX_VALUE,
                offset = 0,
                sortOption = sortOption,
                storageFilter = filter,
            ).ifEmpty { _artists.value }
        },
        fieldsOf = { row -> arrayOf(row.name) },
    )

    val favoritesPagingFlow: kotlinx.coroutines.flow.Flow<PagingData<Song>> = pagedOrFiltered(
        tab = LibraryTabId.LIKED,
        paramsFlow = kotlinx.coroutines.flow.combine(_currentFavoriteSortOption, effectiveStorageFilter) { sort, filter ->
            sort to filter
        },
        pagedFlow = { (sortOption, storageFilter) -> musicRepository.getPaginatedFavoriteSongs(sortOption, storageFilter) },
        loadAllSorted = { (sortOption, storageFilter) ->
            musicRepository.getFavoriteSongsPage(
                limit = Int.MAX_VALUE,
                offset = 0,
                sortOption = sortOption,
                storageFilter = storageFilter,
            )
        },
        fieldsOf = LibraryTabSearch::songFields,
    )

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val favoriteSongCountFlow: kotlinx.coroutines.flow.Flow<Int> = effectiveStorageFilter
        .flatMapLatest { filter -> musicRepository.getFavoriteSongCountFlow(filter) }
        .flowOn(Dispatchers.IO)

    val genres: kotlinx.coroutines.flow.Flow<ImmutableList<com.lostf1sh.pixelplayeross.data.model.Genre>> =
        musicRepository.getGenres()
        .map { genres ->
            genres.map { genre ->
                GenreSeed(
                    id = genre.id,
                    name = genre.name,
                    songCount = genre.songCount,
                    imagePath = genre.imagePath,
                )
            }
        }
        .distinctUntilChanged()
        .map { seeds ->
            seeds.map { seed ->
                val lightThemeColor = com.lostf1sh.pixelplayeross.ui.theme.GenreThemeUtils.getGenreThemeColor(seed.id, isDark = false)
                val darkThemeColor = com.lostf1sh.pixelplayeross.ui.theme.GenreThemeUtils.getGenreThemeColor(seed.id, isDark = true)

                com.lostf1sh.pixelplayeross.data.model.Genre(
                    id = seed.id,
                    name = seed.name,
                    songCount = seed.songCount,
                    imagePath = seed.imagePath,
                    lightColorHex = lightThemeColor.container.toHexString(),
                    onLightColorHex = lightThemeColor.onContainer.toHexString(),
                    darkColorHex = darkThemeColor.container.toHexString(),
                    onDarkColorHex = darkThemeColor.onContainer.toHexString()
                )
            }
                .toImmutableList()
        }
        .combine(genreImagery.pictures) { genres, pictures ->
            genres.map { genre ->
                val covers = pictures[com.lostf1sh.pixelplayeross.data.model.GenreNames.key(genre.name)]?.covers
                if (covers == null) genre else genre.copy(albumCoverUris = covers)
            }.toImmutableList()
        }
        .flowOn(Dispatchers.Default)


    /**
     * Completes once the saved sort and storage filter have been read into the state above (B24-Q1). Until then the state holds
     * its defaults, which are not what the Library shows; an action that has to name "the list as the Library shows it" before
     * any screen has (the Quick Settings tile on a cold start) waits for this.
     */
    private val selectionLoaded = CompletableDeferred<Unit>()
    private var selectionLoadJob: Job? = null

    suspend fun awaitSelectionLoaded() {
        selectionLoaded.await()
    }

    fun initialize() {
        if (selectionLoaded.isCompleted || selectionLoadJob?.isActive == true) return
        selectionLoadJob = scope.launch {
            try {
                loadSavedSelection()
            } finally {
                selectionLoaded.complete(Unit)
            }
        }
    }

    private suspend fun loadSavedSelection() {
        val songSortKey = userPreferencesRepository.songsSortOptionFlow.first()
        _currentSongSortOption.value = SortOption.fromStorageKey(songSortKey, SortOption.SONGS, SortOption.SongTitleAZ)

        val albumSortKey = userPreferencesRepository.albumsSortOptionFlow.first()
        _currentAlbumSortOption.value = SortOption.fromStorageKey(albumSortKey, SortOption.ALBUMS, SortOption.AlbumTitleAZ)

        val artistSortKey = userPreferencesRepository.artistsSortOptionFlow.first()
        _currentArtistSortOption.value = SortOption.fromStorageKey(artistSortKey, SortOption.ARTISTS, SortOption.ArtistNameAZ)

        val folderSortKey = userPreferencesRepository.foldersSortOptionFlow.first()
        _currentFolderSortOption.value = SortOption.fromStorageKey(folderSortKey, SortOption.FOLDERS, SortOption.FolderNameAZ)

        val likedSortKey = userPreferencesRepository.likedSongsSortOptionFlow.first()
        _currentFavoriteSortOption.value = SortOption.fromStorageKey(likedSortKey, SortOption.LIKED, SortOption.LikedSongDateLiked)

        _currentStorageFilter.value = userPreferencesRepository.lastStorageFilterFlow.first()
    }

    private var songsJob: Job? = null
    private var albumsJob: Job? = null
    private var artistsJob: Job? = null
    private var foldersJob: Job? = null
    @Volatile
    private var needsReloadAfterTrim: Boolean = false

    fun startObservingLibraryData() {
        if (
            songsJob?.isActive == true &&
            albumsJob?.isActive == true &&
            artistsJob?.isActive == true &&
            foldersJob?.isActive == true
        ) {
            return
        }

        Timber.tag("LibraryStateHolder").d("startObservingLibraryData called.")
        needsReloadAfterTrim = false

        songsJob = scope.launch {
            _isLoadingLibrary.value = true
            musicRepository.getAudioFiles().conflate().collect { songs ->
                val immutableSongs = withContext(Dispatchers.Default) { songs.toImmutableList() }
                val songsMap = withContext(Dispatchers.Default) { songs.associateBy { it.id } }

                _allSongs.value = immutableSongs
                _allSongsById.value = songsMap

                _isLoadingLibrary.value = false
            }
        }

        albumsJob = scope.launch {
            _isLoadingCategories.value = true
            @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
            kotlinx.coroutines.flow.combine(
                effectiveStorageFilter,
                userPreferencesRepository.minTracksPerAlbumFlow
            ) { filter, minTracks ->
                filter to minTracks
            }.flatMapLatest { (filter, minTracks) ->
                musicRepository.getAlbums(filter, minTracks)
            }.conflate().collect { albums ->
                val sortedAlbums = withContext(Dispatchers.Default) {
                    sortAlbumsList(albums, _currentAlbumSortOption.value).toImmutableList()
                }
                _albums.value = sortedAlbums
                _isLoadingCategories.value = false
            }
        }

        artistsJob = scope.launch {
            _isLoadingCategories.value = true
            @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
            effectiveStorageFilter.flatMapLatest { filter ->
                kotlinx.coroutines.flow.combine(musicRepository.getArtists(filter),allSongs) { artists,_ -> artists }
            }.conflate().collect { artists ->
                val sortedArtists = withContext(Dispatchers.Default) {
                    sortArtistsList(artists, _currentArtistSortOption.value).toImmutableList()
                }
                _artists.value = sortedArtists
                _isLoadingCategories.value = false
            }
        }

        foldersJob = scope.launch {
            @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
            effectiveStorageFilter.flatMapLatest { filter ->
                musicRepository.getMusicFolders(effectiveFoldersStorageFilter(filter))
            }.conflate().collect { folders ->
                val sortedFolders = withContext(Dispatchers.Default) {
                    sortFoldersList(folders, _currentFolderSortOption.value).toImmutableList()
                }
                _musicFolders.value = sortedFolders
            }
        }
    }

    fun loadSongsFromRepository() {
        startObservingLibraryData()
    }

    fun loadAlbumsFromRepository() {
        startObservingLibraryData()
    }

    fun loadArtistsFromRepository() {
        startObservingLibraryData()
    }

    fun loadFoldersFromRepository() {
        startObservingLibraryData()
    }

    fun loadSongsIfNeeded() {
        startObservingLibraryData()
    }

    fun loadAlbumsIfNeeded() {
        startObservingLibraryData()
    }

    fun loadArtistsIfNeeded() {
        startObservingLibraryData()
    }

    /**
     * Sorting is applied to the in-memory state before it is persisted.
     *
     * The DataStore write is a suspend call on the same shared DataStore the album paging flow
     * reads. Awaiting it first meant the album `Pager` could be rebuilt against the *previous* sort
     * key, so a single change produced two generations and the last one could win. Applying the
     * key first makes the re-query and the persisted preference move together.
     */
    fun sortSongs(sortOption: SortOption, persist: Boolean = true) {
        val safe = sortOption.takeIf { it in SortOption.SONGS } ?: SortOption.SongDefaultOrder
        scope.launch {
            awaitSelectionLoaded()
            if (persist && _currentSongSortOption.value.storageKey == safe.storageKey) {
                return@launch
            }
            _currentSongSortOption.value = safe
            if (persist) {
                userPreferencesRepository.setSongsSortOption(safe.storageKey)
            }
        }
    }

    fun sortAlbums(sortOption: SortOption, persist: Boolean = true) {
        val safe = sortOption.takeIf { it in SortOption.ALBUMS } ?: SortOption.AlbumTitleAZ
        scope.launch {
            awaitSelectionLoaded()
            if (persist && _currentAlbumSortOption.value.storageKey == safe.storageKey) {
                return@launch
            }
            _currentAlbumSortOption.value = safe
            if (persist) {
                userPreferencesRepository.setAlbumsSortOption(safe.storageKey)
            }

            val sorted = withContext(Dispatchers.Default) {
                sortAlbumsList(_albums.value, safe).toImmutableList()
            }
            if (_currentAlbumSortOption.value == safe) _albums.value = sorted
        }
    }

    fun sortArtists(sortOption: SortOption, persist: Boolean = true) {
        val safe = sortOption.takeIf { it in SortOption.ARTISTS } ?: SortOption.ArtistNameAZ
        scope.launch {
            awaitSelectionLoaded()
            if (persist && _currentArtistSortOption.value.storageKey == safe.storageKey) {
                return@launch
            }
            _currentArtistSortOption.value = safe
            if (persist) {
                userPreferencesRepository.setArtistsSortOption(safe.storageKey)
            }

            val sorted = withContext(Dispatchers.Default) {
                sortArtistsList(_artists.value, safe).toImmutableList()
            }
            if (_currentArtistSortOption.value == safe) _artists.value = sorted
        }
    }

    fun sortFolders(sortOption: SortOption, persist: Boolean = true) {
        val safe = sortOption.takeIf { it in SortOption.FOLDERS } ?: SortOption.FolderNameAZ
        scope.launch {
            awaitSelectionLoaded()
            if (persist && _currentFolderSortOption.value.storageKey == safe.storageKey) {
                return@launch
            }
            _currentFolderSortOption.value = safe
            if (persist) {
                userPreferencesRepository.setFoldersSortOption(safe.storageKey)
            }

            val sorted = withContext(Dispatchers.Default) {
                sortFoldersList(_musicFolders.value, safe).toImmutableList()
            }
            if (_currentFolderSortOption.value == safe) _musicFolders.value = sorted
        }
    }

    private fun sortAlbumsList(albums: Iterable<Album>, sortOption: SortOption): List<Album> {
        return when (sortOption) {
            SortOption.AlbumTitleAZ -> albums.sortedWith(
                compareBy<Album> { it.title.lowercase() }
                    .thenBy { it.artist.lowercase() }
                    .thenBy { it.id }
            )
            SortOption.AlbumTitleZA -> albums.sortedWith(
                compareByDescending<Album> { it.title.lowercase() }
                    .thenBy { it.artist.lowercase() }
                    .thenBy { it.id }
            )
            SortOption.AlbumArtist -> albums.sortedWith(
                compareBy<Album> { it.artist.lowercase() }
                    .thenBy { it.title.lowercase() }
                    .thenBy { it.id }
            )
            SortOption.AlbumArtistDesc -> albums.sortedWith(
                compareByDescending<Album> { it.artist.lowercase() }
                    .thenBy { it.title.lowercase() }
                    .thenBy { it.id }
            )
            SortOption.AlbumReleaseYear -> albums.sortedWith(
                compareByDescending<Album> { it.year }
                    .thenBy { it.title.lowercase() }
                    .thenBy { it.id }
            )
            SortOption.AlbumReleaseYearAsc -> albums.sortedWith(
                compareBy<Album> { it.year }
                    .thenBy { it.title.lowercase() }
                    .thenBy { it.id }
            )
            SortOption.AlbumDateAdded -> albums.sortedWith(
                compareByDescending<Album> { it.dateAdded }
                    .thenBy { it.title.lowercase() }
                    .thenBy { it.id }
            )
            SortOption.AlbumSizeAsc -> albums.sortedWith(
                compareBy<Album> { it.songCount }
                    .thenBy { it.title.lowercase() }
                    .thenBy { it.id }
            )
            SortOption.AlbumSizeDesc -> albums.sortedWith(
                compareByDescending<Album> { it.songCount }
                    .thenBy { it.title.lowercase() }
                    .thenBy { it.id }
            )
            else -> albums.toList()
        }
    }

    private fun sortArtistsList(artists: Iterable<Artist>, sortOption: SortOption): List<Artist> {
        return when (sortOption) {
            SortOption.ArtistDateAdded -> {
                val newest = newestAddedByArtist(_allSongs.value)
                artists.sortedWith(compareByDescending<Artist> { newest[it.id] ?: 0L }.thenBy { it.name.lowercase() }.thenBy { it.id })
            }
            SortOption.ArtistNameAZ -> artists.sortedWith(
                compareBy<Artist> { it.name.lowercase() }
                    .thenBy { it.id }
            )
            SortOption.ArtistNameZA -> artists.sortedWith(
                compareByDescending<Artist> { it.name.lowercase() }
                    .thenBy { it.id }
            )
            SortOption.ArtistNumSongsDesc -> artists.sortedWith(
                compareByDescending<Artist> { it.songCount }
                    .thenBy { it.name.lowercase() }
                    .thenBy { it.id }
            )
            SortOption.ArtistNumSongsAsc -> artists.sortedWith(
                compareBy<Artist> { it.songCount }
                    .thenBy { it.name.lowercase() }
                    .thenBy { it.id }
            )
            else -> artists.toList()
        }
    }

    private fun sortFoldersList(folders: Iterable<MusicFolder>, sortOption: SortOption): List<MusicFolder> {
        return when (sortOption) {
            SortOption.FolderNameAZ -> folders.sortedWith(
                compareBy<MusicFolder> { it.name.lowercase() }
                    .thenBy { it.path }
            )
            SortOption.FolderNameZA -> folders.sortedWith(
                compareByDescending<MusicFolder> { it.name.lowercase() }
                    .thenBy { it.path }
            )
            SortOption.FolderSongCountAsc -> folders.sortedWith(
                compareBy<MusicFolder> { it.totalSongCount }
                    .thenBy { it.name.lowercase() }
                    .thenBy { it.path }
            )
            SortOption.FolderSongCountDesc -> folders.sortedWith(
                compareByDescending<MusicFolder> { it.totalSongCount }
                    .thenBy { it.name.lowercase() }
                    .thenBy { it.path }
            )
            SortOption.FolderSubdirCountAsc -> folders.sortedWith(
                compareBy<MusicFolder> { it.totalSubFolderCount }
                    .thenBy { it.name.lowercase() }
                    .thenBy { it.path }
            )
            SortOption.FolderSubdirCountDesc -> folders.sortedWith(
                compareByDescending<MusicFolder> { it.totalSubFolderCount }
                    .thenBy { it.name.lowercase() }
                    .thenBy { it.path }
            )
            else -> folders.toList()
        }
    }

    fun sortFavoriteSongs(sortOption: SortOption, persist: Boolean = true) {
        val safe = sortOption.takeIf { it in SortOption.LIKED } ?: SortOption.LikedSongDateLiked
        scope.launch {
            awaitSelectionLoaded()
            if (persist && _currentFavoriteSortOption.value.storageKey == safe.storageKey) {
                return@launch
            }
            _currentFavoriteSortOption.value = safe
            if (persist) {
                userPreferencesRepository.setLikedSongsSortOption(safe.storageKey)
            }
        }
    }

    /**
     * Updates a single song in the in-memory list.
     * Used effectively after metadata edits to reflect changes immediately.
     */
    fun updateSong(updatedSong: Song) {
        _allSongs.update { currentList ->
            currentList.map { if (it.id == updatedSong.id) updatedSong else it }.toImmutableList()
        }
    }

    fun removeSong(songId: String) {
        _allSongs.update { currentList ->
            currentList.filter { it.id != songId }.toImmutableList()
        }
    }

    fun setStorageFilter(filter: com.lostf1sh.pixelplayeross.data.model.StorageFilter) {
        _currentStorageFilter.value = filter
        scope.launch {
            userPreferencesRepository.saveLastStorageFilter(filter)
        }
    }

    @Suppress("DEPRECATION")
    fun trimMemory(level: Int) {
        val shouldReleaseLibraryState =
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
                level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE
        if (!shouldReleaseLibraryState) return

        val hasLoadedData =
            _allSongs.value.isNotEmpty() ||
                _albums.value.isNotEmpty() ||
                _artists.value.isNotEmpty() ||
                _musicFolders.value.isNotEmpty()
        val hasActiveCollectors =
            songsJob?.isActive == true ||
                albumsJob?.isActive == true ||
                artistsJob?.isActive == true ||
                foldersJob?.isActive == true
        if (!hasLoadedData && !hasActiveCollectors) return

        songsJob?.cancel()
        albumsJob?.cancel()
        artistsJob?.cancel()
        foldersJob?.cancel()
        songsJob = null
        albumsJob = null
        artistsJob = null
        foldersJob = null

        _allSongs.value = persistentListOf()
        _allSongsById.value = emptyMap()
        _albums.value = persistentListOf()
        _artists.value = persistentListOf()
        _musicFolders.value = persistentListOf()
        _isLoadingLibrary.value = false
        _isLoadingCategories.value = false
        needsReloadAfterTrim = true
    }

    fun restoreAfterTrimIfNeeded() {
        if (!needsReloadAfterTrim) return
        startObservingLibraryData()
    }
}

private fun androidx.compose.ui.graphics.Color.toHexString(): String {
    return String.format("#%08X", this.toArgb())
}
