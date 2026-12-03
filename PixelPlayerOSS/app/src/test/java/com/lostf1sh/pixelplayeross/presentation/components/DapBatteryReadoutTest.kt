package com.lostf1sh.pixelplayeross.presentation.components

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.lostf1sh.pixelplayeross.R
import com.lostf1sh.pixelplayeross.ui.ds.DapType
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The battery readout (FRONT-FIX 3): the percent, with a bolt before it while the battery is charging.
 *
 * What is proved: charging means CHARGING or FULL while something is plugged in (and nothing else); the bolt is there only while charging;
 * the percent's right edge does not move when charging changes (the row grows to the left); TalkBack reads "Battery 84%, charging" in the
 * three languages; and the live state follows the system's sticky battery broadcast.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w360dp-h805dp-xhdpi")
class DapBatteryReadoutTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    private fun battery(level: Int = 84, scale: Int = 100, status: Int? = null, plugged: Int? = null) =
        Intent(Intent.ACTION_BATTERY_CHANGED).apply {
            putExtra(BatteryManager.EXTRA_LEVEL, level)
            putExtra(BatteryManager.EXTRA_SCALE, scale)
            status?.let { putExtra(BatteryManager.EXTRA_STATUS, it) }
            plugged?.let { putExtra(BatteryManager.EXTRA_PLUGGED, it) }
        }

    // ── what charging means ──────────────────────────────────────────────────────────────────────────

    @Test fun `charging while plugged is charging`() {
        val state = battery(status = BatteryManager.BATTERY_STATUS_CHARGING, plugged = BatteryManager.BATTERY_PLUGGED_AC).toDapBatteryState()
        assertThat(state).isEqualTo(DapBatteryState(84, charging = true))
    }

    @Test fun `full while plugged still counts as charging`() {
        val state = battery(level = 100, status = BatteryManager.BATTERY_STATUS_FULL, plugged = BatteryManager.BATTERY_PLUGGED_USB).toDapBatteryState()
        assertThat(state).isEqualTo(DapBatteryState(100, charging = true))
    }

    @Test fun `unplugged is not charging, whatever the status says`() {
        for (status in listOf(BatteryManager.BATTERY_STATUS_CHARGING, BatteryManager.BATTERY_STATUS_FULL, BatteryManager.BATTERY_STATUS_DISCHARGING)) {
            assertThat(battery(status = status, plugged = 0).toDapBatteryState()?.charging).isFalse()
        }
    }

    @Test fun `plugged but discharging or not charging is not charging`() {
        for (status in listOf(BatteryManager.BATTERY_STATUS_DISCHARGING, BatteryManager.BATTERY_STATUS_NOT_CHARGING)) {
            assertThat(battery(status = status, plugged = BatteryManager.BATTERY_PLUGGED_WIRELESS).toDapBatteryState()?.charging).isFalse()
        }
    }

    @Test fun `an unknown or missing status is not charging`() {
        assertThat(battery(status = BatteryManager.BATTERY_STATUS_UNKNOWN, plugged = BatteryManager.BATTERY_PLUGGED_AC).toDapBatteryState()?.charging).isFalse()
        assertThat(battery().toDapBatteryState()).isEqualTo(DapBatteryState(84, charging = false))
    }

    @Test fun `no usable level is no battery at all`() {
        assertThat(battery(level = -1).toDapBatteryState()).isNull()
        assertThat(battery(scale = 0).toDapBatteryState()).isNull()
        assertThat(battery(level = 120, scale = 100).toDapBatteryState()).isNull()
    }

    // ── the readout ─────────────────────────────────────────────────────────────────────────────────

    @Test fun `the bolt is there only while charging`() {
        var charging by mutableStateOf(false)
        compose.setContent { DapBatteryReadout(84, charging = charging) }
        compose.onNodeWithTag(BATTERY_BOLT_TAG, useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.lock_battery_percent, 84)).assertIsDisplayed()

        compose.runOnIdle { charging = true }
        compose.onNodeWithTag(BATTERY_BOLT_TAG, useUnmergedTree = true).assertIsDisplayed()

        compose.runOnIdle { charging = false }
        compose.onNodeWithTag(BATTERY_BOLT_TAG, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun `the percent keeps its right edge and the bolt sits before it`() {
        var charging by mutableStateOf(false)
        compose.setContent {
            Box(Modifier.width(200.dp), contentAlignment = Alignment.CenterEnd) { DapBatteryReadout(84, charging = charging) }
        }
        val percent = { compose.onNodeWithText(context.getString(R.string.lock_battery_percent, 84), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot }
        val before = percent()

        compose.runOnIdle { charging = true }
        val after = percent()
        val bolt = compose.onNodeWithTag(BATTERY_BOLT_TAG, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

        assertThat(after.right).isEqualTo(before.right)
        assertThat(after.left).isEqualTo(before.left)
        assertThat(bolt.right).isAtMost(after.left)
        // the bolt is drawn at 85 % of the style's font size (12 sp for the readout: 10.2 dp, whose visible bolt is about the cap height), centred on the line
        assertThat(bolt.height / 2f).isWithin(0.5f).of(12f * 0.85f)
        assertThat(bolt.center.y).isWithin(1.5f).of(after.center.y)
    }

    @Test fun `a larger style gets a larger bolt`() {
        compose.setContent { DapBatteryReadout(84, charging = true, style = DapType.Title) }
        val bolt = compose.onNodeWithTag(BATTERY_BOLT_TAG, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertThat(bolt.height / 2f).isGreaterThan(14f)
    }

    @Test fun `TalkBack reads the battery with and without charging`() {
        var charging by mutableStateOf(false)
        compose.setContent { DapBatteryReadout(84, charging = charging) }
        compose.onNodeWithTag(BATTERY_READOUT_TAG).assertContentDescriptionEquals("Battery 84%")
        compose.runOnIdle { charging = true }
        compose.onNodeWithTag(BATTERY_READOUT_TAG).assertContentDescriptionEquals("Battery 84%, charging")
    }

    @Test @Config(qualifiers = "es-w360dp-h805dp-xhdpi") fun `TalkBack reads it in Spanish`() {
        compose.setContent { DapBatteryReadout(84, charging = true) }
        compose.onNodeWithTag(BATTERY_READOUT_TAG).assertContentDescriptionEquals("Batería 84 %, cargando")
    }

    @Test @Config(qualifiers = "sv-w360dp-h805dp-xhdpi") fun `TalkBack reads it in Swedish`() {
        compose.setContent { DapBatteryReadout(84, charging = true) }
        compose.onNodeWithTag(BATTERY_READOUT_TAG).assertContentDescriptionEquals("Batteri 84 %, laddar")
    }

    // ── the live state ──────────────────────────────────────────────────────────────────────────────

    @Suppress("DEPRECATION")
    private fun broadcast(status: Int, plugged: Int, level: Int = 84) {
        context.sendStickyBroadcast(battery(level, 100, status, plugged))
    }

    @Test fun `the live state follows the sticky battery broadcast, charging included`() {
        broadcast(BatteryManager.BATTERY_STATUS_DISCHARGING, 0)
        compose.setContent {
            val state = rememberDapBatteryState()
            if (state != null) DapBatteryReadout(state.percent, state.charging)
        }
        compose.onNodeWithText(context.getString(R.string.lock_battery_percent, 84)).assertIsDisplayed()
        compose.onNodeWithTag(BATTERY_BOLT_TAG, useUnmergedTree = true).assertDoesNotExist()

        compose.runOnIdle { broadcast(BatteryManager.BATTERY_STATUS_CHARGING, BatteryManager.BATTERY_PLUGGED_AC, level = 85) }
        compose.onNodeWithText(context.getString(R.string.lock_battery_percent, 85)).assertIsDisplayed()
        compose.onNodeWithTag(BATTERY_BOLT_TAG, useUnmergedTree = true).assertIsDisplayed()
    }
}
