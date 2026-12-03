package com.lostf1sh.pixelplayeross.presentation.components.subcomps

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp as lerpDp
import coil.size.Size
import com.lostf1sh.pixelplayeross.utils.formatTrackLength
import com.lostf1sh.pixelplayeross.R
import com.lostf1sh.pixelplayeross.data.metadata.MetadataNormalizer
import com.lostf1sh.pixelplayeross.data.model.Song
import com.lostf1sh.pixelplayeross.presentation.components.AutoScrollingText
import com.lostf1sh.pixelplayeross.presentation.components.ShimmerBox
import com.lostf1sh.pixelplayeross.presentation.components.SmartImage
import com.lostf1sh.pixelplayeross.presentation.components.songArtistLabel
import com.lostf1sh.pixelplayeross.presentation.components.songTitleLabel
import com.lostf1sh.pixelplayeross.ui.ds.Dap
import com.lostf1sh.pixelplayeross.ui.ds.DapIcon
import com.lostf1sh.pixelplayeross.ui.ds.DapIconKind
import com.lostf1sh.pixelplayeross.ui.ds.DapRadius
import com.lostf1sh.pixelplayeross.ui.ds.DapSizes
import com.lostf1sh.pixelplayeross.ui.ds.DapSpacing
import com.lostf1sh.pixelplayeross.ui.ds.DapType
import com.lostf1sh.pixelplayeross.ui.ds.LocalDapAccent

private fun lerpFloat(start: Float, stop: Float, fraction: Float): Float {
    return start + (stop - start) * fraction
}

/** Shapes and styles that never change, built once rather than once per row that scrolls in. */
private val RowShape: Shape = RoundedCornerShape(DapRadius.Surface)
private val TitleTextStyle: TextStyle = DapType.MediaRow.merge(fontWeight = FontWeight.SemiBold)

private val HighlightSpec: AnimationSpec<Float> = tween(durationMillis = 400)
private val SelectionVisualSpec: AnimationSpec<Float> = tween(durationMillis = 250)
private val SelectionScaleSpec: AnimationSpec<Float> = spring(
    dampingRatio = Spring.DampingRatioMediumBouncy,
    stiffness = Spring.StiffnessLow
)

/**
 * A 0..1 value that follows [target] with [spec], and costs one state object while it is at rest.
 *
 * Each row used to own an `updateTransition` plus three `animateFloat`s for the highlight and the
 * selection, so every row that scrolled into view built a transition and three animations that
 * almost never ran. The animation machinery is now only composed while a value is actually moving:
 * a row at rest is a `mutableFloatStateOf`, a row whose state just changed animates exactly as before.
 */
@Composable
private fun rememberRowProgress(target: Float, spec: AnimationSpec<Float>): Float {
    val progress = remember { mutableFloatStateOf(target) }
    if (progress.floatValue != target) {
        LaunchedEffect(target) {
            animate(
                initialValue = progress.floatValue,
                targetValue = target,
                animationSpec = spec
            ) { value, _ -> progress.floatValue = value }
        }
    }
    return progress.floatValue
}

