package com.lostf1sh.pixelplayeross.dap.lifecycle

import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import com.lostf1sh.pixelplayeross.dap.mode.HomePicker

/**
 * B84: the one ask for the home role, with nothing of Polylute's own drawn: Android's role dialog (the role API is there from API 29, the app's minimum), or, where the platform has
 * no such dialog for this role, the home picker the page already uses ([HomePicker], no package and no component of any brand).
 *
 * A listener's "no" in the role dialog is a final answer, never a reason to open the picker: the picker is for a platform that *cannot* show
 * the dialog (the role unavailable, no activity to answer the intent), decided by the caller from [roleIntent] being null or
 * the start throwing.
 */
internal object HomeRoleRequest {

    /** Android's own dialog for the HOME role, or null when this device cannot show it (role unavailable, already held). */
    fun roleIntent(context: Context): Intent? {
        val roles = context.getSystemService(RoleManager::class.java) ?: return null
        if (!roles.isRoleAvailable(RoleManager.ROLE_HOME) || roles.isRoleHeld(RoleManager.ROLE_HOME)) return null
        return roles.createRequestRoleIntent(RoleManager.ROLE_HOME)
    }

    /** The fallback: the existing home picker, or null when the device has none either. */
    fun pickerIntent(context: Context): Intent? = HomePicker.resolveIntent(context)
}
