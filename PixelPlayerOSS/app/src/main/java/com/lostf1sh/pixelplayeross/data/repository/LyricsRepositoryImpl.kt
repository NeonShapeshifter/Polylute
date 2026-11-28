package com.lostf1sh.pixelplayeross.data.repository

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.util.LruCache
import androidx.core.net.toUri
import com.google.gson.Gson
import com.lostf1sh.pixelplayeross.R
import com.lostf1sh.pixelplayeross.data.database.MusicDao
import com.lostf1sh.pixelplayeross.data.media.AudioMetadataReader
import com.lostf1sh.pixelplayeross.data.model.Lyrics
import com.lostf1sh.pixelplayeross.data.model.SyncedLine
import com.lostf1sh.pixelplayeross.data.model.LyricsSourcePreference
import com.lostf1sh.pixelplayeross.data.model.Song
import com.lostf1sh.pixelplayeross.data.network.lyrics.LrcLibApiService
import com.lostf1sh.pixelplayeross.data.network.lyrics.LrcLibResponse
import com.lostf1sh.pixelplayeross.data.preferences.UserPreferencesRepository
import com.lostf1sh.pixelplayeross.utils.LyricsImportSecurity
import com.lostf1sh.pixelplayeross.utils.LyricsImportValidationResult
import com.lostf1sh.pixelplayeross.utils.LogUtils
import com.lostf1sh.pixelplayeross.utils.LyricsUtils
import com.lostf1sh.pixelplayeross.utils.NetworkRetryUtils
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import retrofit2.HttpException
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import okhttp3.OkHttpClient
import okhttp3.Request
import timber.log.Timber

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Tag keys that may carry lyrics. Taggers disagree on the name, so the list is deliberately
 * broad and case-insensitive lookups are done against the raw map as well.
 */
private val EMBEDDED_LYRICS_KEYS = listOf(
    "LYRICS",
    "SYNCEDLYRICS",
    "SYNCED LYRICS",
    "UNSYNCEDLYRICS",
    "UNSYNCED LYRICS",
    "TTML",
    "LYRIC"
)

private fun Lyrics.isValid(): Boolean = !synced.isNullOrEmpty() || !plain.isNullOrEmpty()

/** `LyricsEntity.source` values for lyrics that came from the local filesystem. */
internal const val LYRIC_SOURCE_EMBEDDED = "embedded"
internal const val LYRIC_SOURCE_SIDECAR = "sidecar"

/** Source labels used to identify a fetcher, and logged when one of them answers. */
internal const val SOURCE_EMBEDDED = "Embedded"
internal const val SOURCE_SIDECAR = "Local"
internal const val SOURCE_API = "API"

/**
 * The order the lyric sources are tried in.
 *
 * The network is never ahead of a local store, whatever the preference: a source in the file
 * itself or in a `.lrc` beside it is cheaper, works with the radio off, and is the copy the user
 * actually has. It is allowed to sit between two local stores — `API_FIRST` means what it says —
 * but it is always last when there is still a local source left to try.
 */
internal fun lyricsSourceOrder(
    preference: LyricsSourcePreference,
    remoteLyricsEnabled: Boolean
): List<String> = when (preference) {
    LyricsSourcePreference.API_FIRST -> buildList {
        if (remoteLyricsEnabled) add(SOURCE_API)
        add(SOURCE_EMBEDDED)
        add(SOURCE_SIDECAR)
    }

    LyricsSourcePreference.EMBEDDED_FIRST -> buildList {
        add(SOURCE_EMBEDDED)
        add(SOURCE_SIDECAR)
        if (remoteLyricsEnabled) add(SOURCE_API)
    }

    LyricsSourcePreference.LOCAL_FIRST -> buildList {
        add(SOURCE_SIDECAR)
        add(SOURCE_EMBEDDED)
        if (remoteLyricsEnabled) add(SOURCE_API)
    }
}

internal fun parseBestEmbeddedLyricsField(propertyMap: Map<String, Array<String>>?, songId: Long? = null): Lyrics? {
    if (propertyMap.isNullOrEmpty()) return null

    var firstPlainLyrics: Lyrics? = null

    EMBEDDED_LYRICS_KEYS.forEach { key ->
        // TagLib normalises Vorbis/ID3 keys to upper case, but not every reader or container
        // does. Match case-insensitively so a lower-case tag is not silently skipped.
        val fields = propertyMap[key]
            ?: propertyMap.entries.firstOrNull { it.key.equals(key, ignoreCase = true) }?.value
            ?: return@forEach

        fields.forEach { field ->
            if (field.isBlank()) return@forEach

            if (songId != null && com.lostf1sh.pixelplayeross.data.lyrics.LyricsTextPolicy.forStorage(songId, field) == null) return@forEach
            val parsedLyrics = LyricsUtils.parseLyrics(field)
            if (!parsedLyrics.isValid()) return@forEach

            val localLyrics = parsedLyrics.copy(areFromRemote = false)
            if (!localLyrics.synced.isNullOrEmpty()) return localLyrics
            if (firstPlainLyrics == null) firstPlainLyrics = localLyrics
        }
    }

    return firstPlainLyrics
}

/**
 * LyricsData for JSON disk cache (matches Rhythm's format)
 */
private data class LyricsData(
    val plainLyrics: String?,
    val syncedLyrics: String?,
    val wordByWordLyrics: String? = null
) {
    fun hasLyrics(): Boolean =
        !plainLyrics.isNullOrBlank() ||
            !syncedLyrics.isNullOrBlank() ||
            !wordByWordLyrics.isNullOrBlank()
}

private data class RemoteSearchStrategy(
    val name: String,
    val request: suspend () -> Array<LrcLibResponse>?
)

private data class RemoteSearchBatch(
    val strategyName: String,
    val responses: List<LrcLibResponse>,
    /** The strategy ended in an error (after its retries): it did not answer, not even "nothing". */
    val failed: Boolean = false,
)

/**
 * What the strategies run together found (B41-fix2). [allAnswered] is true only when **every** strategy answered, and none of them failed or was
 * left unexamined (B42-fix1): it is false when one failed, and false when the run came back early on a useful answer and cancelled the rest.
 */
private class RemoteStrategiesRun(val responses: List<LrcLibResponse>, val allAnswered: Boolean)

/**
 * What a search of LRCLIB brought back, apart from what any one file takes from it (B41-fix2). The callers that are the same song to LRCLIB share
 * this; **each of them chooses from it for its own duration and version**. [conclusive]: every search that was made answered and was examined (an
 * empty answer is an answer). Then an empty [responses] is "LRCLIB has nothing", and a [responses] with nothing that fits a file is that file's
 * definitive miss (B42-fix1). False when any search failed or was left unexamined: both are a failure to try again after the cooldown.
 */
private class RemoteSearchAnswers(val responses: List<LrcLibResponse>, val conclusive: Boolean)

/** A finished search that may have nobody left to use it (B42-fix1): when it ended, and what it brought back. */
private class CompletedAnswers(val answers: RemoteSearchAnswers, val atMs: Long)

private enum class RemoteLyricsMatchMode {
    AUTOMATIC,
    CANDIDATE
}

private data class RemoteLyricsMatch(
    val response: LrcLibResponse,
    val score: Int
)

