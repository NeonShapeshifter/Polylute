package com.lostf1sh.pixelplayeross.presentation.settings

import android.app.ActivityManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lostf1sh.pixelplayeross.R
import com.lostf1sh.pixelplayeross.dap.admin.AppPinningPolicy
import com.lostf1sh.pixelplayeross.dap.admin.SystemSurfaceHost
import com.lostf1sh.pixelplayeross.dap.admin.SystemSurfaceOutcome
import com.lostf1sh.pixelplayeross.dap.lifecycle.HomeRoleKeeper
import com.lostf1sh.pixelplayeross.dap.mode.HomePicker
import com.lostf1sh.pixelplayeross.presentation.mainActivityOrNull
import com.lostf1sh.pixelplayeross.presentation.viewmodel.ProductModeViewModel
import java.util.Locale

/**
 * "Inicio y modo DAP" with the platform round trips it needs (B34): the activity that owns Lock Task and pinning, Android's home picker
 * and the Security settings, the clipboard. They live here and not in [HomeModeScreen], which only says what the listener asked for.
 */
@Composable
fun HomeModeHost(productModeViewModel: ProductModeViewModel = hiltViewModel()) {
    val context = LocalContext.current
    ProductModeLiveEffect(productModeViewModel)
    val state by productModeViewModel.state.collectAsStateWithLifecycle()
    var batteryOptimizationsIgnored by remember(context) { mutableStateOf(context.ignoresBatteryOptimizations()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        batteryOptimizationsIgnored = context.ignoresBatteryOptimizations()
    }
    val manufacturerHelp = remember { manufacturerBatteryHelp(Build.MANUFACTURER, Build.BRAND) }
    val actions = remember(productModeViewModel, context, manufacturerHelp) {
        val activity = context.mainActivityOrNull()
        HomeModeActionsImpl(
            state = { productModeViewModel.state.value.product },
            requestLevel = productModeViewModel::requestLevel,
            refresh = productModeViewModel::refresh,
            host = activity,
            modeHost = activity,
            openHomePicker = { HomePicker.resolveIntent(context)?.let { context.startSafely(it) } == true },
            openSecuritySettings = { context.startSafely(AppPinningPolicy.securitySettingsIntent()) },
            openBatterySettings = { manufacturer ->
                val destinations = playbackBatteryIntents(context.packageName, manufacturer, manufacturerHelp)
                context.openPlaybackBatterySettings(activity, destinations)
            },
            dpmCommand = productModeViewModel.state.value.dpmCommand,
            copy = { text ->
                context.getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText("dpm", text))
            },
            notify = { message -> Toast.makeText(context, message, Toast.LENGTH_SHORT).show() },
            homeExitChosen = { HomeRoleKeeper(context).choseToLeave() },
        )
    }
    HomeModeScreen(
        state = state.copy(
            batteryOptimizationsIgnored = batteryOptimizationsIgnored,
            manufacturerBatteryHelp = manufacturerHelp,
        ),
        actions = actions,
    )
}

private fun Context.ignoresBatteryOptimizations(): Boolean =
    getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(packageName) == true

internal fun manufacturerBatteryHelp(manufacturer: String, brand: String): Int? {
    val names = setOf(manufacturer.lowercase(Locale.ROOT), brand.lowercase(Locale.ROOT))
    return when {
        "honor" in names || "huawei" in names -> R.string.home_mode_honor_battery_help
        "xiaomi" in names || "redmi" in names || "poco" in names -> R.string.home_mode_xiaomi_battery_help
        else -> null
    }
}

internal fun playbackBatteryIntents(packageName: String, manufacturer: Boolean, manufacturerHelp: Int?): List<Intent> {
    val appDetails = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
    return when {
        !manufacturer -> listOf(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS), appDetails)
        manufacturerHelp == R.string.home_mode_honor_battery_help ->
            listOf(Intent(Intent.ACTION_POWER_USAGE_SUMMARY), Intent(Settings.ACTION_SETTINGS))
        else -> listOf(appDetails, Intent(Intent.ACTION_POWER_USAGE_SUMMARY))
    }
}

private fun Context.openPlaybackBatterySettings(host: SystemSurfaceHost?, destinations: List<Intent>) {
    fun notify(message: Int) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    when (getSystemService(ActivityManager::class.java)?.lockTaskModeState) {
        ActivityManager.LOCK_TASK_MODE_PINNED -> notify(R.string.home_mode_battery_unpin_first)
        ActivityManager.LOCK_TASK_MODE_LOCKED -> {
            if (host == null) {
                notify(R.string.maintenance_not_available)
                return
            }
            fun openNext(remaining: List<Intent>) {
                val next = remaining.firstOrNull()
                if (next == null) {
                    notify(R.string.maintenance_not_available)
                    return
                }
                host.openSystemSurface(next) { result ->
                    when (result) {
                        SystemSurfaceOutcome.OPENED -> Unit
                        SystemSurfaceOutcome.BLOCKED_BY_PIN -> notify(R.string.home_mode_battery_unpin_first)
                        SystemSurfaceOutcome.NOT_LIFTED -> notify(R.string.maintenance_lock_task_exit_failed)
                        SystemSurfaceOutcome.NOT_STARTED -> openNext(remaining.drop(1))
                    }
                }
            }
            openNext(destinations)
        }
        else -> if (!destinations.any(::startSafely)) notify(R.string.maintenance_not_available)
    }
}

private fun Context.startSafely(intent: Intent): Boolean = runCatching { startActivity(intent) }.isSuccess
