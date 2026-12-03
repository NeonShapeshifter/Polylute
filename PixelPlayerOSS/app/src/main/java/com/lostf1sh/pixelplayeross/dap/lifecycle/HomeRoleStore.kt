package com.lostf1sh.pixelplayeross.dap.lifecycle

import android.content.Context
import androidx.core.content.edit
import com.lostf1sh.pixelplayeross.dap.mode.ProductLevel

/** Where [HomeRoleRecord] lives (B84). A seam, so the keeper runs on the JVM without a device. */
internal interface HomeRoleStore {
    fun read(): HomeRoleRecord
    fun write(record: HomeRoleRecord)
}

/**
 * The record in its own preferences file, read synchronously: the update receiver and the activity's resume both need it at once, and a
 * DataStore read would make the receiver wait on I/O it cannot hold the broadcast for. Written with `commit()`, like [com.lostf1sh.pixelplayeross.dap.mode.ProductModeStore],
 * and only when it changed: it is read at every resume and window focus. Not part of any backup (it describes a device's role, not a listener's library).
 */
internal class PreferencesHomeRoleStore(context: Context) : HomeRoleStore {
    private val preferences = context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    override fun read(): HomeRoleRecord = HomeRoleRecord(
        level = preferences.getString(KEY_LEVEL, null)
            ?.let { stored -> ProductLevel.entries.firstOrNull { it.name == stored } }
            ?.takeIf(HomeRoleRestorePolicy::isRemembered),
        leftByChoice = preferences.getBoolean(KEY_LEFT, false),
        ask = preferences.getString(KEY_ASK, null)
            ?.let { stored -> HomeRoleAsk.entries.firstOrNull { it.name == stored } }
            ?: HomeRoleAsk.NONE,
        updateId = preferences.getLong(KEY_UPDATE_ID, 0L),
    )

    override fun write(record: HomeRoleRecord) {
        if (record == read()) return
        // commit = true: the ask is marked before the dialog is launched, and the receiver may be gone right after
        preferences.edit(commit = true) {
            putString(KEY_LEVEL, record.level?.name)
            putBoolean(KEY_LEFT, record.leftByChoice)
            putString(KEY_ASK, record.ask.name)
            putLong(KEY_UPDATE_ID, record.updateId)
        }
    }

    private companion object {
        const val NAME = "home_role_memory"
        const val KEY_LEVEL = "level"
        const val KEY_LEFT = "left_by_choice"
        const val KEY_ASK = "ask"
        const val KEY_UPDATE_ID = "update_id"
    }
}
