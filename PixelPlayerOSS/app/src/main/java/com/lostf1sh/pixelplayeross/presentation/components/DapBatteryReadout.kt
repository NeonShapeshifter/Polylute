package com.lostf1sh.pixelplayeross.presentation.components

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleStartEffect
import com.lostf1sh.pixelplayeross.R
import com.lostf1sh.pixelplayeross.ui.ds.Dap
import com.lostf1sh.pixelplayeross.ui.ds.DapSpacing
import com.lostf1sh.pixelplayeross.ui.ds.DapType

/** The battery as the system reports it: the charge in percent, and whether it is being charged right now. */
@Immutable
internal data class DapBatteryState(val percent: Int, val charging: Boolean)

/**
 * The device battery, kept up to date while the screen is at least STARTED.
 *
 * It reads the sticky `ACTION_BATTERY_CHANGED` broadcast (the first value is there at once) and follows its updates;
 * nothing is polled. Null until the system has reported a charge it can express in percent.
 */
@Composable
internal fun rememberDapBatteryState(): DapBatteryState? {
    val context = LocalContext.current
    var state by remember(context) { mutableStateOf<DapBatteryState?>(null) }
    LifecycleStartEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_BATTERY_CHANGED) state = intent.toDapBatteryState()
            }
        }
        state = context.registerReceiver(receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?.toDapBatteryState()
        onStopOrDispose { context.unregisterReceiver(receiver) }
    }
    return state
}

internal fun Intent.toDapBatteryState(): DapBatteryState? {
    val percent = batteryPercent() ?: return null
    val status = getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
    val plugged = getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
    return DapBatteryState(percent, isDapBatteryCharging(status, plugged))
}

/** Charging means the system says CHARGING, or FULL (still on the charger), **and** something is plugged in. */
internal fun isDapBatteryCharging(status: Int, plugged: Int): Boolean =
    plugged != 0 && (status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL)

private fun Intent.batteryPercent(): Int? {
    val level = getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
    val scale = getIntExtra(BatteryManager.EXTRA_SCALE, -1)
    if (scale <= 0 || level !in 0..scale) return null
    return (level * 100L / scale).toInt()
}

internal const val BATTERY_READOUT_TAG = "battery-readout"
internal const val BATTERY_BOLT_TAG = "battery-bolt"

/** The bolt is drawn this fraction of the text's font size: its visible height is then about the cap height of the line. */
private const val BOLT_SCALE = 0.85f

/**
 * The battery percent as a small line of text, in the secondary text colour.
 *
 * While [charging] a bolt sits **before** the percent, drawn at the text's cap height; nothing else changes, so the
 * percent's right edge stays where it was (the row grows to the left; place it right-aligned). TalkBack reads
 * "Battery 84%, charging" as one item.
 */
@Composable
internal fun DapBatteryReadout(
    percent: Int,
    charging: Boolean = false,
    style: TextStyle = DapType.Readout,
) {
    val text = stringResource(R.string.lock_battery_percent, percent)
    val label = stringResource(R.string.dap_battery_title)
    val chargingLabel = stringResource(R.string.dap_battery_charging)
    val locale = LocalConfiguration.current.locales[0]
    val description = if (charging) {
        stringResource(R.string.dap_battery_readout_charging_description, label, text, chargingLabel.lowercase(locale))
    } else {
        "$label $text"
    }
    val boltSize = with(LocalDensity.current) {
        (if (style.fontSize.isSpecified) style.fontSize else 12.sp).toDp() * BOLT_SCALE
    }
    Row(
        modifier = Modifier.testTag(BATTERY_READOUT_TAG).semantics(mergeDescendants = true) { contentDescription = description },
        horizontalArrangement = Arrangement.spacedBy(DapSpacing.Xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (charging) {
            Icon(
                imageVector = Icons.Rounded.Bolt,
                contentDescription = null,
                tint = Dap.secondaryText,
                modifier = Modifier.size(boltSize).testTag(BATTERY_BOLT_TAG),
            )
        }
        Text(
            text = text,
            style = style,
            color = Dap.secondaryText,
            maxLines = 1,
        )
    }
}