@Singleton
class LyricsRepositoryImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val lrcLibApiService: LrcLibApiService,
    private val lyricsDao: com.lostf1sh.pixelplayeross.data.database.LyricsDao,
    private val okHttpClient: OkHttpClient,
    private val userPreferencesRepository: UserPreferencesRepository
) : LyricsRepository {


    private val deletedDownloads by lazy {
        com.lostf1sh.pixelplayeross.data.musicinfo.DeletedDownloads(
            File(File(context.filesDir, com.lostf1sh.pixelplayeross.data.musicinfo.MusicInfoRepository.FOLDER),
                com.lostf1sh.pixelplayeross.data.musicinfo.DeletedDownloads.FILE_NAME)
        )
    }

    private fun downloadKey(song: Song) = com.lostf1sh.pixelplayeross.data.musicinfo.DownloadKeys.lyrics(song)

    private val downloadedSidecars by lazy {
        com.lostf1sh.pixelplayeross.data.lyrics.DownloadedLyricsFiles(
            com.lostf1sh.pixelplayeross.data.lyrics.AndroidLyricsStorage(context), File(context.filesDir, "lyrics-sidecars.json"))
    }

    override suspend fun downloadedSidecarIdentities(): Set<String> = withContext(Dispatchers.IO) { downloadedSidecars.identities() }

    override suspend fun allowDownloads(songs: List<Song>) = withContext(Dispatchers.IO) {
        if (deletedDownloads.allow(songs.map(::downloadKey))) {
            songs.forEach { song ->
                val key = remoteSearchKey(song)
                val songKey = remoteSongKey(key, song)
                forgetAnswers(key)
                remoteNotFound.remove(key)
                remoteNoFit.remove(songKey)
                remoteFailedAtMs.remove(key)
                remoteFailedAtMs.remove(songKey)
            }
        }
    }

    private val downloadedAssets by lazy { com.lostf1sh.pixelplayeross.data.network.DownloadAssetRegistry(File(context.filesDir, "download-claims.jsonl")) }
    private fun downloadedAsset(song: Song) = com.lostf1sh.pixelplayeross.data.network.DownloadAsset(
        downloadKey(song), File(context.filesDir, "lyrics/${song.id}.json").absolutePath, song.id, song.libraryItemId)
    private suspend fun noteDownloadedLyrics(song: Song, written: Boolean = false, knownRemote: Boolean = false) {
        val file = File(context.filesDir, "lyrics/${song.id}.json")
        if (written || knownRemote || file.isFile) downloadedAssets.note(downloadedAsset(song), written)
    }
    override suspend fun deleteJobDownloads(owner: String) = withContext(Dispatchers.IO) {
        downloadedAssets.release(owner, "lyrics|").forEach { deleteDownloadedAsset(it) }
    }
    private suspend fun deleteDownloadedAsset(asset: com.lostf1sh.pixelplayeross.data.network.DownloadAsset, sidecarHash: String? = null) {
        val row = asset.libraryItemId?.takeIf { it.isNotBlank() }?.let { lyricsDao.getLyricsForLibraryItem(it) }
            ?: asset.songId?.toLongOrNull()?.let { lyricsDao.getLyricsResolvedByIdentity(it) }
        val ownedSidecar = row?.source == LYRIC_SOURCE_SIDECAR && sidecarHash != null &&
            row.content.byteInputStream(Charsets.UTF_8).use { com.lostf1sh.pixelplayeross.data.lyrics.lyricsContentHash(it) } == sidecarHash
        if (row?.source == "remote" || ownedSidecar) {
            checkNotNull(row)
            if (row.libraryItemId.isNotBlank()) lyricsDao.deleteLyricsForLibraryItem(row.libraryItemId) else lyricsDao.deleteLyrics(row.songId)
        }
        asset.file?.let { path ->
            val file = File(path)
            if (file.canonicalPath.startsWith(File(context.filesDir, "lyrics").canonicalPath + File.separator) && file.extension == "json") {
                check(!file.exists() || file.delete()) { "Could not delete downloaded lyrics cache" }
            }
        }
        asset.songId?.let { lyricsCache.remove(generateCacheKey(it)) }
        downloadedAssets.forget(asset.id)
    }
    override suspend fun deleteDownloadedLyrics(song: Song) = withContext(Dispatchers.IO) {
        deletedDownloads.mark(listOf(downloadKey(song)))
        deletedDownloads.withCommitLock {
            val sidecarHash = downloadedSidecars.delete(song)
            deleteDownloadedAsset(downloadedAsset(song), sidecarHash)
            downloadedSidecars.forget(song)
        }
    }

    companion object {
        private const val TAG = "LyricsRepository"
        
        private const val MAX_LYRICS_CACHE_SIZE = 150
        
        private const val LRCLIB_MIN_DELAY = 100L
        private const val MAX_CALLS_PER_MINUTE = 30
        private const val NETWORK_RETRY_ATTEMPTS = 3
        private const val NETWORK_RETRY_INITIAL_DELAY_MS = 500L

        /** B41-fix1 (B8): how long a search that ended in an error is not started again for the same song. */
        private const val REMOTE_FAILURE_COOLDOWN_MS = 30_000L

        /** B42-fix1: how many finished searches are kept for a caller that comes back (a song change cancelled its caller), and for how long. */
        private const val COMPLETED_ANSWERS_MAX = 16
        private const val COMPLETED_ANSWERS_TTL_MS = 10 * 60_000L

        private val BRACKETED_QUALIFIER_REGEX = Regex("""[\(\[\{]([^)\]\}]*)[\)\]\}]""")
        private val FEATURE_QUALIFIER_REGEX = Regex("""\b(feat(?:uring)?|ft)\.?\b""", RegexOption.IGNORE_CASE)
        private val TITLE_SEPARATOR_REGEX = Regex("""\s+[-\u2013\u2014:]\s+""")
        private val TIMING_VARIANT_KEYWORDS = setOf(
            "remix",
            "mix",
            "mashup",
            "bootleg",
            "edit",
            "extended",
            "radio",
            "club",
            "vip",
            "dub",
            "live",
            "acoustic",
            "unplugged",
            "sped",
            "slowed",
            "nightcore",
            "instrumental",
            "karaoke",
            "cover",
            "demo",
            "version",
            "rework",
            "flip",
            "refix"
        )
        private val TITLE_DROP_QUALIFIERS = setOf(
            "explicit",
            "clean",
            "mono",
            "stereo",
            "official audio",
            "official video"
        )
        private val UNKNOWN_ARTISTS = setOf(
            "",
            "<unknown>",
            "unknown",
            "unknown artist",
            "various artists",
            "various"
        )
        private val ARTIST_CONNECTOR_TOKENS = setOf(
            "feat",
            "featuring",
            "ft",
            "and",
            "with",
            "x",
            "vs",
            "the"
        )
    }

    private val repositoryScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val lyricsCache = LruCache<String, Lyrics>(MAX_LYRICS_CACHE_SIZE)

    private val lastApiCalls = ConcurrentHashMap<String, Long>()
    private val apiCallCounts = ConcurrentHashMap<String, RateLimitWindow>()

    // B41-fix1 (B8): one search of LRCLIB per song, whoever asks. Every song load used to make about four identical pairs of searches
    // within a minute (`api/search?track_name=&artist_name=` and `api/search?q=`): the full player, the lyrics sheet and the rest each ask
    // `getLyrics`, a newer ask cancelled the older one in the middle of its search and started the same search again, and "not found" was
    // remembered nowhere. Now the search is a job of the repository's own scope that the callers wait for, so a caller that is cancelled
    // neither stops it for the others nor makes the next one start it again; what it finds is kept as it always was (memory, database, the
    // JSON file) and what it does not find is remembered for the session.
    // B41-fix2: what is shared is the **answer** (the strategies' raw results), not the lyrics chosen from it: the choice is made per file, by its
    // own duration and version, after the shared wait (two files of one title, 180 s and 360 s, used to get the first one's lyrics).
    private val remoteSearches = ConcurrentHashMap<String, Deferred<CompletedAnswers>>()

    /** The songs LRCLIB has nothing for at all (every search answered, all empty), this session: asked again only when the listener asks for a refresh. */
    private val remoteNotFound = com.lostf1sh.pixelplayeross.utils.boundedMemorySet<String>(8192)

    /** The files LRCLIB answered for, with nothing that fits **them** (their duration, their version): per file, never shared with another version. */
    private val remoteNoFit = com.lostf1sh.pixelplayeross.utils.boundedMemorySet<String>(8192)

    /**
     * When a search of a song ended in an error (offline, a server fault, one of its strategies failing), so it is not hammered while it keeps failing.
     * Keyed by the song ([remoteSearchKey]); B42-fix1 also keys it by a file ([remoteSongKey]) for a search that was incomplete and found nothing that fits it.
     */
    private val remoteFailedAtMs = com.lostf1sh.pixelplayeross.utils.boundedMemoryMap<String, Long>(8192)

    // B42-fix1: since B41-fix2 nothing is stored inside the shared job (the callers store what they take from the answer), so an answer that came
    // after its only caller was cancelled (a song change) was thrown away, and the listener coming back asked LRCLIB again. The job now leaves its
    // answer here, before it ends and whether or not anyone is left to read it: a few entries, for a while. The choice from it is still each file's.
    private val completedAnswers = object : LinkedHashMap<String, CompletedAnswers>(COMPLETED_ANSWERS_MAX, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CompletedAnswers>?): Boolean = size > COMPLETED_ANSWERS_MAX
    }

    private fun rememberAnswers(key: String, answers: RemoteSearchAnswers): CompletedAnswers {
        val completed = CompletedAnswers(answers, clockMs())
        synchronized(completedAnswers) { completedAnswers[key] = completed }
        return completed
    }

    private fun completedAnswersFor(key: String): CompletedAnswers? {
        synchronized(completedAnswers) {
            val kept = completedAnswers[key] ?: return null
            if (clockMs() - kept.atMs >= COMPLETED_ANSWERS_TTL_MS) {
                completedAnswers.remove(key)
                return null
            }
            return kept
        }
    }

    /** Drops the kept answer of a song: all of it, or only [answers] (a reader that judged it a failure must not drop a newer one). */
    private fun forgetAnswers(key: String, answers: RemoteSearchAnswers? = null) {
        synchronized(completedAnswers) {
            val kept = completedAnswers[key] ?: return
            if (answers == null || kept.answers === answers) completedAnswers.remove(key)
        }
    }

    /** The clock the error cooldown reads; a test moves it instead of waiting for it. */
    internal var clockMs: () -> Long = System::currentTimeMillis

    private val gson = Gson()

    private suspend fun isExternalLyricsEnabled(): Boolean =
        userPreferencesRepository.externalLyricsEnabledFlow.first()

    /**
     * Executes multiple remote search strategies in parallel and returns the first useful result set.
     * This keeps search responsive while preserving the existing "first useful strategy wins" behavior.
     *
     * "Useful" is [isUseful]: by default any non-empty answer. A caller that knows what it needs (B42-fix1: lyrics that fit **this** file) says so,
     * and an answer that is not useful does not end the run, so the other strategies are still examined and a miss is a miss of all of them.
     */
    private suspend fun runSearchStrategiesFast(
        strategies: List<RemoteSearchStrategy>,
        isUseful: (List<LrcLibResponse>) -> Boolean = { true },
    ): RemoteStrategiesRun = coroutineScope {
        if (strategies.isEmpty()) return@coroutineScope RemoteStrategiesRun(emptyList(), allAnswered = true)

        val channel = Channel<RemoteSearchBatch>(capacity = strategies.size)
        val jobs = strategies.map { strategy ->
            launch {
                val answer = runCatching {
                    withNetworkRetry(operationName = "lrclib_strategy:${strategy.name}") {
                        strategy.request()
                    }
                }.getOrElse { error ->
                    if (error is kotlinx.coroutines.CancellationException) throw error
                    Timber.tag(TAG).d(
                        "Strategy ${strategy.name} failed after retries: ${error.message}"
                    )
                    null
                }
                channel.trySend(
                    RemoteSearchBatch(
                        strategyName = strategy.name,
                        // an answer, even an empty one: the server was asked and said so; no answer at all is a failure
                        responses = answer?.toList().orEmpty(),
                        failed = answer == null,
                    )
                )
            }
        }

        var anyFailed = false
        var received = 0
        // what answered but was not useful: kept, because another file that shares this search may find its own lyrics in it
        val unused = mutableListOf<LrcLibResponse>()
        repeat(strategies.size) {
            val batch = channel.receive()
            received++
            if (batch.failed) anyFailed = true
            if (batch.responses.isNotEmpty()) {
                unused += batch.responses
                if (isUseful(batch.responses)) {
                    Timber.tag(TAG).d("Fast search hit from strategy: ${batch.strategyName} (${batch.responses.size} results)")
                    // coming back now leaves the others unexamined: it only proves the search complete if they had all answered by then
                    val examinedAll = received == strategies.size && !anyFailed
                    jobs.forEach { it.cancel() }
                    channel.close()
                    return@coroutineScope RemoteStrategiesRun(unused.distinctBy { it.id }, allAnswered = examinedAll)
                }
            }
        }

        channel.close()
        RemoteStrategiesRun(unused.distinctBy { it.id }, allAnswered = !anyFailed)
    }

    private suspend fun <T> withNetworkRetry(
        operationName: String,
        maxAttempts: Int = NETWORK_RETRY_ATTEMPTS,
        initialDelayMs: Long = NETWORK_RETRY_INITIAL_DELAY_MS,
        shouldRetry: (Throwable) -> Boolean = { it is IOException || (it is HttpException && (it.code() == 429 || it.code() >= 500)) },
        block: suspend () -> T
    ): T {
        return NetworkRetryUtils.withNetworkRetry(
            operationName = operationName,
            maxAttempts = maxAttempts,
            initialDelayMs = initialDelayMs,
            shouldRetry = shouldRetry,
            onRetry = { attempt, attempts, throwable ->
                Timber.tag(TAG).d(
                    "Retrying $operationName after failure ($attempt/$attempts): ${throwable.message}"
                )
            },
            block = block
        )
    }

    private fun Int.isRetryableHttpStatusCode(): Boolean {
        return this == 429 || this in 500..599
    }

    /**
     * Calculate delay needed before next API call (matching Rhythm)
     */
    private data class RateLimitWindow(
        val windowStartMillis: Long,
        val count: Int
    )

    private fun calculateApiDelay(apiName: String, currentTime: Long): Long {
        val lastCall = lastApiCalls[apiName] ?: 0L
        val minDelay = when (apiName.lowercase()) {
            "lrclib" -> LRCLIB_MIN_DELAY
            else -> 250L
        }

        val timeSinceLastCall = currentTime - lastCall
        if (timeSinceLastCall < minDelay) {
            return minDelay - timeSinceLastCall
        }

        // Check if we're making too many calls in the current fixed 60s window
        val window = apiCallCounts[apiName]
        val callsInLastMinute = if (window != null && (currentTime - window.windowStartMillis) < 60000L) {
            window.count
        } else {
            0
        }
        if (callsInLastMinute >= MAX_CALLS_PER_MINUTE) {
            // Exponential backoff
            return minDelay * 2
        }

        return 0L
    }

    /**
     * Update last API call timestamp (matching Rhythm)
     */
    private fun updateLastApiCall(apiName: String, timestamp: Long) {
        lastApiCalls[apiName] = timestamp

        val currentWindow = apiCallCounts[apiName]
        val updatedWindow = if (currentWindow == null || (timestamp - currentWindow.windowStartMillis) >= 60000L) {
            RateLimitWindow(
                windowStartMillis = timestamp,
                count = 1
            )
        } else {
            currentWindow.copy(count = currentWindow.count + 1)
        }
        apiCallCounts[apiName] = updatedWindow
    }

    /**
     * Main lyrics fetching method with source preference support (matching Rhythm)
     */
    override suspend fun getLyrics(
        song: Song,
        sourcePreference: LyricsSourcePreference,
        forceRefresh: Boolean
    ): Lyrics? = withContext(Dispatchers.IO) {
        val cacheKey = generateCacheKey(song.id)
        
        Timber.tag(TAG).d("===== FETCH LYRICS START: ${song.displayArtist} - ${song.title} (forceRefresh=$forceRefresh, source=$sourcePreference) =====")

        if (!forceRefresh) {
            lyricsCache.get(cacheKey)?.let { cached ->
                if (!cached.areFromRemote || !deletedDownloads.contains(downloadKey(song))) {
                    Timber.tag(TAG).d("===== RETURNING IN-MEMORY CACHED LYRICS =====")
                    if (cached.areFromRemote) noteDownloadedLyrics(song, knownRemote = true)
                    return@withContext cached
                }
                lyricsCache.remove(cacheKey)
            }
            Timber.tag(TAG).d("===== NO IN-MEMORY CACHE HIT, proceeding to fetch =====")
        } else {
            Timber.tag(TAG).d("===== FORCE REFRESH - BYPASSING IN-MEMORY CACHE =====")
        }

        if (!forceRefresh) {
            loadStoredLyrics(song, cacheKey, includeMemoryCache = false)?.let { stored ->
                lyricsCache.put(cacheKey, stored.first)
                Timber.tag(TAG).d("===== RETURNING STORED LYRICS WITHOUT REMOTE FETCH =====")
                return@withContext stored.first
            }
        }

        val remoteLyricsEnabled = isExternalLyricsEnabled()
        val fetchers: Map<String, suspend () -> Lyrics?> = mapOf(
            SOURCE_API to { fetchLyricsFromAPI(song, forceRefresh) },
            SOURCE_EMBEDDED to { loadEmbeddedLyricsFromMetadata(song) },
            SOURCE_SIDECAR to { findLocalLyricsFile(song) }
        )

        for (sourceName in lyricsSourceOrder(sourcePreference, remoteLyricsEnabled)) {
            try {
                val lyrics = fetchers.getValue(sourceName)()
                if (lyrics != null && lyrics.isValid()) {
                    if (lyrics.areFromRemote && deletedDownloads.contains(downloadKey(song))) continue
                    Timber.tag(TAG).d("Found lyrics from $sourceName for: ${song.displayArtist} - ${song.title}")

                    lyricsCache.put(cacheKey, lyrics)

                    // Cache whatever we resolved locally so the next cold start reads the
                    // database instead of going back to the audio file.
                    val rawContent = lyricsToRawContent(lyrics)
                    if (!rawContent.isNullOrBlank()) {
                        when (sourceName) {
                            SOURCE_API -> saveLocalLyricsJson(song, lyrics)
                            SOURCE_EMBEDDED -> persistLocalLyrics(song, rawContent, LYRIC_SOURCE_EMBEDDED)
                            SOURCE_SIDECAR -> persistLocalLyrics(song, rawContent, LYRIC_SOURCE_SIDECAR)
                        }
                    }

                    return@withContext lyrics
                }
            } catch (e: Exception) {
                Timber.tag(TAG).w("Error fetching from source $sourceName: ${e.message}")
            }
        }

        Timber.tag(TAG).d("No lyrics found from any source for: ${song.displayArtist} - ${song.title}")
        return@withContext null
    }

    /**
     * Stores lyrics that were resolved from a local source (embedded tag or sidecar file)
     * so they are available offline without re-reading the audio file.
     */
    private suspend fun persistLocalLyrics(song: Song, rawContent: String, source: String) {
        val songId = song.id.toLongOrNull() ?: return
        runCatching {
            lyricsDao.insert(
                com.lostf1sh.pixelplayeross.data.database.LyricsEntity(
                    songId = songId,
                    content = rawContent,
                    isSynced = LyricsUtils.parseLyrics(rawContent).synced?.isNotEmpty() == true,
                    source = source
                )
            )
        }.onFailure { Timber.tag(TAG).w(it, "Unable to cache local lyrics for ${song.title}") }
    }

    override suspend fun hasLocalLyrics(song: Song): Boolean = withContext(Dispatchers.IO) {
        loadEmbeddedLyricsFromMetadata(song) != null || findLocalLyricsFile(song) != null
    }

    override suspend fun localLyricsTiming(song: Song): LocalLyricsTiming = withContext(Dispatchers.IO) {
        val local = listOfNotNull(loadEmbeddedLyricsFromMetadata(song), findLocalLyricsFile(song))
        when {
            local.isEmpty() -> LocalLyricsTiming.NONE
            local.any { !it.synced.isNullOrEmpty() } -> LocalLyricsTiming.SYNCED
            else -> LocalLyricsTiming.PLAIN
        }
    }

    override suspend fun discoverLyrics(song: Song): String? = withContext(Dispatchers.IO) {
        // Bypass session answer caches: a later Find explicitly retries failed and expired rows.
        val answers = searchLrcLib(song)
        val best = rankRemoteLyricsMatches(song, answers.responses, RemoteLyricsMatchMode.AUTOMATIC).firstOrNull()?.response
        val raw = best?.syncedLyrics?.takeIf(String::isNotBlank) ?: best?.plainLyrics
        if (raw == null && !answers.conclusive) com.lostf1sh.pixelplayeross.data.network.noteLookupFailure()
        raw?.takeIf { com.lostf1sh.pixelplayeross.data.lyrics.LyricsTextPolicy.rejection(it) == null }
    }

    override suspend fun saveDiscoveredLyrics(song: Song, raw: String): Boolean = withContext(Dispatchers.IO) {
        if (com.lostf1sh.pixelplayeross.data.lyrics.LyricsTextPolicy.rejection(raw) != null) return@withContext false
        val parsed = parseForSong(song, raw).copy(areFromRemote = true)
        if (!parsed.isValid()) return@withContext false
        deletedDownloads.commitIfAllowed(downloadKey(song)) {
            var persisted = false
            downloadedSidecars.save(song, raw) { persistRemoteLyricsUnlocked(song, raw, parsed); persisted = true }
            if (!persisted) persistRemoteLyricsUnlocked(song, raw, parsed)
            writeLocalLyricsJson(song, parsed)
            noteDownloadedLyrics(song, knownRemote = true)
            true
        } == true
    }

    override suspend fun prepareForOffline(song: Song): Lyrics? = withContext(Dispatchers.IO) {
        // Explicit selections clear their marks in OfflineDownloads.start. Library jobs use this
        // same resolver without clearing anything; local lyrics remain available in either case.
        val result = getLyrics(song, LyricsSourcePreference.EMBEDDED_FIRST) ?: fetchLyricsFromAPI(song)?.also { saveLocalLyricsJson(song, it) }
        val key = remoteSearchKey(song)
        if (result == null && !deletedDownloads.contains(downloadKey(song)) && (remoteFailedAtMs.containsKey(key) || remoteFailedAtMs.containsKey(remoteSongKey(key, song)))) {
            com.lostf1sh.pixelplayeross.data.network.noteLookupFailure()
        }
        if (result?.areFromRemote == true) noteDownloadedLyrics(song, knownRemote = true)
        result
    }

    override suspend fun getStoredLyrics(song: Song): Pair<Lyrics, String>? = withContext(Dispatchers.IO) {
        val cacheKey = generateCacheKey(song.id)
        loadStoredLyrics(song, cacheKey, includeMemoryCache = true)?.also { stored ->
            lyricsCache.put(cacheKey, stored.first)
        }
    }

    /**
     * Fetches lyrics from LRCLIB API with rate limiting (matching Rhythm)
     */
    private suspend fun fetchLyricsFromAPI(song: Song, forceRefresh: Boolean = false): Lyrics? = withContext(Dispatchers.IO) {
        if (deletedDownloads.contains(downloadKey(song))) return@withContext null
        val cachedJson = loadLocalLyricsJson(song)
        if (cachedJson != null) {
            Timber.tag(TAG).d("===== LOADED LYRICS FROM JSON DISK CACHE =====")
            return@withContext cachedJson
        }

        val key = remoteSearchKey(song)
        val songKey = remoteSongKey(key, song)
        if (!forceRefresh) {
            if (key in remoteNotFound) {
                Timber.tag(TAG).d("LRCLIB has nothing for '${song.title}' (asked already this session): not asking again")
                return@withContext null
            }
            if (songKey in remoteNoFit) {
                Timber.tag(TAG).d("LRCLIB has nothing that fits this version of '${song.title}' (asked already this session): not asking again")
                return@withContext null
            }
            val failedAt = listOfNotNull(remoteFailedAtMs[key], remoteFailedAtMs[songKey]).maxOrNull()
            if (failedAt != null && clockMs() - failedAt < REMOTE_FAILURE_COOLDOWN_MS) {
                Timber.tag(TAG).d("LRCLIB failed for '${song.title}' a moment ago: not asking again yet")
                return@withContext null
            }
        } else {
            remoteNotFound.remove(key)
            remoteNoFit.remove(songKey)
            remoteFailedAtMs.remove(key)
            remoteFailedAtMs.remove(songKey)
            forgetAnswers(key)
        }

        val completed = awaitRemoteAnswers(key, song)
        val lyrics = lyricsFromAnswers(song, key, songKey, completed.answers, completed.atMs)
        if (lyrics != null || completed.answers.conclusive || clockMs() - completed.atMs < REMOTE_FAILURE_COOLDOWN_MS) {
            return@withContext lyrics
        }

        // A cancelled caller may have left an incomplete answer whose cooldown has already elapsed. The reader above dropped that miss,
        // retaining its original failure time; retry now, once, instead of making the listener return again. A useful cached answer returned
        // above stays reusable, including for another file's duration/version.
        val retried = awaitRemoteAnswers(key, song)
        lyricsFromAnswers(song, key, songKey, retried.answers, retried.atMs)
    }

    private val searchPriorities = ConcurrentHashMap<String, com.lostf1sh.pixelplayeross.data.network.RequestPriority>()

    private suspend fun awaitRemoteAnswers(key: String, song: Song): CompletedAnswers {
        val background = kotlinx.coroutines.currentCoroutineContext()[com.lostf1sh.pixelplayeross.data.network.RequestPriority]?.background == true
        val priority = searchPriorities.computeIfAbsent(key) { com.lostf1sh.pixelplayeross.data.network.RequestPriority(background) }
        if (!background) priority.background = false
        // The first caller starts the search in the repository's own scope and the others wait for the same one. (Started only once it is in
        // the map, so that its end can never remove an entry that is not there yet.) B42-fix1: a search that ended with nobody to read it left its
        // answer in `completedAnswers` before the slot was freed, so the job that takes the slot after it reads that instead of asking again.
        val created = repositoryScope.async(context = priority, start = CoroutineStart.LAZY) {
            completedAnswersFor(key) ?: rememberAnswers(key, searchLrcLib(song))
        }
        val running = remoteSearches.putIfAbsent(key, created)
        val search = running ?: created.also { job ->
            job.invokeOnCompletion { remoteSearches.remove(key, job); searchPriorities.remove(key, priority) }
            job.start()
        }
        if (running != null) created.cancel()
        // what was answered is shared; what is taken from it is this file's own
        return search.await().also { remoteSearches.remove(key, search) }
    }

    /** What two songs that are the same song to LRCLIB share: its words for the artist and the title. */
    private fun remoteSearchKey(song: Song): String =
        "${song.displayArtist.trim().replace(Regex("\\(.*?\\)"), "").trim()}|${song.title.trim().replace(Regex("\\(.*?\\)"), "").trim()}".lowercase()

    /** One file: the song's key and what picks a version of it out. */
    private fun remoteSongKey(key: String, song: Song): String = "$key#${song.id}#${song.duration}"

    /**
     * The search itself, with the rate limit: the strategies in parallel, the first that finds something wins. It returns what the server
     * answered and whether every search answered ([RemoteSearchAnswers]); it chooses nothing, because the callers that share it are not all the
     * same file.
     */
    private suspend fun searchLrcLib(song: Song): RemoteSearchAnswers = withContext(Dispatchers.IO) {
        try {
            val cleanArtist = song.displayArtist.trim().replace(Regex("\\(.*?\\)"), "").trim()
            val cleanTitle = song.title.trim().replace(Regex("\\(.*?\\)"), "").trim()
            val simplifiedArtist = cleanArtist.split(" feat.", " ft.", " featuring").first().trim()
            val simplifiedTitle = cleanTitle.split(" feat.", " ft.", " featuring").first().trim()
            val useSimplifiedStrategy =
                simplifiedArtist != cleanArtist || simplifiedTitle != cleanTitle

            val searchStrategies = buildList {
                add(
                    RemoteSearchStrategy("track+artist") {
                        lrcLibApiService.searchLyrics(trackName = cleanTitle, artistName = cleanArtist)
                    }
                )
                add(
                    RemoteSearchStrategy("combined_query") {
                        lrcLibApiService.searchLyrics(query = "$cleanArtist $cleanTitle")
                    }
                )
                if (useSimplifiedStrategy) {
                    add(
                        RemoteSearchStrategy("simplified_track+artist") {
                            lrcLibApiService.searchLyrics(trackName = simplifiedTitle, artistName = simplifiedArtist)
                        }
                    )
                }
                
                val smartTitle = cleanTitleSmart(cleanTitle)
                if (smartTitle != cleanTitle && smartTitle.isNotBlank()) {
                    Timber.tag(TAG).d("Adding smart search strategy for: '$smartTitle' (orig: '$cleanTitle')")
                    add(RemoteSearchStrategy("smart_track_only") {
                        lrcLibApiService.searchLyrics(trackName = smartTitle)
                    })
                }
            }

            // an answer is the end of the run when something in it fits the file that started the search; if not, the others are still asked,
            // so that "nothing fits" is only said when every strategy was examined (B42-fix1)
            val run = runSearchStrategiesFast(searchStrategies) { answer ->
                rankRemoteLyricsMatches(song, answer, RemoteLyricsMatchMode.AUTOMATIC).isNotEmpty()
            }
            var results = run.responses
            // every search that is made counts, the fallback too: "nothing" is only what all of them said
            var conclusive = run.allAnswered

            if (results.isEmpty()) {
                 val separators = charArrayOf('-', ',', '(', ')', '$', '#', ':', '%')
                 val index = cleanTitle.indexOfAny(separators)
                 if (index != -1) {
                     val superCleanTitle = cleanTitle.substring(0, index).trim()
                     if (superCleanTitle.isNotEmpty()) {
                          Timber.tag(TAG).d("Strategy 4: Searching with super simplified title: '$superCleanTitle' (no artist)")
                          val fallback = runCatching {
                                withNetworkRetry(operationName = "lrclib_super_clean_search") {
                                    lrcLibApiService.searchLyrics(trackName = superCleanTitle)
                                }
                          }
                          fallback.exceptionOrNull()?.let { error ->
                              if (error is kotlinx.coroutines.CancellationException) throw error
                              conclusive = false
                          }
                          val fallbackResults = fallback.getOrNull()
                          if (!fallbackResults.isNullOrEmpty()) {
                              results = fallbackResults.toList()
                          }
                     }
                 }
            }

            RemoteSearchAnswers(results, conclusive)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "LRCLIB lyrics fetch failed: ${e.message}")
            RemoteSearchAnswers(emptyList(), conclusive = false)
        }
    }

    /**
     * What this file takes from what LRCLIB answered. Empty and conclusive: LRCLIB has nothing for the song, for the session. Empty and not
     * conclusive: a failure, for the cooldown. Something, and nothing in it fits this file's duration and version: that is **this file's**
     * miss, and says nothing about another version of the song. It is a miss for the session only if the search was conclusive (B42-fix1); if
     * a search failed or was not examined, it is the cooldown's, for this file, and the kept answer is dropped so the retry asks again.
     */
    private suspend fun lyricsFromAnswers(song: Song, key: String, songKey: String, answers: RemoteSearchAnswers, completedAtMs: Long): Lyrics? {
        if (deletedDownloads.contains(downloadKey(song))) return null
        if (answers.responses.isEmpty()) {
            if (answers.conclusive) {
                // Every search was asked and has nothing: not asked again this session.
                Timber.tag(TAG).d("No results from LRCLIB API")
                remoteNotFound.add(key)
            } else {
                // At least one search ended in an error: that is not an answer, and is not remembered as one.
                Timber.tag(TAG).d("LRCLIB did not answer completely")
                remoteFailedAtMs[key] = completedAtMs
                forgetAnswers(key, answers)
            }
            return null
        }

        val bestMatch = rankRemoteLyricsMatches(
            song = song,
            responses = answers.responses,
            mode = RemoteLyricsMatchMode.AUTOMATIC
        ).firstOrNull()?.response

        if (bestMatch != null) {
            val rawLyrics = bestMatch.syncedLyrics ?: bestMatch.plainLyrics
            if (!rawLyrics.isNullOrBlank()) {
                val parsedLyrics = parseForSong(song, rawLyrics).copy(areFromRemote = true)
                if (parsedLyrics.isValid()) {
                    Timber.tag(TAG).d("LRCLIB lyrics found - Synced: ${!bestMatch.syncedLyrics.isNullOrBlank()}, Plain: ${!bestMatch.plainLyrics.isNullOrBlank()}")

                    if (!persistRemoteLyrics(song, rawLyrics, parsedLyrics)) return null

                    remoteNotFound.remove(key)
                    remoteNoFit.remove(songKey)
                    remoteFailedAtMs.remove(key)
                    remoteFailedAtMs.remove(songKey)
                    return parsedLyrics
                }
            }
        }

        if (answers.conclusive) {
            // LRCLIB answered, every search was examined, and nothing in the answer is this file's lyrics: remembered for this file only.
            remoteNoFit.add(songKey)
        } else {
            // Nothing in what was seen fits this file, but a search failed or was not examined, and could have found it: after the cooldown.
            Timber.tag(TAG).d("Nothing that fits '${song.title}' in an incomplete search: asking again after the cooldown")
            remoteFailedAtMs[songKey] = completedAtMs
            forgetAnswers(key, answers)
        }
        return null
    }

    private fun hasLyrics(response: LrcLibResponse): Boolean =
        !response.plainLyrics.isNullOrBlank() || !response.syncedLyrics.isNullOrBlank()

    private fun hasSyncedLyrics(response: LrcLibResponse): Boolean =
        !response.syncedLyrics.isNullOrBlank()

    private fun rankRemoteLyricsMatches(
        song: Song,
        responses: List<LrcLibResponse>,
        mode: RemoteLyricsMatchMode
    ): List<RemoteLyricsMatch> {
        val songDurationSeconds = song.duration / 1000.0
        if (songDurationSeconds <= 0.0) return emptyList()

        return responses
            .mapNotNull { response ->
                val score = remoteLyricsMatchScore(
                    song = song,
                    response = response,
                    mode = mode,
                    songDurationSeconds = songDurationSeconds
                ) ?: return@mapNotNull null
                RemoteLyricsMatch(response, score)
            }
            .sortedWith(
                compareByDescending<RemoteLyricsMatch> { it.score }
                    .thenByDescending { hasSyncedLyrics(it.response) }
                    .thenBy { abs(it.response.duration - songDurationSeconds) }
            )
    }

    private fun remoteLyricsMatchScore(
        song: Song,
        response: LrcLibResponse,
        mode: RemoteLyricsMatchMode,
        songDurationSeconds: Double
    ): Int? {
        if (!hasLyrics(response) || response.duration <= 0.0) return null
        if (!variantDescriptorsCompatible(song, response)) return null

        val hasSynced = hasSyncedLyrics(response)
        val durationTolerance = remoteDurationToleranceSeconds(songDurationSeconds, hasSynced, mode)
        val durationDiff = abs(response.duration - songDurationSeconds)
        if (durationDiff > durationTolerance) return null

        val titleScore = titleMatchScore(song.title, response.name, mode) ?: return null
        val artistScore = artistMatchScore(song.displayArtist, response.artistName)
        if (!isUnknownArtist(song.displayArtist) && artistScore == null) return null

        val durationScore = (durationTolerance - durationDiff).coerceAtLeast(0.0).toInt()
        val syncedScore = if (hasSynced) 10 else 0
        return titleScore + (artistScore ?: 0) + durationScore + syncedScore
    }

    private fun remoteDurationToleranceSeconds(
        songDurationSeconds: Double,
        hasSyncedLyrics: Boolean,
        mode: RemoteLyricsMatchMode
    ): Double {
        return when (mode) {
            RemoteLyricsMatchMode.AUTOMATIC -> {
                if (hasSyncedLyrics) {
                    (songDurationSeconds * 0.02).coerceIn(5.0, 8.0)
                } else {
                    (songDurationSeconds * 0.04).coerceIn(8.0, 15.0)
                }
            }
            RemoteLyricsMatchMode.CANDIDATE -> 15.0
        }
    }

    private fun titleMatchScore(songTitle: String, responseTitle: String, mode: RemoteLyricsMatchMode): Int? {
        val songBase = baseTitleForMatching(songTitle)
        val responseBase = baseTitleForMatching(responseTitle)
        if (songBase.isBlank() || responseBase.isBlank()) return null

        if (songBase == responseBase) return 70

        val songTokens = matchTokens(songBase)
        val responseTokens = matchTokens(responseBase)
        if (songTokens.isEmpty() || responseTokens.isEmpty()) return null

        if (songTokens.size == 1 || responseTokens.size == 1) {
            return if (songTokens == responseTokens) 60 else null
        }

        if (containsWholePhrase(responseBase, songBase) || containsWholePhrase(songBase, responseBase)) {
            return if (mode == RemoteLyricsMatchMode.AUTOMATIC) 58 else 54
        }

        val overlap = songTokens.intersect(responseTokens).size
        val songCoverage = overlap.toDouble() / songTokens.size
        val responseCoverage = overlap.toDouble() / responseTokens.size
        val requiredSongCoverage = if (mode == RemoteLyricsMatchMode.AUTOMATIC) 0.85 else 0.75
        val requiredResponseCoverage = if (mode == RemoteLyricsMatchMode.AUTOMATIC) 0.70 else 0.55

        return if (songCoverage >= requiredSongCoverage && responseCoverage >= requiredResponseCoverage) {
            45
        } else {
            null
        }
    }

    private fun artistMatchScore(songArtist: String, responseArtist: String): Int? {
        if (isUnknownArtist(songArtist)) return 0

        val songBase = normalizeForMatch(songArtist)
        val responseBase = normalizeForMatch(responseArtist)
        if (songBase.isBlank() || responseBase.isBlank()) return null

        if (songBase == responseBase) return 30
        if (containsWholePhrase(responseBase, songBase) || containsWholePhrase(songBase, responseBase)) {
            return 22
        }

        val songTokens = artistTokens(songBase)
        val responseTokens = artistTokens(responseBase)
        if (songTokens.isEmpty() || responseTokens.isEmpty()) return null

        val overlap = songTokens.intersect(responseTokens).size
        val smallerArtistCoverage = overlap.toDouble() / minOf(songTokens.size, responseTokens.size)
        return if (smallerArtistCoverage >= 0.5) 12 else null
    }

    private fun variantDescriptorsCompatible(song: Song, response: LrcLibResponse): Boolean {
        val songVariants = timingVariantTokens(song.title) + timingVariantTokensFromFileName(song)
        val responseVariants = timingVariantTokens(response.name)

        if (songVariants.isEmpty()) {
            return responseVariants.isEmpty()
        }

        return responseVariants == songVariants
    }

    private fun baseTitleForMatching(title: String): String {
        var base = title.replace(Regex("""^\s*\d{1,3}\s*[\._-]\s+"""), "")

        base = BRACKETED_QUALIFIER_REGEX.replace(base) { match ->
            val qualifier = match.groupValues.getOrNull(1).orEmpty()
            if (shouldDropTitleQualifier(qualifier)) " " else " $qualifier "
        }

        var parts = TITLE_SEPARATOR_REGEX.split(base)
        while (parts.size > 1 && shouldDropTitleQualifier(parts.last())) {
            parts = parts.dropLast(1)
        }

        return normalizeForMatch(parts.joinToString(" "))
    }

    private fun shouldDropTitleQualifier(value: String): Boolean {
        val normalized = normalizeForMatch(value)
        if (normalized.isBlank()) return true
        return FEATURE_QUALIFIER_REGEX.containsMatchIn(value) ||
            timingVariantTokens(value).isNotEmpty() ||
            normalized in TITLE_DROP_QUALIFIERS
    }

    private fun timingVariantTokens(value: String): Set<String> {
        val normalized = normalizeForMatch(value)
        if (normalized.isBlank()) return emptySet()

        val tokens = matchTokens(normalized)
        val variants = tokens
            .filter { it in TIMING_VARIANT_KEYWORDS }
            .toMutableSet()

        if (Regex("""\bmash\s+up\b""").containsMatchIn(normalized)) {
            variants += "mashup"
        }
        if ("versus" in tokens || "vs" in tokens) {
            variants += "mashup"
        }

        return variants
    }

    private fun timingVariantTokensFromFileName(song: Song): Set<String> {
        val fileName = songFileName(song)
        if (fileName.isBlank()) return emptySet()

        val variants = BRACKETED_QUALIFIER_REGEX
            .findAll(fileName)
            .flatMap { match -> timingVariantTokens(match.groupValues.getOrNull(1).orEmpty()) }
            .toMutableSet()

        val titleBase = baseTitleForMatching(song.title)
        if (titleBase.isBlank()) return variants

        TITLE_SEPARATOR_REGEX.split(fileName).forEach { part ->
            val normalizedPart = normalizeForMatch(part)
            if (normalizedPart.startsWith("$titleBase ")) {
                variants += timingVariantTokens(normalizedPart.removePrefix(titleBase).trim())
            }
        }

        return variants
    }

    private fun songFileName(song: Song): String {
        if (song.path.isBlank()) return ""
        return runCatching { File(song.path).nameWithoutExtension }.getOrDefault("")
    }

    private fun artistTokens(normalizedArtist: String): Set<String> =
        matchTokens(normalizedArtist)
            .filterNot { it in ARTIST_CONNECTOR_TOKENS }
            .toSet()

    private fun matchTokens(normalizedValue: String): Set<String> =
        normalizedValue
            .split(' ')
            .filter { it.isNotBlank() }
            .toSet()

    private fun containsWholePhrase(haystack: String, needle: String): Boolean {
        if (needle.isBlank()) return false
        return Regex("""(?:^|\s)${Regex.escape(needle)}(?:\s|$)""").containsMatchIn(haystack)
    }

    private fun normalizeForMatch(value: String): String {
        val withoutDiacritics = Normalizer.normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(Regex("""\p{Mn}+"""), "")

        return withoutDiacritics
            .replace("&", " and ")
            .replace(Regex("""[\u2019'`]"""), "")
            .replace(Regex("""[^\p{L}\p{N}]+"""), " ")
            .trim()
            .replace(Regex("""\s+"""), " ")
    }

    private fun isUnknownArtist(value: String): Boolean =
        normalizeForMatch(value) in UNKNOWN_ARTISTS

    private fun parseTtmlTimeToMs(value: String): Long? {
        val raw = value.trim()
        if (raw.isEmpty()) return null

        if (raw.endsWith("s")) {
            val seconds = raw.removeSuffix("s").toDoubleOrNull() ?: return null
            return (seconds * 1000.0).toLong()
        }

        val parts = raw.split(":")
        val secondsPart = parts.lastOrNull()?.toDoubleOrNull() ?: return null
        return when (parts.size) {
            3 -> {
                val hours = parts[0].toLongOrNull() ?: return null
                val minutes = parts[1].toLongOrNull() ?: return null
                (hours * 3_600_000L) + (minutes * 60_000L) + (secondsPart * 1000.0).toLong()
            }
            2 -> {
                val minutes = parts[0].toLongOrNull() ?: return null
                (minutes * 60_000L) + (secondsPart * 1000.0).toLong()
            }
            1 -> (secondsPart * 1000.0).toLong()
            else -> null
        }
    }

    private fun decodeXmlEntities(value: String): String =
        value
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&#39;", "'")

    /**
     * Find local .lrc file next to the music file (matching Rhythm)
     */
    private suspend fun findLocalLyricsFile(song: Song): Lyrics? = withContext(Dispatchers.IO) {
        try {
            val songFile = File(song.path)
            val directory = songFile.parentFile ?: return@withContext null
            val songNameWithoutExt = songFile.nameWithoutExtension

            if (directory.exists()) {
                for (extension in LyricsImportSecurity.supportedFileExtensions()) {
                    val lyricsFile = File(directory, "$songNameWithoutExt.$extension")
                    if (!lyricsFile.exists() || !lyricsFile.canRead()) continue

                    val validated = readValidatedLocalLyrics(lyricsFile, song.id.toLongOrNull())
                    if (validated != null) {
                        Timber.tag(TAG).d("===== FOUND LOCAL LYRICS FILE: ${lyricsFile.name} =====")
                        return@withContext validated.parsedLyrics
                    }
                }

                val cleanArtist = song.displayArtist.replace(Regex("[^a-zA-Z0-9]"), "_")
                val cleanTitle = song.title.replace(Regex("[^a-zA-Z0-9]"), "_")

                for (extension in LyricsImportSecurity.supportedFileExtensions()) {
                    val alternativeLyricsFile = File(directory, "${cleanArtist}_${cleanTitle}.$extension")
                    if (!alternativeLyricsFile.exists() || !alternativeLyricsFile.canRead()) continue

                    val validated = readValidatedLocalLyrics(alternativeLyricsFile, song.id.toLongOrNull())
                    if (validated != null) {
                        Timber.tag(TAG).d("===== FOUND LOCAL LYRICS FILE (alt pattern): ${alternativeLyricsFile.name} =====")
                        return@withContext validated.parsedLyrics
                    }
                }
            }
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error searching for local lyrics file")
        }
        return@withContext null
    }

    private fun readValidatedLocalLyrics(file: File, songId: Long? = null): com.lostf1sh.pixelplayeross.utils.ValidatedLyricsImport? {
        return when (val validation = LyricsImportSecurity.validateLocalLyricsFile(file)) {
            is LyricsImportValidationResult.Valid -> validation.value
            is LyricsImportValidationResult.Invalid -> {
                if (songId != null) com.lostf1sh.pixelplayeross.data.lyrics.LyricsTextPolicy.logDrop(songId, "invalid sidecar")
                null
            }
        }
    }

    private suspend fun persistRemoteLyrics(song: Song, rawLyrics: String, lyrics: Lyrics): Boolean {
        return deletedDownloads.commitIfAllowed(downloadKey(song)) { persistRemoteLyricsUnlocked(song, rawLyrics, lyrics) } == true
    }

    private suspend fun persistRemoteLyricsUnlocked(song: Song, rawLyrics: String, lyrics: Lyrics): Boolean {
        val songId = song.id.toLongOrNull()
        if (songId != null) {
            lyricsDao.insert(
                com.lostf1sh.pixelplayeross.data.database.LyricsEntity(
                    songId = songId,
                    content = rawLyrics,
                    isSynced = !lyrics.synced.isNullOrEmpty(),
                    source = "remote",
                    libraryItemId = song.libraryItemId,
                )
            )
        } else {
            Timber.tag(TAG).w("Skipping DB update for non-numeric song ID")
        }
        lyricsCache.put(generateCacheKey(song.id), lyrics)
        return true
    }

    /**
     * Save lyrics to JSON disk cache (matching Rhythm)
     */
    private suspend fun saveLocalLyricsJson(song: Song, lyrics: Lyrics) {
        deletedDownloads.commitIfAllowed(downloadKey(song)) {
            writeLocalLyricsJson(song, lyrics)
        }
    }

    private suspend fun writeLocalLyricsJson(song: Song, lyrics: Lyrics) {
        try {
            val fileName = "${song.id}.json"
            val lyricsDir = File(context.filesDir, "lyrics")
            lyricsDir.mkdirs()

            val wordByWordLyrics = lyrics.synced
                ?.takeIf { lines -> lines.any { !it.words.isNullOrEmpty() } }
                ?.let(::toWordByWordLrc)

            val lyricsData = LyricsData(
                plainLyrics = lyrics.plain?.joinToString("\n"),
                syncedLyrics = lyrics.synced?.joinToString("\n") { "[${formatTimestamp(it.time)}]${it.line}" },
                wordByWordLyrics = wordByWordLyrics
            )

            val file = File(lyricsDir, fileName)
            val json = gson.toJson(lyricsData)
            file.writeText(json)
            noteDownloadedLyrics(song, written = true)
            Timber.tag(TAG).d("Saved lyrics to JSON cache: ${file.absolutePath}")
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error saving lyrics to JSON cache: ${e.message}")
        }
    }

    /**
     * Load lyrics from JSON disk cache (matching Rhythm)
     */
    private suspend fun loadLocalLyricsJson(song: Song): Lyrics? {
        if (deletedDownloads.contains(downloadKey(song))) return null
        try {
            val data = readLyricsJsonCache(song) ?: return null
            if (data.hasLyrics()) {
                val rawLyrics = data.wordByWordLyrics ?: data.syncedLyrics ?: data.plainLyrics
                val parsed = parseForSong(song, rawLyrics)
                if (parsed.isValid()) {
                    val hasWordTimestamps = parsed.synced?.any { !it.words.isNullOrEmpty() } == true
                    if (!hasWordTimestamps && data.wordByWordLyrics.isNullOrBlank()) {
                        val persistedContent = song.id.toLongOrNull()
                            ?.let { lyricsDao.getLyricsResolvedByIdentity(it)?.content }
                            ?.takeIf { it.isNotBlank() }
                        if (persistedContent != null) {
                            val recovered = LyricsUtils.parseLyrics(persistedContent)
                            val recoveredHasWords = recovered.synced?.any { !it.words.isNullOrEmpty() } == true
                            if (recovered.isValid() && recoveredHasWords) {
                                saveLocalLyricsJson(song, recovered)
                                return recovered.copy(areFromRemote = true)
                            }
                        }

                        if (looksLikeFlattenedWordByWordCache(parsed)) {
                            return null
                        }
                    }
                    return parsed.copy(areFromRemote = true)
                }
            }
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error reading JSON cache: ${e.message}")
        }
        return null
    }

    private fun formatTimestamp(timeMs: Int): String {
        val totalSeconds = timeMs / 1000
        val minutes = totalSeconds / 60
        val seconds = totalSeconds % 60
        val hundredths = (timeMs % 1000) / 10
        return String.format(Locale.US, "%02d:%02d.%02d", minutes, seconds, hundredths)
    }

    private fun toWordByWordLrc(lines: List<SyncedLine>): String {
        return lines.joinToString("\n") { line ->
            val linePrefix = "[${formatTimestamp(line.time)}]"
            val words = line.words
            if (words.isNullOrEmpty()) {
                linePrefix + line.line
            } else {
                val wordsPart = words.mapIndexed { index, word ->
                    val separator = if (index > 0 && word.startsNewWord) " " else ""
                    "$separator<${formatTimestamp(word.time)}>${word.word}"
                }
                    .joinToString("")
                linePrefix + wordsPart
            }
        }
    }

    private fun looksLikeFlattenedWordByWordCache(lyrics: Lyrics): Boolean {
        val synced = lyrics.synced ?: return false
        var suspiciousLines = 0

        for (line in synced) {
            val text = line.line
            if (text.isBlank() || text.any { it.isWhitespace() }) continue

            val hasLongLatinRun = Regex("[A-Za-z]{10,}").containsMatchIn(text)
            if (hasLongLatinRun) {
                suspiciousLines += 1
                if (suspiciousLines >= 2) return true
            }
        }

        return false
    }

    /**
     * Load embedded lyrics from audio file metadata.
     *
     * Reads tags straight from the content URI's file descriptor. Earlier revisions copied the
     * whole audio file into cacheDir first, which cost tens to hundreds of MB per song, leaked
     * whole-song temp files when the process died mid-copy, and made this call slow enough that
     * the Lyrics button could be pressed before the result arrived.
     */
    private suspend fun loadEmbeddedLyricsFromMetadata(song: Song): Lyrics? = withContext(Dispatchers.IO) {
        val propertyMap = when {
            song.contentUriString.isNotEmpty() ->
                AudioMetadataReader.readPropertyMap(context, song.contentUriString.toUri())
            song.path.isNotEmpty() ->
                AudioMetadataReader.readPropertyMap(File(song.path))
            else -> null
        }

        if (propertyMap.isNullOrEmpty()) {
            LogUtils.w(this@LyricsRepositoryImpl, "No embedded tag map for: ${song.title}")
            return@withContext null
        }

        val parsedLyrics = parseBestEmbeddedLyricsField(propertyMap, song.id.toLongOrNull()) ?: readEmbeddedLyricsViaFallbackReader(song)
        if (parsedLyrics != null) {
            Timber.tag(TAG).d(
                "Embedded lyrics for '${song.title}': synced=${parsedLyrics.synced?.size ?: 0} " +
                    "plain=${parsedLyrics.plain?.size ?: 0}"
            )
        }
        parsedLyrics
    }

    /**
     * Last resort for embedded lyrics. Only runs when the fast native reader surfaced no lyrics
     * at all, so the cost of the pure-Java reader is paid exactly when it might change the
     * outcome. Never fabricates timing: whatever the tag holds is used verbatim.
     */
    private suspend fun readEmbeddedLyricsViaFallbackReader(song: Song): Lyrics? = withContext(Dispatchers.IO) {
        if (song.path.isEmpty()) return@withContext null
        val file = File(song.path)
        if (!file.exists() || !file.canRead()) return@withContext null

        runCatching {
            AudioMetadataReader.read(file, readArtwork = false, supplement = true)?.lyrics
        }.getOrNull()
            ?.let { parseForSong(song, it) }
            ?.takeIf { it.isValid() }
            ?.copy(areFromRemote = false)
    }

    private suspend fun loadStoredLyrics(
        song: Song,
        cacheKey: String,
        includeMemoryCache: Boolean
    ): Pair<Lyrics, String>? = withContext(Dispatchers.IO) {
        song.lyrics
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?.let { rawLyrics ->
                parseStoredLyrics(song, rawLyrics)?.let { return@withContext it to rawLyrics }
            }

        val remoteAllowed = !deletedDownloads.contains(downloadKey(song))
        val storedRow = song.id.toLongOrNull()?.let { lyricsDao.getLyricsResolvedByIdentity(it) }
        if (storedRow != null && (storedRow.source != "remote" || remoteAllowed)) {
            storedRow.content.trim().takeIf { it.isNotBlank() }?.let { rawLyrics ->
                parseStoredLyrics(song, rawLyrics)?.let { parsed ->
                    val remote = storedRow.source == "remote"
                    if (remote) noteDownloadedLyrics(song, knownRemote = true)
                    return@withContext parsed.copy(areFromRemote = remote) to rawLyrics
                }
            }
        }

        if (remoteAllowed) {
            readLyricsJsonCache(song)?.takeIf { it.hasLyrics() }?.let { data ->
                val rawLyrics = data.wordByWordLyrics ?: data.syncedLyrics ?: data.plainLyrics
                if (!rawLyrics.isNullOrBlank()) {
                    parseStoredLyrics(song, rawLyrics)?.let { parsed ->
                        noteDownloadedLyrics(song, knownRemote = true)
                        return@withContext parsed.copy(areFromRemote = true) to rawLyrics
                    }
                }
            }
        }

        if (includeMemoryCache) {
            lyricsCache.get(cacheKey)?.takeIf { !it.areFromRemote || remoteAllowed }?.let { cached ->
                lyricsToRawContent(cached)?.let { rawLyrics ->
                    return@withContext cached to rawLyrics
                }
            }
        }

        null
    }

    private fun parseForSong(song: Song, raw: String?): Lyrics {
        if (raw != null && !com.lostf1sh.pixelplayeross.data.lyrics.LyricsTextPolicy.accepts(raw)) {
            song.id.toLongOrNull()?.let { com.lostf1sh.pixelplayeross.data.lyrics.LyricsTextPolicy.forStorage(it, raw) }
            return Lyrics()
        }
        return LyricsUtils.parseLyrics(raw)
    }
    private fun parseStoredLyrics(song: Song, rawLyrics: String): Lyrics? {
        val parsedLyrics = parseForSong(song, rawLyrics)
        return parsedLyrics
            .takeIf { it.isValid() }
            ?.copy(areFromRemote = false)
    }

    private fun lyricsToRawContent(lyrics: Lyrics): String? {
        val syncedLyrics = lyrics.synced
        if (!syncedLyrics.isNullOrEmpty()) {
            val hasWordTimestamps = syncedLyrics.any { !it.words.isNullOrEmpty() }
            return if (hasWordTimestamps) {
                toWordByWordLrc(syncedLyrics)
            } else {
                syncedLyrics.joinToString("\n") { line ->
                    "[${formatTimestamp(line.time)}]${line.line}"
                }
            }
        }

        return lyrics.plain
            ?.takeIf { it.isNotEmpty() }
            ?.joinToString("\n")
            ?.takeIf { it.isNotBlank() }
    }

    private fun readLyricsJsonCache(song: Song): LyricsData? {
        val fileName = "${song.id}.json"
        val file = File(context.filesDir, "lyrics/$fileName")
        if (!file.exists()) return null

        val json = file.readText()
        return gson.fromJson(json, LyricsData::class.java)
    }

    override suspend fun fetchFromRemote(song: Song): Result<Pair<Lyrics, String>> = withContext(Dispatchers.IO) {
        allowDownloads(listOf(song))
        try {
            LogUtils.d(this@LyricsRepositoryImpl, "Fetching lyrics from remote for: ${song.title}")

            val cacheKey = generateCacheKey(song.id)
            loadStoredLyrics(song, cacheKey, includeMemoryCache = true)?.let { stored ->
                lyricsCache.put(cacheKey, stored.first)
                LogUtils.d(
                    this@LyricsRepositoryImpl,
                    "Skipping remote lyrics fetch because stored lyrics already exist for: ${song.title}"
                )
                return@withContext Result.success(stored)
            }

            if (!isExternalLyricsEnabled()) {
                return@withContext Result.failure(LyricsException(context.getString(R.string.lyrics_remote_disabled)))
            }

            val searchResult = searchRemote(song)
            if (searchResult.isSuccess) {
                val (_, results) = searchResult.getOrThrow()
                if (results.isNotEmpty()) {
                    val best = results.first()
                    val rawLyricsToSave = best.rawLyrics

                    if (!persistRemoteLyrics(song, rawLyricsToSave, best.lyrics)) {
                        return@withContext Result.failure(NoLyricsFoundException())
                    }
                    saveLocalLyricsJson(song, best.lyrics)
                    LogUtils.d(this@LyricsRepositoryImpl, "Fetched and cached remote lyrics for: ${song.title}")

                    return@withContext Result.success(Pair(best.lyrics, rawLyricsToSave))
                }
            }

            val response = withNetworkRetry(operationName = "lrclib_get_lyrics") {
                lrcLibApiService.getLyrics(
                    trackName = song.title,
                    artistName = song.displayArtist,
                    albumName = song.album,
                    duration = (song.duration / 1000).toInt()
                )
            }

            val exactMatch = response
                ?.let { rankRemoteLyricsMatches(song, listOf(it), RemoteLyricsMatchMode.AUTOMATIC).firstOrNull()?.response }

            if (exactMatch != null) {
                val rawLyricsToSave = exactMatch.syncedLyrics ?: exactMatch.plainLyrics
                    ?: return@withContext Result.failure(NoLyricsFoundException())

                val parsedLyrics = parseForSong(song, rawLyricsToSave).copy(areFromRemote = true)
                if (!parsedLyrics.isValid()) {
                    return@withContext Result.failure(LyricsException("Parsed lyrics are empty"))
                }

                if (!persistRemoteLyrics(song, rawLyricsToSave, parsedLyrics)) {
                    return@withContext Result.failure(NoLyricsFoundException())
                }
                saveLocalLyricsJson(song, parsedLyrics)
                LogUtils.d(this@LyricsRepositoryImpl, "Fetched and cached remote lyrics (exact match) for: ${song.title}")

                Result.success(Pair(parsedLyrics, rawLyricsToSave))
            } else {
                LogUtils.d(this@LyricsRepositoryImpl, "No lyrics found remotely for: ${song.title}")
                Result.failure(NoLyricsFoundException())
            }
        } catch (e: Exception) {
            LogUtils.e(this@LyricsRepositoryImpl, e, "Error fetching lyrics from remote")
            when {
                e is HttpException && e.code() == 404 -> Result.failure(NoLyricsFoundException())
                e is SocketTimeoutException -> Result.failure(LyricsException(context.getString(R.string.lyrics_fetch_timeout), e))
                e is UnknownHostException -> Result.failure(LyricsException(context.getString(R.string.lyrics_network_error), e))
                e is IOException -> Result.failure(LyricsException(context.getString(R.string.lyrics_network_error), e))
                e is HttpException -> Result.failure(LyricsException(context.getString(R.string.lyrics_server_error, e.code()), e))
                else -> Result.failure(LyricsException(context.getString(R.string.failed_to_fetch_lyrics_from_remote), e))
            }
        }
    }

    override suspend fun searchRemote(song: Song): Result<Pair<String, List<LyricsSearchResult>>> = withContext(Dispatchers.IO) {
        allowDownloads(listOf(song))
        try {
            if (!isExternalLyricsEnabled()) {
                return@withContext Result.failure(LyricsException(context.getString(R.string.lyrics_remote_disabled)))
            }

            LogUtils.d(this@LyricsRepositoryImpl, "Searching remote for lyrics for: ${song.title} by ${song.displayArtist}")

            val combinedQuery = "${song.title} ${song.displayArtist}"
            val cleanTitle = song.title.trim()
            val cleanArtist = song.displayArtist.trim()

            val strategies = buildList {
                add(RemoteSearchStrategy("query+artist") {
                    lrcLibApiService.searchLyrics(query = combinedQuery, artistName = cleanArtist)
                })
                add(RemoteSearchStrategy("track+artist") {
                    lrcLibApiService.searchLyrics(trackName = cleanTitle, artistName = cleanArtist)
                })
                
                val smartTitle = cleanTitleSmart(cleanTitle)
                if (smartTitle != cleanTitle && smartTitle.isNotBlank()) {
                    LogUtils.d(this@LyricsRepositoryImpl, "Adding smart search strategy for: '$smartTitle' (orig: '$cleanTitle')")
                    add(RemoteSearchStrategy("smart_track_only") {
                        lrcLibApiService.searchLyrics(trackName = smartTitle)
                    })
                }

                add(RemoteSearchStrategy("track_only") {
                    lrcLibApiService.searchLyrics(trackName = cleanTitle)
                })
                add(RemoteSearchStrategy("query_title_only") {
                    lrcLibApiService.searchLyrics(query = cleanTitle)
                })
            }

            val uniqueResults = runSearchStrategiesFast(strategies).responses

            if (uniqueResults.isNotEmpty()) {
                val rankedMatches = rankRemoteLyricsMatches(
                    song = song,
                    responses = uniqueResults,
                    mode = RemoteLyricsMatchMode.CANDIDATE
                )
                val results = rankedMatches.mapNotNull { match ->
                    val response = match.response
                    val rawLyrics = response.syncedLyrics ?: response.plainLyrics ?: return@mapNotNull null
                    val parsedLyrics = parseForSong(song, rawLyrics).copy(areFromRemote = true)
                    if (!parsedLyrics.isValid()) {
                        LogUtils.w(this@LyricsRepositoryImpl, "Parsed lyrics are empty for: ${song.title}")
                        return@mapNotNull null
                    }
                    val hasSynced = !response.syncedLyrics.isNullOrEmpty()
                    LogUtils.d(this@LyricsRepositoryImpl, "  Found: ${response.name} by ${response.artistName} (synced: $hasSynced)")
                    LyricsSearchResult(response, parsedLyrics, rawLyrics)
                }

                if (results.isNotEmpty()) {
                    val syncedCount = results.count { !it.record.syncedLyrics.isNullOrEmpty() }
                    LogUtils.d(this@LyricsRepositoryImpl, "Found ${results.size} lyrics for: ${song.title} ($syncedCount with synced)")
                    Result.success(Pair(combinedQuery, results))
                } else {
                    LogUtils.d(this@LyricsRepositoryImpl, "No matching lyrics found for: ${song.title}")
                    Result.failure(NoLyricsFoundException(combinedQuery))
                }
            } else {
                LogUtils.d(this@LyricsRepositoryImpl, "No lyrics found remotely for: ${song.title}")
                Result.failure(NoLyricsFoundException(combinedQuery))
            }
        } catch (e: Exception) {
            LogUtils.e(this@LyricsRepositoryImpl, e, "Error searching remote for lyrics")
            when {
                e is SocketTimeoutException -> Result.failure(LyricsException(context.getString(R.string.lyrics_fetch_timeout), e))
                e is UnknownHostException -> Result.failure(LyricsException(context.getString(R.string.lyrics_network_error), e))
                e is IOException -> Result.failure(LyricsException(context.getString(R.string.lyrics_network_error), e))
                e is HttpException -> Result.failure(LyricsException(context.getString(R.string.lyrics_server_error, e.code()), e))
                else -> Result.failure(LyricsException(context.getString(R.string.failed_to_search_for_lyrics), e))
            }
        }
    }

    override suspend fun searchRemoteByQuery(title: String, artist: String?): Result<Pair<String, List<LyricsSearchResult>>> = withContext(Dispatchers.IO) {
        try {
            if (!isExternalLyricsEnabled()) {
                return@withContext Result.failure(LyricsException(context.getString(R.string.lyrics_remote_disabled)))
            }

            val cleanTitle = title.trim()
            val cleanArtist = artist?.trim()?.takeIf { it.isNotBlank() }
            val query = listOfNotNull(
                cleanTitle.takeIf { it.isNotBlank() },
                cleanArtist
            ).joinToString(" ")

            LogUtils.d(this@LyricsRepositoryImpl, "Manual lyrics search: title=$title, artist=$artist")

            val strategies = buildList {
                add(RemoteSearchStrategy("manual_query") { lrcLibApiService.searchLyrics(query = query) })
                if (!cleanArtist.isNullOrBlank()) {
                    add(
                        RemoteSearchStrategy("manual_track+artist") {
                            lrcLibApiService.searchLyrics(trackName = cleanTitle, artistName = cleanArtist)
                        }
                    )
                }
            }

            val responses = runSearchStrategiesFast(strategies).responses

            if (responses.isEmpty()) {
                return@withContext Result.failure(NoLyricsFoundException(query))
            }

            val results = responses.mapNotNull { response ->
                val rawLyrics = response.syncedLyrics ?: response.plainLyrics ?: return@mapNotNull null
                val parsed = LyricsUtils.parseLyrics(rawLyrics).copy(areFromRemote = true)
                if (!parsed.isValid()) return@mapNotNull null

                LyricsSearchResult(response, parsed, rawLyrics)
            }.sortedByDescending { !it.record.syncedLyrics.isNullOrEmpty() }

            if (results.isEmpty()) {
                Result.failure(NoLyricsFoundException(query))
            } else {
                Result.success(Pair(query, results))
            }
        } catch (e: Exception) {
            LogUtils.e(this@LyricsRepositoryImpl, e, "Manual search failed")
            Result.failure(LyricsException(context.getString(R.string.failed_to_search_for_lyrics), e)
            )
        }
    }

    override suspend fun updateLyrics(songId: Long, lyricsContent: String): Unit = withContext(Dispatchers.IO) {
        LogUtils.d(this@LyricsRepositoryImpl, "Updating lyrics for songId: $songId")

        if (com.lostf1sh.pixelplayeross.data.lyrics.LyricsTextPolicy.forStorage(songId, lyricsContent) == null) {
            val row = lyricsDao.getLyricsResolvedByIdentity(songId)
            if (row != null && row.libraryItemId.isNotBlank()) lyricsDao.deleteLyricsForLibraryItem(row.libraryItemId)
            else lyricsDao.deleteLyrics(songId)
            lyricsCache.remove(generateCacheKey(songId.toString()))
            return@withContext
        }
        val parsedLyrics = LyricsUtils.parseLyrics(lyricsContent)
        if (!parsedLyrics.isValid()) {
            LogUtils.w(this@LyricsRepositoryImpl, "Attempted to save empty lyrics for songId: $songId")
            return@withContext
        }

        lyricsDao.insert(
             com.lostf1sh.pixelplayeross.data.database.LyricsEntity(
                 songId = songId,
                 content = lyricsContent,
                 isSynced = parsedLyrics.synced?.isNotEmpty() == true,
                 source = "manual"
             )
        )

        val cacheKey = generateCacheKey(songId.toString())
        lyricsCache.put(cacheKey, parsedLyrics)
        LogUtils.d(this@LyricsRepositoryImpl, "Updated and cached lyrics for songId: $songId")
    }

    override suspend fun resetLyrics(songId: Long): Unit = withContext(Dispatchers.IO) {
        LogUtils.d(this, "Resetting lyrics for songId: $songId")
        val cacheKey = generateCacheKey(songId.toString())
        lyricsCache.remove(cacheKey)
        try {
            lyricsDao.deleteLyrics(songId)
        } catch (e: Exception) {
            Timber.tag(TAG).w(e, "Error removing lyrics from DB for ID: $songId")
        }
        
        try {
            val file = File(context.filesDir, "lyrics/${songId}.json")
            if (file.exists()) file.delete()
        } catch (e: Exception) {
            Timber.tag(TAG).w("Error deleting JSON cache: ${e.message}")
        }
    }

    override suspend fun resetAllLyrics(): Unit = withContext(Dispatchers.IO) {
        LogUtils.d(this, "Resetting all lyrics")
        lyricsCache.evictAll()
        lyricsDao.deleteAll()
        downloadedAssets.forgetPrefix("lyrics|")
        
        try {
            val lyricsDir = File(context.filesDir, "lyrics")
            if (lyricsDir.exists()) {
                lyricsDir.listFiles()?.forEach { it.delete() }
            }
        } catch (e: Exception) {
            Timber.tag(TAG).w("Error clearing JSON cache: ${e.message}")
        }
    }

    override suspend fun scanAndAssignLocalLrcFiles(
        songs: List<Song>,
        onProgress: suspend (current: Int, total: Int) -> Unit
    ): Int = withContext(Dispatchers.IO) {
        LogUtils.d(this@LyricsRepositoryImpl, "Starting bulk scan for .lrc files for ${songs.size} songs")
        val updatedCount = AtomicInteger(0)
        val processedCount = AtomicInteger(0)
        val total = songs.size

        val idsWithPersistedLyrics = songs
            .mapNotNull { it.id.toLongOrNull() }
            .chunked(900)
            .flatMap { chunk -> lyricsDao.getSongIdsWithLyrics(chunk) }
            .toHashSet()

        val songsToScan = songs.filter { song ->
            val songId = song.id.toLongOrNull()
            song.lyrics.isNullOrBlank() && (songId == null || songId !in idsWithPersistedLyrics)
        }
        val skippedCount = total - songsToScan.size
        processedCount.addAndGet(skippedCount)
        
        LogUtils.d(this@LyricsRepositoryImpl, "Skipping $skippedCount songs that already have lyrics. Scanning ${songsToScan.size} songs.")
        
        onProgress(processedCount.get(), total)
        
        if (songsToScan.isEmpty()) {
            return@withContext 0
        }

        val semaphore = Semaphore(8)

        coroutineScope {
            songsToScan.map { song ->
                async {
                    semaphore.withPermit {
                        try {
                            val songFile = File(song.path)
                            val directory = songFile.parentFile
                            
                            if (directory != null && directory.exists()) {
                                var foundFile: File? = null
                                
                                for (extension in LyricsImportSecurity.supportedFileExtensions()) {
                                    val exactMatch = File(directory, "${songFile.nameWithoutExtension}.$extension")
                                    if (exactMatch.exists() && exactMatch.canRead()) {
                                        foundFile = exactMatch
                                        break
                                    }
                                }
                                
                                if (foundFile == null) {
                                    val cleanArtist = song.displayArtist.replace(Regex("[^a-zA-Z0-9]"), "_")
                                    val cleanTitle = song.title.replace(Regex("[^a-zA-Z0-9]"), "_")
                                    for (extension in LyricsImportSecurity.supportedFileExtensions()) {
                                        val altMatch = File(directory, "${cleanArtist}_${cleanTitle}.$extension")
                                        if (altMatch.exists() && altMatch.canRead()) {
                                            foundFile = altMatch
                                            break
                                        }
                                    }
                                }
                                
                                if (foundFile != null) {
                                    val validated = readValidatedLocalLyrics(foundFile, song.id.toLongOrNull())
                                    if (validated != null) {
                                        try {
                                            lyricsDao.insert(
                                                 com.lostf1sh.pixelplayeross.data.database.LyricsEntity(
                                                     songId = song.id.toLong(),
                                                     content = validated.sanitizedContent,
                                                     isSynced = validated.parsedLyrics.synced?.isNotEmpty() == true,
                                                     source = "local_file"
                                                 )
                                            )
                                            updatedCount.incrementAndGet()
                                            LogUtils.d(this@LyricsRepositoryImpl, "Auto-assigned lyrics from ${foundFile.name}")
                                        } catch (e: Exception) {
                                            Timber.tag(TAG).w(e, "Skipping DB update for ID in scanner: ${song.id}")
                                        }
                                    }
                                }
                            }
                        } catch (e: Exception) {
                            Timber.tag(TAG).w("Error scanning lyrics for ${song.title}: ${e.message}")
                        }
                        
                        val current = processedCount.incrementAndGet()
                        if (current % 20 == 0 || current == total) {
                            onProgress(current, total)
                        }
                    }
                }
            }.awaitAll()
        }
        
        LogUtils.d(this@LyricsRepositoryImpl, "Bulk scan complete. Updated ${updatedCount.get()} songs.")
        return@withContext updatedCount.get()
    }

    override fun clearCache() {
        LogUtils.d(this, "Clearing lyrics in-memory cache")
        lyricsCache.evictAll()
    }

    @Suppress("DEPRECATION")
    override fun trimMemory(level: Int) {
        if (
            level == android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
            level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
            level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
        ) {
            lyricsCache.evictAll()
        }
    }

    @androidx.annotation.VisibleForTesting
    internal fun cacheSizeForTest(): Int = lyricsCache.size()

    private fun generateCacheKey(songId: String): String = songId

    private fun cleanTitleSmart(title: String): String {
        var cleaned = title.replace(Regex("^[\\d\\s.\\-]+"), "")
        
        val splitRegex = Regex("[-()]")
        cleaned = cleaned.split(splitRegex).firstOrNull() ?: cleaned
        
        return cleaned.trim()
    }
}

data class LyricsSearchResult(val record: LrcLibResponse, val lyrics: Lyrics, val rawLyrics: String)

data class NoLyricsFoundException(val query: String? = null) : Exception()

class LyricsException(message: String, cause: Throwable? = null) : Exception(message, cause)
