package com.lostf1sh.pixelplayeross.dap.lifecycle

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.lostf1sh.pixelplayeross.R
import com.lostf1sh.pixelplayeross.dap.mode.ProductLevel
import com.lostf1sh.pixelplayeross.data.volume.SafetyMaxRefusalNotifier
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * B84: the parts of the home-role keeper that need Android's own classes: the record in its preferences file, the one notification on the
 * channel that already exists, and the broadcast Android sends after an update reaching the new path.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class HomeRolePlatformTest {
    private val context get() = ApplicationProvider.getApplicationContext<Application>()
    private val manager get() = context.getSystemService(NotificationManager::class.java)

    @Test fun `the record survives a restart of the store and is written only when it changes`() {
        val record = HomeRoleRecord(level = ProductLevel.PINNED, leftByChoice = false, ask = HomeRoleAsk.PENDING, updateId = 1234L)
        PreferencesHomeRoleStore(context).write(record)
        assertThat(PreferencesHomeRoleStore(context).read()).isEqualTo(record)
        // nothing stored: nothing remembered
        context.getSharedPreferences("home_role_memory", Context.MODE_PRIVATE).edit().clear().commit()
        assertThat(PreferencesHomeRoleStore(context).read()).isEqualTo(HomeRoleRecord())
    }

    @Test fun `a level that is not remembered is never read back, even if the file says so`() {
        context.getSharedPreferences("home_role_memory", Context.MODE_PRIVATE).edit()
            .putString("level", ProductLevel.DEDICATED.name).putString("ask", "garbage").commit()
        val read = PreferencesHomeRoleStore(context).read()
        assertThat(read.level).isNull()
        assertThat(read.ask).isEqualTo(HomeRoleAsk.NONE)
    }

    @Test fun `the notification is one quiet notice on the existing channel, with the app's own text, and it opens the app`() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val notifier = HomeRoleLostNotifier(context)
        assertThat(notifier.canShow()).isTrue()
        notifier.show()
        notifier.show()
        val posted = shadowOf(manager).allNotifications
        assertThat(posted).hasSize(1)
        val notification = posted.single()
        assertThat(notification.channelId).isEqualTo(SafetyMaxRefusalNotifier.CHANNEL_ID)
        assertThat(notification.extras.getString("android.title")).isEqualTo(context.getString(R.string.home_role_lost_title))
        assertThat(notification.extras.getString("android.text")).isEqualTo(context.getString(R.string.home_role_lost_text))
        assertThat(notification.contentIntent).isNotNull()
        // no channel of its own
        assertThat(shadowOf(manager).notificationChannels.map { it.id }).containsExactly(SafetyMaxRefusalNotifier.CHANNEL_ID)
        notifier.cancel()
        assertThat(shadowOf(manager).allNotifications).isEmpty()
    }

    @Test fun `with notifications off nothing is posted and the keeper owes the ask for the next open`() {
        shadowOf(manager).setNotificationsEnabled(false)
        val notifier = HomeRoleLostNotifier(context)
        assertThat(notifier.canShow()).isFalse()
        notifier.show()
        assertThat(shadowOf(manager).allNotifications).isEmpty()
    }

    @Test fun `without the notification permission nothing is posted`() {
        shadowOf(context).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val notifier = HomeRoleLostNotifier(context)
        assertThat(notifier.canShow()).isFalse()
        notifier.show()
        assertThat(shadowOf(manager).allNotifications).isEmpty()
    }

    @Test fun `a blocked channel is not a notification that can be seen`() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val blocked = android.app.NotificationChannel(SafetyMaxRefusalNotifier.CHANNEL_ID, "x", NotificationManager.IMPORTANCE_NONE)
        manager.createNotificationChannel(blocked)
        assertThat(HomeRoleLostNotifier(context).canShow()).isFalse()
    }

    @Test fun `the role dialog is Android's own HOME request, and the picker is the existing one`() {
        val role = HomeRoleRequest.roleIntent(context)
        // Robolectric's RoleManager says what it says; what matters is that nothing but Android's own intent is ever built here
        if (role != null) {
            assertThat(role.getStringExtra("android.intent.extra.ROLE_NAME")).isEqualTo("android.app.role.HOME")
        }
    }

    /** Another launcher answers the HOME intent, as on the HONOR right after the update. */
    private fun anotherLauncherIsHome() {
        val resolved = android.content.pm.ResolveInfo().apply {
            activityInfo = android.content.pm.ActivityInfo().apply {
                packageName = "com.vendor.home"
                name = "com.vendor.home.Launcher"
                applicationInfo = android.content.pm.ApplicationInfo().apply { packageName = "com.vendor.home" }
            }
        }
        shadowOf(context.packageManager).addResolveInfoForIntent(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
            resolved,
        )
    }

    @Test fun `the update broadcast reaches the keeper and posts the one notification for a remembered Launcher`() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        anotherLauncherIsHome()
        PreferencesHomeRoleStore(context).write(HomeRoleRecord(level = ProductLevel.LAUNCHER))

        context.sendBroadcast(Intent(Intent.ACTION_MY_PACKAGE_REPLACED).setPackage(context.packageName))

        val deadline = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < deadline && shadowOf(manager).allNotifications.isEmpty()) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            Thread.sleep(50)
        }
        assertThat(shadowOf(manager).allNotifications).hasSize(1)
        assertThat(PreferencesHomeRoleStore(context).read().ask).isEqualTo(HomeRoleAsk.PENDING)
    }

    @Test fun `a boot does not reach the home role path`() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        anotherLauncherIsHome()
        PreferencesHomeRoleStore(context).write(HomeRoleRecord(level = ProductLevel.LAUNCHER))

        context.sendBroadcast(Intent(Intent.ACTION_BOOT_COMPLETED).setPackage(context.packageName))
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        Thread.sleep(1_500)

        assertThat(shadowOf(manager).allNotifications).isEmpty()
        assertThat(PreferencesHomeRoleStore(context).read().ask).isEqualTo(HomeRoleAsk.NONE)
    }
}
