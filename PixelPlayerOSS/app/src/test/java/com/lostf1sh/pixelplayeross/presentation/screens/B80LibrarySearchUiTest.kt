package com.lostf1sh.pixelplayeross.presentation.screens

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.paging.Pager
import androidx.paging.PagingData
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.lostf1sh.pixelplayeross.R
import com.lostf1sh.pixelplayeross.data.collections.auto.AutoCollectionsState
import com.lostf1sh.pixelplayeross.data.model.LibraryTabId
import com.lostf1sh.pixelplayeross.data.model.Song
import com.lostf1sh.pixelplayeross.data.model.SortOption
import com.lostf1sh.pixelplayeross.data.repository.MediaStoreSongRepository
import com.lostf1sh.pixelplayeross.presentation.components.LocalLibraryTabQueries
import com.lostf1sh.pixelplayeross.presentation.components.PlaylistsList
import com.lostf1sh.pixelplayeross.presentation.components.ScrollbarGutter
import com.lostf1sh.pixelplayeross.presentation.screens.search.components.GenreCategoriesGrid
import com.lostf1sh.pixelplayeross.presentation.viewmodel.LibraryTabSearch
import com.lostf1sh.pixelplayeross.presentation.viewmodel.PlayerViewModel
import com.lostf1sh.pixelplayeross.presentation.viewmodel.PlaylistUiState
import com.lostf1sh.pixelplayeross.presentation.viewmodel.StablePlayerState
import com.lostf1sh.pixelplayeross.ui.ds.DapAccent
import com.lostf1sh.pixelplayeross.ui.ds.DapBaseTheme
import com.lostf1sh.pixelplayeross.ui.ds.DapTheme
import io.mockk.every
import io.mockk.mockk
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w360dp-h805dp-xxhdpi")
class B80LibrarySearchUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun song(i: Int) = Song(
        id = "s-$i",
        title = if (i == 450) "La Canción" else "Track ${i.toString().padStart(4, '0')}",
        artist = if (i == 450) "Arcángel" else "Artist $i",
        artistId = i.toLong(),
        album = "Album $i",
        albumId = i.toLong(),
        path = "/m/$i.flac",
        contentUriString = "content://$i",
        albumArtUriString = null,
        duration = 200_000L,
        mimeType = "audio/flac",
        bitrate = 1000,
        sampleRate = 44100,
    )

    private fun mockVm(current: Song): PlayerViewModel {
        val state = MutableStateFlow(StablePlayerState(currentSong = current, isPlaying = false))
        return mockk<PlayerViewModel>(relaxed = true).also {
            every { it.stablePlayerState } returns state
            every { it.scrollToIndexEvent } returns MutableSharedFlow()
            every { it.libraryLocateRequest } returns MutableStateFlow(null)
            every { it.locatedSongId } returns MutableStateFlow(null)
            every { it.isGenreGridView } returns MutableStateFlow(false)
            every { it.navBarCompactMode } returns MutableStateFlow(false)
            every { it.customGenreIcons } returns MutableStateFlow(emptyMap())
        }
    }

    @Test
    fun clearing_search_restores_pre_search_scroll_position_and_empty_query_says_no_results() {
        val all = (0 until 600).map(::song)
        val vm = mockVm(all[0])
        val search = LibraryTabSearch()
        var query by mutableStateOf("")

        val fullPagingFlow = Pager(MediaStoreSongRepository.LIBRARY_SONGS_PAGING_CONFIG) {
            object : PagingSource<Int, Song>() {
                override fun getRefreshKey(state: PagingState<Int, Song>): Int? = state.anchorPosition
                override suspend fun load(params: LoadParams<Int>): LoadResult<Int, Song> {
                    val offset = (params.key ?: 0).coerceIn(0, all.size)
                    val end = (offset + params.loadSize).coerceAtMost(all.size)
                    return LoadResult.Page(
                        data = all.subList(offset, end),
                        prevKey = if (offset > 0) (offset - params.loadSize).coerceAtLeast(0) else null,
                        nextKey = if (end < all.size) end else null,
                        itemsBefore = offset,
                        itemsAfter = all.size - end,
                    )
                }
            }
        }.flow

        var activeFlow by mutableStateOf<Flow<PagingData<Song>>>(fullPagingFlow)

        compose.setContent {
            DapTheme(baseTheme = DapBaseTheme.Graphite, accent = DapAccent.Sage) {
                CompositionLocalProvider(LocalLibraryTabQueries provides mapOf(LibraryTabId.SONGS to query)) {
                    Box(Modifier.fillMaxSize()) {
                        val items = activeFlow.collectAsLazyPagingItems()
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
                            filtering = query.isNotBlank(),
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText("Track 0000", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }

        // Scroll down away from top (to ~Track 0040)
        repeat(4) {
            compose.onNodeWithTag(ScrollbarGutter.TOUCH_TAG).performTouchInput {
                val y = (it + 1) * 0.1f * height
                down(androidx.compose.ui.geometry.Offset(width - 10f, 20f))
                moveTo(androidx.compose.ui.geometry.Offset(width - 10f, y), delayMillis = 80)
            }
            compose.waitForIdle()
            compose.onNodeWithTag(ScrollbarGutter.TOUCH_TAG).performTouchInput { up() }
        }
        compose.waitForIdle()
        val beforeSearchFirst = compose.onAllNodes(hasText("Track ", substring = true))
            .fetchSemanticsNodes().first().config[androidx.compose.ui.semantics.SemanticsProperties.Text].first().text
        assertThat(beforeSearchFirst).isNotEqualTo("Track 0000")

        // Search "arcangel" -> finds "La Canción"
        query = "arcangel"
        activeFlow = flowOf(LibraryTabSearch.staticPagingData(LibraryTabSearch.filterSongs(all, "arcangel")))
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText("La Canción")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("La Canción").assertIsDisplayed()

        // Search a query matching nothing -> shows no-results message
        query = "notfoundxyz"
        activeFlow = flowOf(LibraryTabSearch.staticPagingData(emptyList()))
        compose.waitUntil(5_000) {
            compose.onAllNodes(androidx.compose.ui.test.hasTestTag("library-search-empty")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("library-search-empty").assertIsDisplayed()

        // Clear search -> returns to the full list at the pre-search scroll position
        query = ""
        activeFlow = fullPagingFlow
        compose.waitForIdle()
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(beforeSearchFirst, substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(beforeSearchFirst).assertIsDisplayed()
    }

    @Test
    fun genres_and_playlists_show_no_results_message_when_query_matches_nothing() {
        val vm = mockVm(song(0))
        val nav = mockk<androidx.navigation.NavController>(relaxed = true)
        var tab by mutableStateOf("genres")
        compose.setContent {
            DapTheme(baseTheme = DapBaseTheme.Graphite, accent = DapAccent.Sage) {
                if (tab == "genres") {
                    GenreCategoriesGrid(
                        genres = persistentListOf(),
                        onGenreClick = {},
                        playerViewModel = vm,
                        query = "nomatch",
                    )
                } else {
                    PlaylistsList(
                        collections = AutoCollectionsState(isReady = true, collections = emptyList(), hidden = emptySet()),
                        playlists = persistentListOf(),
                        playlistsLoading = false,
                        currentSortOption = SortOption.PlaylistNameAZ,
                        isRefreshing = false,
                        onRefresh = {},
                        listBottom = 96.dp,
                        scrollBarBottom = 80.dp,
                        isSelectionMode = false,
                        selectedPlaylistIds = emptySet(),
                        observeSongs = { flowOf(emptyList()) },
                        onOpenCollection = {},
                        onHideCollection = {},
                        onShowCollection = {},
                        onOpenPlaylist = {},
                        onPlaylistLongPress = {},
                        onOpenRuleCollections = {},
                        query = "nomatch",
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("library-search-empty").assertIsDisplayed()

        tab = "playlists"
        compose.waitForIdle()
        compose.onNodeWithTag("library-search-empty").assertIsDisplayed()
    }
}
