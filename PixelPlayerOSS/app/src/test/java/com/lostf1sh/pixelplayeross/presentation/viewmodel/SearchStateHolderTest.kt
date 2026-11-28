package com.lostf1sh.pixelplayeross.presentation.viewmodel

import com.google.common.truth.Truth.assertThat
import com.lostf1sh.pixelplayeross.data.model.SearchFilterType
import com.lostf1sh.pixelplayeross.data.model.SearchResultItem
import com.lostf1sh.pixelplayeross.data.model.Song
import com.lostf1sh.pixelplayeross.data.repository.MusicRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

class SearchStateHolderTest {
    @Test
    fun `a query submitted before the host initializes still returns results`() = runTest {
        val repository = mockk<MusicRepository>()
        val match = SearchResultItem.SongItem(Song.emptySong().copy(title = "Prince"))
        every { repository.searchAll("prince", SearchFilterType.ALL) } returns flowOf(listOf(match))
        val holder = SearchStateHolder(repository, backgroundScope)

        holder.performSearch(" prince ")
        holder.initialize()
        holder.initialize()

        assertThat(holder.searchResponse.first { it != null }?.results).containsExactly(match)
        verify(exactly = 1) { repository.searchAll("prince", SearchFilterType.ALL) }
    }

    @Test
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun `an empty result is only published after the requested query finishes`() = runTest {
        val repository = mockk<MusicRepository>()
        val release = CompletableDeferred<Unit>()
        every { repository.searchAll("missing", SearchFilterType.ALL) } returns flow {
            release.await()
            emit(emptyList())
        }
        val holder = SearchStateHolder(repository, backgroundScope)
        holder.initialize()
        holder.performSearch("missing")
        advanceTimeBy(SEARCH_DEBOUNCE_MS + 1)
        assertThat(holder.searchResponse.value).isNull()

        release.complete(Unit)
        val response = checkNotNull(holder.searchResponse.first { it != null })
        assertThat(response.query).isEqualTo("missing")
        assertThat(response.results).isEmpty()
    }
}
