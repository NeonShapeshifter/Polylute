package com.lostf1sh.pixelplayeross.dap.lifecycle

import com.lostf1sh.pixelplayeross.dap.mode.ProductLevel

/** Where the one ask for the home role stands for one update (B84). */
enum class HomeRoleAsk {
    /** Nothing is owed: the role was never lost to an update, or it came back. */
    NONE,

    /** An update took the role away and the listener has not been asked yet (a notification may have been posted, which is not the ask). */
    PENDING,

    /** The ask for this update happened (Android's role dialog was shown, or it was refused): nothing more until the next update. */
    ASKED,
}

/**
 * What Polylute remembers about its own home role, so an update that resets it can be noticed and answered (B84).
 *
 *  - [level]: the level Polylute was running at the last time it saw itself as the home app on a device with no Device Owner
 *    (Launcher or Pinned; Dedicated is never recorded, its persistent preferred HOME brings the role back by itself).
 *  - [leftByChoice]: the listener left the home role on purpose (the home picker on the page, or Polylute seen not home while it was alive),
 *    so an update that finds another launcher in front is not a loss.
 *  - [ask] and [updateId]: the state of the one ask owed for the update identified by [updateId] (`PackageInfo.lastUpdateTime`).
 */
data class HomeRoleRecord(
    val level: ProductLevel? = null,
    val leftByChoice: Boolean = false,
    val ask: HomeRoleAsk = HomeRoleAsk.NONE,
    val updateId: Long = 0L,
)

/** What the update receiver does about a lost role. */
enum class HomeRoleUpdateAction {
    /** The role was kept, was never Polylute's, was left on purpose, is Dedicated's to bring back, or was already asked for this update. */
    NOTHING,

    /** Post the one notification (and ask when the listener opens Polylute). */
    NOTIFY,

    /** No notification may be posted: show nothing outside the app, and ask once on the next open. */
    ASK_ON_NEXT_OPEN,
}

/** What an open of Polylute does about a role an update took. */
sealed interface HomeRoleOpenAction {
    /** Nothing is owed (or the ask was already made, or the listener left on purpose). */
    data object None : HomeRoleOpenAction

    /** Android's role dialog, once. The record is already marked [HomeRoleAsk.ASKED] when this is returned. */
    data object AskForRole : HomeRoleOpenAction

    /** The role is back (the dialog, or the listener by hand): put the remembered [level] back. */
    data class Restore(val level: ProductLevel) : HomeRoleOpenAction
}

/**
 * B84, the home role an update takes away. Pure: every platform read is an argument and the record is a value.
 *
 * **The cause, in code.** Nothing in Polylute clears the home role on a phone: the only home-policy writes are the Device Owner's
 * (`DapDeviceOwnerController` `addPersistentPreferredActivity` / `clearPackagePersistentPreferredActivities`). On the HONOR the platform
 * hands the role to its own launcher when the package is replaced (`RoleControllerServiceImpl: Package is already a role holder`), and
 * `DapUpdateReturnPolicy` only answers that for Dedicated. Losing the role then resets the requested level to APP
 * (`ProductModeResolver.requestAfterLosingHome`), so the level is lost too. This is decided from what Polylute reads, never from the
 * brand: on a phone that keeps the role after an update, [afterUpdate] says [HomeRoleUpdateAction.NOTHING].
 *
 * **The rule.** Polylute asks at most once per update, and only when it was the home app at Launcher or Pinned, is not any more, and the
 * listener did not leave on purpose. Dedicated is never asked.
 */
object HomeRoleRestorePolicy {

    /** Whether [level] is one this policy remembers. Dedicated is not: the Device Owner's own path brings it back. */
    fun isRemembered(level: ProductLevel?): Boolean = level == ProductLevel.LAUNCHER || level == ProductLevel.PINNED

