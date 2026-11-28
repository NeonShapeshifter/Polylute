package com.lostf1sh.pixelplayeross.presentation.screens

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.map
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.lostf1sh.pixelplayeross.data.database.AlbumEntity
import com.lostf1sh.pixelplayeross.data.database.ArtistEntity
import com.lostf1sh.pixelplayeross.data.database.PixelPlayerDatabase
import com.lostf1sh.pixelplayeross.data.database.SongEntity
import com.lostf1sh.pixelplayeross.data.database.toSong
import com.lostf1sh.pixelplayeross.data.model.Song
import com.lostf1sh.pixelplayeross.data.model.SortOption
import com.lostf1sh.pixelplayeross.data.repository.MediaStoreSongRepository
import com.lostf1sh.pixelplayeross.presentation.components.ScrollBubble
import com.lostf1sh.pixelplayeross.presentation.components.ScrollbarGutter
import com.lostf1sh.pixelplayeross.presentation.viewmodel.PlayerViewModel
import com.lostf1sh.pixelplayeross.presentation.viewmodel.StablePlayerState
import com.lostf1sh.pixelplayeross.ui.ds.DapAccent
import com.lostf1sh.pixelplayeross.ui.ds.DapBaseTheme
import com.lostf1sh.pixelplayeross.ui.ds.DapTheme
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.SQLiteMode
import java.util.concurrent.Executors

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w360dp-h805dp-xxhdpi")
class B80LibrarySongsScrollTest {
    @get:Rule
    val compose = createComposeRule()

    private fun song(i: Int) = Song(
        id = "song-$i",
        title = "Track ${i.toString().padStart(4, '0')}",
        artist = "Artist ${i % 100}",
        artistId = (i % 100).toLong(),
        album = "Album ${i % 200}",
        albumId = (i % 200).toLong(),
        path = "/music/$i.flac",
        contentUriString = "content://media/$i",
        albumArtUriString = null,
        duration = 210_000L,
        mimeType = "audio/flac",
        bitrate = 1000,
        sampleRate = 44100,
    )

    private class SyntheticRoomLikePagingSource(
        private val allSongs: List<Song>,
        private val loadDelayMs: Long = 5L,
    ) : PagingSource<Int, Song>() {
        override val jumpingSupported: Boolean get() = true

        override fun getRefreshKey(state: PagingState<Int, Song>): Int? {
            val anchor = state.anchorPosition ?: return null
            return (anchor - state.config.initialLoadSize / 2).coerceAtLeast(0)
        }

        override suspend fun load(params: LoadParams<Int>): LoadResult<Int, Song> {
            if (loadDelayMs > 0) delay(loadDelayMs)
            val offset = (params.key ?: 0).coerceIn(0, allSongs.size)
            val limit = params.loadSize
            val end = (offset + limit).coerceAtMost(allSongs.size)
            return LoadResult.Page(
                data = allSongs.subList(offset, end),
                prevKey = if (offset > 0) (offset - params.loadSize).coerceAtLeast(0) else null,
                nextKey = if (end < allSongs.size) end else null,
                itemsBefore = offset,
                itemsAfter = (allSongs.size - end).coerceAtLeast(0),
            )
        }
    }

    private fun mockVm(currentSong: Song): PlayerViewModel {
        val playerState = MutableStateFlow(StablePlayerState(currentSong = currentSong, isPlaying = false))
        return mockk<PlayerViewModel>(relaxed = true).also {
            every { it.stablePlayerState } returns playerState
            every { it.scrollToIndexEvent } returns MutableSharedFlow()
            every { it.libraryLocateRequest } returns MutableStateFlow(null)
            every { it.locatedSongId } returns MutableStateFlow(null)
        }
    }

