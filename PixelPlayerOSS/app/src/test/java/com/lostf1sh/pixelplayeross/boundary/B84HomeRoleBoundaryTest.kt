package com.lostf1sh.pixelplayeross.boundary

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import java.io.File

/**
 * B84 at source level: the wiring that sends an update, a resume and the page's picker to the home-role keeper, and the things it must
 * never do (name a brand, open a screen of its own, touch Dedicated). The decisions are `HomeRoleRestorePolicyTest`'s and the replay is
 * `HomeRoleKeeperTest`'s; `HomeRolePlatformTest` sends the real broadcast.
 */
class B84HomeRoleBoundaryTest {
    private val java = "java/com/lostf1sh/pixelplayeross"

    private fun file(relative: String): File = listOf(File(relative), File("app/$relative")).first { it.exists() }
    private fun source(path: String) = file("src/main/$java/$path").readText()
    private fun codeOnly(text: String) = text.lines().joinToString("\n") { it.substringBefore("//") }
    private fun body(text: String, start: String, end: String) = text.substringAfter(start).substringBefore(end)
    private fun values(folder: String) = file("src/main/res/$folder/strings_home_mode.xml").readText()

    private val receiver get() = codeOnly(source("dap/admin/DapPolicyRestoreReceiver.kt"))
    private val activity get() = codeOnly(source("MainActivity.kt"))

    @Test
    fun `a package replacement reaches the keeper, after the Dedicated answer, and a boot does not`() {
        val onReceive = body(receiver, "override fun onReceive(", "/**")
        val call = onReceive.indexOf("keepHomeRoleAfterUpdate(context)")
        assertThat(call).isAtLeast(0)
        // only for the replacement
        assertThat(onReceive.substring(0, call).substringAfterLast("\n")).contains("Intent.ACTION_MY_PACKAGE_REPLACED")
        // after the Dedicated restore and its return-home, which are not touched
        assertThat(onReceive.indexOf("restoreDedicatedPoliciesIfActive(trigger)")).isLessThan(call)
        assertThat(onReceive.indexOf("bringHomeBackAfterUpdate(")).isLessThan(call)

        val keep = body(receiver, "private fun keepHomeRoleAfterUpdate(", "private companion object")
        assertThat(keep).contains("goAsync()")
        assertThat(keep).contains("pending.finish()")
        assertThat(keep).contains("HomeRoleKeeper(appContext).afterUpdate(updateId")
        assertThat(keep).contains("lastUpdateTime")
        assertThat(keep).contains("isHomeExitChosen")
        // nothing is started from the receiver: no activity, no role, no picker
        assertThat(keep).doesNotContain("startActivity")
        assertThat(keep).doesNotContain("RoleManager")
    }

    @Test
    fun `the Dedicated return policy is not changed and does not know the new path`() {
        val policy = codeOnly(source("dap/lifecycle/DapUpdateReturnPolicy.kt"))
        assertThat(policy).doesNotContain("HomeRole")
        assertThat(policy).contains("restore.isDeviceOwner")
        assertThat(policy).contains("restore.containmentConfigured")
    }

    @Test
    fun `the activity looks at a resume (asking allowed) and at a focus gain (asking not allowed), and remembers nothing for a Device Owner`() {
        val resume = body(activity, "override fun onResume() {", "override fun onPause")
        assertThat(resume).contains("keepHomeRole(\"onResume\", mayAsk = true)")
        assertThat(resume.indexOf("reconcileOwnerPolicyIfHomeChanged(\"onResume\")")).isLessThan(resume.indexOf("keepHomeRole(\"onResume\""))

        val focus = body(activity, "override fun onWindowFocusChanged(", "private fun keepHomeRole(")
        assertThat(focus).contains("keepHomeRole(\"windowFocus\", mayAsk = false)")

        val keep = body(activity, "private fun keepHomeRole(", "private fun askForHomeRole()")
        assertThat(keep).contains("isDeviceOwner = product.isDeviceOwner")
        assertThat(keep).contains("held = ownerPolicyIsHeldOff()")
        assertThat(keep).contains("mayAsk = mayAsk && resumedNow")
    }

