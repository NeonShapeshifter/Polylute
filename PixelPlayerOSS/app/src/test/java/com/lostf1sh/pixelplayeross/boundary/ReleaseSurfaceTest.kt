package com.lostf1sh.pixelplayeross.boundary

import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.lostf1sh.pixelplayeross.BuildConfig
import com.lostf1sh.pixelplayeross.R
import com.lostf1sh.pixelplayeross.data.dac.fiio.DacEqPreGainSenseSwitch
import com.lostf1sh.pixelplayeross.data.dac.fiio.DacEqWriteSwitch
import com.lostf1sh.pixelplayeross.data.dac.fiio.PreGainSense
import com.lostf1sh.pixelplayeross.data.service.player.RateSwitchPrerollSetting
import com.lostf1sh.pixelplayeross.presentation.components.NoiseMarkPolicy
import com.lostf1sh.pixelplayeross.presentation.settings.MaintenanceToolsPolicy
import java.io.File
import java.util.Locale
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * B35 (R6): the release build shows no debug surface. The same class runs in both variants and each asserts the answer of its own build
 * from the real `BuildConfig.DEBUG`, so the debug run proves the checks are not vacuous (the thing they look for is there) and the release
 * run (`./gradlew :app:testReleaseUnitTest --tests '*ReleaseSurfaceTest'`) proves it is gone:
 *
 * - the debug source set's classes (the `SET_*` receiver, the capture and the DAC EQ commands, the button-sheet activity) are not in the release;
 * - B86: "Mark noise now" (the row in the More sheet and in Maintenance, its dialog and the code that writes the file) is a debug build's too; B39-S2
 *   had put it in every build. What the detailed log reads from the same object (the stream's state and the output's seconds) stays in every build;
 * - the test crash row is not offered, and the persisted
 *   debug switches (the DAC EQ write override, the rate-switch preroll, the pre-gain sense) ignore what is stored
 *   in their files and refuse to be set.
 *
 * What the release *artifact* contains is a separate check, `tools/release-surface/check_release_surface.py`, run on the built bundle.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class ReleaseSurfaceTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val debugBuild = BuildConfig.DEBUG

    private val switches = listOf(
        DacEqWriteSwitch::class.java,
        DacEqPreGainSenseSwitch::class.java,
        RateSwitchPrerollSetting::class.java,
    )

    /** The process-wide singletons cache what they read once; each test starts them over. */
    private fun forgetSingletons() {
        for (type in switches) type.getDeclaredField("shared").apply { isAccessible = true }.set(null, null)
    }

    private fun prefs(name: String) = context.getSharedPreferences(name, Context.MODE_PRIVATE)

    @Before
    fun fresh() {
        forgetSingletons()
    }

    @After
    fun clean() {
        forgetSingletons()
        for (name in listOf(DacEqWriteSwitch.PREFERENCES, RateSwitchPrerollSetting.PREFERENCES)) {
            prefs(name).edit().clear().commit()
        }
    }

    @Test
    fun `the debug source set exists in a debug build and in no other`() {
        val debugOnly = listOf(
            "com.lostf1sh.pixelplayeross.dap.admin.DapDebugPolicyReceiver",   // every SET_* override and the read-only probes
            "com.lostf1sh.pixelplayeross.dap.admin.DirectPathCapture",
            "com.lostf1sh.pixelplayeross.dap.admin.DacEqDebugCommands",
            "com.lostf1sh.pixelplayeross.ui.ds.DapButtonSheetActivity",
        )
        for (name in debugOnly) {
            val present = runCatching { Class.forName(name) }.isSuccess
            assertThat(present).isEqualTo(debugBuild)
        }
    }

    @Test
    fun `the noise mark row is offered in a debug build and in no other, and the old debug hooks are gone from both`() {
        // B86: the same decision the Maintenance row and the More sheet row ask, for both builds
        assertThat(NoiseMarkPolicy.offered()).isEqualTo(debugBuild)
        assertThat(NoiseMarkPolicy.offered(debugBuild = false)).isFalse()
        assertThat(NoiseMarkPolicy.offered(debugBuild = true)).isTrue()
        // the object stays in the main source set: the detailed log reads the stream's state through it (R8 keeps that half only)
        assertThat(runCatching { Class.forName("com.lostf1sh.pixelplayeross.data.diagnostics.NoiseMark") }.isSuccess).isTrue()
        // the hook object and the provider that installed it in a debug build are gone for good, in both variants
        for (gone in listOf("com.lostf1sh.pixelplayeross.data.diagnostics.DebugHooks", "com.lostf1sh.pixelplayeross.dap.admin.DebugHooksProvider")) {
            assertThat(runCatching { Class.forName(gone) }.isSuccess).isFalse()
        }
    }

    @Test
    fun `the test crash is offered in a debug build and in no other, whatever the page asks`() {
        assertThat(MaintenanceToolsPolicy.offersTestCrash()).isEqualTo(debugBuild)
        assertThat(MaintenanceToolsPolicy.offersTestCrash(debugBuild = false)).isFalse()
    }

    @Test
    fun `a stored DAC EQ write override opens the gate in a debug build and never in another`() {
        prefs(DacEqWriteSwitch.PREFERENCES).edit().putBoolean(DacEqWriteSwitch.KEY, true).commit()

        val switch = DacEqWriteSwitch.shared(context)
        assertThat(switch.isAllowed()).isEqualTo(debugBuild)

        switch.set(false)
        switch.set(true)                                                    // somebody asks for it
        assertThat(switch.isAllowed()).isEqualTo(debugBuild)
        if (!debugBuild) {
            // refused, not stored: the file still holds only what was put there by hand
            assertThat(prefs(DacEqWriteSwitch.PREFERENCES).getBoolean(DacEqWriteSwitch.KEY, false)).isTrue()
            switch.set(false)
            assertThat(prefs(DacEqWriteSwitch.PREFERENCES).getBoolean(DacEqWriteSwitch.KEY, false)).isTrue()
        }
    }

    @Test
    fun `a stored rate-switch preroll is applied in a debug build and reads zero in another`() {
        prefs(RateSwitchPrerollSetting.PREFERENCES).edit().putInt(RateSwitchPrerollSetting.KEY, 500).commit()

        val setting = RateSwitchPrerollSetting.shared(context)
        assertThat(setting.ms()).isEqualTo(if (debugBuild) 500 else 0)
        assertThat(setting.set(250)).isEqualTo(debugBuild)
        assertThat(setting.ms()).isEqualTo(if (debugBuild) 250 else 0)
    }

    @Test
    fun `a stored pre-gain sense answers in a debug build and is ignored in another`() {
        prefs(DacEqWriteSwitch.PREFERENCES).edit().putString(DacEqPreGainSenseSwitch.KEY, "boost").commit()

        val switch = DacEqPreGainSenseSwitch.shared(context)
        assertThat(switch.override()).isEqualTo(if (debugBuild) PreGainSense.BOOST else null)
        switch.set(PreGainSense.ATTENUATION)
        assertThat(switch.override()).isEqualTo(if (debugBuild) PreGainSense.ATTENUATION else null)
    }

    // ── the name (B35-fix1 R3): the debug app is another app and says so ─────────────────────────────────────────────────────────

    @Test
    fun `the app is named Polylute in a release and Polylute Debug in a debug build, in every language`() {
        val expected = if (debugBuild) "Polylute Debug" else "Polylute"
        for (tag in listOf("en", "es", "sv")) {
            val localized = context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(Locale.forLanguageTag(tag)) })
            assertWithMessage(tag).that(localized.getString(R.string.app_name)).isEqualTo(expected)
        }
        assertThat(context.packageManager.getApplicationLabel(context.applicationInfo).toString()).isEqualTo(expected)
    }

    @Test
    fun `the in app name keeps its localized fallback and the installer uses a resource label`() {
        fun appName(file: File) = Regex("""<string name="app_name"[^>]*>([^<]*)</string>""").find(file.readText())?.groupValues?.get(1)
        assertThat(appName(File(app, "main/res/values/strings.xml"))).isEqualTo("Polylute")
        assertThat(appName(File(app, "debug/res/values/strings.xml"))).isEqualTo("Polylute Debug")
        // a localized app_name would outrank the default one the debug source set overrides, and the debug app would be named after the release
        for (set in listOf("main", "debug")) {
            File(app, "$set/res").listFiles { dir -> dir.isDirectory && dir.name.startsWith("values-") }.orEmpty().forEach { dir ->
                dir.listFiles().orEmpty().filter { it.extension == "xml" }.forEach {
                    assertWithMessage("${it.path} defines app_name").that(it.readText()).doesNotContain("name=\"app_name\"")
                }
            }
        }
        // B48-4: the application and the launcher entries name the app by the resource (the debug source set overrides its value), not by a literal
        assertThat(File(app, "main/AndroidManifest.xml").readText()).contains("android:label=\"@string/app_name\"")
        assertThat(File(app, "main/AndroidManifest.xml").readText()).doesNotContain("appLabel")
        assertThat(File(app, "release/AndroidManifest.xml").takeIf { it.isFile }?.readText().orEmpty()).doesNotContain("Polylute Debug")
    }

    // ── the sources, in either variant: what a release is made of ────────────────────────────────────

    private val app = File("src")

    @Test
    fun `no action of the debug bridge is spelled in the main manifest or the main sources`() {
        val actions = Regex("""android:name="(com\.lostf1sh\.pixelplayeross\.debug\.[A-Z_]+)"""")
            .findAll(File(app, "debug/AndroidManifest.xml").readText()).map { it.groupValues[1] }.toList()
        assertThat(actions).isNotEmpty()
        val main = File(app, "main/AndroidManifest.xml").readText() +
            File(app, "main/java").walkTopDown().filter { it.isFile && it.extension == "kt" }.joinToString("\n") { it.readText() }
        for (action in actions) assertThat(main).doesNotContain(action)
        for (variant in listOf("release", "benchmark")) {
            val manifest = File(app, "$variant/AndroidManifest.xml")
            if (manifest.isFile) {
                assertThat(manifest.readText()).doesNotContain("pixelplayeross.debug.")
                assertThat(manifest.readText()).doesNotContain("DapDebugPolicyReceiver")
            }
        }
        assertThat(File(app, "main/AndroidManifest.xml").readText()).doesNotContain("DapDebugPolicyReceiver")
    }

    @Test
    fun `B86 both noise mark rows sit behind the policy, and nothing else in the main sources opens the mark`() {
        fun code(file: File) = file.readLines().filterNot { it.trim().let { line -> line.startsWith("*") || line.startsWith("//") || line.startsWith("/*") } }
            .joinToString("\n") { it.substringBefore("//") }.replace("\r\n", "\n")
        val components = "main/java/com/lostf1sh/pixelplayeross/presentation/components"
        val sheet = code(File(app, "$components/SongInfoBottomSheet.kt"))
        val maintenance = code(File(app, "main/java/com/lostf1sh/pixelplayeross/presentation/screens/MaintenanceScreen.kt"))
        // the More sheet: one guard, ahead of the row, the state and the dialog
        val sheetGuard = sheet.indexOf("if (onViewTrackDetails != null && NoiseMarkPolicy.offered()) {")
        assertThat(sheetGuard).isAtLeast(0)
        for (name in listOf("rememberNoiseMarkState()", "R.string.noise_mark)", "NoiseMarkDialog(noiseMark)", "R.string.more_group_diagnostics")) {
            assertWithMessage(name).that(sheet.indexOf(name)).isGreaterThan(sheetGuard)
            assertWithMessage(name).that(sheet.indexOf(name)).isEqualTo(sheet.lastIndexOf(name))
        }
        // Maintenance: the page's parameter defaults to the policy and one `if` holds the row, the state and the dialog
        assertThat(maintenance).contains("offersNoiseMark: Boolean = NoiseMarkPolicy.offered(),")
        val maintenanceGuard = maintenance.indexOf("if (offersNoiseMark) {")
        assertThat(maintenanceGuard).isAtLeast(0)
        for (name in listOf("rememberNoiseMarkState()", "R.string.noise_mark)", "NoiseMarkDialog(noiseMark)")) {
            assertWithMessage(name).that(maintenance.indexOf(name)).isGreaterThan(maintenanceGuard)
            assertWithMessage(name).that(maintenance.indexOf(name)).isEqualTo(maintenance.lastIndexOf(name))
        }
        // the gate is the policy and not a second spelling of BuildConfig.DEBUG at the call sites
        assertThat(sheet).doesNotContain("BuildConfig.DEBUG")
        assertThat(maintenance).doesNotContain("BuildConfig.DEBUG")
        assertThat(code(File(app, "$components/NoiseMarkAction.kt"))).contains("fun offered(debugBuild: Boolean = BuildConfig.DEBUG): Boolean = debugBuild")
        // nobody else in the main sources uses the mark's state, its dialog, its writer or its strings
        val users = File(app, "main/java").walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { file ->
                val c = code(file)
                listOf("rememberNoiseMarkState", "NoiseMarkDialog", "NoiseMark.mark(", "NoiseMark.shareIntent", "R.string.noise_mark").any { c.contains(it) }
            }.map { it.name }.toList()
        assertThat(users).containsExactly("NoiseMarkAction.kt", "NoiseMark.kt", "SongInfoBottomSheet.kt", "MaintenanceScreen.kt")
        // and the one-time clean-up of the files 1.1.0-1.4.2 wrote is scheduled from the application, outside the debug build
        assertThat(code(File(app, "main/java/com/lostf1sh/pixelplayeross/PixelPlayerApplication.kt"))).contains("RetiredNoiseMarkCleanup.purge(this@PixelPlayerApplication)")
    }

    @Test
    fun `the main source set never refers to a class of the debug source set`() {
        val debugClasses = File(app, "debug/java").walkTopDown().filter { it.isFile && it.extension == "kt" }
            .flatMap { file ->
                Regex("""^(?:internal |private )?(?:class|object|interface)\s+(\w+)""", RegexOption.MULTILINE)
                    .findAll(file.readText()).map { it.groupValues[1] }
            }.toSet()
        assertThat(debugClasses).containsAtLeast("DapDebugPolicyReceiver", "DapButtonSheetActivity")
        // B39-S2: the noise mark is not a debug class (B86: its row is gated by NoiseMarkPolicy in the main sources, not moved to the debug source set)
        assertThat(debugClasses).doesNotContain("NoiseMark")
        val main = File(app, "main/java").walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        for (file in main) {
            val code = file.readLines().filterNot { it.trim().let { line -> line.startsWith("*") || line.startsWith("//") || line.startsWith("/*") } }
                .joinToString("\n") { it.substringBefore("//") }
            for (name in debugClasses) {
                assertWithMessage("${file.name} refers to $name").that(Regex("""\b$name\b""").containsMatchIn(code)).isFalse()
            }
        }
    }
}
