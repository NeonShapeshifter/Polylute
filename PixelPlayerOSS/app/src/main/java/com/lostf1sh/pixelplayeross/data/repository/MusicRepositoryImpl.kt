package com.lostf1sh.pixelplayeross.data.repository

import kotlinx.coroutines.flow.onStart



import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore

import com.lostf1sh.pixelplayeross.data.metadata.LibraryRepairPolicy
import com.lostf1sh.pixelplayeross.data.model.Song
import com.lostf1sh.pixelplayeross.data.repository.ArtistImageRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton
import androidx.core.net.toUri
import com.lostf1sh.pixelplayeross.data.database.FavoritesDao
import com.lostf1sh.pixelplayeross.data.database.MusicDao
import com.lostf1sh.pixelplayeross.data.database.PixelPlayerDatabase
import com.lostf1sh.pixelplayeross.data.database.SearchHistoryDao
import com.lostf1sh.pixelplayeross.data.database.SearchHistoryEntity
import com.lostf1sh.pixelplayeross.data.database.SongSearchRow
import com.lostf1sh.pixelplayeross.data.database.toAlbum
import com.lostf1sh.pixelplayeross.data.database.toArtist
import com.lostf1sh.pixelplayeross.data.database.toSearchHistoryItem
import com.lostf1sh.pixelplayeross.data.database.toSong
import com.lostf1sh.pixelplayeross.presentation.utils.SearchRelevance
import com.lostf1sh.pixelplayeross.utils.TextFold
import com.lostf1sh.pixelplayeross.data.model.Album
import com.lostf1sh.pixelplayeross.data.model.Artist
import com.lostf1sh.pixelplayeross.data.model.Genre
import com.lostf1sh.pixelplayeross.data.model.GenreGroup
import com.lostf1sh.pixelplayeross.data.model.GenreGrouping
import com.lostf1sh.pixelplayeross.data.model.GenreKeyMigration
import com.lostf1sh.pixelplayeross.data.model.GenreNames
import com.lostf1sh.pixelplayeross.data.model.Lyrics
import com.lostf1sh.pixelplayeross.data.model.LyricsSourcePreference
import com.lostf1sh.pixelplayeross.data.model.MusicFolder
import com.lostf1sh.pixelplayeross.data.model.Playlist
import com.lostf1sh.pixelplayeross.data.model.SearchFilterType
import com.lostf1sh.pixelplayeross.data.model.SearchHistoryItem
import com.lostf1sh.pixelplayeross.data.model.SearchResultItem
import com.lostf1sh.pixelplayeross.data.model.SortOption
import com.lostf1sh.pixelplayeross.data.model.FolderSource
import com.lostf1sh.pixelplayeross.data.model.StorageFilter
import com.lostf1sh.pixelplayeross.data.preferences.PlaylistPreferencesRepository
import com.lostf1sh.pixelplayeross.data.preferences.UserPreferencesRepository
import com.lostf1sh.pixelplayeross.ui.theme.GenreThemeUtils
import com.lostf1sh.pixelplayeross.utils.AlbumArtUtils
import com.lostf1sh.pixelplayeross.utils.DirectoryFilterUtils
import com.lostf1sh.pixelplayeross.utils.LogUtils
import com.lostf1sh.pixelplayeross.utils.StorageType
import com.lostf1sh.pixelplayeross.utils.StorageUtils
import com.lostf1sh.pixelplayeross.utils.boundedMemoryMap
import com.lostf1sh.pixelplayeross.utils.toHexString
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.map
import androidx.paging.filter
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CoroutineScope
import timber.log.Timber

