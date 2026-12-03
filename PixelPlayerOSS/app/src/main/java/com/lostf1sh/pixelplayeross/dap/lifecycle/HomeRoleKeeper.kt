package com.lostf1sh.pixelplayeross.dap.lifecycle

import android.content.Context
import com.lostf1sh.pixelplayeross.dap.mode.ProductLevel
import timber.log.Timber

/**
 * B84: puts [HomeRoleRestorePolicy] to work: reads and writes the record, posts or cancels the one notification. It starts nothing and
 * asks Android for nothing: the activity does that with what [onOpen] returns, because only an activity can show a role dialog or pin
 * itself. Main thread, or the receiver's own thread: every step is a few preference reads.
 */
internal class HomeRoleKeeper(
    private val store: HomeRoleStore,
    private val notice: HomeRoleNotice,
) {
    constructor(context: Context) : this(PreferencesHomeRoleStore(context), HomeRoleLostNotifier(context))

    /** What the receiver reads about the platform at one moment. */
    data class UpdateLook(val homeNow: Boolean, val isDeviceOwner: Boolean, val dedicatedExitChosen: Boolean)

    /**
     * `MY_PACKAGE_REPLACED`: decides, records the owed ask and posts the notification. Dedicated (a Device Owner) is
     * [HomeRoleUpdateAction.NOTHING], so it never sees a notification: `DapUpdateReturnPolicy` and the persistent preferred HOME bring it back.
     *
     * The platform hands the role to its own launcher while the package is being replaced, and nothing says that has finished by the time
     * this broadcast arrives. A look that still finds Polylute home, for a Polylute that was remembered as home, is therefore repeated every
     * [WATCH_STEP_MS] for up to [WATCH_WINDOW_MS] (the caller holds the broadcast open with `goAsync`); a phone that keeps the role pays that
     * once per update and nothing else happens. The first look that finds the role gone decides.
     */
    suspend fun afterUpdate(
        updateId: Long,
        look: () -> UpdateLook,
        pause: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
    ): HomeRoleUpdateAction {
        var waited = 0L
        while (true) {
            val seen = look()
            val record = store.read()
            val action = HomeRoleRestorePolicy.afterUpdate(
                wasHomeLevel = record.level,
                homeNow = seen.homeNow,
                isDeviceOwner = seen.isDeviceOwner,
                exitChosen = record.leftByChoice || seen.dedicatedExitChosen,
                askedForThisUpdate = HomeRoleRestorePolicy.askedForUpdate(record, updateId),
                notificationsAllowed = notice.canShow(),
            )
            val watch = action == HomeRoleUpdateAction.NOTHING && seen.homeNow && !seen.isDeviceOwner &&
                HomeRoleRestorePolicy.isRemembered(record.level) && !record.leftByChoice && !seen.dedicatedExitChosen &&
                waited < WATCH_WINDOW_MS
            if (watch) {
                pause(WATCH_STEP_MS)
                waited += WATCH_STEP_MS
                continue
            }
            store.write(HomeRoleRestorePolicy.afterUpdateRecord(record, action, updateId))
            if (action == HomeRoleUpdateAction.NOTIFY) notice.show()
            Timber.tag(TAG).i(
                "Package replaced: remembered=%s home=%s owner=%s left=%s update=%d waited=%dms -> %s",
                record.level, seen.homeNow, seen.isDeviceOwner, record.leftByChoice, updateId, waited, action,
            )
            return action
        }
    }

    /**
     * A look at Polylute's own home role while the app is alive (a resume, or a window focus). Never for a Device Owner: Dedicated is not
     * remembered and is not asked.
     *
     * @param level the level in force (`ProductModeState.level`), meaningful only when [homeNow].
     * @param mayAsk an open of Polylute (a resume), not a window-focus look.
     * @param held something deliberately holds the screen (Maintenance, a system-dialog flow): the ask waits for the next open.
     */
    fun onOpen(homeNow: Boolean, isDeviceOwner: Boolean, level: ProductLevel?, mayAsk: Boolean, held: Boolean): HomeRoleOpenAction {
        if (isDeviceOwner) return HomeRoleOpenAction.None
        val record = store.read()
        val (next, action) = if (homeNow) HomeRoleRestorePolicy.onHome(record, level)
        else HomeRoleRestorePolicy.onNotHome(record, mayAsk, held)
        store.write(next)
        if (action is HomeRoleOpenAction.Restore || (homeNow && record.ask != HomeRoleAsk.NONE)) notice.cancel()
        if (action == HomeRoleOpenAction.AskForRole) notice.cancel()
        if (action != HomeRoleOpenAction.None) Timber.tag(TAG).i("Home role look: home=%s level=%s -> %s", homeNow, level, action)
        return action
    }

    /** The listener opened the page's home picker to choose another launcher (the exit stands until Polylute is seen as home again). */
    fun choseToLeave() {
        store.write(HomeRoleRestorePolicy.onChoseToLeave(store.read()))
        notice.cancel()
    }

    internal companion object {
        private const val TAG = "HomeRoleKeeper"
        const val WATCH_STEP_MS = 1_000L
        const val WATCH_WINDOW_MS = 8_000L
    }
}
