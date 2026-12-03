package com.lostf1sh.pixelplayeross.dap.lifecycle

import com.google.common.truth.Truth.assertThat
import com.lostf1sh.pixelplayeross.dap.mode.ProductLevel
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

/**
 * B84: the keeper over a fake store and a fake notification, replaying whole updates: what the listener sees (a notification, one role
 * dialog, a restored level) for each level and each permission state.
 */
class HomeRoleKeeperTest {

    private class FakeStore(var record: HomeRoleRecord = HomeRoleRecord()) : HomeRoleStore {
        var writes = 0
        override fun read() = record
        override fun write(record: HomeRoleRecord) {
            if (record != this.record) writes++
            this.record = record
        }
    }

    private class FakeNotice(var allowed: Boolean = true) : HomeRoleNotice {
        var shown = 0
        var cancelled = 0
        override fun canShow() = allowed
        override fun show() { shown++ }
        override fun cancel() { cancelled++ }
    }

    private fun keeper(store: FakeStore, notice: FakeNotice) = HomeRoleKeeper(store, notice)

    private fun update(
        keeper: HomeRoleKeeper,
        id: Long = 1L,
        home: Boolean = false,
        owner: Boolean = false,
        exit: Boolean = false,
        looks: MutableList<Boolean>? = null,
        pauses: MutableList<Long>? = null,
    ): HomeRoleUpdateAction = runBlocking {
        var n = 0
        keeper.afterUpdate(
            updateId = id,
            look = {
                val seen = looks?.getOrNull(n++) ?: home
                HomeRoleKeeper.UpdateLook(homeNow = seen, isDeviceOwner = owner, dedicatedExitChosen = exit)
            },
            pause = { pauses?.add(it) },
        )
    }

    private fun open(keeper: HomeRoleKeeper, home: Boolean, level: ProductLevel? = ProductLevel.LAUNCHER, mayAsk: Boolean = true, held: Boolean = false, owner: Boolean = false) =
        keeper.onOpen(homeNow = home, isDeviceOwner = owner, level = level, mayAsk = mayAsk, held = held)

    // ── Launcher ──────────────────────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `Launcher lost to an update with notifications on - one notification, one ask on the open, the level comes back`() {
        val store = FakeStore(); val notice = FakeNotice(allowed = true); val keeper = keeper(store, notice)
        assertThat(open(keeper, home = true, level = ProductLevel.LAUNCHER)).isEqualTo(HomeRoleOpenAction.None)

        assertThat(update(keeper)).isEqualTo(HomeRoleUpdateAction.NOTIFY)
        assertThat(notice.shown).isEqualTo(1)

        assertThat(open(keeper, home = false)).isEqualTo(HomeRoleOpenAction.AskForRole)
        assertThat(open(keeper, home = false)).isEqualTo(HomeRoleOpenAction.None)
        assertThat(notice.shown).isEqualTo(1)

