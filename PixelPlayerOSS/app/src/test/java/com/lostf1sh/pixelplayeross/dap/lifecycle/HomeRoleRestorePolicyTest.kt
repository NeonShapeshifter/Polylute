package com.lostf1sh.pixelplayeross.dap.lifecycle

import com.google.common.truth.Truth.assertThat
import com.lostf1sh.pixelplayeross.dap.mode.ProductLevel
import org.junit.jupiter.api.Test

/**
 * B84: the home role an update takes away, decided as pure policy. Every case is what the code reads, never a brand: a phone that keeps
 * the role after an update is the `homeNow = true` rows.
 */
class HomeRoleRestorePolicyTest {

    private fun update(
        was: ProductLevel? = ProductLevel.LAUNCHER,
        homeNow: Boolean = false,
        owner: Boolean = false,
        exit: Boolean = false,
        asked: Boolean = false,
        notifications: Boolean = true,
    ) = HomeRoleRestorePolicy.afterUpdate(was, homeNow, owner, exit, asked, notifications)

    // ── the decision after the update ─────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `lost at Launcher with notifications allowed is one notification`() {
        assertThat(update(was = ProductLevel.LAUNCHER)).isEqualTo(HomeRoleUpdateAction.NOTIFY)
    }

    @Test
    fun `lost at Pinned with notifications allowed is one notification`() {
        assertThat(update(was = ProductLevel.PINNED)).isEqualTo(HomeRoleUpdateAction.NOTIFY)
    }

    @Test
    fun `lost with notifications off shows nothing outside the app and asks on the next open`() {
        assertThat(update(notifications = false)).isEqualTo(HomeRoleUpdateAction.ASK_ON_NEXT_OPEN)
        assertThat(update(was = ProductLevel.PINNED, notifications = false)).isEqualTo(HomeRoleUpdateAction.ASK_ON_NEXT_OPEN)
    }

    @Test
    fun `a phone that kept the role after the update does nothing`() {
        assertThat(update(homeNow = true)).isEqualTo(HomeRoleUpdateAction.NOTHING)
        assertThat(update(was = ProductLevel.PINNED, homeNow = true, notifications = false)).isEqualTo(HomeRoleUpdateAction.NOTHING)
    }

    @Test
    fun `a Polylute that was never remembered as home does nothing, and so does Dedicated as a remembered level`() {
        assertThat(update(was = null)).isEqualTo(HomeRoleUpdateAction.NOTHING)
        assertThat(update(was = ProductLevel.DEDICATED)).isEqualTo(HomeRoleUpdateAction.NOTHING)
        assertThat(HomeRoleRestorePolicy.isRemembered(ProductLevel.DEDICATED)).isFalse()
    }

    @Test
    fun `a listener who left on purpose is never asked`() {
        assertThat(update(exit = true)).isEqualTo(HomeRoleUpdateAction.NOTHING)
        assertThat(update(exit = true, notifications = false)).isEqualTo(HomeRoleUpdateAction.NOTHING)
    }

    @Test
    fun `an ask already made or owed for this update is not made twice`() {
        assertThat(update(asked = true)).isEqualTo(HomeRoleUpdateAction.NOTHING)
        assertThat(update(asked = true, notifications = false)).isEqualTo(HomeRoleUpdateAction.NOTHING)
    }

    @Test
    fun `a Device Owner is Dedicated's and never notified, whatever else is true`() {
        assertThat(update(owner = true)).isEqualTo(HomeRoleUpdateAction.NOTHING)
        assertThat(update(owner = true, was = ProductLevel.PINNED, notifications = false)).isEqualTo(HomeRoleUpdateAction.NOTHING)
    }

    @Test
    fun `the ask is owed per update, not for ever`() {
        val record = HomeRoleRecord(level = ProductLevel.LAUNCHER, ask = HomeRoleAsk.ASKED, updateId = 100L)
        assertThat(HomeRoleRestorePolicy.askedForUpdate(record, 100L)).isTrue()
        assertThat(HomeRoleRestorePolicy.askedForUpdate(record, 200L)).isFalse()
        assertThat(HomeRoleRestorePolicy.askedForUpdate(HomeRoleRecord(), 100L)).isFalse()
    }

    @Test
    fun `the record after the update owes the ask only when something was decided`() {
        val record = HomeRoleRecord(level = ProductLevel.PINNED)
        assertThat(HomeRoleRestorePolicy.afterUpdateRecord(record, HomeRoleUpdateAction.NOTHING, 7L)).isEqualTo(record)
        for (action in listOf(HomeRoleUpdateAction.NOTIFY, HomeRoleUpdateAction.ASK_ON_NEXT_OPEN)) {
            val owed = HomeRoleRestorePolicy.afterUpdateRecord(record, action, 7L)
            assertThat(owed.ask).isEqualTo(HomeRoleAsk.PENDING)
            assertThat(owed.updateId).isEqualTo(7L)
            assertThat(owed.level).isEqualTo(ProductLevel.PINNED)
        }
    }

    // ── remembering while home ────────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `seeing itself home at Launcher or Pinned remembers the level and clears a mark of leaving`() {
        val left = HomeRoleRecord(level = ProductLevel.LAUNCHER, leftByChoice = true)
        val (pinned, action) = HomeRoleRestorePolicy.onHome(left, ProductLevel.PINNED)
        assertThat(pinned).isEqualTo(HomeRoleRecord(level = ProductLevel.PINNED, leftByChoice = false))
        assertThat(action).isEqualTo(HomeRoleOpenAction.None)
        assertThat(HomeRoleRestorePolicy.onHome(pinned, ProductLevel.LAUNCHER).first.level).isEqualTo(ProductLevel.LAUNCHER)
    }

    @Test
    fun `a level that is not remembered is not written`() {
        val record = HomeRoleRecord(level = ProductLevel.PINNED)
        assertThat(HomeRoleRestorePolicy.onHome(record, ProductLevel.DEDICATED).first).isEqualTo(record)
        assertThat(HomeRoleRestorePolicy.onHome(record, null).first).isEqualTo(record)
    }

    // ── what comes back ───────────────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `the role coming back restores the remembered level, not what is in force after the update`() {
        val owed = HomeRoleRecord(level = ProductLevel.PINNED, ask = HomeRoleAsk.ASKED, updateId = 5L)
        // the update ended the pin: what is in force now is Launcher, and the remembered Pinned is what is put back
        val (next, action) = HomeRoleRestorePolicy.onHome(owed, ProductLevel.LAUNCHER)
        assertThat(action).isEqualTo(HomeRoleOpenAction.Restore(ProductLevel.PINNED))
        assertThat(next.ask).isEqualTo(HomeRoleAsk.NONE)
        assertThat(next.level).isEqualTo(ProductLevel.PINNED)
    }

    @Test
    fun `a Launcher that was lost is restored as Launcher`() {
        val owed = HomeRoleRecord(level = ProductLevel.LAUNCHER, ask = HomeRoleAsk.PENDING, updateId = 5L)
        assertThat(HomeRoleRestorePolicy.onHome(owed, ProductLevel.LAUNCHER).second).isEqualTo(HomeRoleOpenAction.Restore(ProductLevel.LAUNCHER))
    }

    @Test
    fun `restoring happens once`() {
        val owed = HomeRoleRecord(level = ProductLevel.PINNED, ask = HomeRoleAsk.ASKED, updateId = 5L)
        val (next, _) = HomeRoleRestorePolicy.onHome(owed, ProductLevel.LAUNCHER)
        val (_, second) = HomeRoleRestorePolicy.onHome(next, ProductLevel.LAUNCHER)
        assertThat(second).isEqualTo(HomeRoleOpenAction.None)
    }

    // ── the ask on an open ────────────────────────────────────────────────────────────────────────────────────────────────────

    private val pending = HomeRoleRecord(level = ProductLevel.LAUNCHER, ask = HomeRoleAsk.PENDING, updateId = 9L)

    @Test
    fun `an open that finds the role gone asks once and marks it asked before anything is shown`() {
        val (next, action) = HomeRoleRestorePolicy.onNotHome(pending, mayAsk = true, held = false)
        assertThat(action).isEqualTo(HomeRoleOpenAction.AskForRole)
        assertThat(next.ask).isEqualTo(HomeRoleAsk.ASKED)
        // the next open, a refusal or not: nothing
        assertThat(HomeRoleRestorePolicy.onNotHome(next, mayAsk = true, held = false).second).isEqualTo(HomeRoleOpenAction.None)
    }

    @Test
    fun `no ask on a window-focus look or while something holds the screen, and it is still owed at the next open`() {
        for ((mayAsk, held) in listOf(false to false, true to true, false to true)) {
            val (next, action) = HomeRoleRestorePolicy.onNotHome(pending, mayAsk, held)
            assertThat(action).isEqualTo(HomeRoleOpenAction.None)
            assertThat(next).isEqualTo(pending)
        }
    }

    @Test
    fun `after a refusal nothing more until the next update, which asks again`() {
        val (refused, _) = HomeRoleRestorePolicy.onNotHome(pending, mayAsk = true, held = false)
        repeat(5) { assertThat(HomeRoleRestorePolicy.onNotHome(refused, true, false).second).isEqualTo(HomeRoleOpenAction.None) }
        // the next update decides again from the same remembered level
        assertThat(
            HomeRoleRestorePolicy.afterUpdate(
                refused.level, homeNow = false, isDeviceOwner = false, exitChosen = refused.leftByChoice,
                askedForThisUpdate = HomeRoleRestorePolicy.askedForUpdate(refused, 10L), notificationsAllowed = true,
            ),
        ).isEqualTo(HomeRoleUpdateAction.NOTIFY)
    }

    @Test
    fun `not home while the process is alive with nothing owed is the listener's own choice`() {
        val home = HomeRoleRecord(level = ProductLevel.PINNED)
        val (next, action) = HomeRoleRestorePolicy.onNotHome(home, mayAsk = true, held = false)
        assertThat(action).isEqualTo(HomeRoleOpenAction.None)
        assertThat(next.leftByChoice).isTrue()
        // so an update after that is not a loss
        assertThat(
            HomeRoleRestorePolicy.afterUpdate(next.level, false, false, next.leftByChoice, false, true),
        ).isEqualTo(HomeRoleUpdateAction.NOTHING)
    }

    @Test
    fun `choosing another launcher on the page drops an owed ask and marks the exit`() {
        val next = HomeRoleRestorePolicy.onChoseToLeave(pending)
        assertThat(next.leftByChoice).isTrue()
        assertThat(next.ask).isEqualTo(HomeRoleAsk.NONE)
        assertThat(HomeRoleRestorePolicy.onNotHome(next, true, false).second).isEqualTo(HomeRoleOpenAction.None)
    }

    @Test
    fun `a picker that was cancelled costs nothing - home again clears the mark`() {
        val left = HomeRoleRestorePolicy.onChoseToLeave(HomeRoleRecord(level = ProductLevel.LAUNCHER))
        val (back, action) = HomeRoleRestorePolicy.onHome(left, ProductLevel.LAUNCHER)
        assertThat(back.leftByChoice).isFalse()
        assertThat(action).isEqualTo(HomeRoleOpenAction.None)
    }
}
