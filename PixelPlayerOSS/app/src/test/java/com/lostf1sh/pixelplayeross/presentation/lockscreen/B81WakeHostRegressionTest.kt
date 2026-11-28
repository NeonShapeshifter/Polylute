package com.lostf1sh.pixelplayeross.presentation.lockscreen

import android.app.Application
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.os.SystemClock
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertIsDisplayed
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.lostf1sh.pixelplayeross.data.stats.Kit
import com.lostf1sh.pixelplayeross.presentation.viewmodel.StablePlayerState
import com.lostf1sh.pixelplayeross.ui.ds.DapTheme
import java.time.Duration
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import timber.log.Timber

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class B81WakeHostRegressionTest {
    @get:Rule val compose = createComposeRule()

    private val cover = CoverSignal()
    private val visible = mutableStateOf(false)
    private lateinit var view: View
    private lateinit var context: Context
    private lateinit var receiver: BroadcastReceiver
    private lateinit var coveredLifecycle: Lifecycle
    private val trace = object : Timber.DebugTree() {
        override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
            if (tag == "DapLockScreen") println(message)
        }
    }

    @Before fun attachTrace() = Timber.plant(trace)
    @After fun detachTrace() = Timber.uproot(trace)

    private fun mount(suppressed: Boolean = false) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            view = LocalView.current
            context = LocalContext.current
            DapTheme {
                Box(Modifier.fillMaxSize()) {
                    FreezeWhileCovered(
                        frozen = visible.value,
                        hidden = visible.value || cover.covered,
                        modifier = Modifier.fillMaxSize(),
                        cover = cover,
                    ) {
                        coveredLifecycle = LocalLifecycleOwner.current.lifecycle
                        Text("Synthetic player")
                    }
                    DapLockScreenHost(
                        state = StablePlayerState(currentSong = Kit.song(1)),
                        enabled = true,
                        dedicated = true,
                        currentSongPresent = { true },
                        currentPositionProvider = { 0L },
                        onPrevious = {},
                        onPlayPause = {},
                        onNext = {},
                        onToggleShuffle = {},
                        onToggleRepeat = {},
                        outputLine = null,
                        batteryPercent = null,
                        onSurfaceVisibleChange = { visible.value = it },
                        cover = cover,
                        systemKeyguardSuppressed = { suppressed },
                    )
                }
            }
        }
        compose.mainClock.advanceTimeByFrame()
        val app = ApplicationProvider.getApplicationContext<Application>()
        receiver = shadowOf(app).getReceiversForIntent(Intent(Intent.ACTION_SCREEN_OFF))
            .single { it.javaClass.name.contains("DapLockScreenHost") }
    }

    private fun setRetainedFocus(focused: Boolean) {
        // Set the state read by View.hasWindowFocus without firing a window focus callback.
        val attachInfo = ReflectionHelpers.getField<Any>(view, "mAttachInfo")
        ReflectionHelpers.setField(attachInfo, "mHasWindowFocus", focused)
        assertThat(view.hasWindowFocus()).isEqualTo(focused)
    }

    private fun screen(interactive: Boolean) {
        shadowOf(context.getSystemService(PowerManager::class.java)).setIsInteractive(interactive)
        val action = if (interactive) Intent.ACTION_SCREEN_ON else Intent.ACTION_SCREEN_OFF
        receiver.onReceive(context, Intent(action))
    }

    private fun advance(ms: Long) {
        // Move the Android and Compose clocks together so a delay registered by a new
        // composition cannot see Android jump past most of its interval in one step.
        var remaining = ms
        while (remaining > 0) {
            val slice = minOf(remaining, 16L)
            compose.runOnIdle { ShadowSystemClock.advanceBy(Duration.ofMillis(slice)) }
            compose.mainClock.advanceTimeBy(slice, ignoreFrameDuration = true)
            remaining -= slice
        }
    }

    private fun wakeWithKeyguard(focused: Boolean) {
        setRetainedFocus(focused)
        shadowOf(context.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true)
        screen(interactive = false)
        assertThat(cover.covered).isTrue()
        assertThat(coveredLifecycle.currentState).isEqualTo(Lifecycle.State.CREATED)

        ShadowSystemClock.advanceBy(Duration.ofMillis(248))
        screen(interactive = true)
        assertThat(cover.covered).isTrue()
    }

    @Test
    fun `screen on resolves in dedicated mode with retained focus and a stale lock report`() {
        mount(suppressed = true)
        compose.runOnIdle { wakeWithKeyguard(focused = true) }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        compose.runOnIdle {
            assertThat(visible.value).isTrue()
            assertThat(cover.covered).isTrue()
        }
    }

    @Test
    fun `an unfocused wake waits beyond the handoff and shows on real focus after unlock`() {
        mount()
        compose.runOnIdle { wakeWithKeyguard(focused = false) }
        advance(1_500)
        compose.runOnIdle {
            assertThat(cover.covered).isTrue()
            assertThat(visible.value).isFalse()
            shadowOf(context.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(false)
            setRetainedFocus(true)
            ReflectionHelpers.callInstanceMethod<Unit>(
                view.viewTreeObserver,
                "dispatchOnWindowFocusChange",
                ClassParameter.from(Boolean::class.javaPrimitiveType, true),
            )
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        compose.runOnIdle { assertThat(visible.value).isTrue() }
    }

    @Test
    fun `focused wake restores the player when the system reading never clears`() {
        mount()
        compose.onNodeWithText("Synthetic player").assertIsDisplayed()
        compose.runOnIdle { wakeWithKeyguard(focused = true) }
        val wokeAt = SystemClock.elapsedRealtime()
        advance(100)
        compose.runOnIdle { assertThat(cover.covered).isTrue() }
        advance(650)
        compose.runOnIdle {
            // The exact 699–700 ms transition is pinned by the pure policy test.
            assertThat(SystemClock.elapsedRealtime() - wokeAt).isLessThan(2_000L)
            assertThat(cover.covered).isFalse()
            assertThat(coveredLifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)).isTrue()
            assertThat(visible.value).isFalse()
        }
        compose.onNodeWithText("Synthetic player").assertIsDisplayed()

        // A late unlock broadcast cannot raise the surface after the player is usable again.
        compose.runOnIdle {
            shadowOf(context.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(false)
            receiver.onReceive(context, Intent(Intent.ACTION_USER_PRESENT))
        }
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle { assertThat(visible.value).isFalse() }
    }
}
