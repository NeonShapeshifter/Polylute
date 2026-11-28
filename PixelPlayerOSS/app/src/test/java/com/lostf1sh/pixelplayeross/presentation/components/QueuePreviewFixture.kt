package com.lostf1sh.pixelplayeross.presentation.components

import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import com.lostf1sh.pixelplayeross.data.model.Song
import com.lostf1sh.pixelplayeross.presentation.components.player.predictSkipNextCarouselIndex
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.flow.MutableStateFlow

internal fun queuePreviewFixture(queue: ImmutableList<Song>, index: Int, repeat: Int = Player.REPEAT_MODE_OFF) =
    MutableStateFlow(predictSkipNextCarouselIndex(index, queue, repeat)?.let { queue[it].asQueuePreviewItem() })

internal fun Song.asQueuePreviewItem(): MediaItem = MediaItem.Builder().setMediaId(id)
    .setMediaMetadata(MediaMetadata.Builder().setTitle(title).build())
    .build()