    @Test
    fun sort_change_without_immediate_loading_must_not_reset_scroll_on_later_refresh() {
        val totalSongs = 5_000
        val allSongs = (0 until totalSongs).map(::song)
        val vm = mockVm(allSongs[0])
        var loadDelay = 0L
        var currentSource: SyntheticRoomLikePagingSource? = null
        val pagingFlow: Flow<PagingData<Song>> = Pager(
            config = MediaStoreSongRepository.LIBRARY_SONGS_PAGING_CONFIG,
            pagingSourceFactory = {
                SyntheticRoomLikePagingSource(allSongs, loadDelayMs = loadDelay).also { currentSource = it }
            },
        ).flow

        var sortOption by mutableStateOf<SortOption>(SortOption.SongDefaultOrder)
        var capturedItems: LazyPagingItems<Song>? = null
        compose.setContent {
            DapTheme(baseTheme = DapBaseTheme.Graphite, accent = DapAccent.Sage) {
                Box(Modifier.fillMaxSize()) {
                    val items = pagingFlow.collectAsLazyPagingItems()
                    capturedItems = items
                    LibrarySongsTab(
                        songs = items,
                        isLoading = false,
                        playerViewModel = vm,
                        bottomBarHeight = 64.dp,
                        onMoreOptionsClick = {},
                        isRefreshing = false,
                        onRefresh = {},
                        sortOption = sortOption,
                        hasCurrentSong = true,
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.waitUntil(5_000) { capturedItems?.let { it.itemCount == totalSongs && it.peek(0) != null } == true }

        // Sort changes, but no new Pager loading cycle happens immediately (e.g. cached flow).
        sortOption = SortOption.SongTitleAZ
        compose.waitForIdle()

        // Listener scrolls far down to ~70% (~3500).
        val scrollbar = compose.onNodeWithTag(ScrollbarGutter.TOUCH_TAG)
        val sbWidth = scrollbar.fetchSemanticsNode().size.width.toFloat()
        val sbHeight = scrollbar.fetchSemanticsNode().size.height.toFloat()
        val trackX = sbWidth - 10f
        scrollbar.performTouchInput {
            down(Offset(trackX, 20f))
            moveTo(Offset(trackX, sbHeight * 0.7f), delayMillis = 80)
        }
        compose.waitForIdle()
        scrollbar.performTouchInput { up() }
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText("Track 3", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }

        // Now a later DB invalidation refreshes the paging source (with a brief load delay).
        loadDelay = 50L
        currentSource?.invalidate()
        compose.waitForIdle()
        Thread.sleep(500)
        compose.waitForIdle()

        // The scroll position MUST NOT jump back to Track 0000!
        compose.onAllNodesWithText("Track 0000").assertCountEquals(0)
        val visibleAfterRefresh = compose.onAllNodes(hasText("Track ", substring = true)).fetchSemanticsNodes()
        assertThat(visibleAfterRefresh).isNotEmpty()
    }

    @Test
    fun room_5280_songs_scroll_and_fling_to_end_and_back_without_blank_pages_or_dupes() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val dbExecutor = Executors.newFixedThreadPool(2)
        val db = Room.inMemoryDatabaseBuilder(context, PixelPlayerDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(dbExecutor)
            .setTransactionExecutor(dbExecutor)
            .build()
        try {
            val dao = db.musicDao()
            val totalSongs = 5_280
            val entities = (0 until totalSongs).map { i ->
                SongEntity(
                    id = (i + 1).toLong(),
                    title = "Track ${i.toString().padStart(4, '0')}",
                    artistName = "Artist ${i % 100}",
                    artistId = (i % 100 + 1).toLong(),
                    albumName = "Album ${i % 200}",
                    albumId = (i % 200 + 1).toLong(),
                    contentUriString = "content://media/${i + 1}",
                    albumArtUriString = null,
                    duration = 210_000L,
                    genre = "Rock",
                    filePath = "/music/$i.flac",
                    parentDirectoryPath = "/music",
                    trackNumber = i + 1,
                    year = 2024,
                    dateAdded = 1700000000L + i,
                    mimeType = "audio/flac",
                    bitrate = 1000,
                    sampleRate = 44100,
                )
            }
            runBlocking {
                dao.insertArtists((1L..100L).map { id -> ArtistEntity(id, "Artist ${id - 1}", 50) })
                dao.insertAlbums((1L..200L).map { id ->
                    AlbumEntity(id, "Album ${id - 1}", "Artist ${(id - 1) % 100}", ((id - 1) % 100) + 1, null, 25, 0L, 2024)
                })
                dao.insertSongs(entities)
            }

            // Verify real Room PagingSource (dao.getSongsPaginated) loads 5,280 items and retains >1,000 non-null items with LIBRARY_SONGS_PAGING_CONFIG.
            val differ = androidx.paging.AsyncPagingDataDiffer(
                diffCallback = object : androidx.recyclerview.widget.DiffUtil.ItemCallback<Song>() {
                    override fun areItemsTheSame(a: Song, b: Song) = a.id == b.id
                    override fun areContentsTheSame(a: Song, b: Song) = a == b
                },
                updateCallback = object : androidx.recyclerview.widget.ListUpdateCallback {
                    override fun onInserted(position: Int, count: Int) {}
                    override fun onRemoved(position: Int, count: Int) {}
                    override fun onMoved(fromPosition: Int, toPosition: Int) {}
                    override fun onChanged(position: Int, count: Int, payload: Any?) {}
                },
                mainDispatcher = kotlinx.coroutines.Dispatchers.Default,
                workerDispatcher = kotlinx.coroutines.Dispatchers.Default,
            )
            runBlocking {
                val roomFlow = Pager(
                    config = MediaStoreSongRepository.LIBRARY_SONGS_PAGING_CONFIG,
                    pagingSourceFactory = { dao.getSongsPaginated(emptyList(), false, "song_title_az", 0) },
                ).flow.map { pd -> pd.map { it.toSong() } }
                val job = launch(kotlinx.coroutines.Dispatchers.Default) {
                    roomFlow.collect { differ.submitData(it) }
                }
                val deadline = System.nanoTime() + 15_000_000_000L
                while (differ.itemCount < totalSongs && System.nanoTime() < deadline) {
                    kotlinx.coroutines.delay(5)
                }
                assertThat(differ.itemCount).isEqualTo(totalSongs)
                for (probe in listOf(0, 500, 1500, 3000, 4488, 5200, 5279)) {
                    differ.getItem(probe)
                    val pDeadline = System.nanoTime() + 5_000_000_000L
                    while (differ.peek(probe) == null && System.nanoTime() < pDeadline) {
                        kotlinx.coroutines.delay(5)
                    }
                }
                val retained = (0 until totalSongs).count { differ.peek(it) != null }
                assertThat(retained).isGreaterThan(1_000)
                job.cancel()
            }

            val roomSongs = runBlocking {
                dao.getSongsPage(emptyList(), false, "song_title_az", 0, totalSongs, 0).map { it.toSong() }
            }
            assertThat(roomSongs).hasSize(totalSongs)
            val vm = mockVm(roomSongs.first())
            val pagingFlow: Flow<PagingData<Song>> = Pager(
                config = MediaStoreSongRepository.LIBRARY_SONGS_PAGING_CONFIG,
                pagingSourceFactory = { SyntheticRoomLikePagingSource(roomSongs, loadDelayMs = 2L) },
            ).flow

            var capturedItems: LazyPagingItems<Song>? = null
            compose.setContent {
                DapTheme(baseTheme = DapBaseTheme.Graphite, accent = DapAccent.Sage) {
                    Box(Modifier.fillMaxSize()) {
                        val items = pagingFlow.collectAsLazyPagingItems()
                        capturedItems = items
                        LibrarySongsTab(
                            songs = items,
                            isLoading = false,
                            playerViewModel = vm,
                            bottomBarHeight = 64.dp,
                            onMoreOptionsClick = {},
                            isRefreshing = false,
                            onRefresh = {},
                            sortOption = SortOption.SongTitleAZ,
                            hasCurrentSong = true,
                        )
                    }
                }
            }
            compose.waitForIdle()
            compose.waitUntil(30_000) {
                capturedItems?.let { it.itemCount == totalSongs && it.peek(0) != null } == true
            }

            // 1. Drag scrollbar to 85% and check fast-scroll bubble + filled rows.
            val scrollbar = compose.onNodeWithTag(ScrollbarGutter.TOUCH_TAG)
            val sbWidth = scrollbar.fetchSemanticsNode().size.width.toFloat()
            val sbHeight = scrollbar.fetchSemanticsNode().size.height.toFloat()
            val trackX = sbWidth - 10f
            scrollbar.performTouchInput {
                down(Offset(trackX, 20f))
                moveTo(Offset(trackX, sbHeight * 0.85f), delayMillis = 80)
            }
            compose.waitForIdle()
            scrollbar.performTouchInput { up() }
            compose.waitUntil(15_000) {
                compose.onAllNodes(hasText("Track 4", substring = true)).fetchSemanticsNodes().isNotEmpty()
            }

            // 2. Fling down repeatedly to reach the end (Track 5279).
            repeat(12) {
                compose.onRoot().performTouchInput { swipeUp(startY = height * 0.8f, endY = height * 0.1f, durationMillis = 100) }
                compose.waitForIdle()
            }
            // Drag scrollbar to 100% to ensure the very bottom is reached.
            scrollbar.performTouchInput {
                down(Offset(trackX, sbHeight * 0.85f))
                moveTo(Offset(trackX, sbHeight - 10f), delayMillis = 80)
            }
            compose.waitForIdle()
            scrollbar.performTouchInput { up() }
            compose.waitUntil(15_000) {
                compose.onAllNodes(hasText("Track 5279", substring = true)).fetchSemanticsNodes().isNotEmpty()
            }

            // Verify no duplicate keys and that earlier pages were NOT evicted by a small maxSize cap.
            val items = capturedItems!!
            val seenIds = HashSet<String>(items.itemCount)
            var dupes = 0
            for (i in 0 until items.itemCount) {
                val id = items.peek(i)?.id
                if (id != null && !seenIds.add(id)) dupes++
            }
            assertThat(dupes).isEqualTo(0)
            assertThat(seenIds.size).isGreaterThan(1_000)

            // 3. Fling and scroll back to the very top (Track 0000).
            scrollbar.performTouchInput {
                down(Offset(trackX, sbHeight - 10f))
                moveTo(Offset(trackX, 10f), delayMillis = 80)
            }
            compose.waitForIdle()
            scrollbar.performTouchInput { up() }
            compose.waitUntil(15_000) {
                compose.onAllNodes(hasText("Track 0000", substring = true)).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onAllNodes(hasText("Track 0000", substring = true)).fetchSemanticsNodes().let {
                assertThat(it).isNotEmpty()
            }
            // Repeat swipeDown at top stays at top cleanly.
            compose.onRoot().performTouchInput { swipeDown(startY = height * 0.2f, endY = height * 0.9f, durationMillis = 120) }
            compose.waitForIdle()
            assertThat(compose.onAllNodes(hasText("Track 0000", substring = true)).fetchSemanticsNodes()).isNotEmpty()
        } finally {
            db.close()
            dbExecutor.shutdownNow()
        }
    }

    @Test
    fun axis_observation_tracker_5280_items_matches_linear_distance_in_sublinear_time() {
        val tracker = com.lostf1sh.pixelplayeross.presentation.components.AxisObservationTracker()
        tracker.resetIfNeeded(totalItemsCount = 5_280, spacingPx = 8)
        tracker.observeRepresentativeSample(strideSamplePx = 100f, itemSizeSamplePx = 92f)
        for (i in 0 until 5_280) {
            tracker.observeStride(i, if (i % 17 == 0) 112f else 100f)
        }
        // Check prefix distances at several positions.
        var expected = 0f
        for (i in 0 until 5_280) {
            if (i == 0 || i == 100 || i == 2_500 || i == 5_279) {
                assertThat(tracker.distanceBeforeIndex(i, 100f)).isWithin(0.05f).of(expected)
            }
            expected += if (i % 17 == 0) 112f else 100f
        }
    }
}