@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class MusicRepositoryImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val userPreferencesRepository: UserPreferencesRepository,
    private val playlistPreferencesRepository: PlaylistPreferencesRepository,
    private val searchHistoryDao: SearchHistoryDao,
    private val musicDao: MusicDao,
    private val lyricsRepository: LyricsRepository,
    private val songRepository: SongRepository,
    private val favoritesDao: FavoritesDao,
    private val artistImageRepository: ArtistImageRepository,
    private val folderTreeBuilder: FolderTreeBuilder,
    /**
     * Told when something the listening statistics and the automatic collections are derived from has changed.
     *
     * A signal rather than the readers themselves, so the dependency runs one way: they depend on the library,
     * and the library does not know they exist.
     */
    private val libraryChangeSignal: com.lostf1sh.pixelplayeross.data.stats.LibraryChangeSignal,
    private val database: PixelPlayerDatabase? = null,
) : MusicRepository {

    companion object {
        /** Maximum number of search results to load at once to avoid memory issues with large libraries. */
        private const val SEARCH_RESULTS_LIMIT = 100
        private const val MAX_COMPOSER_RESULTS = 20
        private const val UNKNOWN_GENRE_NAME = "Unknown"
        private const val UNKNOWN_GENRE_ID = "unknown"
    }

    private val directoryScanMutex = Mutex()
    private val repositoryScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val defaultLibraryPagingConfig = PagingConfig(
        pageSize = 50,
        enablePlaceholders = true,
        maxSize = 250
    )
    @Volatile private var currentSongArtistPrefetchJob: Job? = null
    @Volatile private var currentSongArtistPrefetchSongId: Long? = null

    private fun normalizePath(path: String): String =
        runCatching { File(path).canonicalPath }.getOrElse { File(path).absolutePath }

    /**
     * PHASE 14.0Z3 — the app's authoritative "no artwork" answer, used ONLY on the mix path
     * (`getSongsByIds`), which is what feeds `DailyMixStateHolder.hydrate` and therefore
     * Home's mix covers. Deliberately not applied to the paged/list queries, so the Library
     * is untouched. Read-only over an existing marker: it cannot create a false negative.
     */
    private fun isArtworkAbsentMarked(songId: Long): Boolean =
        runCatching { AlbumArtUtils.isArtworkAbsent(context, songId) }.getOrDefault(false)

    /** Cached directory filter — recomputed when allowed/blocked dirs preferences change or when the set of song folders changes. */
    data class CachedDirFilter(val allowedParentDirs: List<String> = emptyList(), val applyFilter: Boolean = false)

    private data class OrderedSongIdsRequest(
        val sort: SortOption,
        val storage: StorageFilter,
        val directories: CachedDirFilter,
        val libraryVersion: Long,
        val databaseVersion: Long?,
        val liked: Boolean,
    )

    private val orderedSongIdsCache = boundedMemoryMap<OrderedSongIdsRequest, List<Long>>(4)
    private val orderedSongIdsDatabaseVersion = MutableStateFlow<Long?>(null)

    init {
        database?.let { db ->
            repositoryScope.launch {
                db.invalidationTracker.createFlow("songs", "favorites").collect {
                    orderedSongIdsDatabaseVersion.update { (it ?: -1L) + 1L }
                }
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private val cachedDirFilter: StateFlow<CachedDirFilter> = combine(
        userPreferencesRepository.allowedDirectoriesFlow,
        userPreferencesRepository.blockedDirectoriesFlow
    ) { allowed, blocked -> allowed to blocked }
        .flatMapLatest { (allowed, blocked) ->
            if (blocked.isEmpty()) {
                // No blocked dirs => no directory filter is applied. Avoid observing the
                // songs table at all in this (common) case.
                flowOf(CachedDirFilter(emptyList(), false))
            } else {
                // Recompute whenever the set of song folders changes (e.g. after a sync),
                // so the filter never freezes at a stale/empty snapshot. Previously this
                // was computed once, eagerly at construction — before the first sync — which
                // on some devices left allowedParentDirs empty while applyFilter stayed true,
                // making queue-building queries (getSongIdsSorted) return nothing and collapse
                // the playback queue to just the tapped song.
                musicDao.getDistinctParentDirectoriesFlow()
                    .distinctUntilChanged()
                    .map { parentDirs ->
                        val (dirs, apply) = DirectoryFilterUtils.computeAllowedParentDirs(
                            allowedDirs = allowed,
                            blockedDirs = blocked,
                            getAllParentDirs = { parentDirs },
                            normalizePath = ::normalizePath
                        )
                        CachedDirFilter(dirs, apply)
                    }
            }
        }
        .stateIn(repositoryScope, SharingStarted.Eagerly, CachedDirFilter())

    private fun List<Artist>.missingImageCandidates(): List<Pair<Long, String>> =
        asSequence()
            .filter { it.effectiveImageUrl.isNullOrBlank() && it.name.isNotBlank() }
            .map { it.id to it.name }
            .distinctBy { (_, name) -> name.trim().lowercase() }
            .toList()

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun getAudioFiles(): Flow<List<Song>> {
        return combine(
            userPreferencesRepository.allowedDirectoriesFlow,
            userPreferencesRepository.blockedDirectoriesFlow
        ) { allowedDirs, blockedDirs ->
            allowedDirs to blockedDirs
        }.flatMapLatest { (allowedDirs, blockedDirs) ->
            observeAllowedDirs(allowedDirs, blockedDirs).map { (allowedParentDirs, applyDirectoryFilter) ->
                musicDao.getAllSongs(
                    allowedParentDirs = allowedParentDirs,
                    applyDirectoryFilter = applyDirectoryFilter
                ).catch { error ->
                    if (error is kotlinx.coroutines.CancellationException || !isCursorReadFailure(error)) throw error
                    emit(readAllSongRows(allowedParentDirs, applyDirectoryFilter))
                }
            }.flatMapLatest { it }
        }.map { entities ->
            entities.map { it.toSong() }
        }.distinctUntilChanged().conflate().flowOn(Dispatchers.IO)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun getPaginatedSongs(sortOption: SortOption, storageFilter: com.lostf1sh.pixelplayeross.data.model.StorageFilter): Flow<PagingData<Song>> {
        return songRepository.getPaginatedSongs(sortOption, storageFilter)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun getPaginatedAlbums(
        sortOption: SortOption,
        storageFilter: StorageFilter,
        minTracks: Int
    ): Flow<PagingData<Album>> {
        return combine(
            userPreferencesRepository.allowedDirectoriesFlow,
            userPreferencesRepository.blockedDirectoriesFlow
        ) { allowedDirs, blockedDirs ->
            allowedDirs to blockedDirs
        }.flatMapLatest { (allowedDirs, blockedDirs) ->
            observeAllowedDirs(allowedDirs, blockedDirs).map { (allowedParentDirs, applyDirectoryFilter) ->
                Pager(
                    config = defaultLibraryPagingConfig,
                    pagingSourceFactory = {
                        musicDao.getAlbumsPaginated(
                            allowedParentDirs = allowedParentDirs,
                            applyDirectoryFilter = applyDirectoryFilter,
                            filterMode = storageFilter.toFilterMode(),
                            sortOrder = sortOption.storageKey,
                            minTracks = minTracks
                        )
                    }
                ).flow
            }.flatMapLatest { it }
        }.map { pagingData ->
            pagingData.map { entity -> entity.toAlbum() }
        }.flowOn(Dispatchers.IO)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun getPaginatedArtists(
        sortOption: SortOption,
        storageFilter: StorageFilter
    ): Flow<PagingData<Artist>> {
        return combine(
            userPreferencesRepository.allowedDirectoriesFlow,
            userPreferencesRepository.blockedDirectoriesFlow,
            userPreferencesRepository.groupByAlbumArtistFlow
        ) { allowedDirs, blockedDirs, groupByAlbumArtist ->
            Triple(allowedDirs, blockedDirs, groupByAlbumArtist)
        }.flatMapLatest { (allowedDirs, blockedDirs, groupByAlbumArtist) ->
            observeAllowedDirs(allowedDirs, blockedDirs).map { (allowedParentDirs, applyDirectoryFilter) ->
                Pager(
                    config = defaultLibraryPagingConfig,
                    pagingSourceFactory = {
                        if (groupByAlbumArtist) {
                            musicDao.getArtistsPaginatedByAlbumArtist(
                                allowedParentDirs = allowedParentDirs,
                                applyDirectoryFilter = applyDirectoryFilter,
                                filterMode = storageFilter.toFilterMode(),
                                sortOrder = sortOption.storageKey
                            )
                        } else {
                            musicDao.getArtistsPaginated(
                                allowedParentDirs = allowedParentDirs,
                                applyDirectoryFilter = applyDirectoryFilter,
                                filterMode = storageFilter.toFilterMode(),
                                sortOrder = sortOption.storageKey
                            )
                        }
                    }
                ).flow
            }.flatMapLatest { it }
        }.map { pagingData ->
            pagingData.map { entity -> entity.toArtist() }
        }.flowOn(Dispatchers.IO)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun getPaginatedFavoriteSongs(sortOption: SortOption, storageFilter: StorageFilter): Flow<PagingData<Song>> {
        return songRepository.getPaginatedFavoriteSongs(sortOption, storageFilter)
    }

    override suspend fun getFavoriteSongsOnce(storageFilter: StorageFilter): List<Song> {
        return songRepository.getFavoriteSongsOnce(storageFilter)
    }

    override suspend fun getFavoriteSongsPage(
        limit: Int,
        offset: Int,
        sortOption: SortOption,
        storageFilter: StorageFilter
    ): List<Song> = withContext(Dispatchers.IO) {
        val filter = cachedDirFilter.value
        musicDao.getFavoriteSongsPage(
            allowedParentDirs = filter.allowedParentDirs,
            applyDirectoryFilter = filter.applyFilter,
            sortOrder = sortOption.storageKey,
            filterMode = storageFilter.toFilterMode(),
            limit = limit,
            offset = offset
        ).map { it.toSong() }
    }

    override fun getFavoriteSongCountFlow(storageFilter: StorageFilter): Flow<Int> {
        return songRepository.getFavoriteSongCountFlow(storageFilter)
    }

    override fun getSongCountFlow(): Flow<Int> {
        return musicDao.getSongCount().distinctUntilChanged()
    }

    override suspend fun getSongsPage(
        limit: Int,
        offset: Int,
        sortOption: SortOption,
        storageFilter: StorageFilter
    ): List<Song> = withContext(Dispatchers.IO) {
        val filter = cachedDirFilter.value
        musicDao.getSongsPage(
            allowedParentDirs = filter.allowedParentDirs,
            applyDirectoryFilter = filter.applyFilter,
            sortOrder = sortOption.storageKey,
            filterMode = storageFilter.toFilterMode(),
            limit = limit,
            offset = offset
        ).map { it.toSong() }
    }

    override suspend fun getAlbumsPage(
        limit: Int,
        offset: Int,
        sortOption: SortOption,
        storageFilter: StorageFilter,
        minTracks: Int
    ): List<Album> = withContext(Dispatchers.IO) {
        val filter = cachedDirFilter.value
        musicDao.getAlbumsPage(
            allowedParentDirs = filter.allowedParentDirs,
            applyDirectoryFilter = filter.applyFilter,
            sortOrder = sortOption.storageKey,
            filterMode = storageFilter.toFilterMode(),
            minTracks = minTracks,
            limit = limit,
            offset = offset
        ).map { it.toAlbum() }
    }

    override suspend fun getArtistsPage(
        limit: Int,
        offset: Int,
        sortOption: SortOption,
        storageFilter: StorageFilter
    ): List<Artist> = withContext(Dispatchers.IO) {
        val filter = cachedDirFilter.value
        musicDao.getArtistsPage(
            allowedParentDirs = filter.allowedParentDirs,
            applyDirectoryFilter = filter.applyFilter,
            sortOrder = sortOption.storageKey,
            filterMode = storageFilter.toFilterMode(),
            limit = limit,
            offset = offset
        ).map { it.toArtist() }
    }

    override suspend fun getFirstPlayableSong(): Song? = withContext(Dispatchers.IO) {
        val allowedDirs = userPreferencesRepository.allowedDirectoriesFlow.first()
        val blockedDirs = userPreferencesRepository.blockedDirectoriesFlow.first()
        val (allowedParentDirs, applyDirectoryFilter) =
            computeAllowedDirs(allowedDirs, blockedDirs)
        musicDao.getFirstPlayableSong(
            allowedParentDirs = allowedParentDirs,
            applyDirectoryFilter = applyDirectoryFilter
        )?.toSong()
    }

    /**
     * Compute allowed parent directories by subtracting blocked dirs from all known dirs.
     * Returns Pair(allowedDirs, applyFilter) for use with Room DAO filtered queries.
     */
    private fun observeAllowedDirs(
        allowedDirs: Set<String>,
        blockedDirs: Set<String>,
    ): Flow<Pair<List<String>, Boolean>> = DirectoryFilterUtils.observeAllowedParentDirs(
        allowedDirs,
        blockedDirs,
        { musicDao.getDistinctParentDirectoriesFlow() },
        ::normalizePath,
    )

    private suspend fun computeAllowedDirs(
        allowedDirs: Set<String>,
        blockedDirs: Set<String>
    ): Pair<List<String>, Boolean> {
        return DirectoryFilterUtils.computeAllowedParentDirs(
            allowedDirs = allowedDirs,
            blockedDirs = blockedDirs,
            getAllParentDirs = { musicDao.getDistinctParentDirectories() },
            normalizePath = ::normalizePath
        )
    }

    private fun StorageFilter.toFilterMode(): Int = when (this) {
        StorageFilter.ALL -> 0
        StorageFilter.OFFLINE -> 1
        StorageFilter.ONLINE -> 2
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun getAlbumDurationsMs(): Flow<Map<Long, Long>> =
        musicDao.albumDurations().map { rows -> rows.associate { it.albumId to it.totalMs } }

    override fun getAlbums(storageFilter: StorageFilter, minTracks: Int): Flow<List<Album>> {
        return combine(
            userPreferencesRepository.allowedDirectoriesFlow,
            userPreferencesRepository.blockedDirectoriesFlow
        ) { allowedDirs, blockedDirs ->
            allowedDirs to blockedDirs
        }.flatMapLatest { (allowedDirs, blockedDirs) ->
            observeAllowedDirs(allowedDirs, blockedDirs).flatMapLatest { (allowedParentDirs, applyFilter) ->
                musicDao.getAlbums(allowedParentDirs, applyFilter, storageFilter.toFilterMode(), minTracks)
                    .map { entities -> entities.map { it.toAlbum() } }
                    .distinctUntilChanged()
            }
        }.conflate().flowOn(Dispatchers.IO)
    }

    override fun getAlbumById(id: Long): Flow<Album?> {
        return musicDao.getAlbumById(id).map { it?.toAlbum() }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun getArtists(storageFilter: StorageFilter): Flow<List<Artist>> {
        return combine(
            userPreferencesRepository.allowedDirectoriesFlow,
            userPreferencesRepository.blockedDirectoriesFlow
        ) { allowedDirs, blockedDirs ->
            allowedDirs to blockedDirs
        }.flatMapLatest { (allowedDirs, blockedDirs) ->
            observeAllowedDirs(allowedDirs, blockedDirs).flatMapLatest { (allowedParentDirs, applyFilter) ->
                musicDao.getArtistsWithSongCountsFiltered(
                    allowedParentDirs = allowedParentDirs,
                    applyDirectoryFilter = applyFilter,
                    filterMode = storageFilter.toFilterMode()
                )
                    .distinctUntilChanged()
                    .map { entities ->
                        entities.map { it.toArtist() }
                    }
            }
        }.conflate().flowOn(Dispatchers.IO)
    }

    override suspend fun getAutoSourceSongsPage(albumId: Long?, artistId: Long?, limit: Int, offset: Int): List<Song> = withContext(Dispatchers.IO) {
        val filter = cachedDirFilter.value
        val albumArtist = userPreferencesRepository.groupByAlbumArtistFlow.first()
        musicDao.getAutoSourceSongsPage(albumId, artistId, albumArtist, filter.allowedParentDirs, filter.applyFilter, limit, offset).map { it.toSong() }
    }

    override fun getSongsForAlbum(albumId: Long): Flow<List<Song>> {
        return musicDao.getSongsByAlbumId(albumId).map { entities ->
            // Disc, then track (FIX-3): the track alone interleaves the discs of a multi-disc album.
            entities.map { it.toSong() }.sortedWith(
                LibraryRepairPolicy.albumOrder<Song>({ it.discNumber }, { it.trackNumber }, { it.title })
            )
        }.flowOn(Dispatchers.IO)
    }

    override fun observeArtistsForHome(artistIds: List<Long>): Flow<List<Artist>> =
        musicDao.observeArtistsForHome(artistIds).map { rows -> rows.map { it.toArtist() } }.flowOn(Dispatchers.IO)

    override fun getArtistById(artistId: Long): Flow<Artist?> {
        return musicDao.getArtistById(artistId).map { it?.toArtist() }
    }

    override suspend fun getArtistIdByName(name: String): Long? = withContext(Dispatchers.IO) {
        musicDao.getArtistIdByName(name)
    }

    override fun getArtistsForSong(songId: Long): Flow<List<Artist>> {
        return musicDao.getArtistsForSong(songId)
            .map { entities -> entities.map { it.toArtist() } }
            .distinctUntilChanged()
            .onEach { artists ->
                val missingImages = artists.missingImageCandidates()
                if (missingImages.isNotEmpty()) {
                    val isNewSong = currentSongArtistPrefetchSongId != songId
                    if (isNewSong) {
                        currentSongArtistPrefetchJob?.cancel()
                        currentSongArtistPrefetchSongId = songId
                    } else if (currentSongArtistPrefetchJob?.isActive == true) {
                        return@onEach
                    }

                    currentSongArtistPrefetchJob = repositoryScope.launch {
                        artistImageRepository.prefetchArtistImages(missingImages)
                    }
                }
            }
            .flowOn(Dispatchers.IO)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun getSongsForArtist(artistId: Long): Flow<List<Song>> {
        return userPreferencesRepository.groupByAlbumArtistFlow.flatMapLatest { groupByAlbumArtist ->
            if (groupByAlbumArtist) {
                musicDao.getSongsForArtistByAlbumArtist(artistId)
            } else {
                musicDao.getSongsForArtist(artistId)
            }
        }.map { entities ->
            entities.map { it.toSong() }
        }.flowOn(Dispatchers.IO)
    }

    override suspend fun getAllUniqueAudioDirectories(): Set<String> = withContext(Dispatchers.IO) {
        LogUtils.d(this, "getAllUniqueAudioDirectories")
        directoryScanMutex.withLock {
            val directories = mutableSetOf<String>()
            val projection = arrayOf(MediaStore.Audio.Media.DATA)
            val selection = "(${MediaStore.Audio.Media.IS_MUSIC} != 0 OR ${MediaStore.Audio.Media.DATA} LIKE '%.m4a' OR ${MediaStore.Audio.Media.DATA} LIKE '%.flac')"
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection, selection, null, null
            )?.use { c ->
                val dataColumn = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)
                while (c.moveToNext()) {
                    File(c.getString(dataColumn)).parent?.let { directories.add(it) }
                }
            }
            LogUtils.i(this, "Found ${directories.size} unique audio directories")
            return@withLock directories
        }
    }

    override fun getAllUniqueAlbumArtUris(): Flow<List<Uri>> {
        return musicDao.getAllUniqueAlbumArtUrisFromSongs().map { uriStrings ->
            uriStrings.mapNotNull { it.toUri() }
        }.flowOn(Dispatchers.IO)
    }

    override fun searchSongs(query: String, titleOnly: Boolean): Flow<List<Song>> {
        val needle = TextFold.fold(query)
        if (needle.isEmpty()) return flowOf(emptyList())
        return combine(
            userPreferencesRepository.allowedDirectoriesFlow,
            userPreferencesRepository.blockedDirectoriesFlow
        ) { allowedDirs, blockedDirs ->
            allowedDirs to blockedDirs
        }.flatMapLatest { (allowedDirs, blockedDirs) ->
            val (allowedParentDirs, applyDirectoryFilter) =
                computeAllowedDirs(allowedDirs, blockedDirs)
            musicDao.observeSongSearchRows(allowedParentDirs, applyDirectoryFilter)
                .map { rows ->
                    withContext(Dispatchers.Default) {
                        rankAndSelectSongSearchIds(rows, needle, titleOnly, SEARCH_RESULTS_LIMIT)
                    }
                }
                .distinctUntilChanged()
                .flatMapLatest { matchedIds ->
                    if (matchedIds.isEmpty()) {
                        flowOf(emptyList())
                    } else {
                        val order = HashMap<Long, Int>(matchedIds.size * 2).apply {
                            matchedIds.forEachIndexed { index, id -> put(id, index) }
                        }
                        musicDao.getSongsByIds(matchedIds, allowedParentDirs, applyDirectoryFilter).map { entities ->
                            entities.sortedBy { order[it.id] ?: Int.MAX_VALUE }.map { it.toSong() }
                        }
                    }
                }
        }.flowOn(Dispatchers.IO)
    }


    override fun searchAlbums(query: String, minTracks: Int): Flow<List<Album>> {
        val needle = TextFold.fold(query)
        if (needle.isEmpty()) return flowOf(emptyList())
        return musicDao.observeSearchableAlbums(emptyList(), false, minTracks).map { entities ->
            entities.filter { album ->
                needle in TextFold.fold(album.title) || needle in TextFold.fold(album.artistName)
            }.map { it.toAlbum() }
        }.flowOn(Dispatchers.Default)
    }

    override fun searchArtists(query: String): Flow<List<Artist>> {
        val needle = TextFold.fold(query)
        if (needle.isEmpty()) return flowOf(emptyList())
        return musicDao.observeSearchableArtists(emptyList(), false).map { entities ->
            entities.filter { artist ->
                needle in TextFold.fold(artist.name)
            }.map { it.toArtist() }
        }.flowOn(Dispatchers.Default)
    }

    override suspend fun searchPlaylists(query: String): List<Playlist> {
        val needle = TextFold.fold(query)
        if (needle.isEmpty()) return emptyList()
        return playlistPreferencesRepository.userPlaylistsFlow.first()
            .filter { playlist ->
                needle in TextFold.fold(playlist.name)
            }
    }

    override fun searchComposers(query: String): Flow<List<com.lostf1sh.pixelplayeross.data.media.ComposerResult>> {
        if (TextFold.fold(query).isEmpty()) return flowOf(emptyList())
        return composerRows().combine(userPreferencesRepository.artistDelimitersFlow) { rows, delimiters ->
            com.lostf1sh.pixelplayeross.data.media.ComposerNames.matching(rows, delimiters, query).take(MAX_COMPOSER_RESULTS)
        }.flowOn(Dispatchers.Default)
    }

    override fun getSongsByComposer(name: String): Flow<List<Song>> {
        if (name.isBlank()) return flowOf(emptyList())
        return combine(userPreferencesRepository.allowedDirectoriesFlow, userPreferencesRepository.blockedDirectoriesFlow) { allowed, blocked -> allowed to blocked }
            .flatMapLatest { (allowed, blocked) ->
                observeAllowedDirs(allowed, blocked).flatMapLatest { (parents, apply) ->
                    musicDao.getAllComposerValues(parents, apply)
                        .combine(userPreferencesRepository.artistDelimitersFlow) { rows, delimiters ->
                            com.lostf1sh.pixelplayeross.data.media.ComposerNames.valuesFor(rows, delimiters, name).toList().sorted()
                        }
                        .distinctUntilChanged()
                        .flatMapLatest { values ->
                            if (values.isEmpty()) flowOf(emptyList()) else musicDao.getSongsByComposerValues(values, parents, apply)
                        }
                }
            }
            .map { entities -> entities.map { it.toSong() } }
            .flowOn(Dispatchers.IO)
    }

    /** All composer tag values with song counts, for the allowed folders. */
    private fun composerRows(): Flow<List<com.lostf1sh.pixelplayeross.data.database.ComposerCountRow>> =
        combine(userPreferencesRepository.allowedDirectoriesFlow, userPreferencesRepository.blockedDirectoriesFlow) { allowed, blocked -> allowed to blocked }
            .flatMapLatest { (allowed, blocked) ->
                observeAllowedDirs(allowed, blocked).flatMapLatest { (parents, apply) -> musicDao.getAllComposerValues(parents, apply) }
            }

    override fun searchAll(query: String, filterType: SearchFilterType): Flow<List<SearchResultItem>> {
        val needle = TextFold.fold(query)
        if (needle.isEmpty()) return flowOf(emptyList())
        val playlistsFlow = playlistPreferencesRepository.userPlaylistsFlow.map { playlists ->
            playlists.filter { playlist -> needle in TextFold.fold(playlist.name) }
        }

        return combine(
            userPreferencesRepository.minTracksPerAlbumFlow
        ) { (minTracks) ->
            minTracks
        }.flatMapLatest { minTracks ->
            when (filterType) {
                SearchFilterType.ALL -> {
                    combine(
                        searchSongs(query),
                        searchAlbums(query, minTracks),
                        searchArtists(query),
                        playlistsFlow,
                        searchComposers(query)
                    ) { songs, albums, artists, playlists, composers ->
                        mutableListOf<SearchResultItem>().apply {
                            songs.forEach { add(SearchResultItem.SongItem(it)) }
                            albums.forEach { add(SearchResultItem.AlbumItem(it)) }
                            artists.forEach { add(SearchResultItem.ArtistItem(it)) }
                            playlists.forEach { add(SearchResultItem.PlaylistItem(it)) }
                            composers.forEach { add(SearchResultItem.ComposerItem(it.name, it.songCount)) }
                        }
                    }
                }
                SearchFilterType.SONGS -> searchSongs(query, titleOnly = true).map { songs -> songs.map { SearchResultItem.SongItem(it) } }
                SearchFilterType.ALBUMS -> searchAlbums(query, minTracks).map { albums -> albums.map { SearchResultItem.AlbumItem(it) } }
                SearchFilterType.ARTISTS -> searchArtists(query).map { artists -> artists.map { SearchResultItem.ArtistItem(it) } }
                SearchFilterType.PLAYLISTS -> playlistsFlow.map { playlists -> playlists.map { SearchResultItem.PlaylistItem(it) } }
                SearchFilterType.COMPOSERS -> searchComposers(query).map { composers -> composers.map { SearchResultItem.ComposerItem(it.name, it.songCount) } }
            }
        }.flowOn(Dispatchers.Default)
    }

    internal fun rankAndSelectSongSearchIds(
        rows: List<SongSearchRow>,
        foldedNeedle: String,
        titleOnly: Boolean,
        limit: Int = SEARCH_RESULTS_LIMIT,
    ): List<Long> {
        if (foldedNeedle.isEmpty() || rows.isEmpty() || limit <= 0) return emptyList()
        data class RankedRow(val id: Long, val rank: Int, val foldedTitle: String)
        val matched = ArrayList<RankedRow>()
        for (row in rows) {
            val foldedTitle = TextFold.fold(row.title)
            val titleRank = SearchRelevance.rankFolded(foldedTitle, foldedNeedle)
            val rank = if (titleRank != SearchRelevance.NO_MATCH) {
                titleRank
            } else if (!titleOnly) {
                val artistRank = SearchRelevance.rankFolded(TextFold.fold(row.artistName), foldedNeedle)
                if (artistRank != SearchRelevance.NO_MATCH) artistRank + SearchRelevance.SECONDARY_OFFSET
                else SearchRelevance.NO_MATCH
            } else {
                SearchRelevance.NO_MATCH
            }
            if (rank != SearchRelevance.NO_MATCH) {
                matched.add(RankedRow(row.id, rank, foldedTitle))
            }
        }
        if (matched.isEmpty()) return emptyList()
        matched.sortWith(compareBy<RankedRow> { it.rank }.thenBy { it.foldedTitle }.thenBy { it.id })
        val count = minOf(matched.size, limit)
        val ids = ArrayList<Long>(count)
        for (i in 0 until count) ids.add(matched[i].id)
        return ids
    }

    override suspend fun addSearchHistoryItem(query: String) {
        withContext(Dispatchers.IO) {
            searchHistoryDao.deleteByQuery(query)
            searchHistoryDao.insert(SearchHistoryEntity(query = query, timestamp = System.currentTimeMillis()))
        }
    }

    override suspend fun getRecentSearchHistory(limit: Int): List<SearchHistoryItem> {
        return withContext(Dispatchers.IO) {
            searchHistoryDao.getRecentSearches(limit).map { it.toSearchHistoryItem() }
        }
    }

    override suspend fun deleteSearchHistoryItemByQuery(query: String) {
        withContext(Dispatchers.IO) {
            searchHistoryDao.deleteByQuery(query)
        }
    }

    override suspend fun clearSearchHistory() {
        withContext(Dispatchers.IO) {
            searchHistoryDao.clearAll()
        }
    }

    override fun getMusicByGenre(genreId: String): Flow<List<Song>> {
        return combine(
            userPreferencesRepository.mockGenresEnabledFlow,
            userPreferencesRepository.allowedDirectoriesFlow,
            userPreferencesRepository.blockedDirectoriesFlow
        ) { mockEnabled, allowedDirs, blockedDirs ->
            Triple(mockEnabled, allowedDirs, blockedDirs)
        }.flatMapLatest { (mockEnabled, allowedDirs, blockedDirs) ->
            flow {
                val (allowedParentDirs, applyDirectoryFilter) =
                    computeAllowedDirs(allowedDirs, blockedDirs)
                val genreName = if (mockEnabled) "Mock" else genreId
                emit(
                    if (genreName.equals("unknown", ignoreCase = true)) {
                        musicDao.getSongsWithNullGenre(
                            allowedParentDirs = allowedParentDirs,
                            applyDirectoryFilter = applyDirectoryFilter
                        )
                    } else {
                        // B56-5: the genre as the library reads it (merged spellings, split lists): the songs whose tag value is one of the values that name it.
                        musicDao.getGenreCounts(allowedParentDirs, applyDirectoryFilter)
                            .map { rows ->
                                val tagValues = HashMap<String, Int>()
                                for (row in rows) if (!row.genre.isNullOrBlank()) tagValues.merge(row.genre, row.songCount, Int::plus)
                                GenreGrouping.find(GenreGrouping.of(tagValues), genreName)?.rawValues.orEmpty().toList().sorted()
                            }
                            .distinctUntilChanged()
                            .flatMapLatest { values ->
                                if (values.isEmpty()) flowOf(emptyList())
                                else musicDao.getSongsByGenreValues(values, allowedParentDirs, applyDirectoryFilter)
                            }
                    }
                )
            }.flatMapLatest { it }
        }.map { entities ->
            entities.map { it.toSong() }
        }.flowOn(Dispatchers.IO)
    }

    override fun getSongsByIds(songIds: List<String>): Flow<List<Song>> {
        if (songIds.isEmpty()) return flowOf(emptyList())
        val longIds = songIds.mapNotNull { it.toLongOrNull() }
        if (longIds.isEmpty()) return flowOf(emptyList())
        return musicDao.getSongsByIds(longIds, emptyList(), false).map { entities ->
            val songMap = entities.associate {
                it.id.toString() to it.toSong(artworkAbsent = ::isArtworkAbsentMarked)
            }
            songIds.mapNotNull { songMap[it] }
        }.flowOn(Dispatchers.IO)
    }

    override suspend fun getSongsByIdsOnce(songIds: List<String>): List<Song> = withContext(Dispatchers.IO) {
        val longIds = songIds.mapNotNull(String::toLongOrNull)
        if (longIds.isEmpty()) return@withContext emptyList()
        val songsById = musicDao.getSongsByIdsListSimple(longIds).associate {
            it.id.toString() to it.toSong(artworkAbsent = ::isArtworkAbsentMarked)
        }
        songIds.mapNotNull(songsById::get)
    }

    override suspend fun getSongByPath(path: String): Song? {
        return withContext(Dispatchers.IO) {
            musicDao.getSongByPath(path)?.toSong()
        }
    }

    override suspend fun invalidateCachesDependentOnAllowedDirectories() {
        libraryChangeSignal.changed("library directory filter changed")
    }

    override suspend fun catalogFilterKey(): String = listOf(
        userPreferencesRepository.allowedDirectoriesFlow.first().sorted(),
        userPreferencesRepository.blockedDirectoriesFlow.first().sorted(),
    ).joinToString("\u0000") { paths -> paths.joinToString("\n") }

    override suspend fun getAllSongsOnce(): List<Song> = withContext(Dispatchers.IO) {
        val allowedDirs = userPreferencesRepository.allowedDirectoriesFlow.first()
        val blockedDirs = userPreferencesRepository.blockedDirectoriesFlow.first()
        val (allowedParentDirs, applyDirectoryFilter) =
            computeAllowedDirs(allowedDirs, blockedDirs)
        readAllSongRows(allowedParentDirs, applyDirectoryFilter).mapNotNull { row ->
            try { row.toSong() } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (error: Exception) { logUnreadableSong(row.id, error); null }
        }
    }

    private val unreadableSongIds = com.lostf1sh.pixelplayeross.utils.boundedMemorySet<Long>(1024)
    private fun logUnreadableSong(id: Long, error: Exception) {
        if (unreadableSongIds.add(id)) Timber.tag("MusicRepo").w(error, "Skipped unreadable song %d", id)
    }
    private fun isCursorReadFailure(error: Throwable): Boolean = generateSequence(error) { it.cause }.take(8).any {
        it.message?.contains("CursorWindow", ignoreCase = true) == true || it.javaClass.simpleName == "SQLiteBlobTooBigException"
    }
    private suspend fun readAllSongRows(allowedParentDirs: List<String>, applyDirectoryFilter: Boolean): List<com.lostf1sh.pixelplayeross.data.database.SongEntity> {
        try { return musicDao.getAllSongs(allowedParentDirs, applyDirectoryFilter).first() }
        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (error: Exception) { if (!isCursorReadFailure(error)) throw error }
        return musicDao.getAllSongIds().mapNotNull { id ->
            try { musicDao.getSongListRow(id, allowedParentDirs, applyDirectoryFilter) }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (error: Exception) { if (!isCursorReadFailure(error)) throw error; logUnreadableSong(id, error); null }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun getDistinctAlbumArtSongs(): Flow<List<Song>> {
        return combine(
            userPreferencesRepository.allowedDirectoriesFlow,
            userPreferencesRepository.blockedDirectoriesFlow
        ) { allowedDirs, blockedDirs ->
            allowedDirs to blockedDirs
        }.flatMapLatest { (allowedDirs, blockedDirs) ->
            flow {
                val (allowedParentDirs, applyDirectoryFilter) =
                    computeAllowedDirs(allowedDirs, blockedDirs)
                emit(
                    musicDao.getDistinctAlbumArtSongs(
                        allowedParentDirs = allowedParentDirs,
                        applyDirectoryFilter = applyDirectoryFilter
                    )
                )
            }.flatMapLatest { it }
        }.map { entities ->
            entities.map { it.toSong() }
        }.distinctUntilChanged().flowOn(Dispatchers.IO)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun getHomeMixPreviewSongs(limit: Int): Flow<List<Song>> {
        return combine(
            userPreferencesRepository.allowedDirectoriesFlow,
            userPreferencesRepository.blockedDirectoriesFlow
        ) { allowedDirs, blockedDirs ->
            allowedDirs to blockedDirs
        }.flatMapLatest { (allowedDirs, blockedDirs) ->
            flow {
                val (allowedParentDirs, applyDirectoryFilter) =
                    computeAllowedDirs(allowedDirs, blockedDirs)
                emit(
                    musicDao.getHomeMixPreviewSongs(
                        limit = limit,
                        allowedParentDirs = allowedParentDirs,
                        applyDirectoryFilter = applyDirectoryFilter
                    )
                )
            }.flatMapLatest { it }
        }.map { entities ->
            entities.map { it.toSong() }
        }.distinctUntilChanged().flowOn(Dispatchers.IO)
    }

    override suspend fun getAllAlbumsOnce(storageFilter: StorageFilter, minTracks: Int): List<Album> = withContext(Dispatchers.IO) {
        val filter = cachedDirFilter.value
        musicDao.getAlbumsPage(
            allowedParentDirs = filter.allowedParentDirs,
            applyDirectoryFilter = filter.applyFilter,
            sortOrder = SortOption.AlbumTitleAZ.storageKey,
            filterMode = storageFilter.toFilterMode(),
            minTracks = minTracks,
            limit = Int.MAX_VALUE,
            offset = 0
        ).map { it.toAlbum() }
    }

    override suspend fun getAllArtistsOnce(): List<Artist> = withContext(Dispatchers.IO) {
        val filter = cachedDirFilter.value
        musicDao.getArtistsWithSongCountsFiltered(
            allowedParentDirs = filter.allowedParentDirs,
            applyDirectoryFilter = filter.applyFilter,
            filterMode = StorageFilter.ALL.toFilterMode()
        ).first().map { it.toArtist() }
    }

    override suspend fun setFavoriteStatus(songId: String, isFavorite: Boolean) = withContext(Dispatchers.IO) {
        val id = songId.toLongOrNull() ?: return@withContext
        if (isFavorite) {
            favoritesDao.setFavorite(
                com.lostf1sh.pixelplayeross.data.database.FavoritesEntity(
                    songId = id,
                    isFavorite = true
                )
            )
        } else {
            favoritesDao.removeFavorite(id)
        }
        // A favourite is the input of "Favoritos olvidados" and part of the catalog the history is read against.
        libraryChangeSignal.changed("favourite changed")
    }

    override suspend fun getFavoriteSongIdsOnce(): Set<String> = withContext(Dispatchers.IO) {
        favoritesDao.getFavoriteSongIdsOnce()
            .map { it.toString() }
            .toSet()
    }

    override fun getFavoriteSongIdsFlow(): Flow<Set<String>> {
        return favoritesDao.getFavoriteSongIds()
            .map { ids -> ids.asSequence().map(Long::toString).toSet() }
            .distinctUntilChanged()
    }

    override suspend fun toggleFavoriteStatus(songId: String): Boolean = withContext(Dispatchers.IO) {
        val id = songId.toLongOrNull() ?: return@withContext false
        val isFav = favoritesDao.isFavorite(id) ?: false
        val newFav = !isFav
        setFavoriteStatus(songId, newFav)
        return@withContext newFav
    }

    override fun getSong(songId: String): Flow<Song?> {
        val longId = songId.toLongOrNull()
        return if (longId != null) {
            musicDao.getSongById(longId).map { it?.toSong() }.flowOn(Dispatchers.IO)
        } else {
            flowOf(null)
        }
    }

    override fun getGenres(): Flow<List<Genre>> {
        return combine(
            userPreferencesRepository.allowedDirectoriesFlow,
            userPreferencesRepository.blockedDirectoriesFlow
        ) { allowedDirs, blockedDirs ->
            allowedDirs to blockedDirs
        }.flatMapLatest { (allowedDirs, blockedDirs) ->
            observeAllowedDirs(allowedDirs, blockedDirs).map { (allowedParentDirs, applyDirectoryFilter) ->
                combine(
                    musicDao.getUniqueGenres(
                        allowedParentDirs = allowedParentDirs,
                        applyDirectoryFilter = applyDirectoryFilter
                    ),
                    musicDao.hasUnknownGenre(
                        allowedParentDirs = allowedParentDirs,
                        applyDirectoryFilter = applyDirectoryFilter
                    ),
                    musicDao.getGenreCounts(allowedParentDirs, applyDirectoryFilter).onStart { emit(emptyList()) },
                ) { genreNames, hasUnknown, groupedCounts ->
                    // B56-5: the tag values as stored and how many songs carry each; read into genres by GenreGrouping (merged spellings, split lists)
                    val countsByTag = HashMap<String, Int>()
                    for (row in groupedCounts) countsByTag.merge(row.genre.orEmpty(), row.songCount, Int::plus)
                    val tagValues = LinkedHashMap<String, Int>()
                    for (name in genreNames) tagValues[name] = countsByTag[name] ?: 0
                    for ((tag, count) in countsByTag) if (tag.isBlank()) tagValues[tag] = count        // songs with no genre tag: the unknown genre
                    val groups = GenreGrouping.of(tagValues)
                    val unknownCount = groups.firstOrNull { it.key == GenreNames.UnknownKey }?.songCount
                    val groupsWithUnknown = if (hasUnknown && unknownCount == null) {
                        groups + GenreGroup(GenreNames.UnknownKey, UNKNOWN_GENRE_NAME, 0, mapOf(UNKNOWN_GENRE_NAME to 0), emptySet())
                    } else groups
                    groupsWithUnknown
                }
            }.flatMapLatest { it }
        }.combine(musicDao.observeGenreImages().onStart { emit(emptyList()) }) { groups, images ->
            val paths = images.associate { it.genreKey to it.imagePath }
            // B56-5: an image stored under an older spelling's id follows the merged genre (and is moved to its id, once)
            val moves = GenreKeyMigration.plan(groups, paths.keys)
            for (move in moves) musicDao.moveGenreImage(move.from, move.to)
            val moved = moves.associate { it.to to paths[it.from] }
            groups.map { group ->
                buildGenre(group.displayName).copy(
                    songCount = group.songCount,
                    imagePath = paths[group.id] ?: moved[group.id],
                )
            }
        }.conflate().flowOn(Dispatchers.IO)
    }

    private fun buildGenre(genreName: String): Genre {
        val id = Genre.idFor(genreName)
        val lightThemeColor = GenreThemeUtils.getGenreThemeColor(id, isDark = false)
        val darkThemeColor = GenreThemeUtils.getGenreThemeColor(id, isDark = true)
        return Genre(
            id = id,
            name = genreName,
            lightColorHex = lightThemeColor.container.toHexString(),
            onLightColorHex = lightThemeColor.onContainer.toHexString(),
            darkColorHex = darkThemeColor.container.toHexString(),
            onDarkColorHex = darkThemeColor.onContainer.toHexString()
        )
    }

    override suspend fun getLyrics(
        song: Song,
        sourcePreference: LyricsSourcePreference,
        forceRefresh: Boolean
    ): Lyrics? {
        artistImageRepository.notePlayingSong(song)
        return lyricsRepository.getLyrics(song, sourcePreference, forceRefresh)
    }

    override suspend fun getStoredLyrics(song: Song): Pair<Lyrics, String>? {
        return lyricsRepository.getStoredLyrics(song)
    }

    /**
     * Fetches a song's lyrics from the LRCLIB API, persists them in the database
     * and returns them as a parsed Lyrics object.
     *
     * @param song The song to look up lyrics for.
     * @return A Result object containing the Lyrics object if found, or an error.
     */
    override suspend fun getLyricsFromRemote(song: Song): Result<Pair<Lyrics, String>> {
        return lyricsRepository.fetchFromRemote(song)
    }

    override suspend fun searchRemoteLyrics(song: Song): Result<Pair<String, List<LyricsSearchResult>>> {
        return lyricsRepository.searchRemote(song)
    }

    override suspend fun allowLyricsDownload(song: Song) {
        lyricsRepository.allowDownloads(listOf(song))
    }

    override suspend fun searchRemoteLyricsByQuery(title: String, artist: String?): Result<Pair<String, List<LyricsSearchResult>>> {
        return lyricsRepository.searchRemoteByQuery(title, artist)
    }

    override suspend fun updateLyrics(songId: Long, lyrics: String) {
        lyricsRepository.updateLyrics(songId, lyrics)
    }

    override suspend fun resetLyrics(songId: Long) {
        lyricsRepository.resetLyrics(songId)
    }

    override suspend fun resetAllLyrics() {
        lyricsRepository.resetAllLyrics()
    }

    override fun getMusicFolders(storageFilter: StorageFilter): Flow<List<MusicFolder>> {
        return combine(
            userPreferencesRepository.allowedDirectoriesFlow,
            userPreferencesRepository.blockedDirectoriesFlow,
            userPreferencesRepository.isFolderFilterActiveFlow,
            userPreferencesRepository.foldersSourceFlow,
            userPreferencesRepository.foldersVolumeRootFlow
        ) { allowedDirs, blockedDirs, isFolderFilterActive, folderSource, volumeRoot ->
            FolderFlowConfig(
                allowedDirs = allowedDirs,
                blockedDirs = blockedDirs,
                isFolderFilterActive = isFolderFilterActive,
                folderSource = folderSource,
                volumeRoot = volumeRoot
            )
        }.flatMapLatest { config ->
            observeAllowedDirs(config.allowedDirs, config.blockedDirs).map { (allowedParentDirs, applyDirectoryFilter) ->
                musicDao.getFolderSongs(
                    allowedParentDirs = allowedParentDirs,
                    applyDirectoryFilter = applyDirectoryFilter,
                    filterMode = storageFilter.toFilterMode()
                ).distinctUntilChanged()
                    .map { folderSongs ->
                        folderTreeBuilder.buildFolderTree(
                            folderSongs = folderSongs,
                            allowedDirs = config.allowedDirs,
                            blockedDirs = config.blockedDirs,
                            isFolderFilterActive = config.isFolderFilterActive,
                            folderSource = config.folderSource,
                            context = context,
                            preferredRootPath = config.volumeRoot
                        )
                    }
                    .distinctUntilChanged()
            }.flatMapLatest { it }
        }.conflate().flowOn(Dispatchers.IO)
    }

    private data class FolderFlowConfig(
        val allowedDirs: Set<String>,
        val blockedDirs: Set<String>,
        val isFolderFilterActive: Boolean,
        val folderSource: FolderSource,
        val volumeRoot: String
    )

    override suspend fun deleteById(id: Long) {
        musicDao.deleteById(id)
        libraryChangeSignal.changed("song deleted")
    }

    override suspend fun getSongIdsSorted(
        sortOption: SortOption,
        storageFilter: StorageFilter
    ): List<Long> = getOrderedSongIds(sortOption, storageFilter, liked = false)

    override suspend fun getFavoriteSongIdsSorted(
        sortOption: SortOption,
        storageFilter: StorageFilter
    ): List<Long> = getOrderedSongIds(sortOption, storageFilter, liked = true)

    private suspend fun getOrderedSongIds(
        sortOption: SortOption,
        storageFilter: StorageFilter,
        liked: Boolean,
    ): List<Long> {
        val filter = cachedDirFilter.value
        val request = OrderedSongIdsRequest(
            sortOption, storageFilter, filter, libraryChangeSignal.version.value,
            orderedSongIdsDatabaseVersion.value, liked,
        )
        orderedSongIdsCache.get(request)?.let { return it }
        // A cache miss belongs to the caller so superseding playback also cancels its read.
        val sort = sortOption.storageKey
        val mode = storageFilter.toFilterMode()
        val orderedIds = if (liked) {
            musicDao.getFavoriteSongIdsSorted(filter.allowedParentDirs, filter.applyFilter, sort, mode)
        } else {
            musicDao.getSongIdsSorted(filter.allowedParentDirs, filter.applyFilter, sort, mode)
        }
        if (request.databaseVersion != null) orderedSongIdsCache[request] = orderedIds
        return orderedIds
    }

    override suspend fun getSongIdByContentUri(contentUri: String): Long? =
        withContext(Dispatchers.IO) {
            musicDao.getSongIdByContentUri(contentUri)
        }

}
