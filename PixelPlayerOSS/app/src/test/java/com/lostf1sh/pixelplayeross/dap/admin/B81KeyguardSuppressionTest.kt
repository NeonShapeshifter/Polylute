package com.lostf1sh.pixelplayeross.dap.admin

import android.app.ActivityManager
import android.app.Application
import android.app.KeyguardManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.lostf1sh.pixelplayeross.data.diagnostics.MaintenanceOverride
import com.lostf1sh.pixelplayeross.data.diagnostics.MaintenanceOverrideStore
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

@Implements(DevicePolicyManager::class)
class B81KeyguardPolicyShadow {
    private var features = DevicePolicyManager.LOCK_TASK_FEATURE_NONE
    private var permittedPackages = emptySet<String>()

    @Implementation
    fun isDeviceOwnerApp(packageName: String): Boolean = packageName == ownerPackage

    @Implementation
    fun setLockTaskPackages(admin: ComponentName, packages: Array<String>) {
        permittedPackages = packages.toSet()
    }

    @Implementation
    fun isLockTaskPermitted(packageName: String): Boolean = packageName in permittedPackages

    @Implementation
    fun setLockTaskFeatures(admin: ComponentName, flags: Int) {
        features = flags
    }

    @Implementation
    fun getLockTaskFeatures(admin: ComponentName): Int = features

    @Implementation
    fun setKeyguardDisabled(admin: ComponentName, disabled: Boolean): Boolean =
        !disabled || acceptsDisable

    companion object {
        var ownerPackage: String? = null
        var acceptsDisable = false
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, shadows = [B81KeyguardPolicyShadow::class])
class B81KeyguardSuppressionTest {
    private val context: Application get() = ApplicationProvider.getApplicationContext()
    private val policy get() = context.getSystemService(DevicePolicyManager::class.java)
    private val activity get() = shadowOf(context.getSystemService(ActivityManager::class.java))
    private val keyguard get() = shadowOf(context.getSystemService(KeyguardManager::class.java))
    private lateinit var owner: DapDeviceOwnerController
    private lateinit var store: DapContainmentStore

    @Before
    fun setUp() {
        B81KeyguardPolicyShadow.acceptsDisable = false
        owner = DapDeviceOwnerController(context)
        store = DapContainmentStore(context)
        B81KeyguardPolicyShadow.ownerPackage = context.packageName
        activity.setLockTaskModeState(ActivityManager.LOCK_TASK_MODE_NONE)
        keyguard.setIsDeviceSecure(false)
        keyguard.setIsDeviceLocked(false)
        store.setDedicatedModeEnabled(false)
        owner.reconcileKeyguardPolicy()
        store.setDedicatedModeEnabled(true)
        owner.setDapLockScreenEnabled(true)
    }

    @Test
    fun `a mask alone does not confirm suppression before lock task is held`() {
        policy.setLockTaskFeatures(owner.adminComponent, DapKeyguardPolicy.APPLIANCE_WAKE_FEATURES)
        assertThat(owner.isSystemKeyguardSuppressed()).isFalse()
        activity.setLockTaskModeState(ActivityManager.LOCK_TASK_MODE_LOCKED)
        assertThat(owner.isSystemKeyguardSuppressed()).isTrue()
        policy.setLockTaskFeatures(owner.adminComponent, DapKeyguardPolicy.SYSTEM_KEYGUARD_IN_WAKE_FEATURES)
        assertThat(owner.isSystemKeyguardSuppressed()).isFalse()
    }

    @Test
    fun `maintenance needs a successful disable and a later refusal invalidates it`() {
        owner.reconcileKeyguardPolicy()
        assertThat(owner.isSystemKeyguardSuppressed()).isFalse()

        B81KeyguardPolicyShadow.acceptsDisable = true
        owner.reconcileKeyguardPolicy()
        val otherController = DapDeviceOwnerController(context)
        assertThat(otherController.isSystemKeyguardSuppressed()).isTrue()

        B81KeyguardPolicyShadow.acceptsDisable = false
        otherController.reconcileKeyguardPolicy()
        assertThat(owner.isSystemKeyguardSuppressed()).isFalse()
    }

    @Test
    fun `live credentials mode and maintenance override outrank a successful disable`() {
        B81KeyguardPolicyShadow.acceptsDisable = true
        owner.reconcileKeyguardPolicy()
        assertThat(owner.isSystemKeyguardSuppressed()).isTrue()

        keyguard.setIsDeviceSecure(true)
        assertThat(owner.isSystemKeyguardSuppressed()).isFalse()
        keyguard.setIsDeviceSecure(false)
        keyguard.setIsDeviceLocked(true)
        assertThat(owner.isSystemKeyguardSuppressed()).isFalse()
        keyguard.setIsDeviceLocked(false)

        val overrides = MaintenanceOverrideStore(context)
        overrides.setActive(MaintenanceOverride.DAP_LOCK_SCREEN_INTEGRATION, true)
        assertThat(owner.isSystemKeyguardSuppressed()).isFalse()
        overrides.clearAll()
        assertThat(owner.isSystemKeyguardSuppressed()).isTrue()

        activity.setLockTaskModeState(ActivityManager.LOCK_TASK_MODE_PINNED)
        assertThat(owner.isSystemKeyguardSuppressed()).isFalse()
        activity.setLockTaskModeState(ActivityManager.LOCK_TASK_MODE_NONE)
        store.setDedicatedModeEnabled(false)
        assertThat(owner.isSystemKeyguardSuppressed()).isFalse()
    }
}
