package com.lostf1sh.pixelplayeross.presentation.screens

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AColor
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.activity.OnBackPressedDispatcher
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import com.lostf1sh.pixelplayeross.data.model.Album
import com.lostf1sh.pixelplayeross.data.model.ArtistRef
import com.lostf1sh.pixelplayeross.data.model.Genre
import com.lostf1sh.pixelplayeross.data.model.Song
import com.lostf1sh.pixelplayeross.presentation.B33Renders
import com.lostf1sh.pixelplayeross.presentation.components.MusicInfoAboutState
import com.lostf1sh.pixelplayeross.presentation.navigation.DapBackAuthority
import com.lostf1sh.pixelplayeross.presentation.navigation.LocalDapBackNavigation
import com.lostf1sh.pixelplayeross.presentation.viewmodel.AlbumDetailUiState
import com.lostf1sh.pixelplayeross.presentation.viewmodel.AlbumDetailViewModel
import com.lostf1sh.pixelplayeross.presentation.viewmodel.GenreAlbum
import com.lostf1sh.pixelplayeross.presentation.viewmodel.GenreArtist
import com.lostf1sh.pixelplayeross.presentation.viewmodel.GenreDetailUiState
import com.lostf1sh.pixelplayeross.presentation.viewmodel.PlayerViewModel
import com.lostf1sh.pixelplayeross.presentation.viewmodel.PlaylistViewModel
import com.lostf1sh.pixelplayeross.presentation.viewmodel.StablePlayerState
import com.lostf1sh.pixelplayeross.presentation.viewmodel.ThemeStateHolder
import com.lostf1sh.pixelplayeross.ui.ds.Dap
import com.lostf1sh.pixelplayeross.ui.ds.DapAccent
import com.lostf1sh.pixelplayeross.ui.ds.DapBaseTheme
import com.lostf1sh.pixelplayeross.ui.ds.DapTheme
import com.lostf1sh.pixelplayeross.ui.theme.LocalPixelPlayerDarkTheme
import io.mockk.every
import io.mockk.mockk
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * B85: renders for the owner, 360 x 805 dp at xhdpi, over made-up data: the genre page as it lands, and the album page (one disc with 12 tracks, one
 * playing and one with no number; and a two-disc album). The same source runs against the tree as it was at the start of the batch
 * (`B33_PREFIX=before`) and as it is now (`after`): it uses only what both trees have, so the pair differ in nothing but the pages.
 * `B33_RENDERS` names the folder.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = android.app.Application::class, qualifiers = "w360dp-h805dp-xhdpi")
class B85RendersTest {
    @get:Rule
    val compose = createComposeRule()

    private val context get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private var hostView: android.view.View? = null

    private fun cover(name: String, from: Int, to: Int): String {
        val bitmap = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888)
        val paint = Paint().apply { shader = LinearGradient(0f, 0f, 400f, 400f, from, to, Shader.TileMode.CLAMP) }
        Canvas(bitmap).drawRect(0f, 0f, 400f, 400f, paint)
        val file = File(context.cacheDir, "$name.png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return "file://${file.absolutePath}"
    }

    private val covers get() = listOf(
        cover("b85-a", AColor.rgb(18, 40, 80), AColor.rgb(200, 40, 40)),
        cover("b85-b", AColor.rgb(60, 60, 60), AColor.rgb(190, 190, 150)),
        cover("b85-c", AColor.rgb(20, 80, 60), AColor.rgb(230, 200, 90)),
        cover("b85-d", AColor.rgb(90, 30, 90), AColor.rgb(240, 160, 200)),
    )

    private fun song(id: Int, title: String, album: Long, albumTitle: String, track: Int, disc: Int?, art: String?) = Song.emptySong().copy(
        id = "$id", libraryItemId = "item-$id", title = title, artist = "Synthetic Band", artistId = 1L,
        artists = listOf(ArtistRef(1L, "Synthetic Band", true)), album = albumTitle, albumId = album, trackNumber = track, discNumber = disc,
        duration = 190_000L + id * 3_000L, genre = "Ska", albumArtUriString = art,
    )

    @Composable
    private fun Shell(body: @Composable () -> Unit) {
        val view = LocalView.current
        SideEffect { hostView = view }
        DapTheme(baseTheme = DapBaseTheme.Graphite, accent = DapAccent.Sage) {
            CompositionLocalProvider(
                LocalDapBackNavigation provides DapBackAuthority(OnBackPressedDispatcher()),
                LocalPixelPlayerDarkTheme provides true,
            ) { Box(Modifier.fillMaxSize().background(Dap.background)) { body() } }
        }
    }

