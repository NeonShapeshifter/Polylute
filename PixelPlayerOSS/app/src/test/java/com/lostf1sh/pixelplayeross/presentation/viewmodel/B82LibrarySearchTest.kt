package com.lostf1sh.pixelplayeross.presentation.viewmodel

import com.google.common.truth.Truth.assertThat
import com.lostf1sh.pixelplayeross.data.library.folderDiscHasSongs
import com.lostf1sh.pixelplayeross.data.library.folderDiscSongsInOrder
import com.lostf1sh.pixelplayeross.data.library.sortSongsForFolderView
import com.lostf1sh.pixelplayeross.data.model.MusicFolder
import com.lostf1sh.pixelplayeross.data.model.Song
import com.lostf1sh.pixelplayeross.data.model.SortOption
import kotlinx.collections.immutable.toImmutableList
import org.junit.jupiter.api.Test

class B82LibrarySearchTest {

    private fun song(
        id: String,
        title: String,
        artist: String = "Someone",
        album: String = "Some Album",
        path: String = "/storage/emulated/0/Music/$id.flac",
        trackNumber: Int = 1,
    ) = Song.emptySong().copy(
        id = id,
        title = title,
        artist = artist,
        album = album,
        path = path,
        trackNumber = trackNumber,
    )

    @Test
    fun `hey ranks Hey and Hey Jude above Choke by THEY`() {
        val choke = song("1", title = "Choke", artist = "I Dont Know How But They Found Me")
        val heyJude = song("2", title = "Hey Jude", artist = "The Beatles")
        val hey = song("3", title = "Hey", artist = "Pixies")

        // Alphabetical input order puts Choke first.
        val sorted = listOf(choke, heyJude, hey)
        val ranked = LibraryTabSearch.filterSongs(sorted, "hey")

        assertThat(ranked.map { it.title }).containsExactly("Hey", "Hey Jude", "Choke").inOrder()
    }

    @Test
    fun `song search never matches filesystem path segments`() {
        val neon = song(
            id = "10",
            title = "Neon Lights",
            artist = "Solar",
            album = "Night Drive",
            path = "/storage/emulated/0/Music/FLAC/archive.flac",
        )
        val folder = MusicFolder(
            path = "/storage/emulated/0/Music/FLAC",
            name = "FLAC",
            songs = listOf(neon).toImmutableList(),
            musicRootPath = "/storage/emulated/0/Music",
        )

        for (noise in listOf("storage", "emulated", "music", "flac", "archive")) {
            assertThat(LibraryTabSearch.songMatches(noise, neon)).isFalse()
            assertThat(LibraryTabSearch.filterSongs(listOf(neon), noise)).isEmpty()
            assertThat(folderDiscSongsInOrder(folder, SortOption.FolderNameAZ, noise)).isEmpty()
            assertThat(folderDiscHasSongs(folder, noise)).isFalse()
        }
    }

    @Test
    fun `multi-token cross-field matches and full phrase outranks split match`() {
        val neonLights = song("1", title = "Neon Lights", artist = "Solar", album = "Night Drive")
        val splitLights = song("2", title = "Lights", artist = "Neon", album = "Other")
        val unrelated = song("3", title = "Sunset", artist = "Solar", album = "Day")
        val all = listOf(splitLights, neonLights, unrelated)

        assertThat(LibraryTabSearch.filterSongs(all, "solar neon").map { it.id })
            .containsExactly("1")
        assertThat(LibraryTabSearch.filterSongs(all, "solar missing")).isEmpty()

        val phraseRanked = LibraryTabSearch.filterSongs(all, "neon lights")
        assertThat(phraseRanked.map { it.id }).containsExactly("1", "2").inOrder()

        // Shorter token must not double-count inside a longer token in the same text.
        assertThat(LibraryTabSearch.matchesQuery("Álbum A", "Álbum B", "Rock/Álbum B")).isFalse()
    }

    @Test
    fun `tie-breaker preserves original tab sort order on equal relevance`() {
        val zSong = song("z", title = "Hey Zeta", artist = "Artist Z")
        val aSong = song("a", title = "Hey Alpha", artist = "Artist A")
        // Simulate Z->A tab sort order: both have LEADING_WORD for "hey", so Z->A order must be preserved.
        val zaOrder = listOf(zSong, aSong)
        assertThat(LibraryTabSearch.filterSongs(zaOrder, "hey").map { it.id })
            .containsExactly("z", "a").inOrder()
    }

    @Test
    fun `folderDiscSongsInOrder and folderDiscHasSongs match visible filtered folder songs`() {
        val choke = song(
            id = "1",
            title = "Choke",
            artist = "I Dont Know How But They Found Me",
            album = "Razzmatazz",
            path = "/storage/emulated/0/Music/Mix/01.flac",
            trackNumber = 1,
        )
        val heyJude = song(
            id = "2",
            title = "Hey Jude",
            artist = "The Beatles",
            album = "Past Masters",
            path = "/storage/emulated/0/Music/Mix/02.flac",
            trackNumber = 2,
        )
        val hey = song(
            id = "3",
            title = "Hey",
            artist = "Pixies",
            album = "Doolittle",
            path = "/storage/emulated/0/Music/Mix/03.flac",
            trackNumber = 3,
        )
        val folder = MusicFolder(
            path = "/storage/emulated/0/Music/Mix",
            name = "Mix",
            songs = listOf(choke, heyJude, hey).toImmutableList(),
            musicRootPath = "/storage/emulated/0/Music",
        )

        val visibleOrder = LibraryTabSearch.filterSongs(
            sortSongsForFolderView(folder.songs, SortOption.FolderNameAZ),
            "hey",
        )
        val discOrder = folderDiscSongsInOrder(folder, SortOption.FolderNameAZ, "hey")
        assertThat(discOrder).isEqualTo(visibleOrder)
        assertThat(discOrder.map { it.title }).containsExactly("Hey", "Hey Jude", "Choke").inOrder()
        assertThat(folderDiscHasSongs(folder, "hey")).isTrue()
        assertThat(folderDiscHasSongs(folder, "pixies hey")).isTrue()
        assertThat(folderDiscHasSongs(folder, "emulated")).isFalse()
    }
}
