package com.lostf1sh.pixelplayeross.data.preferences

/**
 * B56 phase 3.4 (#24), updated in B80: how the lyrics show in the full player. Replaces the "Lyrics under the cover" on/off switch of B41.
 *
 *  - [OVER_COVER]: the two lines on the player page (today's switch on), and the Lyrics page;
 *  - [FULL_PAGE]: nothing on the player page (today's switch off), the Lyrics page stays.
 *
 * The former `"off"` choice was removed in B80; a stored `"off"` (or restored backup with `"off"`) is mapped as a read-only alias to [FULL_PAGE].
 *
 * Stored under its own key ([storageKey]); the old boolean (`lyrics_under_cover_v1`) is read once, only while the new key does not exist yet
 * ([fromLegacyBoolean]): true is OVER_COVER, false is FULL_PAGE, absent is the default.
 */
enum class LyricsMode(val storageKey: String) {
    OVER_COVER("over_cover"),
    FULL_PAGE("full_page");

    /** The two lines of synced lyrics on the player page. */
    val showsLinesOnPlayer: Boolean get() = this == OVER_COVER

    /** The Lyrics page of the player's pager. Always true since B80 removed the Off choice. */
    val hasLyricsPage: Boolean get() = true

    companion object {
        private const val LEGACY_OFF_STORAGE_KEY = "off"
        val DEFAULT = OVER_COVER

        fun fromStorageKey(key: String?): LyricsMode? = when (key) {
            OVER_COVER.storageKey -> OVER_COVER
            FULL_PAGE.storageKey -> FULL_PAGE
            LEGACY_OFF_STORAGE_KEY -> FULL_PAGE
            else -> null
        }

        /** What the old on/off switch meant in the lyrics mode setting. */
        fun fromLegacyBoolean(underCover: Boolean?): LyricsMode = when (underCover) {
            false -> FULL_PAGE
            true, null -> OVER_COVER
        }
    }
}