    private fun show(body: @Composable () -> Unit) {
        compose.setContent { Shell(body) }
        compose.waitForIdle()
        val statusPx = (24 * compose.density.density).toInt()
        compose.runOnUiThread {
            ViewCompat.dispatchApplyWindowInsets(
                hostView!!,
                WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, statusPx, 0, 0)).build(),
            )
        }
        compose.waitForIdle()
        // the image loader reads on its own threads
        Thread.sleep(2000)
        compose.waitForIdle()
    }

    // ── the genre page, as it lands ──────────────────────────────────────────────────────────────────

    @Test
    fun `genre page landing view`() {
        val art = covers
        val albums = (1..6).map { n ->
            GenreAlbum(n.toLong(), "Album $n", "Synthetic Band", art[n % art.size], 2000 + n, 8 - n)
        }
        val songs = (1..14).map { n -> song(n, "Song $n", (n % 6 + 1).toLong(), "Album ${n % 6 + 1}", n, null, art[n % art.size]) }
        val state = GenreDetailUiState(
            genre = Genre("ska", "Ska", songCount = songs.size),
            songs = songs, albums = albums,
            artists = listOf(GenreArtist(1, "Synthetic Band", 9, 6), GenreArtist(2, "Second Band", 3, 2), GenreArtist(3, "Third Band", 2, 1)),
            artwork = kotlinx.collections.immutable.persistentListOf(art[0], art[1], art[2]),
        )
        show {
            GenrePage(
                title = "Ska", state = state, currentSongId = null, isUnknownGenre = false,
                onBack = {}, onRetry = {}, onPlay = {}, onShuffle = {}, onQuickFill = {}, onPlaySong = {}, onMoreSong = {},
            )
        }
        B33Renders.saveAs(compose, "genre-landing-${B33Renders.prefix}")
    }

    // ── the album page ───────────────────────────────────────────────────────────────────────────────

    private fun albumPage(songs: List<Song>, playingId: String?, albumTitle: String) {
        val art = covers[0]
        val player = mockk<PlayerViewModel>(relaxed = true).also {
            every { it.sheetState } returns MutableStateFlow(com.lostf1sh.pixelplayeross.presentation.viewmodel.PlayerSheetState.COLLAPSED)
            every { it.stablePlayerState } returns MutableStateFlow(StablePlayerState(currentSong = songs.firstOrNull { s -> s.id == playingId }, isPlaying = playingId != null))
            every { it.favoriteSongIds } returns MutableStateFlow(emptySet())
            every { it.navBarCompactMode } returns MutableStateFlow(false)
            every { it.selectedSongForInfo } returns MutableStateFlow(null)
            every { it.themeStateHolder } returns mockk<ThemeStateHolder>(relaxed = true).also { holder ->
                every { holder.getAlbumColorSchemeFlow(any(), any()) } returns MutableStateFlow(null)
            }
        }
        val viewModel = mockk<AlbumDetailViewModel>(relaxed = true)
        every { viewModel.uiState } returns MutableStateFlow(
            AlbumDetailUiState(album = Album(id = 1L, title = albumTitle, artist = "Synthetic Band", year = 2018, dateAdded = 0L, albumArtUriString = art, songCount = songs.size), songs = songs)
        )
        every { viewModel.about } returns MutableStateFlow(MusicInfoAboutState())
        val infoActions = mockk<com.lostf1sh.pixelplayeross.presentation.viewmodel.MusicInfoActionsViewModel>(relaxed = true).also { actions ->
            every { actions.result } returns MutableStateFlow<com.lostf1sh.pixelplayeross.presentation.viewmodel.MusicInfoActionResult?>(null)
        }
        show {
            AlbumDetailScreen(
                albumId = "1", navController = rememberNavController(), playerViewModel = player,
                viewModel = viewModel, playlistViewModel = mockk<PlaylistViewModel>(relaxed = true), infoActions = infoActions,
            )
        }
    }

    private fun scrollDown() {
        compose.onRoot().performTouchInput { swipeUp(startY = bottom * 0.85f, endY = top + 120f, durationMillis = 400) }
        compose.waitForIdle()
        Thread.sleep(600)
        compose.waitForIdle()
    }

    /** One disc, 12 tracks: track 3 is playing, track 5 has no number in its file. */
    private fun oneDisc(): List<Song> = (1..12).map { n ->
        song(n, "Track title $n", 1L, "Synthetic Album", if (n == 5) 0 else n, null, covers[0])
    }

    /** Two discs of six tracks; the second disc's numbers restart at 1 and the file keeps its disc in the tag. */
    private fun twoDiscs(): List<Song> = (1..12).map { n ->
        val disc = if (n <= 6) 1 else 2
        val track = if (n <= 6) n else n - 6
        song(n, "Track title $n", 1L, "Two Disc Album", track, disc, covers[0])
    }

    @Test
    fun `album page one disc, top`() {
        albumPage(oneDisc(), playingId = "3", albumTitle = "Synthetic Album")
        B33Renders.saveAs(compose, "album-one-disc-top-${B33Renders.prefix}")
    }

    @Test
    fun `album page one disc, scrolled`() {
        albumPage(oneDisc(), playingId = "3", albumTitle = "Synthetic Album")
        scrollDown()
        B33Renders.saveAs(compose, "album-one-disc-scrolled-${B33Renders.prefix}")
    }

    @Test
    fun `album page two discs, scrolled`() {
        albumPage(twoDiscs(), playingId = null, albumTitle = "Two Disc Album")
        scrollDown()
        B33Renders.saveAs(compose, "album-two-discs-scrolled-${B33Renders.prefix}")
    }
}