/** One line of row text. `Text` from Material 3 resolves nothing more than this when the caller passes a style. */
@Composable
private fun RowText(text: String, style: TextStyle, color: Color) {
    BasicText(
        text = text,
        style = style.merge(color = color),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}

/** B42-fix3 (item 8): how much of the accent the playing row is washed with over the cover glass. */
private const val GLASS_HIGHLIGHT_ALPHA = 0.12f

internal val EnhancedSongRowHorizontalPadding = 13.dp

/** B85-fix1: where the album page's list puts the left edge of its rows (the list's start content padding). */
internal val AlbumSongListStartPadding = 16.dp

/**
 * B85-fix1: the album page's rows (the ones with the track number) start their content at the page's left gutter, the same x as the album's title
 * and artist in the header, so the row's own start padding is the gutter less the list's: the row box (and the highlight drawn on it) stays where it
 * was, and only what is inside it moves left. The end padding is the usual one: the "..." button does not move.
 */
internal val AlbumTrackNumberRowStartPadding = DapSpacing.Gutter - AlbumSongListStartPadding

/** B85: the width of the track-number slot of an album page's row (three digits of [DapType.ValueSmall] fit), and the gap after it. */
internal val TrackNumberSlotWidth = 32.dp
private val TrackNumberSlotGap = 8.dp

/** The test tag of the playing indicator drawn in the track-number slot. */
internal const val TrackNumberPlayingTag = "track-number-playing"

/**
 * B85: the track number of [song] within its disc, or null when the file has none. A stored value that still carries the disc
 * (`disc * 1000 + track`, a library not yet repaired) is unpacked the way Track Details does, so a row never reads "1012".
 */
internal fun trackNumberInDisc(song: Song): Int? =
    MetadataNormalizer.unpackStoredPosition(song.trackNumber, song.discNumber).track.takeIf { it > 0 }

/**
 * Enhanced song list item with multi-selection support.
 * 
 * @param song The song to display
 * @param isPlaying Whether this song is currently playing
 * @param isCurrentSong Whether this is the current song in the queue (may be paused)
 * @param isLoading Whether to show loading shimmer state
 * @param showAlbumArt Whether to show the album art
 * @param showTrackNumber B85: the album page's rows; when the cover is not shown, a slot in its place holds the track number (the playing
 * indicator while the row plays, nothing when the file has no number). No effect when the cover is shown.
 * @param albumArtSize Size of the album art thumbnail when shown
 * @param customShape Optional custom shape for the surface
 * @param isSelected Whether this item is selected in multi-selection mode
 * @param isSelectionMode Whether multi-selection mode is active
 * @param onLongPress Callback for long press gesture (activates selection)
 * @param onMoreOptionsClick Callback for more options button
 * @param onClick Callback for tap gesture
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EnhancedSongListItem(
    modifier: Modifier = Modifier,
    song: Song,
    isPlaying: Boolean,
    isCurrentSong: Boolean = false,
    isLoading: Boolean = false,
    showAlbumArt: Boolean = true,
    showTrackNumber: Boolean = false,
    albumArtSize: Dp = DapSizes.ThumbRow,
    customShape: Shape? = null,
    containerColorOverride: Color? = null,
    isSelected: Boolean = false,
    selectionIndex: Int? = null,
    isSelectionMode: Boolean = false,
    showMoreOptionsButton: Boolean = true,
    onLongPress: () -> Unit = {},
    onMoreOptionsClick: (Song) -> Unit,
    onClick: (() -> Unit)?,
    showDuration: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    if (isLoading) {
        SongRowSkeleton(
            modifier = modifier,
            showAlbumArt = showAlbumArt,
            albumArtSize = albumArtSize,
            containerColorOverride = containerColorOverride
        )
        return
    }

    val isHighlighted = isCurrentSong
    val highlightProgress = rememberRowProgress(if (isHighlighted) 1f else 0f, HighlightSpec)
    val selectionVisualProgress = rememberRowProgress(if (isSelected) 1f else 0f, SelectionVisualSpec)
    val selectionScaleProgress = rememberRowProgress(if (isSelected) 1f else 0f, SelectionScaleSpec)

    val palette = Dap
    val surfaceShape = if (customShape != null && !isHighlighted) customShape else RowShape

    // Rows, not cards: a row sits on the page and a hairline separates it from the next one.
    val baseContainerColor = containerColorOverride ?: Color.Transparent
    val showSelectionDecoration = selectionVisualProgress > 0.001f

    // At rest (the case for nearly every row on screen) nothing is blended, so nothing pays for the
    // Oklab conversions `lerp` does; a row that is highlighting or selecting blends as before.
    val containerColor: Color
    val contentColor: Color
    val moreTint: Color
    if (highlightProgress == 0f && selectionVisualProgress == 0f) {
        containerColor = baseContainerColor
        contentColor = palette.primaryText
        moreTint = palette.tertiaryText
    } else {
        // B42-fix3 (item 1): the accent is read only by a row that is playing or being selected. A row at rest does not subscribe to it, so a
        // song change (which changes the accent in the cover modes) recomposes the two rows it concerns and none of the others.
        val accent = LocalDapAccent.current
        // over the cover glass the playing row is not a card but a low-alpha wash of the accent (B42-fix3, item 8); a selected row is a panel
        val highlightFill = if (palette.glass != null) accent.copy(alpha = GLASS_HIGHLIGHT_ALPHA) else palette.surface
        val playbackContainerColor = lerpColor(baseContainerColor, highlightFill, highlightProgress)
        containerColor = lerpColor(playbackContainerColor, palette.panel, selectionVisualProgress)
        // over the glass the title stays the page's ink: an accent title on an accent wash would not keep AA, and the wash and the mark say it
        val playbackContentColor = if (palette.glass != null) palette.primaryText else lerpColor(palette.primaryText, accent, highlightProgress)
        contentColor = lerpColor(playbackContentColor, palette.primaryText, selectionVisualProgress)
        moreTint = lerpColor(palette.tertiaryText, palette.secondaryText, highlightProgress)
    }

    val resources = LocalContext.current.resources
    val albumArtTargetSizePx = with(LocalDensity.current) { albumArtSize.roundToPx() }
    // B42-fix3 (item 2): one `Size` per row, not one per recomposition. Coil's `Size` is not a stable type to Compose, so a new one every time made
    // `SmartImage` (and Coil's painter inside it) run again on every frame of the highlight animation of a row that was playing or is now.
    val albumArtTargetSize = remember(albumArtTargetSizePx) { Size(albumArtTargetSizePx, albumArtTargetSizePx) }

    var rowModifier = modifier.fillMaxWidth()
    if (selectionScaleProgress != 0f) {
        rowModifier = rowModifier.scale(lerpFloat(1f, 0.98f, selectionScaleProgress))
    }
    rowModifier = rowModifier.clip(surfaceShape)
    if (showSelectionDecoration) {
        val colors = MaterialTheme.colorScheme
        rowModifier = rowModifier.border(
            width = lerpDp(0.dp, 2.5.dp, selectionVisualProgress),
            color = lerpColor(colors.primary.copy(alpha = 0f), colors.primary, selectionVisualProgress),
            shape = surfaceShape
        )
    }

    if (onClick != null) {
        val latestOnClick by rememberUpdatedState(onClick)
        val latestOnLongPress by rememberUpdatedState(onLongPress)
        rowModifier = rowModifier
            .semantics(mergeDescendants = true) {
                role = Role.Button
                onClick {
                    if (isSelectionMode) {
                        onLongPress()
                    } else {
                        onClick()
                    }
                    true
                }
                onLongClick { onLongPress(); true }
            }
            .pointerInput(isSelectionMode) {
                // 11-22: the gesture coroutine outlives recompositions, so it calls the latest handlers. It used to keep the first
                // ones: a row reused for another song (Home's Daily Mix after its midnight refresh) played the song that row had shown before.
                detectTapGestures(
                    onTap = {
                        if (isSelectionMode) {
                            latestOnLongPress()
                        } else {
                            latestOnClick()
                        }
                    },
                    onLongPress = {
                        latestOnLongPress()
                    }
                )
            }
    }
    Box(
        modifier = rowModifier.background(containerColor, surfaceShape),
        propagateMinConstraints = true
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = if (showTrackNumber && !showAlbumArt) AlbumTrackNumberRowStartPadding else EnhancedSongRowHorizontalPadding,
                    end = EnhancedSongRowHorizontalPadding,
                    top = 12.dp,
                    bottom = 12.dp
                ),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (leading != null) {
                leading()
                Spacer(Modifier.width(DapSpacing.Sm))
            }
            if (showAlbumArt) {
                Box(
                    modifier = Modifier
                        .size(albumArtSize)
                        .background(palette.panelRaised, RowShape)
                ) {
                    SmartImage(
                        model = song.albumArtUriString,
                        contentDescription = null,
                        shape = RowShape,
                        targetSize = albumArtTargetSize,
                        modifier = Modifier.fillMaxSize()
                    )

                    if (showSelectionDecoration) {
                        val colors = MaterialTheme.colorScheme
                        val selectionOverlayContentColor = lerpColor(
                            Color.Transparent,
                            colors.onPrimary,
                            selectionVisualProgress
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    color = lerpColor(
                                        Color.Transparent,
                                        colors.primary.copy(alpha = 0.7f),
                                        selectionVisualProgress
                                    ),
                                    shape = RowShape
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            if (selectionIndex != null && selectionIndex >= 0) {
                                Text(
                                    text = selectionIndex.toString(),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = selectionOverlayContentColor
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.CheckCircle,
                                    contentDescription = stringResource(R.string.presentation_batch_g_list_cd_selected),
                                    tint = selectionOverlayContentColor,
                                    modifier = Modifier.size(28.dp)
                                )
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.width(14.dp))
            } else if (showTrackNumber) {
                val trackNumber = trackNumberInDisc(song)
                // the playing indicator takes the number's place while the row plays; the trailing one is not drawn then, so there is one
                val playingHere = isCurrentSong && isPlaying && !isSelectionMode
                Box(
                    modifier = Modifier
                        .width(TrackNumberSlotWidth)
                        .then(
                            if (trackNumber != null) Modifier.clearAndSetSemantics {
                                contentDescription = resources.getString(R.string.album_track_number_cd, trackNumber)
                            } else Modifier
                        ),
                    // B85-fix1: the number's left edge is the slot's, so every number (9, 10, 112) starts on the gutter line
                    contentAlignment = Alignment.CenterStart
                ) {
                    if (playingHere) {
                        PlayingEqIcon(
                            modifier = Modifier.size(width = 18.dp, height = 16.dp).testTag(TrackNumberPlayingTag),
                            color = LocalDapAccent.current,
                            isPlaying = isPlaying
                        )
                    } else if (trackNumber != null) {
                        Text(
                            text = trackNumber.toString(),
                            style = DapType.ValueSmall,
                            color = palette.secondaryText,
                            textAlign = TextAlign.Start,
                            maxLines = 1,
                        )
                    }
                }
                Spacer(modifier = Modifier.width(TrackNumberSlotGap))
            } else {
                Spacer(modifier = Modifier.width(4.dp))
            }

            Column(
                modifier = Modifier
                    .weight(1f)
            ) {
                if (isHighlighted && !isSelectionMode) {
                    // The text below takes its colour from LocalContentColor; Material's Surface used
                    // to set it from the row's container colour, so keep setting exactly that.
                    CompositionLocalProvider(LocalContentColor provides contentColorFor(containerColor)) {
                        AutoScrollingText(
                            text = songTitleLabel(song),
                            style = TitleTextStyle,
                            // the marquee's fade is a mask: only its alpha matters, and a translucent fill (the glass's wash) must not fade the title
                            gradientEdgeColor = containerColor.copy(alpha = 1f),
                            modifier = Modifier.graphicsLayer(),
                        )
                    }
                } else {
                    RowText(
                        text = songTitleLabel(song),
                        style = TitleTextStyle,
                        color = contentColor
                    )
                }
                // No artist line, and no spacer for one, when the track names no artist. A row
                // whose second line reads `<unknown>` is worse than a row with one line.
                songArtistLabel(song)?.let { artistLabel ->
                    Spacer(modifier = Modifier.height(4.dp))
                    RowText(
                        text = artistLabel,
                        style = DapType.Note,
                        color = palette.secondaryText
                    )
                }
            }

            val showPlayingIndicator = isCurrentSong && isPlaying && !isSelectionMode && !(showTrackNumber && !showAlbumArt)
            val showTrailingAction = showMoreOptionsButton && !isSelectionMode

            if (showPlayingIndicator) {
                PlayingEqIcon(
                    modifier = Modifier
                        .padding(start = DapSpacing.Sm)
                        .size(width = 18.dp, height = 16.dp),
                    color = LocalDapAccent.current,
                    isPlaying = isPlaying
                )
            }

            if (showPlayingIndicator || showTrailingAction) {
                Spacer(modifier = Modifier.width(DapSpacing.Sm))
            }

            if (showDuration) {
                Spacer(Modifier.width(DapSpacing.Md))
                Text(
                    text = formatTrackLength(song.duration),
                    style = DapType.ValueSmall,
                    color = palette.tertiaryText,
                    maxLines = 1,
                )
            }
            if (trailing != null) {
                Spacer(Modifier.width(DapSpacing.Sm))
                trailing()
            }

            if (showTrailingAction) {
                Box(
                    modifier = Modifier
                        .size(DapSizes.MinTouchTarget)
                        .clip(RowShape)
                        .clickable { onMoreOptionsClick(song) }
                        .semantics {
                            // Read when the semantics are collected, not on every composition of every row.
                            contentDescription = resources.getString(
                                R.string.presentation_batch_g_list_cd_more_for_title,
                                song.title
                            )
                        },
                    contentAlignment = Alignment.Center
                ) {
                    DapIcon(kind = DapIconKind.More, tint = moreTint, size = 18.dp)
                }
            }
        }
    }
}

/** The loading row: same footprint as a song row, static shimmer blocks. */
@Composable
private fun SongRowSkeleton(
    modifier: Modifier,
    showAlbumArt: Boolean,
    albumArtSize: Dp,
    containerColorOverride: Color?
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(RowShape)
            .background(containerColorOverride ?: MaterialTheme.colorScheme.surfaceContainerLow, RowShape),
        propagateMinConstraints = true
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 13.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (showAlbumArt) {
                ShimmerBox(
                    modifier = Modifier
                        .size(albumArtSize)
                        .clip(RowShape)
                )
                Spacer(modifier = Modifier.width(12.dp))
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = if (showAlbumArt) 0.dp else 4.dp)
            ) {
                ShimmerBox(
                    modifier = Modifier
                        .fillMaxWidth(0.7f)
                        .height(20.dp)
                        .clip(SkeletonLineShape)
                )
                Spacer(modifier = Modifier.height(4.dp))
                ShimmerBox(
                    modifier = Modifier
                        .fillMaxWidth(0.5f)
                        .height(16.dp)
                        .clip(SkeletonLineShape)
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            ShimmerBox(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RowShape)
            )
        }
    }
}

private val SkeletonLineShape: Shape = RoundedCornerShape(4.dp)
