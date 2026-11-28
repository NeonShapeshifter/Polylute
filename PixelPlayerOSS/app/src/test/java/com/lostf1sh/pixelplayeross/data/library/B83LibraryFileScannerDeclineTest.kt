package com.lostf1sh.pixelplayeross.data.library

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class B83LibraryFileScannerDeclineTest {

    @Test
    fun persistentMemory_declineAll_writesInSingleTransactionAndRespectsMaxDeclined() {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val realPrefs = base.getSharedPreferences("b83_decline_test", Context.MODE_PRIVATE)
        realPrefs.edit().clear().commit()

        var editCalls = 0
        var applyOrCommitCalls = 0
        val countingPrefs = object : SharedPreferences by realPrefs {
            override fun edit(): SharedPreferences.Editor {
                editCalls++
                val delegate = realPrefs.edit()
                return object : SharedPreferences.Editor by delegate {
                    override fun apply() {
                        applyOrCommitCalls++
                        delegate.apply()
                    }

                    override fun commit(): Boolean {
                        applyOrCommitCalls++
                        return delegate.commit()
                    }
                }
            }
        }
        val wrappedContext = object : ContextWrapper(base) {
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = countingPrefs
        }

        val memory = LibraryFileScanner.Memory.persistent(wrappedContext)
        val candidates = (1..25).map { idx ->
            LibraryFileWalk.Candidate(
                path = "/music/declined_$idx.flac",
                size = 1_000L + idx,
                modifiedMs = 2_000L + idx,
                why = if (idx % 2 == 0) LibraryFileWalk.Why.MISSING else LibraryFileWalk.Why.INCOMPLETE,
            )
        }

        memory.declineAll(candidates)

        assertThat(editCalls).isEqualTo(1)
        assertThat(applyOrCommitCalls).isEqualTo(1)
        candidates.forEach { candidate ->
            assertThat(memory.declined(candidate)).isTrue()
        }

        // Now exceed MAX_DECLINED (500) and verify pruning keeps the store bounded
        val overflow = (1..520).map { idx ->
            LibraryFileWalk.Candidate(
                path = "/music/overflow_$idx.flac",
                size = 5_000L + idx,
                modifiedMs = 6_000L + idx,
                why = LibraryFileWalk.Why.MISSING,
            )
        }
        memory.declineAll(overflow)
        assertThat(realPrefs.all.size).isAtMost(500)
        assertThat(memory.declined(overflow.last())).isTrue()
    }
}
