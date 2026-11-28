package com.lostf1sh.pixelplayeross.presentation.components.player

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.lostf1sh.pixelplayeross.R
import com.lostf1sh.pixelplayeross.data.model.Lyrics
import com.lostf1sh.pixelplayeross.data.model.Song
import com.lostf1sh.pixelplayeross.data.model.SyncedLine
import com.lostf1sh.pixelplayeross.data.preferences.AlbumArtQuality
import com.lostf1sh.pixelplayeross.data.preferences.CarouselStyle
import com.lostf1sh.pixelplayeross.data.preferences.FullPlayerLoadingTweaks
import com.lostf1sh.pixelplayeross.data.preferences.LyricsMode
import com.lostf1sh.pixelplayeross.presentation.components.LocalMaterialTheme
import com.lostf1sh.pixelplayeross.presentation.components.subcomps.LyricsModeChoices
import com.lostf1sh.pixelplayeross.presentation.settings.AppearanceSettingsActions
import com.lostf1sh.pixelplayeross.presentation.settings.AppearanceSettingsScreen
import com.lostf1sh.pixelplayeross.presentation.settings.AppearanceSettingsState
import com.lostf1sh.pixelplayeross.presentation.viewmodel.LyricsSearchUiState
import com.lostf1sh.pixelplayeross.presentation.viewmodel.PlaybackAudioMetadata
import com.lostf1sh.pixelplayeross.presentation.viewmodel.PlayerSheetState
import com.lostf1sh.pixelplayeross.presentation.viewmodel.SettingsUiState
import com.lostf1sh.pixelplayeross.presentation.viewmodel.StablePlayerState
import com.lostf1sh.pixelplayeross.ui.ds.Dap
import com.lostf1sh.pixelplayeross.ui.ds.DapAccent
import com.lostf1sh.pixelplayeross.ui.ds.DapBaseTheme
import com.lostf1sh.pixelplayeross.ui.ds.DapTheme
import com.lostf1sh.pixelplayeross.ui.theme.DapAppearanceChoice
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = android.app.Application::class, qualifiers = "w360dp-h805dp-xxhdpi")
class B80LyricsModeAndPagerTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private fun s(id: Int) = context.getString(id)

    private val song = Song(
        id = "1",
        title = "Track One",
        artist = "Artist",
        artistId = 7L,
        album = "Album",
        albumId = 9L,
        path = "/m/1.flac",
        contentUriString = "content://1",
        albumArtUriString = null,
        duration = 200_000L,
        mimeType = "audio/flac",
        bitrate = 1000,
        sampleRate = 44100,
    )

    private val lyrics = Lyrics(
        synced = listOf(SyncedLine(1_000, "Line one"), SyncedLine(5_000, "Line two")),
    )

    private fun buildState(mode: LyricsMode): FullPlayerUiState = buildFullPlayerUiState(
        env = PlayerSheetEnv(
            loadingTweaks = FullPlayerLoadingTweaks(delayAll = false),
            isSheetDragGestureActive = false,
            currentSheetState = PlayerSheetState.EXPANDED,
            allowRealtimeUpdates = false,
            expansionFractionProvider = { 1f },
        ),
        song = song,
        queue = persistentListOf(song),
        queueSourceName = "All Songs",
        mediaItemIndex = 0,
        carouselStyle = CarouselStyle.NO_PEEK,
        artists = persistentListOf(),
        albumArtQuality = AlbumArtQuality.MEDIUM,
        audioMetadata = PlaybackAudioMetadata(mediaId = song.id, mimeType = "audio/flac", sampleRate = 44100),
        showFileInfo = true,
        isFavorite = false,
        isBuffering = false,
        isShuffleEnabled = false,
        repeatMode = Player.REPEAT_MODE_OFF,
        isPlayingProvider = { true },
        playWhenReadyProvider = { true },
        currentPositionProvider = { 10_000L },
        totalDurationProvider = { 200_000L },
        lyrics = PlayerLyricsState(
            searchState = LyricsSearchUiState.Idle,
            stablePlayerStateFlow = MutableStateFlow(
                StablePlayerState(
                    currentSong = song,
                    isPlaying = true,
                    totalDuration = 200_000L,
                    lyrics = lyrics,
                    lyricsResolveCompleted = true,
                )
            ),
            playbackPositionFlow = MutableStateFlow(1_500L),
            externalLyricsEnabled = true,
            lyricsSyncOffset = 0,
            immersiveLyricsEnabled = false,
            immersiveLyricsTimeout = 4000L,
            isImmersiveTemporarilyDisabled = false,
            isShuffleEnabled = false,
            repeatMode = Player.REPEAT_MODE_OFF,
            isFavorite = false,
            lyricsProvider = { lyrics },
            lyricsResolveCompletedProvider = { true },
            underCover = mode.showsLinesOnPlayer,
            mode = mode,
        ),
        isLandscape = false,
    )

    private fun runFor(ms: Long) {
        var elapsed = 0L
        while (elapsed < ms) {
            compose.mainClock.advanceTimeBy(100)
            compose.waitForIdle()
            elapsed += 100
        }
    }

    @Test
    fun switching_modes_from_sheet_with_lyrics_and_details_current_never_crashes() {
        var mode by mutableStateOf(LyricsMode.OVER_COVER)
        val changes = mutableListOf<LyricsMode>()
        val signal = PlayerPageSignal()
        val actions = object : FullPlayerActions by NoActions() {
            override fun onLyricsModeChange(mode: LyricsMode) {
                changes += mode
            }
        }
        compose.mainClock.autoAdvance = false
        compose.setContent {
            Box(Modifier.fillMaxSize().background(Dap.background)) {
                CompositionLocalProvider(
                    LocalMaterialTheme provides darkColorScheme(),
                    LocalPlayerPageSignal provides signal,
                ) {
                    FullPlayerScreen(
                        state = buildState(mode),
                        actions = actions,
                        pageSlots = PlayerPageSlots(menu = { Text("Menu") }, details = { Text("Details") }),
                        mountModalInputBridge = false,
                    )
                }
            }
        }
        compose.waitForIdle()

        // 1. Go to Lyrics page, open the sheet, switch to Full page.
        signal.openLyrics()
        runFor(1_500)
        assertThat(signal.page).isEqualTo(PlayerPage.LYRICS)

        signal.openLyricsModes()
        runFor(500)
        compose.onAllNodesWithText(s(R.string.lyrics_mode_over_cover)).assertCountEquals(1)
        compose.onAllNodesWithText(s(R.string.lyrics_mode_full_page)).assertCountEquals(1)
        compose.onAllNodesWithText("Off").assertCountEquals(0)

        compose.onNodeWithText(s(R.string.lyrics_mode_full_page)).performClick()
        runFor(500)
        mode = LyricsMode.FULL_PAGE
        runFor(500)
        assertThat(changes).containsExactly(LyricsMode.FULL_PAGE)

        // 2. Go to Details page, open the sheet, switch back to Over the cover.
        signal.openDetails()
        runFor(1_500)
        assertThat(signal.page).isEqualTo(PlayerPage.DETAILS)

        signal.openLyricsModes()
        runFor(500)
        compose.onNodeWithText(s(R.string.lyrics_mode_over_cover)).performClick()
        runFor(500)
        mode = LyricsMode.OVER_COVER
        runFor(500)
        assertThat(changes).containsExactly(LyricsMode.FULL_PAGE, LyricsMode.OVER_COVER).inOrder()
    }

    @Test
    fun shrinking_page_list_while_details_or_lyrics_current_never_crashes() {
        var pages by mutableStateOf<List<PlayerPage>>(PlayerPage.entries)
        val signal = PlayerPageSignal()
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val pagesState = rememberPlayerPagesState(pages = pages)
            Box(Modifier.fillMaxSize().background(Dap.background)) {
                CompositionLocalProvider(
                    LocalMaterialTheme provides darkColorScheme(),
                    LocalPlayerPageSignal provides signal,
                ) {
                    FullPlayerScreen(
                        state = buildState(LyricsMode.FULL_PAGE),
                        actions = NoActions(),
                        pageSlots = PlayerPageSlots(menu = { Text("Menu") }, details = { Text("Details") }),
                        mountModalInputBridge = false,
                        pagesOverride = pagesState,
                    )
                }
            }
        }
        compose.waitForIdle()

        // Shrink while Details (index 3) is current.
        signal.openDetails()
        runFor(1_500)
        assertThat(signal.page).isEqualTo(PlayerPage.DETAILS)
        pages = PlayerPage.entries - PlayerPage.LYRICS
        runFor(500)
        assertThat(signal.page).isEqualTo(PlayerPage.PLAYER)

        // Expand back, move to Lyrics (index 2), shrink again.
        pages = PlayerPage.entries
        runFor(500)
        signal.openLyrics()
        runFor(1_500)
        assertThat(signal.page).isEqualTo(PlayerPage.LYRICS)
        pages = PlayerPage.entries - PlayerPage.LYRICS
        runFor(500)
        assertThat(signal.page).isEqualTo(PlayerPage.PLAYER)
    }

    @Test
    fun lyrics_mode_sheet_and_appearance_setting_expose_exactly_two_choices() {
        assertThat(LyricsMode.entries).containsExactly(LyricsMode.OVER_COVER, LyricsMode.FULL_PAGE).inOrder()

        var mode by mutableStateOf(LyricsMode.OVER_COVER)
        val noAppearanceActions = object : AppearanceSettingsActions {
            override fun onAppLanguageChange(value: String) {}
            override fun onAccentChange(value: DapAccent) {}
            override fun onAppColorSourceChange(value: String) {}
            override fun onCoverThemeChoiceChange(value: String) {}
            override fun onPlayerThemePreferenceChange(value: String) {}
            override fun onShowBookmarkButtonChange(value: Boolean) {}
            override fun onShowPlayerFileInfoChange(value: Boolean) {}
            override fun onAlbumArtQualityChange(value: AlbumArtQuality) {}
            override fun onLaunchTabChange(value: String) {}
            override fun onLibraryNavigationModeChange(value: String) {}
            override fun onThemeChoiceChange(choice: DapAppearanceChoice) {}
            override fun onOpenPaletteStyle() {}
            override fun onCoverGlassMovingChange(value: Boolean) {}
            override fun onLyricsModeChange(value: LyricsMode) {}
            override fun onImmersiveLyricsEnabledChange(value: Boolean) {}
            override fun onImmersiveLyricsTimeoutChange(value: Long) {}
            override fun onLyricsAlignmentChange(value: String) {}
            override fun onShowLyricsTranslationChange(value: Boolean) {}
            override fun onShowLyricsRomanizationChange(value: Boolean) {}
            override fun onUseAnimatedLyricsChange(value: Boolean) {}
            override fun onAnimatedLyricsBlurEnabledChange(value: Boolean) {}
            override fun onAnimatedLyricsBlurStrengthChange(value: Float) {}
            override fun onDapLockScreenEnabledChange(value: Boolean) {}
        }

        compose.setContent {
            DapTheme(baseTheme = DapBaseTheme.Graphite, accent = DapAccent.Sage) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    Box(androidx.compose.ui.Modifier.testTag("lyrics-mode-sheet-choices")) {
                        LyricsModeChoices(mode = mode, onSelect = { mode = it })
                    }
                    AppearanceSettingsScreen(
                        state = AppearanceSettingsState.from(SettingsUiState(lyricsMode = mode)),
                        actions = noAppearanceActions,
                    )
                }
            }
        }
        compose.waitForIdle()

        val radioButtons = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton) and
            androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.hasTestTag("lyrics-mode-sheet-choices"))
        compose.onAllNodes(radioButtons).assertCountEquals(2)
        compose.onAllNodesWithText(s(R.string.lyrics_mode_full_page)).assertCountEquals(1)
        compose.onAllNodesWithText("Off").assertCountEquals(0)

        // Appearance row reflects mode change and has no Off choice.
        compose.onNodeWithText(s(R.string.lyrics_mode_full_page)).performClick()
        compose.waitForIdle()
        assertThat(mode).isEqualTo(LyricsMode.FULL_PAGE)
        compose.onNodeWithText(s(R.string.lyrics_mode_desc)).performScrollTo().assertExists()
        compose.onAllNodesWithText(s(R.string.lyrics_mode_full_page)).assertCountEquals(2)
        compose.onAllNodesWithText("Off").assertCountEquals(0)
    }
}
