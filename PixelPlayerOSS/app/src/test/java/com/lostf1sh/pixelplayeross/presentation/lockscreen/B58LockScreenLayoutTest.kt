package com.lostf1sh.pixelplayeross.presentation.lockscreen

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.google.common.truth.Truth.assertThat
import com.lostf1sh.pixelplayeross.R
import com.lostf1sh.pixelplayeross.data.model.Song
import com.lostf1sh.pixelplayeross.presentation.B58Renders
import com.lostf1sh.pixelplayeross.ui.ds.DapPalette
import com.lostf1sh.pixelplayeross.ui.ds.LocalDapPalette
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * B58 7 (#77): the DAP lock screen with a smaller clock, higher, and a bigger cover, at the HONOR's 720 x 1610 px (360 x 805 dp, xhdpi). Written against the screen's public composable only
 * (the clock and the cover are found by what they show), so the same file runs in the tree as it was and writes the "before" PNGs. The rules of B22/B25 (flick, wake window, freeze under
 * lock, sleep) are in their own tests, which run unchanged.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = android.app.Application::class, qualifiers = "w360dp-h805dp-xhdpi")
class B58LockScreenLayoutTest {
    @get:Rule val compose = createComposeRule()

    private val context get() = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
    private val song = Song(
        id = "1", title = "La Costa Del Silencio", artist = "Artist One", artistId = 7L, album = "Album One", albumId = 9L, path = "/m/1.flac",
        contentUriString = "content://1", albumArtUriString = null, duration = 280_000L, mimeType = "audio/flac", bitrate = 1003, sampleRate = 44100,
    )

    private fun show(
        palette: DapPalette,
        displayedSong: () -> Song = { song },
        modifier: Modifier = Modifier,
    ) {
        compose.setContent {
            CompositionLocalProvider(LocalDapPalette provides palette) {
                DapLockScreen(
                    song = displayedSong(), isPlaying = true, isShuffleEnabled = false, repeatMode = androidx.media3.common.Player.REPEAT_MODE_ALL,
                    currentPositionProvider = { 180_000L }, totalDuration = 280_000L,
                    outputLine = "SNOWSKY Melody", outputDetails = "USB Direct · 16 bits · 44,1 kHz", outputUntouched = true, batteryPercent = 33,
                    onPrevious = {}, onPlayPause = {}, onNext = {}, onToggleShuffle = {}, onToggleRepeat = {}, onDismiss = {}, onRevealingChange = {},
                    modifier = modifier,
                )
            }
        }
        compose.waitForIdle()
    }

    /** dp of a px value at the test's density (xhdpi = 2). */
    private fun dp(px: Float) = px / 2f

    /** The clock's time and the cover's square, by the tags the screen puts on them (the "before" copy gets the same two tags and nothing else). */
    private fun clockBounds() = compose.onNodeWithTag("lock_clock").fetchSemanticsNode().boundsInRoot

    private fun coverBounds() = compose.onNodeWithTag("lock_cover").fetchSemanticsNode().boundsInRoot

    @Test fun the_clock_is_smaller_and_higher_and_the_cover_bigger_in_the_dark() {
        show(DapPalette.Graphite)
        check()
        B58Renders.save(compose, "lock-screen-dark")
    }

    @Test fun the_clock_is_smaller_and_higher_and_the_cover_bigger_in_the_light() {
        show(DapPalette.Light)
        check()
        B58Renders.save(compose, "lock-screen-light")
    }

    private fun check() {
        val clock = clockBounds()
        val cover = coverBounds()
        println("B58 lock layout [${B58Renders.phase}] clock top=${dp(clock.top)}dp height=${dp(clock.height)}dp, cover ${dp(cover.width)}x${dp(cover.height)}dp at top=${dp(cover.top)}dp")
        // before: the clock started 48 dp down and was 64 sp (a line about 64 dp tall); the cover was 216 dp square
        if (B58Renders.phase == "after") {
            assertThat(dp(clock.top)).isAtMost(20f)
            assertThat(dp(clock.height)).isAtMost(62f)
            // Nearly edge to edge, with an 8 dp inset on each side (no system bars in this test, so 344 dp on the HONOR's 360 dp width).
            assertThat(dp(cover.width)).isAtLeast(330f)
            assertThat(dp(cover.width)).isAtMost(344.5f)
            assertThat(cover.width).isWithin(1f).of(cover.height)
        }
        // whatever the size: the cover is square, centred, below the clock and wholly on the screen
        assertThat(cover.top).isAtLeast(clock.bottom)
        assertThat(cover.left).isAtLeast(0f)
        assertThat(cover.right).isAtMost(720f)
        assertThat(cover.bottom).isAtMost(1610f)
        assertThat((cover.left + cover.right) / 2f).isWithin(2f).of(360f)
    }

    @Test fun nothing_else_is_pushed_out_the_title_the_controls_and_the_way_out_are_still_on_the_screen() {
        show(DapPalette.Graphite)
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        listOf(
            compose.onNodeWithText(song.title),
            compose.onNodeWithContentDescription(context.getString(R.string.lock_screen_open_app)),
        ).forEach { node ->
            val b = node.fetchSemanticsNode().boundsInRoot
            assertThat(b.bottom).isAtMost(root.bottom)
            assertThat(b.top).isAtLeast(coverBounds().bottom)
        }
    }

