package com.lostf1sh.pixelplayeross.data.startup

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import java.io.File
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * B86: the noise marks that 1.1.0-1.4.2 wrote (synthetic text here) are removed once by a release and kept by a debug build, and a phone that never
 * had the folder, or that has it empty, is not an error.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class RetiredNoiseMarkCleanupTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val folder get() = File(context.filesDir, "noise-marks")

    @Before fun prepare() {
        folder.deleteRecursively()
    }

    @After fun cleanup() {
        folder.deleteRecursively()
    }

    private fun leaveMarks() {
        folder.mkdirs()
        File(folder, "noise-20261017-154012.txt").writeText("NOISE MARK\nsynthetic\n")
        File(folder, "noise-20261017-154012-1.txt").writeText("NOISE MARK\nsynthetic\n")
        File(folder, "stranger.bin").writeText("not ours")
    }

    @Test fun `a release removes the folder the retired tool wrote`() {
        leaveMarks()
        RetiredNoiseMarkCleanup.purge(context, debugBuild = false)
        assertThat(folder.exists()).isFalse()
    }

    @Test fun `a debug build keeps its marks`() {
        leaveMarks()
        RetiredNoiseMarkCleanup.purge(context, debugBuild = true)
        assertThat(folder.listFiles()!!.map { it.name }).containsExactly("noise-20261017-154012.txt", "noise-20261017-154012-1.txt", "stranger.bin")
    }

    @Test fun `no folder and an empty folder are not an error, and a second run does nothing`() {
        RetiredNoiseMarkCleanup.purge(context, debugBuild = false)
        folder.mkdirs()
        RetiredNoiseMarkCleanup.purge(context, debugBuild = false)
        assertThat(folder.exists()).isFalse()
        RetiredNoiseMarkCleanup.purge(context, debugBuild = false)
        assertThat(folder.exists()).isFalse()
    }

    @Test fun `it touches nothing but the folder, and the folder name is the one the tool used`() {
        assertThat(RetiredNoiseMarkCleanup.DIRECTORY).isEqualTo(com.lostf1sh.pixelplayeross.data.diagnostics.NoiseMark.DIRECTORY)
        val neighbour = File(context.filesDir, "detailed-logs").apply { mkdirs() }
        File(neighbour, "log.txt").writeText("synthetic")
        leaveMarks()
        RetiredNoiseMarkCleanup.purge(context, debugBuild = false)
        assertThat(File(neighbour, "log.txt").exists()).isTrue()
        neighbour.deleteRecursively()
    }
}