    /**
     * What the receiver does after the package was replaced.
     *
     * @param wasHomeLevel the remembered level, or null when Polylute was not (seen as) the home app.
     * @param homeNow Polylute is the home app right now.
     * @param isDeviceOwner Dedicated's path: never notified, the persistent preferred HOME brings the role back.
     * @param exitChosen the listener left on purpose (this policy's mark, or Dedicated's recorded home exit).
     * @param askedForThisUpdate the ask for this very update already happened or is already owed (a redelivered broadcast).
     * @param notificationsAllowed a notification can be seen (permission, app toggle and channel).
     */
    fun afterUpdate(
        wasHomeLevel: ProductLevel?,
        homeNow: Boolean,
        isDeviceOwner: Boolean,
        exitChosen: Boolean,
        askedForThisUpdate: Boolean,
        notificationsAllowed: Boolean,
    ): HomeRoleUpdateAction = when {
        isDeviceOwner -> HomeRoleUpdateAction.NOTHING
        !isRemembered(wasHomeLevel) -> HomeRoleUpdateAction.NOTHING
        homeNow -> HomeRoleUpdateAction.NOTHING
        exitChosen -> HomeRoleUpdateAction.NOTHING
        askedForThisUpdate -> HomeRoleUpdateAction.NOTHING
        notificationsAllowed -> HomeRoleUpdateAction.NOTIFY
        else -> HomeRoleUpdateAction.ASK_ON_NEXT_OPEN
    }

    /** The record after [afterUpdate] decided [action] for the update [updateId]. */
    fun afterUpdateRecord(record: HomeRoleRecord, action: HomeRoleUpdateAction, updateId: Long): HomeRoleRecord =
        if (action == HomeRoleUpdateAction.NOTHING) record
        else record.copy(ask = HomeRoleAsk.PENDING, updateId = updateId)

    /** Whether the ask for [updateId] was already made or is already owed. */
    fun askedForUpdate(record: HomeRoleRecord, updateId: Long): Boolean =
        record.updateId == updateId && record.ask != HomeRoleAsk.NONE

    /**
     * Polylute sees itself as the home app, on a device with no Device Owner, at [level]. Returns the record to keep and, when an ask was
     * owed, the level to put back (the role came back by the dialog or by hand).
     *
     * The level to put back is the *remembered* one, read before it is overwritten with what is in force now (an update ended any pin).
     */
    fun onHome(record: HomeRoleRecord, level: ProductLevel?): Pair<HomeRoleRecord, HomeRoleOpenAction> {
        val inForce = level?.takeIf(::isRemembered)
        if (record.ask != HomeRoleAsk.NONE) {
            val back = record.level?.takeIf(::isRemembered)
            val next = record.copy(level = back ?: inForce, leftByChoice = false, ask = HomeRoleAsk.NONE)
            return next to (back?.let(HomeRoleOpenAction::Restore) ?: HomeRoleOpenAction.None)
        }
        if (inForce == null) return record to HomeRoleOpenAction.None
        val next = record.copy(level = inForce, leftByChoice = false)
        return next to HomeRoleOpenAction.None
    }

    /**
     * Polylute is not the home app now, on a device with no Device Owner, and the process is awake. An ask owed by an update is still
     * owed: [mayAsk] says this is an open of Polylute (not a window-focus look), and [held] that something else holds the screen (a
     * Maintenance window, a system dialog flow), so the ask waits for the next open. With no ask owed, Polylute being seen not home
     * while alive is the listener's own choice: the update later will not be a loss.
     */
    fun onNotHome(record: HomeRoleRecord, mayAsk: Boolean, held: Boolean): Pair<HomeRoleRecord, HomeRoleOpenAction> = when {
        record.ask == HomeRoleAsk.NONE ->
            (if (record.leftByChoice) record else record.copy(leftByChoice = true)) to HomeRoleOpenAction.None
        record.ask == HomeRoleAsk.PENDING && !record.leftByChoice && mayAsk && !held ->
            record.copy(ask = HomeRoleAsk.ASKED) to HomeRoleOpenAction.AskForRole
        else -> record to HomeRoleOpenAction.None
    }

    /**
     * The listener chose another home app (the page's picker): the exit stands and an ask owed for an earlier update is dropped, so
     * nothing asks again. Seeing Polylute as home again clears the mark ([onHome]), so a picker that was cancelled costs nothing.
     */
    fun onChoseToLeave(record: HomeRoleRecord): HomeRoleRecord =
        record.copy(leftByChoice = true, ask = HomeRoleAsk.NONE)
}
