package com.lostf1sh.pixelplayeross.presentation.screens

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.lostf1sh.pixelplayeross.R
import com.lostf1sh.pixelplayeross.data.model.Song
import com.lostf1sh.pixelplayeross.presentation.components.subcomps.AlbumSongListStartPadding
import com.lostf1sh.pixelplayeross.presentation.components.subcomps.AlbumTrackNumberRowStartPadding
import com.lostf1sh.pixelplayeross.presentation.components.subcomps.TrackNumberPlayingTag
import com.lostf1sh.pixelplayeross.presentation.components.subcomps.trackNumberInDisc
import com.lostf1sh.pixelplayeross.presentation.viewmodel.StablePlayerState
import com.lostf1sh.pixelplayeross.ui.ds.Dap
import com.lostf1sh.pixelplayeross.ui.ds.DapAccent
import com.lostf1sh.pixelplayeross.ui.ds.DapBaseTheme
import com.lostf1sh.pixelplayeross.ui.ds.DapSpacing
import com.lostf1sh.pixelplayeross.ui.ds.DapTheme
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * B85 B: the album page's rows show the track number within the disc where the cover would be (the playing indicator instead while the row
 * plays; an empty slot when the file has no number), with a "Track N" description first for a screen reader. Every other list keeps its covers.
 * B85-fix1: that slot starts on the page's left gutter (the number is left-aligned in it), the title follows, the "..." button stays.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w360dp-h805dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class B85AlbumTrackNumberTest {
    @get:Rule val compose = createComposeRule()

    private val context get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun song(n: Int, title: String, track: Int, disc: Int? = null) =
        Song.emptySong().copy(id = "$n", title = title, artist = "Artist", trackNumber = track, discNumber = disc, duration = 200_000L)

    private fun show(playing: String? = null, isPlaying: Boolean = true, rows: @androidx.compose.runtime.Composable (LibraryPlaybackStates) -> Unit) {
        compose.setContent {
            DapTheme(darkTheme = true, baseTheme = DapBaseTheme.Graphite, accent = DapAccent.Sage) {
                val states = androidx.compose.runtime.remember { LibraryPlaybackStates(mutableStateOf(StablePlayerState(currentSong = playing?.let { id -> Song.emptySong().copy(id = id) }, isPlaying = isPlaying))) }
                Column(Modifier.fillMaxSize().background(Dap.background)) { rows(states) }
            }
        }
        compose.waitForIdle()
    }

    @androidx.compose.runtime.Composable
    private fun AlbumRow(song: Song, states: LibraryPlaybackStates, numbers: Boolean = true) =
        LibraryPlaybackAwareSongItem(song = song, playback = states, showAlbumArt = false, showTrackNumber = numbers, onMoreOptionsClick = {}, onClick = {})

    // the playing row's title is a marquee: two copies of the text, both at the same left
    private fun left(text: String) = compose.onAllNodes(hasText(text), useUnmergedTree = true)[0].fetchSemanticsNode().boundsInRoot.left

    // ── which number a row shows ─────────────────────────────────────────────────────────────────────

    @Test
    fun `the number is the track within its disc, however the file stores it`() {
        assertThat(trackNumberInDisc(song(1, "a", 3))).isEqualTo(3)
        assertThat(trackNumberInDisc(song(1, "a", 3, disc = 2))).isEqualTo(3)
        // a value that still carries its disc (disc * 1000 + track) is unpacked, never printed as "1012"
        assertThat(trackNumberInDisc(song(1, "a", 1012))).isEqualTo(12)
        assertThat(trackNumberInDisc(song(1, "a", 2005, disc = 2))).isEqualTo(5)
        // no number in the file
        assertThat(trackNumberInDisc(song(1, "a", 0))).isNull()
        assertThat(trackNumberInDisc(song(1, "a", -1))).isNull()
        assertThat(trackNumberInDisc(song(1, "a", 0, disc = 2))).isNull()
        assertThat(trackNumberInDisc(song(1, "a", 1000))).isNull()
    }

    @Test
    fun `a row shows its number, and a disc-encoded one shows the track`() {
        show { states ->
            AlbumRow(song(1, "First", 7), states)
            AlbumRow(song(2, "Second", 2005, disc = 2), states)
        }
        compose.onNodeWithText("7", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("5", useUnmergedTree = true).assertExists()
        assertThat(compose.onAllNodes(hasText("2005"), useUnmergedTree = true).fetchSemanticsNodes()).isEmpty()
    }

    @Test
    fun `a file with no number leaves an empty slot, and the titles still line up`() {
        show { states ->
            AlbumRow(song(1, "Numbered", 4), states)
            AlbumRow(song(2, "Unnumbered", 0), states)
        }
        compose.onNodeWithText("4", useUnmergedTree = true).assertExists()
        assertThat(compose.onAllNodes(hasText("0"), useUnmergedTree = true).fetchSemanticsNodes()).isEmpty()
        assertThat(left("Unnumbered")).isEqualTo(left("Numbered"))
    }

    // ── B85-fix1: the row's content starts on the page's left gutter ─────────────────────────────────

    private fun dp(v: Float) = with(compose.density) { v.dp.toPx() }

    private fun moreBounds(title: String) =
        compose.onNode(hasContentDescription(context.getString(R.string.presentation_batch_g_list_cd_more_for_title, title)), useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot

    /** The album page's list: its rows begin [AlbumSongListStartPadding] from the screen edge, as the lazy column's content padding puts them. */
    @androidx.compose.runtime.Composable
    private fun AlbumList(content: @androidx.compose.runtime.Composable () -> Unit) =
        Column(Modifier.padding(start = AlbumSongListStartPadding, end = 16.dp)) { content() }

    @Test
    fun `the number's left edge is the page gutter, one digit or two, and the title follows the slot`() {
        show { states ->
            AlbumList {
                AlbumRow(song(1, "Nine", 9), states)
                AlbumRow(song(2, "Ten", 10), states)
                AlbumRow(song(3, "Hundred twelve", 112), states)
            }
        }
        val gutter = dp(DapSpacing.Gutter.value)
        listOf("9", "10", "112").forEach { n ->
            val number = compose.onNodeWithText(n, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            // 9 and 10 share their left edge, on the gutter (the header's title and artist start at the same x)
            assertThat(number.left).isWithin(dp(1f)).of(gutter)
        }
        // the slot is still 32 dp and 8 dp precede the title: the title moved left by the same 9 dp (it was at 16 + 13 + 32 + 8 = 69 dp)
        val title = compose.onNodeWithText("Nine", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertThat(title.left).isWithin(dp(1f)).of(dp(20f + 32f + 8f))
        assertThat(dp(69f) - title.left).isWithin(dp(1f)).of(dp(9f))
        assertThat(compose.onNodeWithText("112", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.right).isAtMost(title.left)
        // the lazy column's content padding is the constant the row inset is computed from
        assertThat(AlbumSongListStartPadding + AlbumTrackNumberRowStartPadding).isEqualTo(DapSpacing.Gutter)
    }

    @Test
    fun `the more button of an album row is where it was`() {
        show { states ->
            AlbumList {
                AlbumRow(song(1, "Numbered", 4), states)
                // the same row as before B85-fix1 would draw it: no number asked for, so the usual start padding
                AlbumRow(song(2, "Reference", 4), states, numbers = false)
            }
        }
        val more = moreBounds("Numbered")
        assertThat(more.right).isWithin(0.5f).of(moreBounds("Reference").right)
        assertThat(more.left).isWithin(0.5f).of(moreBounds("Reference").left)
        assertThat(more.width).isWithin(0.5f).of(dp(48f))
        // 16 dp of list padding + 13 dp of row padding from the right edge
        assertThat(more.right).isWithin(dp(1f)).of(dp(360f - 16f - 13f))
    }

    @Test
    fun `the playing indicator also starts on the gutter`() {
        show(playing = "2") { states ->
            AlbumList { AlbumRow(song(2, "Now playing", 2), states) }
        }
        val indicator = compose.onAllNodes(hasTestTag(TrackNumberPlayingTag), useUnmergedTree = true).fetchSemanticsNodes().single().boundsInRoot
        assertThat(indicator.left).isWithin(dp(1f)).of(dp(DapSpacing.Gutter.value))
    }

    @Test
    fun `a row of any other list keeps its inset`() {
        show { states ->
            AlbumList {
                // a list with covers, and a list without covers and without numbers: both as they were
                LibraryPlaybackAwareSongItem(song = song(1, "With cover", 3), playback = states, onMoreOptionsClick = {}, onClick = {})
                AlbumRow(song(2, "No cover", 3), states, numbers = false)
            }
        }
        // 16 (list) + 13 (row) + 4 (spacer) for the row without a cover
        assertThat(left("No cover")).isWithin(dp(1f)).of(dp(16f + 13f + 4f))
        // 16 + 13 + 50 (cover) + 14 for the row with one
        assertThat(left("With cover")).isWithin(dp(1f)).of(dp(16f + 13f + 50f + 14f))
    }

    // ── the playing row ──────────────────────────────────────────────────────────────────────────────

    @Test
    fun `the playing row shows the playing indicator in the slot instead of its number, and only that one`() {
        show(playing = "2") { states ->
            AlbumRow(song(1, "Before", 1), states)
            AlbumRow(song(2, "Now playing", 2), states)
            AlbumRow(song(3, "After", 3), states)
        }
        compose.onNodeWithText("1", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("3", useUnmergedTree = true).assertExists()
        assertThat(compose.onAllNodes(hasText("2"), useUnmergedTree = true).fetchSemanticsNodes()).isEmpty()
        val indicators = compose.onAllNodes(hasTestTag(TrackNumberPlayingTag), useUnmergedTree = true).fetchSemanticsNodes()
        assertThat(indicators).hasSize(1)
        // in the slot, left of the title, where the number would be
        assertThat(indicators.single().boundsInRoot.right).isAtMost(left("Now playing"))
        assertThat(left("Now playing")).isEqualTo(left("Before"))
    }

    @Test
    fun `a paused current row keeps its number`() {
        show(playing = "2", isPlaying = false) { states ->
            AlbumRow(song(2, "Paused here", 2), states)
        }
        compose.onNodeWithText("2", useUnmergedTree = true).assertExists()
        assertThat(compose.onAllNodes(hasTestTag(TrackNumberPlayingTag), useUnmergedTree = true).fetchSemanticsNodes()).isEmpty()
    }

    // ── what a screen reader hears ───────────────────────────────────────────────────────────────────

    @Test
    fun `the row reads Track N before its title`() {
        show { states -> AlbumRow(song(1, "Numbered", 7), states) }
        val row = compose.onNode(androidx.compose.ui.test.hasText("Numbered"), useUnmergedTree = false).fetchSemanticsNode()
        val descriptions = row.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        assertThat(descriptions).contains(context.getString(R.string.album_track_number_cd, 7))
        assertThat(context.getString(R.string.album_track_number_cd, 7)).isEqualTo("Track 7")
        // the number's own text is not read a second time
        val texts = row.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
        assertThat(texts).doesNotContain("7")
        assertThat(texts).contains("Numbered")
    }

    @Test
    fun `a row with no number says no track`() {
        show { states -> AlbumRow(song(1, "Unnumbered", 0), states) }
        val row = compose.onNode(androidx.compose.ui.test.hasText("Unnumbered")).fetchSemanticsNode()
        val descriptions = row.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        assertThat(descriptions.none { it.startsWith("Track") }).isTrue()
    }

    // ── nothing else changes ─────────────────────────────────────────────────────────────────────────

    @Test
    fun `a row that is not asked for the number shows none, with or without its cover`() {
        show { states ->
            AlbumRow(song(1, "Plain no cover", 9), states, numbers = false)
            LibraryPlaybackAwareSongItem(song = song(2, "With cover", 8), playback = states, onMoreOptionsClick = {}, onClick = {})
            // asked for the number, but the cover is shown: the cover stays, the number is not drawn
            LibraryPlaybackAwareSongItem(song = song(3, "Cover and flag", 6), playback = states, showTrackNumber = true, onMoreOptionsClick = {}, onClick = {})
        }
        listOf("9", "8", "6").forEach { assertThat(compose.onAllNodes(hasText(it), useUnmergedTree = true).fetchSemanticsNodes()).isEmpty() }
    }

    @Test
    fun `only the album page asks for the number`() {
        val main = File("src/main/java/com/lostf1sh/pixelplayeross")
        val callers = main.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { Regex("""showTrackNumber\s*=\s*true""").containsMatchIn(it.readText()) }
            .map { it.name }.toList()
        assertThat(callers).containsExactly("AlbumDetailScreen.kt")
    }
}
