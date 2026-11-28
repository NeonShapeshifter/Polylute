package com.lostf1sh.pixelplayeross.data.preferences

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.google.common.truth.Truth.assertThat
import com.lostf1sh.pixelplayeross.data.model.PlaybackQueueItemSnapshot
import com.lostf1sh.pixelplayeross.data.model.PlaybackQueueSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@OptIn(ExperimentalCoroutinesApi::class)
class B80SnapshotColdStartDecodeTest {

    private val mainExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "B80FakeMainThread")
    }
    private val mainDispatcher = mainExecutor.asCoroutineDispatcher()

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
        mainExecutor.shutdownNow()
    }

    @Test
    fun `cold start decode of 5000-track snapshot runs on background dispatcher and preserves merged position`() = runBlocking {
        val tempDir = Files.createTempDirectory("b80-cold-snapshot-test")
        val pbFile: File = tempDir.resolve("settings.preferences_pb").toFile()
        val json = Json { ignoreUnknownKeys = true }

        try {
            // 1. Seed a realistic 5,000-track queue snapshot on disk and close writer scope to simulate cold process.
            val items = (0 until 5_000).map { i ->
                PlaybackQueueItemSnapshot(
                    mediaId = "song-$i",
                    uri = "content://media/external/audio/media/$i",
                    title = "Track Title Number $i",
                    artist = "Artist ${(i % 250) + 1}",
                    albumTitle = "Album ${(i % 500) + 1}",
                    artworkUri = "content://media/external/audio/albumart/${(i % 500) + 1}",
                    durationMs = 210_000L,
                )
            }
            val seedScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val seedStore = PreferenceDataStoreFactory.create(
                scope = seedScope,
                produceFile = { pbFile },
            )
            val seedRepo = UserPreferencesRepository(
                dataStore = seedStore,
                json = json,
                positionStore = InMemoryPlaybackPositionStore(),
            )
            seedRepo.setPlaybackQueueSnapshot(
                PlaybackQueueSnapshot(
                    items = items,
                    currentMediaId = "song-2499",
                    currentIndex = 2499,
                    currentPositionMs = 12_000L,
                    shuffleEnabled = true,
                    shuffleOrder = (0 until 5_000).toList().reversed(),
                    savedAtEpochMs = 1_700_000_000_000L,
                )
            )
            seedScope.cancel()
            val fileBytes = pbFile.length()

            // 2. Cold start with Dispatchers.Main set to a dedicated named thread.
            Dispatchers.setMain(mainDispatcher)
            val coldScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val rawColdStore = PreferenceDataStoreFactory.create(
                scope = coldScope,
                produceFile = { pbFile },
            )
            val dataEmissionThread = AtomicReference<String>()
            val positionReadThread = AtomicReference<String>()
            val trackedStore = object : DataStore<Preferences> {
                override val data: Flow<Preferences> = rawColdStore.data.onEach {
                    dataEmissionThread.compareAndSet(null, Thread.currentThread().name)
                }
                override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
                    rawColdStore.updateData(transform)
            }
            val trackedPositions = object : PlaybackPositionStore {
                private val mark = PlaybackPositionMark("song-2499", 98_765L, 1_700_000_005_000L)
                override fun write(mark: PlaybackPositionMark) {}
                override fun read(): PlaybackPositionMark? {
                    positionReadThread.compareAndSet(null, Thread.currentThread().name)
                    return mark
                }
                override fun clear() {}
            }
            val coldRepo = UserPreferencesRepository(
                dataStore = trackedStore,
                json = json,
                positionStore = trackedPositions,
            )

            // 3. Call from Main dispatcher (matching PlaybackStateHolder.initialize() & PlayerViewModel.init).
            val callbackThread = AtomicReference<String>()
            val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
            val mainLatch = CountDownLatch(1)
            mainScope.async {
                val t0 = System.nanoTime()
                val decoded = coldRepo.getPlaybackQueueSnapshotOnce()
                val firstMs = (System.nanoTime() - t0) / 1e6
                callbackThread.set(Thread.currentThread().name)

                val t1 = System.nanoTime()
                val second = coldRepo.getPlaybackQueueSnapshotOnce()
                val secondMs = (System.nanoTime() - t1) / 1e6

                println(
                    "SNAPSHOT_5000_PB_BYTES=$fileBytes " +
                        "COLD_DECODE_MS=${"%.3f".format(firstMs)} " +
                        "SECOND_READ_MS=${"%.3f".format(secondMs)} " +
                        "DATA_THREAD=${dataEmissionThread.get()} " +
                        "POS_THREAD=${positionReadThread.get()} " +
                        "CALLER_THREAD=${callbackThread.get()}"
                )

                assertThat(decoded).isNotNull()
                assertThat(decoded!!.items).hasSize(5_000)
                assertThat(decoded.shuffleOrder).hasSize(5_000)
                assertThat(decoded.currentMediaId).isEqualTo("song-2499")
                assertThat(decoded.currentPositionMs).isEqualTo(98_765L)
                assertThat(second!!.items).hasSize(5_000)
                assertThat(dataEmissionThread.get()).doesNotContain("B80FakeMainThread")
                assertThat(positionReadThread.get()).doesNotContain("B80FakeMainThread")
                assertThat(callbackThread.get()).contains("B80FakeMainThread")
                mainLatch.countDown()
            }.await()

            assertThat(mainLatch.await(10, TimeUnit.SECONDS)).isTrue()
            mainScope.cancel()
            coldScope.cancel()
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }
}