    @Test
    fun `the ask is Android's role dialog, the existing picker is only the fallback, and nothing of Polylute's own is drawn`() {
        val ask = body(activity, "private fun askForHomeRole()", "private fun restoreHomeLevel(")
        assertThat(ask).contains("HomeRoleRequest.roleIntent(this)")
        assertThat(ask.indexOf("HomeRoleRequest.roleIntent(this)")).isLessThan(ask.indexOf("HomeRoleRequest.pickerIntent(this)"))
        assertThat(ask).doesNotContain("setContent")

        val request = codeOnly(source("dap/lifecycle/HomeRoleRequest.kt"))
        assertThat(request).contains("RoleManager.ROLE_HOME")
        assertThat(request).contains("createRequestRoleIntent(RoleManager.ROLE_HOME)")
        assertThat(request).contains("HomePicker.resolveIntent(context)")
    }

    @Test
    fun `a Pinned level goes back through its normal request, and only when Android's switch is not known to be off`() {
        val restore = body(activity, "private fun restoreHomeLevel(", "private fun reconcileScreenTimeoutDrift(")
        assertThat(restore).contains("productModeController.requestLevel(level)")
        assertThat(restore).contains("AppPinningPolicy.canRequest(readiness, state)")
        assertThat(restore).contains("requestAppPinning()")
    }

    @Test
    fun `the page's picker records the exit, and only when a picker opened on a phone`() {
        val host = codeOnly(source("presentation/settings/HomeModeHost.kt"))
        assertThat(host).contains("homeExitChosen = { HomeRoleKeeper(context).choseToLeave() }")
        val actions = codeOnly(source("presentation/settings/SettingsActionsWiring.kt"))
        val choose = body(actions, "override fun onChooseHomeApp()", "override fun onSelectLevel(")
        assertThat(choose).contains("if (openHomePicker()) homeExitChosen()")
        // the Dedicated branch is the Device Owner's own recorded exit and does not call it
        assertThat(body(choose, "current.isDedicatedActive ->", "else ->")).doesNotContain("homeExitChosen")
    }

    @Test
    fun `the notification uses the existing quiet channel and no new one, and the policy and keeper name no device`() {
        val notifier = codeOnly(source("dap/lifecycle/HomeRoleLostNotifier.kt"))
        assertThat(notifier).contains("SafetyMaxRefusalNotifier.CHANNEL_ID")
        assertThat(notifier).doesNotContain("OFFER_CHANNEL_ID")
        assertThat(notifier).contains(".setSilent(true)")
        assertThat(notifier).doesNotContain("PRIORITY_HIGH")
        for (name in listOf("dap/lifecycle/HomeRoleRestorePolicy.kt", "dap/lifecycle/HomeRoleKeeper.kt", "dap/lifecycle/HomeRoleRequest.kt", "dap/lifecycle/HomeRoleLostNotifier.kt")) {
            val text = codeOnly(source(name))
            assertThat(text).doesNotContain("hihonor")
            assertThat(text).doesNotContain("ComponentName(\"")
            assertThat(text).doesNotContain("Build.MANUFACTURER")
            assertThat(text).doesNotContain("Build.BRAND")
        }
        // the policy is pure
        val policy = codeOnly(source("dap/lifecycle/HomeRoleRestorePolicy.kt"))
        assertThat(policy).doesNotContain("import android")
    }

    @Test
    fun `the record is device-local, outside every backup channel, and the text exists in the three languages`() {
        assertThat(file("src/main/res/xml/backup_rules.xml").readText()).contains("home_role_memory.xml")
        val extraction = file("src/main/res/xml/data_extraction_rules.xml").readText()
        assertThat(Regex("home_role_memory\\.xml").findAll(extraction).count()).isEqualTo(2)
        for (folder in listOf("values", "values-es", "values-sv")) {
            val text = values(folder)
            assertThat(text).contains("name=\"home_role_lost_title\"")
            assertThat(text).contains("name=\"home_role_lost_text\"")
        }
    }
}
