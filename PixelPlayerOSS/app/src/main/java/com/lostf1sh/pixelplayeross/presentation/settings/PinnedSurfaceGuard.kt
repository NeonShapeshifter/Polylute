package com.lostf1sh.pixelplayeross.presentation.settings

import com.lostf1sh.pixelplayeross.R

/**
 * Opening another app's screen (Android's notification settings, the Wi-Fi and Bluetooth panels) while Android app pinning holds Polylute.
 *
 * The pin holds the task: Android refuses to start another app's screen, or ends the pin to do it, and the pin belongs to the listener, who
 * ends it with Android's own gesture. So nothing is launched; the listener is told how to get out of the pin ([R.string.system_surface_unpin_first]).
 * A dialog that opens inside this app's own task (the notification permission, the Bluetooth enable confirmation) is not such a screen and does
 * not come through here.
 *
 * @return true when [open] ran.
 */
internal inline fun openOtherAppScreenUnlessPinned(pinned: Boolean, notify: (Int) -> Unit, open: () -> Unit): Boolean {
    if (pinned) {
        notify(R.string.system_surface_unpin_first)
        return false
    }
    open()
    return true
}
