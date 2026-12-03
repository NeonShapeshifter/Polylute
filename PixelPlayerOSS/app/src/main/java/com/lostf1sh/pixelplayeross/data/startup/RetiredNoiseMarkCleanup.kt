package com.lostf1sh.pixelplayeross.data.startup

import android.content.Context
import com.lostf1sh.pixelplayeross.BuildConfig
import java.io.File
import timber.log.Timber

/**
 * B86: "Mark noise now" is a debug-build tool again. From 1.1.0 (B39-S2) to 1.4.2 it was in every build and could have left up to
 * twenty text files in `files/noise-marks/`, each with the song's title, the DAC's name and the phone model, plus a copy of the USB journal. A
 * release has no way to open or share them any more and PRIVACY.md no longer describes them, so the first start after the update removes the folder.
 *
 * A debug build keeps its marks: that is where the tool lives. Idempotent and safe to run on every start: nothing to do once the folder is gone, and a
 * folder that cannot be removed is logged and left, never thrown.
 */
object RetiredNoiseMarkCleanup {
    /** The folder the retired tool wrote to (`NoiseMark.DIRECTORY`, spelled out because the tool is not part of a release). */
    internal const val DIRECTORY = "noise-marks"

    fun purge(context: Context, debugBuild: Boolean = BuildConfig.DEBUG) {
        if (debugBuild) return
        purge(File(context.filesDir, DIRECTORY))
    }

    internal fun purge(directory: File): Boolean {
        if (!directory.exists()) return false
        return runCatching { directory.deleteRecursively() }
            .onFailure { Timber.tag("RetiredNoiseMark").w(it, "Could not remove the old noise marks") }
            .onSuccess { if (it) Timber.tag("RetiredNoiseMark").i("Removed the old noise marks") }
            .getOrDefault(false)
    }
}
