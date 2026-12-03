package com.lostf1sh.pixelplayeross.boundary

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import java.io.File

/**
 * FRONT-FIX 6 at source level (the Hilt activity cannot run on the JVM, as B34BoundaryTest says): while Android app pinning holds the app,
 * a confirmation that is a dialog inside the app's own task goes ahead, and a screen of another app is not opened, with a message.
 */
class FrontFixPinBoundaryTest {
    private val java = "java/com/lostf1sh/pixelplayeross"

    private fun file(relative: String): File = listOf(File(relative), File("app/$relative")).first { it.exists() }
    private fun source(path: String) = file("src/main/$java/$path").readText()
    private fun codeOnly(text: String) = text.lines().joinToString("\n") { it.substringBefore("//") }

    @Test
    fun `a temporary system confirmation while pinned answers yes and touches no Lock Task`() {
        val activity = codeOnly(source("MainActivity.kt"))
        val begin = activity.substringAfter("fun beginTemporarySystemConfirmation(").substringBefore("fun isAppPinned()")
        // the old refusal is gone: nothing answers false for a pin
        assertThat(begin).doesNotContain("onResult(false)")
        // pinned (or not Dedicated) is answered at once, before any session begins or any Lock Task call
        val atOnce = begin.substringBefore("DapTemporarySystemFlowSession.begin()")
        assertThat(atOnce).contains("LOCK_TASK_MODE_PINNED")
        assertThat(atOnce).contains("onResult(true)")
        assertThat(atOnce).doesNotContain("stopLockTask()")
        // the Lock Task that is stopped is the app's own lock, never a pin
        assertThat(begin).contains("lockTaskModeState() == ActivityManager.LOCK_TASK_MODE_LOCKED")
    }

    @Test
    fun `the callers that open another app's screen are guarded and the in-task dialogs are not`() {
        val wireless = codeOnly(source("presentation/settings/DeviceSettingsHost.kt"))
        val wirelessLauncher = wireless.substringAfter("val launchWirelessSystemSettings").substringBefore("val launchBluetoothEnableConfirmation")
        assertThat(wirelessLauncher).contains("openOtherAppScreenUnlessPinned(")
        val bluetoothEnable = wireless.substringAfter("val launchBluetoothEnableConfirmation").substringBefore("val bluetoothConnectPermissionLauncher")
        assertThat(bluetoothEnable).doesNotContain("openOtherAppScreenUnlessPinned")

        val sheet = codeOnly(source("presentation/components/SafetyMaxNotificationPromptSheet.kt"))
        val settings = sheet.substringAfter("internal fun openAppNotificationSettings(").substringBefore("internal fun launchPostNotificationsRequest(")
        assertThat(settings).contains("openOtherAppScreenUnlessPinned(")
        val permission = sheet.substringAfter("internal fun launchPostNotificationsRequest(").substringBefore("internal fun finishNotificationPermissionFlow(")
        assertThat(permission).doesNotContain("openOtherAppScreenUnlessPinned")
        assertThat(permission).contains("beginTemporarySystemConfirmation")
    }

    @Test
    fun `every place that reads the outcome of a system surface handles the pin`() {
        val main = file("src/main/$java").walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        val readers = main.filter { codeOnly(it.readText()).contains("SystemSurfaceOutcome.NOT_LIFTED ->") }
        assertThat(readers.map { it.name }).containsExactly("SettingsActionsWiring.kt", "HomeModeHost.kt")
        readers.forEach { f ->
            val code = codeOnly(f.readText())
            val whens = Regex("SystemSurfaceOutcome\\.NOT_LIFTED ->").findAll(code).count()
            assertThat(Regex("SystemSurfaceOutcome\\.BLOCKED_BY_PIN ->").findAll(code).count()).isEqualTo(whens)
        }
    }

    @Test
    fun `the pinned message and the battery description exist in en, es and sv and name the way out`() {
        fun values(folder: String, name: String) = file("src/main/res/$folder/$name").readText()
        val pinned = mapOf("values" to "Unpin now", "values-es" to "Soltar ahora", "values-sv" to "Släpp nu")
        pinned.forEach { (folder, button) ->
            val line = values(folder, "strings_home_mode.xml").lines().first { it.contains("name=\"system_surface_unpin_first\"") }
            assertThat(line).contains(button)
        }
        listOf("values", "values-es", "values-sv").forEach { folder ->
            assertThat(values(folder, "strings_dap_control_center.xml")).contains("name=\"dap_battery_readout_charging_description\"")
        }
    }
}