    @Test fun progress_stays_close_to_the_artist_without_resizing_the_cover_on_the_honor() {
        val track = mutableStateOf(song)
        show(DapPalette.Graphite, { track.value }, Modifier.padding(top = 36.dp))
        val shortTitleCover = coverBounds()
        val gapAfterShortTitle = artistToProgressGap()
        val longTitle = "Flower In A Hurricane (feat. Tame Impala, SZA, King Gizzard and the Lizard Wizard)"

        compose.runOnIdle { track.value = song.copy(title = longTitle) }

        assertThat(coverBounds()).isEqualTo(shortTitleCover)
        assertThat(dp(shortTitleCover.width)).isAtLeast(332f)
        assertThat(gapAfterShortTitle).isWithin(1f).of(16f)
        assertThat(artistToProgressGap()).isWithin(1f).of(gapAfterShortTitle)
        assertThat(compose.onNodeWithText(longTitle).fetchSemanticsNode().boundsInRoot.top)
            .isAtLeast(shortTitleCover.bottom)
    }

    /** The cover is 344 dp wide on the HONOR's 360 x 805 dp when the other blocks leave room for it (the header comment of DapLockScreen says so). */
    @Test fun the_cover_is_344_dp_on_the_honor() {
        show(DapPalette.Graphite)
        assertThat(dp(coverBounds().width)).isWithin(0.5f).of(344f)
    }

    private val oneLineTitle = "La Costa Del Silencio"
    private val twoLineTitle = "Nocturne For A Quiet Evening By The Frozen Lake Near The Old Mill"
    private val longTitle = "Flower In A Hurricane (feat. Tame Impala, SZA, King Gizzard and the Lizard Wizard) - Live At The Quiet Lake, Extended Version"

    /** What owner 11-30 asked to hold still: play/pause, next, previous and the progress line. */
    private fun controlBounds(): Map<String, androidx.compose.ui.geometry.Rect> = mapOf(
        "playPause" to context.getString(R.string.cd_pause),
        "next" to context.getString(R.string.lock_transport_next),
        "previous" to context.getString(R.string.lock_transport_previous),
        "progress" to context.getString(R.string.cd_playback_position),
    ).mapValues { (_, description) -> compose.onNodeWithContentDescription(description).fetchSemanticsNode().boundsInRoot }

    @Test fun the_controls_and_the_cover_stay_put_whatever_the_title_and_the_text_moves() {
        val track = mutableStateOf(song.copy(title = oneLineTitle))
        show(DapPalette.Graphite, { track.value })
        val cover = coverBounds()
        val controls = controlBounds()
        val gap = artistToProgressGap()
        val titleHeights = mutableMapOf(oneLineTitle to titleBounds(oneLineTitle).height)
        val titleTops = mutableMapOf(oneLineTitle to titleBounds(oneLineTitle).top)

        for (title in listOf(twoLineTitle, longTitle)) {
            compose.runOnIdle { track.value = song.copy(title = title) }
            assertThat(coverBounds()).isEqualTo(cover)
            assertThat(controlBounds()).isEqualTo(controls)
            // the artist keeps its distance above the progress line (16 dp), whatever the title
            assertThat(artistToProgressGap()).isWithin(0.5f).of(gap)
            titleHeights[title] = titleBounds(title).height
            titleTops[title] = titleBounds(title).top
        }
        // the cases are what they claim to be: one line is shorter than two, and a title of 3+ lines ends at two (ellipsized)
        assertThat(titleHeights[twoLineTitle]!!).isGreaterThan(titleHeights[oneLineTitle]!! * 1.5f)
        assertThat(titleHeights[longTitle]!!).isWithin(1f).of(titleHeights[twoLineTitle]!!)
        // the text is aligned to the bottom of its room: a short title starts lower, and its spare room is above it, under the cover
        assertThat(titleTops[oneLineTitle]!!).isGreaterThan(titleTops[twoLineTitle]!!)
        assertThat(titleTops[oneLineTitle]!! - cover.bottom).isGreaterThan(titleTops[twoLineTitle]!! - cover.bottom)
    }

    @Test fun a_song_without_an_artist_follows_the_same_rule() {
        val track = mutableStateOf(song)
        show(DapPalette.Graphite, { track.value })
        val cover = coverBounds()
        val controls = controlBounds()

        compose.runOnIdle { track.value = song.copy(artist = "", title = twoLineTitle) }

        assertThat(coverBounds()).isEqualTo(cover)
        assertThat(controlBounds()).isEqualTo(controls)
        // with no artist the title's last line is the one that sits above the progress line
        val title = titleBounds(twoLineTitle)
        assertThat(dp(controls.getValue("progress").top - title.bottom)).isWithin(1f).of(16f)
    }

    private fun titleBounds(title: String) = compose.onNodeWithText(title).fetchSemanticsNode().boundsInRoot

    private fun artistToProgressGap(): Float {
        val artist = compose.onNodeWithText(song.artist).fetchSemanticsNode().boundsInRoot
        val progress = compose.onNodeWithContentDescription(context.getString(R.string.cd_playback_position))
            .fetchSemanticsNode().boundsInRoot
        return dp(progress.top - artist.bottom)
    }
}
