package com.lostf1sh.pixelplayeross.presentation.components

import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.google.common.truth.Truth.assertThat
import com.lostf1sh.pixelplayeross.data.model.SyncedLine
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, qualifiers = "w360dp-h805dp-xhdpi")
class B83SyncedLyricsRecompositionTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun ticksWithinSameLine_doNotRecomposeSyncedLyricsList_whileLineAdvanceAndOverrideWork() {
        val positionFlow = MutableStateFlow(0L)
        var overrideMs by mutableStateOf<Long?>(null)
        val lines = List(20) { index ->
            SyncedLine(time = index * 3_000, line = "Lyric line number $index")
        }.toImmutableList()

        var listContentExecutions = 0

        compose.setContent {
            MaterialTheme {
                SyncedLyricsList(
                    lines = lines,
                    listState = rememberLazyListState(),
                    playbackPositionFlow = positionFlow,
                    lyricsSyncOffset = 0,
                    positionOverrideMs = overrideMs,
                    accentColor = Color.Cyan,
                    textStyle = MaterialTheme.typography.titleLarge,
                    onLineClick = {},
                    highlightZoneFraction = 0.08f,
                    highlightOffsetDp = 32.dp,
                    autoscrollAnimationSpec = tween(300),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(0.dp),
                    footer = {
                        listContentExecutions++
                    }
                )
            }
        }

        compose.waitForIdle()
        val initialExecutions = listContentExecutions
        assertThat(initialExecutions).isAtLeast(1)

        // Feed 20 position ticks within line 0 (0..2000 ms)
        for (tick in 1..20) {
            positionFlow.value = tick * 100L
            compose.waitForIdle()
        }

        // LazyColumn content must NOT re-execute on every tick within the same line
        assertThat(listContentExecutions).isEqualTo(initialExecutions)

        // Advancing into a later line must update currentLineIndex and auto-scroll it into view
        positionFlow.value = 30_500L
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_500)
        compose.waitForIdle()
        compose.onNodeWithTag("synced_line_30000").assertIsDisplayed()

        // positionOverrideMs must still update highlight/scroll immediately
        overrideMs = 54_200L
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_500)
        compose.waitForIdle()
        compose.onNodeWithTag("synced_line_54000").assertIsDisplayed()
    }
}
