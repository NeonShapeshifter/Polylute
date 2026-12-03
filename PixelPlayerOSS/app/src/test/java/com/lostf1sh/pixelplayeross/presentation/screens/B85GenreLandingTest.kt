package com.lostf1sh.pixelplayeross.presentation.screens

import android.app.Application
import androidx.activity.OnBackPressedDispatcher
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.lostf1sh.pixelplayeross.R
import com.lostf1sh.pixelplayeross.data.model.Genre
import com.lostf1sh.pixelplayeross.data.model.Song
import com.lostf1sh.pixelplayeross.presentation.navigation.DapBackAuthority
import com.lostf1sh.pixelplayeross.presentation.navigation.LocalDapBackNavigation
import com.lostf1sh.pixelplayeross.presentation.viewmodel.GenreAlbum
import com.lostf1sh.pixelplayeross.presentation.viewmodel.GenreArtist
import com.lostf1sh.pixelplayeross.presentation.viewmodel.GenreDetailUiState
import com.lostf1sh.pixelplayeross.presentation.viewmodel.SourceLocateRequests
import com.lostf1sh.pixelplayeross.ui.ds.Dap
import com.lostf1sh.pixelplayeross.ui.ds.DapBaseTheme
import com.lostf1sh.pixelplayeross.ui.ds.DapTheme
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * B85 A: the genre page lands on its overview (top artists, albums, then "All songs (N)"), not on the song list. "All songs" opens the list,
 * Back from the list returns to the overview and only then leaves the page; a genre with no album and no artist to show lands on its songs;
 * Play and Shuffle are the header's and act on the same songs as before. Synthetic data, the real page at 360 x 805 dp (xhdpi).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w360dp-h805dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class B85GenreLandingTest {
    @get:Rule val compose = createComposeRule()

    private val context get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val calls = mutableListOf<String>()

    private fun song(n: Int, title: String, artist: Long, album: Long) =
        Song.emptySong().copy(id = "$n", title = title, artist = "Artist $artist", artistId = artist, album = "Album $album", albumId = album)

    private val songs = listOf(
        song(1, "Alpha", 1, 10), song(2, "Bravo", 1, 10), song(3, "Charlie", 1, 11), song(4, "Delta", 2, 12), song(5, "Echo", 3, 13), song(6, "Foxtrot", 3, 13),
    )
    private val withAlbums = GenreDetailUiState(
        genre = Genre("rock", "Rock", songCount = 6),
        songs = songs,
        albums = listOf(
            GenreAlbum(10, "Album 10", "Band One", null, 2001, 2), GenreAlbum(11, "Album 11", "Band One", null, 2002, 1),
            GenreAlbum(12, "Album 12", "Band Two", null, 2003, 1), GenreAlbum(13, "Album 13", "Band Three", null, 2004, 2),
        ),
        artists = listOf(GenreArtist(1, "Artist 1", 3, 2), GenreArtist(2, "Artist 2", 1, 1), GenreArtist(3, "Artist 3", 2, 1, plays = 9)),
    )
    /** Songs with no album and no artist to list: the overview would draw nothing but its "All songs" row. */
    private val looseOnly = GenreDetailUiState(genre = Genre("rock", "Rock", songCount = 6), songs = songs)

    @After fun clearRequest() {
        SourceLocateRequests.request.value?.let { SourceLocateRequests.consume(it.token) }
    }

    /** The page as the route builds it: [startOnAllSongs] is left at its default unless the test says. */
    private fun show(state: GenreDetailUiState, startOnAllSongs: Boolean? = null) {
        compose.setContent {
            DapTheme(darkTheme = true, baseTheme = DapBaseTheme.Graphite) {
                CompositionLocalProvider(LocalDapBackNavigation provides DapBackAuthority(OnBackPressedDispatcher())) {
                    Box(Modifier.fillMaxSize().background(Dap.background)) {
                        if (startOnAllSongs == null) {
                            GenrePage(
                                title = "Rock", state = state, currentSongId = null, isUnknownGenre = false,
                                onBack = { calls += "back" }, onRetry = {}, onPlay = { calls += "play" }, onShuffle = { calls += "shuffle" }, onQuickFill = {},
                                onPlaySong = { calls += "song:${it.id}" }, onMoreSong = {},
                            )
                        } else {
                            GenrePage(
                                title = "Rock", state = state, currentSongId = null, isUnknownGenre = false,
                                onBack = { calls += "back" }, onRetry = {}, onPlay = { calls += "play" }, onShuffle = { calls += "shuffle" }, onQuickFill = {},
                                onPlaySong = { calls += "song:${it.id}" }, onMoreSong = {}, startOnAllSongs = startOnAllSongs,
                            )
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private val verticalScroll = SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)

    private fun scrollTo(tag: String) {
        compose.onNode(verticalScroll).performScrollToNode(hasTestTag(tag))
        compose.waitForIdle()
    }

    private fun count(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().size
    private fun back() {
        compose.onNodeWithContentDescription(context.getString(R.string.auth_cd_back)).performClick()
        compose.waitForIdle()
    }

    @Test
    fun `the page lands on the overview, not on the songs`() {
        show(withAlbums)

        compose.onNodeWithTag(GenreOverviewTags.TopArtists).assertExists()
        scrollTo(GenreOverviewTags.AllSongs)
        compose.onNodeWithText("All songs (6)").assertExists()
        assertThat(count("Alpha")).isEqualTo(0)
    }

    @Test
    fun `All songs opens the list, and Back returns to the overview and only then leaves the genre`() {
        show(withAlbums)
        scrollTo(GenreOverviewTags.AllSongs)

        compose.onNodeWithTag(GenreOverviewTags.AllSongs).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Alpha").assertExists()
        compose.onNodeWithTag(GenreOverviewTags.TopArtists).assertDoesNotExist()

        back()
        compose.onNodeWithTag(GenreOverviewTags.TopArtists).assertExists()
        assertThat(count("Alpha")).isEqualTo(0)
        assertThat(calls).isEmpty()

        back()
        assertThat(calls).containsExactly("back")
    }

    @Test
    fun `a genre with no album and no artist to show lands on its songs, and Back leaves at once`() {
        show(looseOnly)

        compose.onNodeWithText("Alpha").assertExists()
        assertThat(compose.onAllNodes(hasTestTag(GenreOverviewTags.AllSongs)).fetchSemanticsNodes()).isEmpty()
        assertThat(compose.onAllNodes(hasTestTag(GenreOverviewTags.TopArtists)).fetchSemanticsNodes()).isEmpty()

        back()
        assertThat(calls).containsExactly("back")
    }

    @Test
    fun `a page asked to start on the songs still does`() {
        show(withAlbums, startOnAllSongs = true)

        compose.onNodeWithText("Alpha").assertExists()
        compose.onNodeWithTag(GenreOverviewTags.TopArtists).assertDoesNotExist()
    }

    @Test
    fun `a song the player asked to locate opens the list, not the overview`() {
        SourceLocateRequests.request("genre_detail/rock", "4", null)
        show(withAlbums)

        compose.onNodeWithText("Delta").assertExists()
        compose.onNodeWithTag(GenreOverviewTags.TopArtists).assertDoesNotExist()
    }

    @Test
    fun `Play and Shuffle are the header's on the overview, as they were on the list`() {
        show(withAlbums)

        compose.onNodeWithContentDescription(context.getString(R.string.presentation_batch_b_play_it)).performClick()
        compose.onNodeWithContentDescription(context.getString(R.string.shortcut_shuffle_short)).performClick()

        assertThat(calls).containsExactly("play", "shuffle").inOrder()
    }
}