        // the listener says yes
        assertThat(open(keeper, home = true, level = ProductLevel.LAUNCHER)).isEqualTo(HomeRoleOpenAction.Restore(ProductLevel.LAUNCHER))
        assertThat(open(keeper, home = true, level = ProductLevel.LAUNCHER)).isEqualTo(HomeRoleOpenAction.None)
        assertThat(store.record.ask).isEqualTo(HomeRoleAsk.NONE)
    }

    @Test
    fun `Launcher lost with notifications off - nothing outside the app, the ask on the next open`() {
        val store = FakeStore(); val notice = FakeNotice(allowed = false); val keeper = keeper(store, notice)
        open(keeper, home = true, level = ProductLevel.LAUNCHER)

        assertThat(update(keeper)).isEqualTo(HomeRoleUpdateAction.ASK_ON_NEXT_OPEN)
        assertThat(notice.shown).isEqualTo(0)
        assertThat(open(keeper, home = false)).isEqualTo(HomeRoleOpenAction.AskForRole)
        assertThat(open(keeper, home = false)).isEqualTo(HomeRoleOpenAction.None)
    }

    // ── Pinned ────────────────────────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `Pinned lost to an update comes back as Pinned, not as Launcher`() {
        val store = FakeStore(); val notice = FakeNotice(); val keeper = keeper(store, notice)
        open(keeper, home = true, level = ProductLevel.PINNED)

        assertThat(update(keeper)).isEqualTo(HomeRoleUpdateAction.NOTIFY)
        assertThat(open(keeper, home = false)).isEqualTo(HomeRoleOpenAction.AskForRole)
        // the role is back and the pin is gone with the old process: Launcher is what is in force, Pinned is what was
        assertThat(open(keeper, home = true, level = ProductLevel.LAUNCHER)).isEqualTo(HomeRoleOpenAction.Restore(ProductLevel.PINNED))
    }

    @Test
    fun `the listener who picks Polylute by hand gets the level back too, with no dialog`() {
        val store = FakeStore(); val notice = FakeNotice(allowed = true); val keeper = keeper(store, notice)
        open(keeper, home = true, level = ProductLevel.PINNED)
        update(keeper)
        // the first thing that happens is the role being back (picked by hand before Polylute was opened): no ask, the level is restored
        assertThat(open(keeper, home = true, level = ProductLevel.LAUNCHER)).isEqualTo(HomeRoleOpenAction.Restore(ProductLevel.PINNED))
        assertThat(notice.cancelled).isAtLeast(1)
    }

    // ── refusal, exit, never nag ──────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `after a refusal nothing more until the next update, and the next update asks again`() {
        val store = FakeStore(); val notice = FakeNotice(); val keeper = keeper(store, notice)
        open(keeper, home = true, level = ProductLevel.LAUNCHER)
        update(keeper, id = 1L)
        assertThat(open(keeper, home = false)).isEqualTo(HomeRoleOpenAction.AskForRole)
        // refused: the next opens and focus looks ask nothing
        repeat(4) { assertThat(open(keeper, home = false)).isEqualTo(HomeRoleOpenAction.None) }
        assertThat(update(keeper, id = 1L)).isEqualTo(HomeRoleUpdateAction.NOTHING) // a redelivered broadcast of the same update
        assertThat(notice.shown).isEqualTo(1)

        assertThat(update(keeper, id = 2L)).isEqualTo(HomeRoleUpdateAction.NOTIFY)
        assertThat(notice.shown).isEqualTo(2)
        assertThat(open(keeper, home = false)).isEqualTo(HomeRoleOpenAction.AskForRole)
    }

    @Test
    fun `a listener who left through the page's picker is never asked or notified`() {
        val store = FakeStore(); val notice = FakeNotice(); val keeper = keeper(store, notice)
        open(keeper, home = true, level = ProductLevel.PINNED)
        keeper.choseToLeave()
        assertThat(update(keeper)).isEqualTo(HomeRoleUpdateAction.NOTHING)
        assertThat(open(keeper, home = false)).isEqualTo(HomeRoleOpenAction.None)
        assertThat(notice.shown).isEqualTo(0)
    }

    @Test
    fun `a listener who left in Android's settings and opened Polylute since is never asked`() {
        val store = FakeStore(); val notice = FakeNotice(); val keeper = keeper(store, notice)
        open(keeper, home = true, level = ProductLevel.LAUNCHER)
        // Polylute is opened as a normal app while another launcher is home
        assertThat(open(keeper, home = false)).isEqualTo(HomeRoleOpenAction.None)
        assertThat(update(keeper)).isEqualTo(HomeRoleUpdateAction.NOTHING)
        assertThat(notice.shown).isEqualTo(0)
    }

    @Test
    fun `an exit still waiting for the picker on a Device Owner is an exit too`() {
        val store = FakeStore(); val notice = FakeNotice(); val keeper = keeper(store, notice)
        open(keeper, home = true, level = ProductLevel.LAUNCHER)
        assertThat(update(keeper, exit = true)).isEqualTo(HomeRoleUpdateAction.NOTHING)
    }

    @Test
    fun `an ask held off by a Maintenance window or a focus look waits for an open`() {
        val store = FakeStore(); val notice = FakeNotice(); val keeper = keeper(store, notice)
        open(keeper, home = true, level = ProductLevel.LAUNCHER)
        update(keeper)
        assertThat(open(keeper, home = false, held = true)).isEqualTo(HomeRoleOpenAction.None)
        assertThat(open(keeper, home = false, mayAsk = false)).isEqualTo(HomeRoleOpenAction.None)
        assertThat(open(keeper, home = false)).isEqualTo(HomeRoleOpenAction.AskForRole)
    }

    // ── Dedicated, App and a phone that keeps the role ────────────────────────────────────────────────────────────────────────

    @Test
    fun `Dedicated is untouched - no record, no notification, no ask`() {
        val store = FakeStore(); val notice = FakeNotice(); val keeper = keeper(store, notice)
        // a Device Owner is never remembered, even at Launcher on the way to Dedicated
        assertThat(open(keeper, home = true, level = ProductLevel.LAUNCHER, owner = true)).isEqualTo(HomeRoleOpenAction.None)
        assertThat(store.record).isEqualTo(HomeRoleRecord())
        assertThat(update(keeper, owner = true, home = false)).isEqualTo(HomeRoleUpdateAction.NOTHING)
        assertThat(update(keeper, owner = true, home = true)).isEqualTo(HomeRoleUpdateAction.NOTHING)
        assertThat(open(keeper, home = false, owner = true)).isEqualTo(HomeRoleOpenAction.None)
        assertThat(notice.shown).isEqualTo(0)
        assertThat(store.writes).isEqualTo(0)
    }

    @Test
    fun `App mode - never home - is never notified`() {
        val store = FakeStore(); val notice = FakeNotice(); val keeper = keeper(store, notice)
        open(keeper, home = false)
        assertThat(update(keeper)).isEqualTo(HomeRoleUpdateAction.NOTHING)
        assertThat(open(keeper, home = false)).isEqualTo(HomeRoleOpenAction.None)
        assertThat(notice.shown).isEqualTo(0)
    }

    @Test
    fun `a phone that keeps the role after the update is watched for the late loss and then left alone`() {
        val store = FakeStore(); val notice = FakeNotice(); val keeper = keeper(store, notice)
        open(keeper, home = true, level = ProductLevel.PINNED)
        val pauses = mutableListOf<Long>()
        assertThat(update(keeper, home = true, pauses = pauses)).isEqualTo(HomeRoleUpdateAction.NOTHING)
        // it looked again until the window closed, and stopped
        assertThat(pauses.sum()).isEqualTo(HomeRoleKeeper.WATCH_WINDOW_MS)
        assertThat(notice.shown).isEqualTo(0)
        assertThat(store.record.ask).isEqualTo(HomeRoleAsk.NONE)
    }

    @Test
    fun `a role the platform takes a moment after the broadcast is still caught`() {
        val store = FakeStore(); val notice = FakeNotice(); val keeper = keeper(store, notice)
        open(keeper, home = true, level = ProductLevel.LAUNCHER)
        val pauses = mutableListOf<Long>()
        // still home on the first two looks, gone on the third
        assertThat(update(keeper, looks = mutableListOf(true, true, false), pauses = pauses)).isEqualTo(HomeRoleUpdateAction.NOTIFY)
        assertThat(pauses).hasSize(2)
        assertThat(notice.shown).isEqualTo(1)
    }

    @Test
    fun `a Polylute never seen as home does not wait or look again`() {
        val store = FakeStore(); val notice = FakeNotice(); val keeper = keeper(store, notice)
        val pauses = mutableListOf<Long>()
        assertThat(update(keeper, home = true, pauses = pauses)).isEqualTo(HomeRoleUpdateAction.NOTHING)
        assertThat(pauses).isEmpty()
    }

    @Test
    fun `the record is written only when it changes`() {
        val store = FakeStore(); val notice = FakeNotice(); val keeper = keeper(store, notice)
        repeat(20) { open(keeper, home = true, level = ProductLevel.LAUNCHER) }
        assertThat(store.writes).isEqualTo(1)
    }
}
