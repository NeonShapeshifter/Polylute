package com.lostf1sh.pixelplayeross.presentation.screens

import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.BatteryManager
import androidx.activity.OnBackPressedDispatcher
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.navigation.NavController
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.lostf1sh.pixelplayeross.R
import com.lostf1sh.pixelplayeross.dap.mode.*
import com.lostf1sh.pixelplayeross.presentation.navigation.*
import com.lostf1sh.pixelplayeross.presentation.settings.HomeModeState
import com.lostf1sh.pixelplayeross.presentation.viewmodel.*
import com.lostf1sh.pixelplayeross.ui.ds.*
import com.lostf1sh.pixelplayeross.ui.glass.B42Renders
import io.mockk.*
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk=[35],application=Application::class,qualifiers="es-w360dp-h805dp-xhdpi")
class B55SettingsRootRenderTest {
    @get:Rule val compose=createComposeRule()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    @Suppress("DEPRECATION")
    private fun broadcastBatteryLevel(level: Int, charging: Boolean = false) {
        context.sendStickyBroadcast(
            Intent(Intent.ACTION_BATTERY_CHANGED)
                .putExtra(BatteryManager.EXTRA_LEVEL, level)
                .putExtra(BatteryManager.EXTRA_SCALE, 100)
                .putExtra(BatteryManager.EXTRA_STATUS, if (charging) BatteryManager.BATTERY_STATUS_CHARGING else BatteryManager.BATTERY_STATUS_DISCHARGING)
                .putExtra(BatteryManager.EXTRA_PLUGGED, if (charging) BatteryManager.BATTERY_PLUGGED_AC else 0)
        )
    }

    private fun show(dap:Boolean) {
        val device=mockk<DeviceControlViewModel>(relaxed=true)
        every { device.uiState } returns MutableStateFlow(DeviceControlUiState(brightnessPercent=80))
        val mode=mockk<ProductModeViewModel>(relaxed=true)
        val product=ProductModeState(ProductModeRequest.APP,if(dap) EffectiveProductMode.LAUNCHER else EffectiveProductMode.APP,false,false,isPolyluteHome=dap)
        every { mode.state } returns MutableStateFlow(HomeModeState(product=product))
        val nav=mockk<NavController>(relaxed=true)
        compose.setContent { DapTheme(baseTheme=DapBaseTheme.Graphite,accent=DapAccent.Sage) {
            CompositionLocalProvider(LocalDapBackNavigation provides DapBackAuthority(OnBackPressedDispatcher())) {
                SettingsScreen(nav,{},device,mode)
            }
        } }
        compose.waitForIdle()
        val bitmap=B42Renders.screen(compose)
        assertThat(bitmap.width).isEqualTo(720);assertThat(bitmap.height).isEqualTo(1610)
        val out=File(System.getenv("B55_SETTINGS_RENDERS") ?: "build/test-artifacts/B55/png-after/settings").apply { mkdirs() }
        File(out,if(dap) "dap.png" else "app.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) };bitmap.recycle()
    }
    @After fun cleanup() { unmockkAll() }
    @Test fun `app Settings root contains neither Battery nor Brightness`() {
        broadcastBatteryLevel(75)
        show(false)
        compose.onAllNodesWithText(context.getString(R.string.dap_brightness_title),useUnmergedTree=true).assertCountEquals(0)
        compose.onNodeWithText(context.getString(R.string.lock_battery_percent, 75)).assertDoesNotExist()
    }
    @Test fun `DAP Settings shows the live battery as a small readout level with the title and aligned to the brightness value`() {
        broadcastBatteryLevel(75)
        show(true)
        compose.onAllNodesWithText(context.getString(R.string.dap_brightness_title),useUnmergedTree=true)[0].assertIsDisplayed()
        compose.onAllNodesWithText(context.getString(R.string.dap_battery_title),useUnmergedTree=true).assertCountEquals(0)

        val title = compose.onAllNodesWithText(context.getString(R.string.settings_top_bar_title))[0]
        val titleBounds = title.fetchSemanticsNode().boundsInRoot
        val brightnessBounds = compose.onNodeWithText("80%").fetchSemanticsNode().boundsInRoot
        val battery = compose.onNodeWithText(context.getString(R.string.lock_battery_percent, 75))
        battery.assertIsDisplayed()
        val batteryBounds = battery.fetchSemanticsNode().boundsInRoot
        assertThat(batteryBounds.right).isWithin(1f).of(brightnessBounds.right)
        assertThat(batteryBounds.center.y).isWithin(1f).of(titleBounds.center.y)
        assertThat(batteryBounds.bottom).isLessThan(brightnessBounds.top)
        // a readout, not part of the title: the Readout style (mono, 12 sp), not the title's
        val titleStyle = title.textStyle()
        val batteryStyle = battery.textStyle()
        assertThat(batteryStyle.fontFamily).isEqualTo(DapType.Readout.fontFamily)
        assertThat(batteryStyle.fontWeight).isEqualTo(DapType.Readout.fontWeight)
        assertThat(batteryStyle.fontSize).isEqualTo(DapType.Readout.fontSize)
        assertThat(batteryStyle.fontSize).isNotEqualTo(titleStyle.fontSize)
        assertThat(batteryStyle.fontFamily).isNotEqualTo(titleStyle.fontFamily)
        // not charging: no bolt
        compose.onNodeWithTag(com.lostf1sh.pixelplayeross.presentation.components.BATTERY_BOLT_TAG, useUnmergedTree = true).assertDoesNotExist()

        compose.runOnIdle { broadcastBatteryLevel(74) }
        compose.onNodeWithText(context.getString(R.string.lock_battery_percent, 74)).assertIsDisplayed()
        battery.assertDoesNotExist()
    }

    @Test fun `DAP Settings shows a bolt before the percent while charging and the percent does not move`() {
        broadcastBatteryLevel(75)
        show(true)
        val percent = context.getString(R.string.lock_battery_percent, 75)
        val before = compose.onNodeWithText(percent, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val brightnessRight = compose.onNodeWithText("80%").fetchSemanticsNode().boundsInRoot.right

        compose.runOnIdle { broadcastBatteryLevel(75, charging = true) }
        val bolt = compose.onNodeWithTag(com.lostf1sh.pixelplayeross.presentation.components.BATTERY_BOLT_TAG, useUnmergedTree = true)
        bolt.assertIsDisplayed()
        val after = compose.onNodeWithText(percent, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

        assertThat(after.right).isEqualTo(before.right)
        assertThat(after.right).isWithin(1f).of(brightnessRight)
        assertThat(bolt.fetchSemanticsNode().boundsInRoot.right).isAtMost(after.left)
        // charging is announced with the percent
        compose.onNodeWithTag(com.lostf1sh.pixelplayeross.presentation.components.BATTERY_READOUT_TAG)
            .assertContentDescriptionEquals("Batería ${percent}, cargando")
    }

    private fun SemanticsNodeInteraction.textStyle(): androidx.compose.ui.text.TextStyle {
        val layouts = mutableListOf<TextLayoutResult>()
        performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        return layouts.single().layoutInput.style
    }
}
