package com.lostf1sh.pixelplayeross.presentation.settings

import android.app.Application
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.lostf1sh.pixelplayeross.R
import com.lostf1sh.pixelplayeross.presentation.components.openAppNotificationSettings
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * FRONT-FIX 6: another app's settings screen is not opened while Android app pinning holds Polylute; the listener is told how to get out of the
 * pin, and nothing is launched.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PinnedSurfaceGuardTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    @Test fun `pinned shows the pinned message and opens nothing`() {
        val messages = mutableListOf<Int>()
        var opened = 0
        val ran = openOtherAppScreenUnlessPinned(pinned = true, notify = { messages += it }) { opened++ }
        assertThat(ran).isFalse()
        assertThat(opened).isEqualTo(0)
        assertThat(messages).containsExactly(R.string.system_surface_unpin_first)
    }

    @Test fun `not pinned opens the screen and says nothing`() {
        val messages = mutableListOf<Int>()
        var opened = 0
        val ran = openOtherAppScreenUnlessPinned(pinned = false, notify = { messages += it }) { opened++ }
        assertThat(ran).isTrue()
        assertThat(opened).isEqualTo(1)
        assertThat(messages).isEmpty()
    }

    @Test fun `the app notification settings are not launched while pinned`() {
        val messages = mutableListOf<Int>()
        openAppNotificationSettings(context, pinned = true, notify = { messages += it })
        assertThat(messages).containsExactly(R.string.system_surface_unpin_first)
        assertThat(shadowOf(context as Application).nextStartedActivity).isNull()
    }

    @Test fun `the app notification settings are launched when not pinned`() {
        val messages = mutableListOf<Int>()
        openAppNotificationSettings(context, pinned = false, notify = { messages += it })
        assertThat(messages).isEmpty()
        val started: Intent = shadowOf(context as Application).nextStartedActivity
        assertThat(started.action).isEqualTo(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        assertThat(started.getStringExtra(Settings.EXTRA_APP_PACKAGE)).isEqualTo(context.packageName)
    }
}
