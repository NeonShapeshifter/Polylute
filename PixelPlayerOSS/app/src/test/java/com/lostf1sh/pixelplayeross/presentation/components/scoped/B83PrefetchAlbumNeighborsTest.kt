package com.lostf1sh.pixelplayeross.presentation.components.scoped

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import coil.Coil
import coil.ImageLoader
import coil.request.Disposable
import coil.request.ImageRequest
import com.google.common.truth.Truth.assertThat
import com.lostf1sh.pixelplayeross.data.model.Song
import kotlinx.collections.immutable.persistentListOf
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class B83PrefetchAlbumNeighborsTest {
    @get:Rule
    val compose = createComposeRule()

    @After
    fun tearDown() {
        Coil.reset()
    }

    @Test
    fun prefetchAlbumNeighborsImg_enqueuesAgainstSharedCoilImageLoader() {
        val context = ApplicationProvider.getApplicationContext<android.app.Application>()
        val delegate = ImageLoader(context)
        val enqueuedData = mutableListOf<Any?>()
        val recordingLoader = object : ImageLoader by delegate {
            override fun enqueue(request: ImageRequest): Disposable {
                enqueuedData.add(request.data)
                return delegate.enqueue(request)
            }
        }
        Coil.setImageLoader(recordingLoader)

        val prev = Song(
            id = "1", title = "Prev", artist = "A", artistId = 1L, album = "Al", albumId = 1L,
            path = "/1.flac", contentUriString = "content://1", albumArtUriString = "content://art/1",
            duration = 100_000L, mimeType = "audio/flac", bitrate = 1000, sampleRate = 44100
        )
        val current = Song(
            id = "2", title = "Curr", artist = "A", artistId = 1L, album = "Al", albumId = 1L,
            path = "/2.flac", contentUriString = "content://2", albumArtUriString = "content://art/2",
            duration = 100_000L, mimeType = "audio/flac", bitrate = 1000, sampleRate = 44100
        )
        val next = Song(
            id = "3", title = "Next", artist = "A", artistId = 1L, album = "Al", albumId = 1L,
            path = "/3.flac", contentUriString = "content://3", albumArtUriString = "content://art/3",
            duration = 100_000L, mimeType = "audio/flac", bitrate = 1000, sampleRate = 44100
        )

        compose.setContent {
            PrefetchAlbumNeighborsImg(
                current = current,
                queue = persistentListOf(prev, current, next),
                radius = 1
            )
        }
        compose.waitForIdle()

        assertThat(enqueuedData).containsExactly("content://art/1", "content://art/3").inOrder()
    }
}
