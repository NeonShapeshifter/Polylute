package com.lostf1sh.pixelplayeross.presentation

import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.BatteryManager
import androidx.activity.OnBackPressedDispatcher
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.navigation.NavController
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.lostf1sh.pixelplayeross.data.model.Song
import com.lostf1sh.pixelplayeross.dap.mode.EffectiveProductMode
import com.lostf1sh.pixelplayeross.dap.mode.ProductModeRequest
import com.lostf1sh.pixelplayeross.dap.mode.ProductModeState
import com.lostf1sh.pixelplayeross.presentation.lockscreen.DapLockScreen
import com.lostf1sh.pixelplayeross.presentation.navigation.DapBackAuthority
import com.lostf1sh.pixelplayeross.presentation.navigation.LocalDapBackNavigation
import com.lostf1sh.pixelplayeross.presentation.screens.SettingsScreen
import com.lostf1sh.pixelplayeross.presentation.settings.HomeModeState
import com.lostf1sh.pixelplayeross.presentation.viewmodel.DeviceControlUiState
import com.lostf1sh.pixelplayeross.presentation.viewmodel.DeviceControlViewModel
import com.lostf1sh.pixelplayeross.presentation.viewmodel.ProductModeViewModel
import com.lostf1sh.pixelplayeross.ui.ds.DapAccent
import com.lostf1sh.pixelplayeross.ui.ds.DapBaseTheme
import com.lostf1sh.pixelplayeross.ui.ds.DapTheme
import com.lostf1sh.pixelplayeross.ui.glass.B42Renders
import io.mockk.every
import io.mockk.mockk
import io.mockk.unmockkAll
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * FRONT-FIX: the renders for the owner's review, at the HONOR's 720 x 1610 px (360 x 805 dp, xhdpi), over made-up songs (no private data).
 *
 * Saved under `FRONT_FIX_RENDERS` (default `build/test-artifacts/FrontFix/renders`) as `<name>-after.png`; the same file run in the scratch copy of the tree as it was
 * (11-29, a path containing `FrontFix-before`, or `FRONT_FIX_PHASE=before`) writes `<name>-before.png`. When both exist, the "after" run writes `<name>-compare.png`
 * (before left, after right).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "es-w360dp-h805dp-xhdpi")
class FrontFixRenders {
    @get:Rule val compose = createComposeRule()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    @After fun cleanup() { unmockkAll() }

    private val phase: String
        get() = if (File("").absoluteFile.path.contains("FrontFix-before") || System.getenv("FRONT_FIX_PHASE") == "before") "before" else "after"
    private val root: File
        get() = File(System.getenv("FRONT_FIX_RENDERS") ?: "build/test-artifacts/FrontFix/renders").apply { mkdirs() }

    private fun save(bitmap: Bitmap, name: String) {
        assertThat(bitmap.width).isEqualTo(720)
        assertThat(bitmap.height).isEqualTo(1610)
        File(root, "$name-$phase.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val before = File(root, "$name-before.png")
        if (phase == "after" && before.exists()) {
            val left = android.graphics.BitmapFactory.decodeFile(before.path)
            val gap = 24
            val both = Bitmap.createBitmap(left.width + gap + bitmap.width, maxOf(left.height, bitmap.height), Bitmap.Config.ARGB_8888)
            val canvas = Canvas(both)
            canvas.drawColor(android.graphics.Color.rgb(128, 128, 128))
            canvas.drawBitmap(left, 0f, 0f, null)
            canvas.drawBitmap(bitmap, (left.width + gap).toFloat(), 0f, null)
            File(root, "$name-compare.png").outputStream().use { both.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    private fun song(title: String) = Song(
        id = "1", title = title, artist = "Artist One", artistId = 7L, album = "Album One", albumId = 9L, path = "/m/1.flac",
        contentUriString = "content://1", albumArtUriString = null, duration = 280_000L, mimeType = "audio/flac", bitrate = 1003, sampleRate = 44100,
    )

    private fun lock(name: String, title: String, charging: Boolean) {
        compose.setContent {
            DapTheme(baseTheme = DapBaseTheme.Graphite, accent = DapAccent.Sage) {
                DapLockScreen(
                    song = song(title), isPlaying = true, isShuffleEnabled = false, repeatMode = androidx.media3.common.Player.REPEAT_MODE_ALL,
                    currentPositionProvider = { 180_000L }, totalDuration = 280_000L,
                    outputLine = "SNOWSKY Melody", outputDetails = "USB Direct · 24 bits · 48 kHz", outputUntouched = true,
                    batteryPercent = 84,
                    batteryCharging = charging,
                    onPrevious = {}, onPlayPause = {}, onNext = {}, onToggleShuffle = {}, onToggleRepeat = {}, onDismiss = {}, onRevealingChange = {},
                )
            }
        }
        compose.waitForIdle()
        save(B42Renders.screen(compose), name)
    }

    private val oneLine = "La Costa Del Silencio"
    private val twoLines = "Nocturne For A Quiet Evening By The Frozen Lake Near The Old Mill"

    @Test fun `lock one-line title, not charging`() = lock("lock-one-line", oneLine, charging = false)
    @Test fun `lock one-line title, charging`() = lock("lock-one-line-charging", oneLine, charging = true)
    @Test fun `lock two-line title, not charging`() = lock("lock-two-lines", twoLines, charging = false)
    @Test fun `lock two-line title, charging`() = lock("lock-two-lines-charging", twoLines, charging = true)

    @Suppress("DEPRECATION")
    @Test fun `DAP Settings root, charging`() {
        context.sendStickyBroadcast(
            Intent(Intent.ACTION_BATTERY_CHANGED)
                .putExtra(BatteryManager.EXTRA_LEVEL, 84)
                .putExtra(BatteryManager.EXTRA_SCALE, 100)
                .putExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_CHARGING)
                .putExtra(BatteryManager.EXTRA_PLUGGED, BatteryManager.BATTERY_PLUGGED_AC)
        )
        val device = mockk<DeviceControlViewModel>(relaxed = true)
        every { device.uiState } returns MutableStateFlow(DeviceControlUiState(brightnessPercent = 80))
        val mode = mockk<ProductModeViewModel>(relaxed = true)
        val product = ProductModeState(ProductModeRequest.APP, EffectiveProductMode.LAUNCHER, false, false, isPolyluteHome = true)
        every { mode.state } returns MutableStateFlow(HomeModeState(product = product))
        val nav = mockk<NavController>(relaxed = true)
        compose.setContent {
            DapTheme(baseTheme = DapBaseTheme.Graphite, accent = DapAccent.Sage) {
                CompositionLocalProvider(LocalDapBackNavigation provides DapBackAuthority(OnBackPressedDispatcher())) {
                    SettingsScreen(nav, {}, device, mode)
                }
            }
        }
        compose.waitForIdle()
        save(B42Renders.screen(compose), "settings-dap-charging")
    }
}
