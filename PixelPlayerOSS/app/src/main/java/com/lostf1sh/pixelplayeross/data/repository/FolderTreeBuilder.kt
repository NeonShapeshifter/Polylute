package com.lostf1sh.pixelplayeross.data.repository

import android.content.Context
import android.os.Environment
import com.lostf1sh.pixelplayeross.data.database.FolderSongRow
import com.lostf1sh.pixelplayeross.data.metadata.LibraryRepairPolicy
import com.lostf1sh.pixelplayeross.data.model.FolderSource
import com.lostf1sh.pixelplayeross.data.model.MusicFolder
import com.lostf1sh.pixelplayeross.data.model.Song
import com.lostf1sh.pixelplayeross.utils.DirectoryRuleResolver
import com.lostf1sh.pixelplayeross.utils.LocalArtworkUri
import com.lostf1sh.pixelplayeross.utils.StorageType
import com.lostf1sh.pixelplayeross.utils.StorageUtils
import kotlinx.collections.immutable.toImmutableList
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class FolderTreeBuilder @Inject constructor() {

    private companion object {
        val FOLDER_SONG_ORDER: Comparator<Song> =
            LibraryRepairPolicy.albumOrder<Song>({ it.discNumber }, { it.trackNumber }, { it.title })
        val FOLDER_NAME_ORDER: Comparator<MusicFolder> =
            Comparator { a, b -> a.name.compareTo(b.name, ignoreCase = true) }
    }

    fun buildFolderTree(
        folderSongs: List<FolderSongRow>,
        allowedDirs: Set<String>,
        blockedDirs: Set<String>,
        isFolderFilterActive: Boolean,
        folderSource: FolderSource,
        context: Context,
        preferredRootPath: String = ""
    ): List<MusicFolder> {
        val resolver = DirectoryRuleResolver(allowedDirs, blockedDirs)

        val filteredSongs = if (isFolderFilterActive && blockedDirs.isNotEmpty()) {
            folderSongs.filter { song ->
                val normalizedParent = normalizePath(song.parentDirectoryPath)
                normalizedParent.isNotBlank() && !resolver.isBlocked(normalizedParent)
            }
        } else {
            folderSongs
        }

        if (filteredSongs.isEmpty()) return emptyList()

        val storages = StorageUtils.getAvailableStorages(context)
        val internalStorageRoot = storages
            .firstOrNull { it.storageType == StorageType.INTERNAL }
            ?.path
            ?.path
            ?: Environment.getExternalStorageDirectory().path
        val normalizedInternalRoot = normalizePath(internalStorageRoot)
        val removableStorageRoots = storages
            .filter { it.storageType != StorageType.INTERNAL }
            .map { it.path.path }
            .toSet()
        val sdStorageRoot = StorageUtils.getSdCardStorage(context)?.path?.path
        val knownRemovableRoots = if (sdStorageRoot != null) removableStorageRoots + sdStorageRoot else removableStorageRoots

        val inferred = inferRemovableStorageRoots(filteredSongs, normalizedInternalRoot, knownRemovableRoots)
        val hasInternalSongs = filteredSongs.any { isPathAtOrUnder(normalizePath(it.parentDirectoryPath), normalizedInternalRoot) }
        val effectiveSource = when {
            folderSource == FolderSource.SD_CARD && inferred.isNotEmpty() -> FolderSource.SD_CARD
            hasInternalSongs -> FolderSource.INTERNAL
            inferred.isNotEmpty() -> FolderSource.SD_CARD
            else -> folderSource
        }
        val selectedRootPaths = when (effectiveSource) {
            FolderSource.INTERNAL -> setOf(internalStorageRoot)
            FolderSource.SD_CARD -> buildSet {
                addAll(knownRemovableRoots)
                addAll(inferred)
            }
        }

        val availableRoots = selectedRootPaths.filter { root ->
            val normalizedRoot = normalizePath(root)
            filteredSongs.any { isPathAtOrUnder(normalizePath(it.parentDirectoryPath), normalizedRoot) }
        }.sorted()
        val selectedRoot = preferredRootPath.takeIf { it in availableRoots } ?: availableRoots.firstOrNull()
        return buildCompactTree(filteredSongs, setOfNotNull(selectedRoot), allowedDirs)
    }

    /** Included music roots replace the storage scaffolding. No filesystem traversal. */
    internal fun buildCompactTree(
        songs: List<FolderSongRow>,
        volumeRoots: Set<String>,
        includedRoots: Set<String>
    ): List<MusicFolder> {
        val volumes = volumeRoots.map(::normalizePath)
        val roots = includedRoots.map(::normalizePath).filter { candidate ->
            volumes.any { isPathAtOrUnder(candidate, it) }
        }.ifEmpty { volumes }
        // Prefer the outer included root when includes overlap, so songs appear once.
        val distinctRoots = roots.distinct().filterNot { candidate ->
            roots.any { it != candidate && isPathAtOrUnder(candidate, it) }
        }
        return distinctRoots.flatMap { root ->
            val tree = buildFolderTreeForRoot(songs, root, includeRoot = true)
            tree.map { compact(it, root) }
        }.sortedWith(FOLDER_NAME_ORDER)
    }

    private fun compact(folder: MusicFolder, root: String): MusicFolder {
        var leaf = folder
        var name = folder.name
        while (leaf.songs.isEmpty() && leaf.subFolders.size == 1) {
            leaf = leaf.subFolders.single()
            name += " / " + leaf.name
        }
        return leaf.copy(
            name = name,
            musicRootPath = root,
            subFolders = leaf.subFolders.map { compact(it, root) }.toImmutableList()
        )
    }

    internal fun buildFolderTreeForRoots(
        folderSongs: List<FolderSongRow>,
        selectedRootPaths: Set<String>
    ): List<MusicFolder> {
        val normalizedRoots = normalizeRootPaths(selectedRootPaths)
        if (normalizedRoots.isEmpty()) return emptyList()

        return normalizedRoots
            .flatMap { rootPath ->
                buildFolderTreeForRoot(
                    folderSongs = folderSongs,
                    selectedRootPath = rootPath
                )
            }
            .filter { it.totalSongCount > 0 }
            .sortedWith(FOLDER_NAME_ORDER)
    }

    private fun buildFolderTreeForRoot(
        folderSongs: List<FolderSongRow>,
        selectedRootPath: String,
        includeRoot: Boolean = false
    ): List<MusicFolder> {
        val normalizedSelectedRoot = normalizePath(selectedRootPath)
        val folderMap = mutableMapOf<String, TempFolder>()
        var rootFolder: TempFolder? = null
        val rootLength = normalizedSelectedRoot.length

        for (song in folderSongs) {
            val parentPath = normalizePath(song.parentDirectoryPath)
            if (parentPath.isBlank() || !isPathAtOrUnder(parentPath, normalizedSelectedRoot)) continue

            if (rootFolder == null) {
                rootFolder = getOrCreateTempFolder(normalizedSelectedRoot, folderMap)
            }

            val folder = getOrCreateTempFolder(parentPath, folderMap)
            folder.songs.add(song.toFolderStubSong(parentPath))

            var currentPath = parentPath
            while (currentPath.length > rootLength) {
                val parentOfCurrent = getParentPath(currentPath) ?: break
                if (parentOfCurrent.length < rootLength ||
                    (parentOfCurrent.length == rootLength && parentOfCurrent != normalizedSelectedRoot)
                ) {
                    break
                }

                val parentFolder = getOrCreateTempFolder(parentOfCurrent, folderMap)
                val added = parentFolder.subFolderPaths.add(currentPath)

                if (!added) break

                currentPath = parentOfCurrent
            }
        }

        val resolvedRoot = rootFolder ?: return emptyList()

        if (includeRoot) return listOfNotNull(buildImmutableFolder(resolvedRoot.path, folderMap)).filter { it.totalSongCount > 0 }

        return resolvedRoot.subFolderPaths
            .mapNotNull { path -> buildImmutableFolder(path, folderMap) }
            .filter { it.totalSongCount > 0 }
            .sortedWith(FOLDER_NAME_ORDER)
    }

    internal fun inferRemovableStorageRoots(
        folderSongs: List<FolderSongRow>,
        internalStorageRoot: String,
        knownRemovableRoots: Set<String>
    ): Set<String> {
        val normalizedInternalRoot = normalizePath(internalStorageRoot)
        val normalizedKnownRemovableRoots = normalizeRootPaths(knownRemovableRoots)

        return folderSongs.mapNotNullTo(LinkedHashSet()) { song ->
            val parentPath = normalizePath(song.parentDirectoryPath)
            if (parentPath.isBlank() || isPathAtOrUnder(parentPath, normalizedInternalRoot)) {
                return@mapNotNullTo null
            }

            normalizedKnownRemovableRoots.firstOrNull { root ->
                isPathAtOrUnder(parentPath, root)
            } ?: inferStorageRootFromPath(parentPath)
        }
    }

    private fun inferStorageRootFromPath(path: String): String? {
        val parts = path.trim('/').split('/').filter { it.isNotBlank() }
        if (parts.isEmpty()) return null

        return when {
            parts[0] == "storage" && parts.size >= 3 && parts[1] == "emulated" ->
                "/storage/emulated/${parts[2]}"
            parts[0] == "storage" && parts.size >= 2 ->
                "/storage/${parts[1]}"
            parts.size >= 3 && parts[0] == "mnt" && parts[1] == "media_rw" ->
                "/mnt/media_rw/${parts[2]}"
            parts.size >= 2 && parts[0] == "mnt" ->
                "/mnt/${parts[1]}"
            parts[0].startsWith("sdcard", ignoreCase = true) ->
                "/${parts[0]}"
            else -> null
        }
    }

    private fun normalizeRootPaths(rootPaths: Set<String>): List<String> {
        val normalizedRoots = rootPaths
            .map(::normalizePath)
            .filter { it.isNotBlank() }
            .distinct()

        return normalizedRoots.filterNot { candidate ->
            normalizedRoots.any { other ->
                other != candidate && isPathAtOrUnder(path = other, root = candidate)
            }
        }
    }

    private fun isPathAtOrUnder(path: String, root: String): Boolean {
        if (path.length == root.length) return path == root
        if (path.length < root.length) return false
        return path[root.length] == '/' && path.startsWith(root)
    }

    private fun getOrCreateTempFolder(path: String, map: MutableMap<String, TempFolder>): TempFolder {
        return map[path] ?: TempFolder(path, getNameFromPath(path)).also { map[path] = it }
    }

    private fun buildImmutableFolder(path: String, map: Map<String, TempFolder>): MusicFolder? {
        val temp = map[path] ?: return null

        val subFolders = temp.subFolderPaths
            .mapNotNull { subPath -> buildImmutableFolder(subPath, map) }
            .sortedWith(FOLDER_NAME_ORDER)
            .toImmutableList()

        return MusicFolder(
            path = temp.path,
            name = temp.name,
            songs = temp.songs
                // Disc, then track (FIX-3): a folder holding a multi-disc album would interleave.
                .sortedWith(FOLDER_SONG_ORDER)
                .toImmutableList(),
            subFolders = subFolders
        )
    }

    private fun getParentPath(path: String): String? {
        val lastSeparatorIndex = path.lastIndexOf('/')
        if (lastSeparatorIndex <= 0) return null 
        return path.substring(0, lastSeparatorIndex)
    }

    private fun getNameFromPath(path: String): String {
        val lastSeparatorIndex = path.lastIndexOf('/')
        if (lastSeparatorIndex == -1) return path
        return path.substring(lastSeparatorIndex + 1)
    }
    
    private fun normalizePath(path: String): String {
        return if (path.endsWith("/")) path.dropLast(1) else path
    }

    private fun FolderSongRow.toFolderStubSong(parentPath: String = normalizePath(parentDirectoryPath)): Song {
        val resolvedPath = filePath.takeIf { it.isNotBlank() }
            ?: if (parentPath.isBlank()) title else "$parentPath/$title"
        val resolvedAlbumArtUri = when {
            LocalArtworkUri.isLocalArtworkUri(albumArtUriString) -> albumArtUriString
            id > 0L && LocalArtworkUri.looksLikeVolatileArtworkUri(albumArtUriString) ->
                LocalArtworkUri.buildSongUri(id)
            else -> albumArtUriString
        }
        return Song(
            id = id.toString(),
            title = title,
            artist = artistName,
            artistId = -1L,
            album = albumName,
            albumId = albumId,
            path = resolvedPath,
            contentUriString = "",
            albumArtUriString = resolvedAlbumArtUri,
            duration = 0L,
            trackNumber = trackNumber,
            discNumber = discNumber,
            year = 0,
            dateAdded = 0L,
            dateModified = 0L,
            mimeType = null,
            bitrate = null,
            sampleRate = null
        )
    }

    private class TempFolder(
        val path: String,
        val name: String,
        val songs: MutableList<Song> = ArrayList(), 
        val subFolderPaths: MutableSet<String> = HashSet() 
    )
}
