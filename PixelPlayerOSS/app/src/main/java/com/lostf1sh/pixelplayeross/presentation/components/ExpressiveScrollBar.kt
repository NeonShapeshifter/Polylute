package com.lostf1sh.pixelplayeross.presentation.components

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyGridItemInfo
import androidx.compose.foundation.lazy.grid.LazyGridLayoutInfo
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.layout.layout
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lostf1sh.pixelplayeross.ui.ds.Dap
import com.lostf1sh.pixelplayeross.ui.ds.DapSpacing
import androidx.compose.ui.util.fastFirstOrNull
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlin.math.abs

private data class ScrollMetrics(
    val progress: Float,
    val totalItemsCount: Int,
    val maxScrollIndex: Int,
    val scrollableHeight: Float
)

private data class VisibleGridLineMetrics(
    val index: Int,
    val offsetPx: Int,
    val sizePx: Int
)

private fun estimateListFallbackStridePx(
    visibleItems: List<LazyListItemInfo>,
    spacingPx: Int
): Float {
    val strideSamples = visibleItems
        .zipWithNext()
        .mapNotNull { (current, next) ->
            (next.offset - current.offset)
                .takeIf { next.index == current.index + 1 && it > 0 }
                ?.toFloat()
        }

    return medianOrNull(strideSamples)
        ?: medianOrNull(visibleItems.map { it.size.toFloat() + spacingPx })
        ?: 1f
}

private fun observeListLayoutMetrics(
    layoutInfo: LazyListLayoutInfo,
    tracker: AxisObservationTracker
) {
    tracker.resetIfNeeded(
        totalItemsCount = layoutInfo.totalItemsCount,
        spacingPx = layoutInfo.mainAxisItemSpacing
    )

    val visibleItems = layoutInfo.visibleItemsInfo
    if (visibleItems.isEmpty()) return

    tracker.observeRepresentativeSample(
        strideSamplePx = estimateListFallbackStridePx(
            visibleItems = visibleItems,
            spacingPx = layoutInfo.mainAxisItemSpacing
        ),
        itemSizeSamplePx = medianOrNull(visibleItems.map { it.size.toFloat() })
    )

    visibleItems.forEach { item ->
        tracker.observeItemSize(index = item.index, sizePx = item.size.toFloat())
    }

    visibleItems
        .zipWithNext()
        .forEach { (current, next) ->
            if (next.index == current.index + 1) {
                tracker.observeStride(
                    index = current.index,
                    stridePx = (next.offset - current.offset).toFloat()
                )
            }
        }

    val lastVisibleItem = visibleItems.last()
    if (lastVisibleItem.index < layoutInfo.totalItemsCount - 1) {
        tracker.observeStride(
            index = lastVisibleItem.index,
            stridePx = (lastVisibleItem.size + layoutInfo.mainAxisItemSpacing).toFloat()
        )
    }
}

private fun buildVisibleGridLines(layoutInfo: LazyGridLayoutInfo): List<VisibleGridLineMetrics> {
    val isVertical =
        layoutInfo.orientation == androidx.compose.foundation.gestures.Orientation.Vertical
    val groupedLines = linkedMapOf<Int, MutableList<LazyGridItemInfo>>()

    layoutInfo.visibleItemsInfo.forEach { item ->
        val lineIndex = if (isVertical) item.row else item.column
        if (lineIndex >= 0) {
            groupedLines.getOrPut(lineIndex) { mutableListOf() }.add(item)
        }
    }

    return groupedLines
        .entries
        .map { (lineIndex, itemsInLine) ->
            VisibleGridLineMetrics(
                index = lineIndex,
                offsetPx = itemsInLine.minOf { if (isVertical) it.offset.y else it.offset.x },
                sizePx = itemsInLine.maxOf { if (isVertical) it.size.height else it.size.width }
            )
        }
        .sortedBy { it.index }
}

private fun estimateGridFallbackStridePx(
    visibleLines: List<VisibleGridLineMetrics>,
    spacingPx: Int
): Float {
    val strideSamples = visibleLines
        .zipWithNext()
        .mapNotNull { (current, next) ->
            (next.offsetPx - current.offsetPx)
                .takeIf { next.index == current.index + 1 && it > 0 }
                ?.toFloat()
        }

    return medianOrNull(strideSamples)
        ?: medianOrNull(visibleLines.map { it.sizePx.toFloat() + spacingPx })
        ?: 1f
}

private fun observeGridLayoutMetrics(
    layoutInfo: LazyGridLayoutInfo,
    tracker: AxisObservationTracker
): List<VisibleGridLineMetrics> {
    tracker.resetIfNeeded(
        totalItemsCount = layoutInfo.totalItemsCount,
        spacingPx = layoutInfo.mainAxisItemSpacing
    )

    val visibleLines = buildVisibleGridLines(layoutInfo)
    if (visibleLines.isEmpty()) return visibleLines

    tracker.observeRepresentativeSample(
        strideSamplePx = estimateGridFallbackStridePx(
            visibleLines = visibleLines,
            spacingPx = layoutInfo.mainAxisItemSpacing
        ),
        itemSizeSamplePx = medianOrNull(visibleLines.map { it.sizePx.toFloat() })
    )

    visibleLines.forEach { line ->
        tracker.observeItemSize(index = line.index, sizePx = line.sizePx.toFloat())
    }

    visibleLines
        .zipWithNext()
        .forEach { (current, next) ->
            if (next.index == current.index + 1) {
                tracker.observeStride(
                    index = current.index,
                    stridePx = (next.offsetPx - current.offsetPx).toFloat()
                )
            }
        }

    val totalLines = ((layoutInfo.totalItemsCount + layoutInfo.maxSpan - 1) / layoutInfo.maxSpan)
        .coerceAtLeast(1)
    val lastVisibleLine = visibleLines.last()
    if (lastVisibleLine.index < totalLines - 1) {
        tracker.observeStride(
            index = lastVisibleLine.index,
            stridePx = (lastVisibleLine.sizePx + layoutInfo.mainAxisItemSpacing).toFloat()
        )
    }

    return visibleLines
}

/** What the bar does with a touch, set by the bar's content and run by the input on its outer box (see [sharedPointerInput]). Null: nothing to scroll. */
private class ScrollbarGestures {
    var gesture: ScrollbarGesture? = null
}

/** One touch, from its first [down] to its last up. An interface because the scope it runs in is restricted: a function value cannot be invoked in it. */
private interface ScrollbarGesture {
    suspend fun AwaitPointerEventScope.run(down: PointerInputChange)
}

/**
 * The fast-scroll bar, drawn **over** the end margin of the list (B41-fix1, B9: see [ScrollbarGutter]): it takes no room of its own, and its
 * touch target is [ScrollbarGutter.TouchWidth] wide, invisible, over the margin and the content's edge. A press in that target grabs the thumb
 * only where the thumb is (and while it can be seen), or anywhere along the thin strip at the very edge; every other touch, a tap on a row's
 * trailing control or a scroll that happens to start near the edge, is not touched by the bar and reaches the list (the bar's input is
 * [sharedPointerInput]: an ordinary one would have taken the hit from the list under it).
 *
 * @param contentEndMargin how far from the end edge the list's content stops (its end padding, plus what its rows pad themselves by): where that is
 *   less than the idle thumb's reach ([ScrollbarGutter.thumbCoversContent]) the thumb is shown only while the list scrolls or is held.
 * @param endInset how far the caller inset the bar from the end edge (`Modifier.padding(end = ...)`), which moves the thumb in.
 */
@Composable
fun ExpressiveScrollBar(
    contentEndMargin: Dp,
    modifier: Modifier = Modifier,
    listState: LazyListState? = null,
    gridState: LazyGridState? = null,
    minHeight: Dp = 40.dp,
    thickness: Dp = 3.dp,
    indicatorExpandedWidth: Dp = 6.dp,
    indicatorExpandedWidthBoost: Dp = 0.dp,
    indicatorRightCornerRadius: Dp = 2.dp,
    paddingEnd: Dp = 3.dp,
    endInset: Dp = ScrollbarGutter.DefaultInset,
    dragLabelProvider: ((Int) -> String?)? = null,
    dragLabelSize: Dp = ScrollBubble.Size,
    dragLabelGap: Dp = ScrollBubble.Gap
) {
    val listMetricsTracker = remember(listState) { AxisObservationTracker() }
    val gridMetricsTracker = remember(gridState) { AxisObservationTracker() }
    var isPressed by remember { mutableStateOf(false) }
    var isDragging by remember { mutableStateOf(false) }
    // B58 5 (#76): tell the screen (the Library fades its floating discs) that a thumb is held, for as long as it is, and when this bar leaves
    DisposableEffect(isDragging) {
        // the value this effect was made for, not the state read again when it is disposed (by then it has changed, which is why it is being disposed)
        val held = isDragging
        if (held) ScrollDragSignal.begin()
        onDispose { if (held) ScrollDragSignal.end() }
    }
    var dragProgress by remember { mutableFloatStateOf(-1f) }
    var pendingScrollIndex by remember { mutableIntStateOf(-1) }
    var retainedDragLabel by remember { mutableStateOf<String?>(null) }
    val displayedProgress = remember { Animatable(0f) }
    var hasSyncedDisplayedProgress by remember { mutableStateOf(false) }

    // Position, not state. The accent means "confirmed / applied / active" and nowhere else, so a
    // scrollbar is set in the neutral text ramp: text/3 for the thumb. It has to be readable as a
    // position, never loud enough to compete with the artwork. B29-fix1 F6: the thumb alone. There
    // used to be a hairline track above and below it with a gap around the thumb, which read as a
    // second, dim scrollbar next to the bright one.
    val primaryColor = Dap.tertiaryText
    val expandedIndicatorWidth = (indicatorExpandedWidth + indicatorExpandedWidthBoost).coerceAtLeast(thickness)
    val indicatorRightCornerRadiusPx = with(LocalDensity.current) { indicatorRightCornerRadius.toPx() }

    val gestures = remember { ScrollbarGestures() }
    val isInteracting = isPressed || isDragging

    // B41-fix1 (B9): a thumb that would sit over the content when idle is there only while the list scrolls or is held, and fades out after a moment.
    val fadesWhenIdle = ScrollbarGutter.thumbCoversContent(contentEndMargin, endInset)
    val sourceScrolling = listState?.isScrollInProgress == true || gridState?.isScrollInProgress == true
    var recentlyActive by remember { mutableStateOf(true) }
    LaunchedEffect(isInteracting || sourceScrolling) {
        if (isInteracting || sourceScrolling) {
            recentlyActive = true
        } else {
            kotlinx.coroutines.delay(ScrollbarGutter.IDLE_FADE_DELAY_MS)
            recentlyActive = false
        }
    }
    val thumbAlphaState = animateFloatAsState(
        targetValue = if (!fadesWhenIdle || recentlyActive) 1f else 0f,
        animationSpec = tween(durationMillis = 250),
        label = "ThumbAlpha"
    )
    val thumbAlpha by thumbAlphaState

    val animatedWidth by animateDpAsState(
        targetValue = if (isInteracting) expandedIndicatorWidth else thickness,
        animationSpec = tween(durationMillis = 200),
        label = "WidthAnimation"
    )

    BoxWithConstraints(
        modifier = modifier
            .fillMaxHeight()
            .width(maxOf(ScrollbarGutter.TouchWidth, expandedIndicatorWidth + paddingEnd))
            .testTag(ScrollbarGutter.TOUCH_TAG)
            // On the outermost node of the bar: a shared input shares the hit with the list only from there (one nested inside is not shared).
            .sharedPointerInput {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    gestures.gesture?.let { with(it) { run(down) } }
                }
            }
    ) {
        val density = LocalDensity.current
        val constraintsMaxWidth = maxWidth
        val constraintsMaxHeight = maxHeight
        val coarseJumpThresholdPx = with(density) { 16.dp.toPx() }
        val smoothJumpMinDistancePx = with(density) { 10.dp.toPx() }

        val canScrollForward by remember { derivedStateOf { listState?.canScrollForward ?: gridState?.canScrollForward ?: false } }
        val canScrollBackward by remember { derivedStateOf { listState?.canScrollBackward ?: gridState?.canScrollBackward ?: false } }
        
        if (!canScrollForward && !canScrollBackward) {
            SideEffect { gestures.gesture = null }
            return@BoxWithConstraints
        }

        fun getScrollStats(): ScrollMetrics {
            val totalItemsCount: Int
            val currentScrollPx: Float
            val totalScrollableContentPx: Float
            val approximateMaxScrollIndex: Int

            if (listState != null) {
                val layoutInfo = listState.layoutInfo
                val visibleItems = layoutInfo.visibleItemsInfo
                totalItemsCount = layoutInfo.totalItemsCount

                if (visibleItems.isEmpty()) {
                    return ScrollMetrics(
                        progress = 0f,
                        totalItemsCount = totalItemsCount,
                        maxScrollIndex = 1,
                        scrollableHeight = 1f
                    )
                }

                observeListLayoutMetrics(layoutInfo, listMetricsTracker)

                val viewportHeightPx =
                    (layoutInfo.viewportEndOffset - layoutInfo.viewportStartOffset).toFloat()
                        .coerceAtLeast(1f)
                val itemStridePx = listMetricsTracker.representativeStridePx(
                    fallbackStridePx = estimateListFallbackStridePx(
                        visibleItems = visibleItems,
                        spacingPx = layoutInfo.mainAxisItemSpacing
                    )
                )
                val representativeItemSizePx = listMetricsTracker.representativeItemSizePx(
                    fallbackItemSizePx = medianOrNull(visibleItems.map { it.size.toFloat() }) ?: 1f
                )
                val estimatedVisibleItems = (viewportHeightPx / itemStridePx).coerceAtLeast(1f)
                val lastItemIndex = (totalItemsCount - 1).coerceAtLeast(0)

                currentScrollPx = (
                    listMetricsTracker.distanceBeforeIndex(
                        index = listState.firstVisibleItemIndex,
                        representativeStridePx = itemStridePx
                    ) + listState.firstVisibleItemScrollOffset
                    ).coerceAtLeast(0f)
                totalScrollableContentPx = (
                    layoutInfo.beforeContentPadding +
                        layoutInfo.afterContentPadding
                    ).toFloat()
                    .plus(
                        listMetricsTracker.distanceBeforeIndex(
                            index = lastItemIndex,
                            representativeStridePx = itemStridePx
                        ) + listMetricsTracker.itemSizePx(
                            index = lastItemIndex,
                            representativeItemSizePx = representativeItemSizePx
                        ) - viewportHeightPx
                    )
                    .coerceAtLeast(1f)
                approximateMaxScrollIndex =
                    (totalItemsCount - estimatedVisibleItems).toInt().coerceAtLeast(1)
            } else if (gridState != null) {
                val layoutInfo = gridState.layoutInfo
                totalItemsCount = layoutInfo.totalItemsCount

                val visibleLines = observeGridLayoutMetrics(layoutInfo, gridMetricsTracker)
                val viewportHeightPx =
                    (layoutInfo.viewportEndOffset - layoutInfo.viewportStartOffset).toFloat()
                        .coerceAtLeast(1f)
                val itemsPerRow = layoutInfo.maxSpan.coerceAtLeast(1)
                val totalRows = ((totalItemsCount + itemsPerRow - 1) / itemsPerRow).coerceAtLeast(1)
                val rowStridePx = gridMetricsTracker.representativeStridePx(
                    fallbackStridePx = estimateGridFallbackStridePx(
                        visibleLines = visibleLines,
                        spacingPx = layoutInfo.mainAxisItemSpacing
                    )
                )
                val representativeRowSizePx = gridMetricsTracker.representativeItemSizePx(
                    fallbackItemSizePx = medianOrNull(visibleLines.map { it.sizePx.toFloat() }) ?: 1f
                )
                val estimatedVisibleRows = (viewportHeightPx / rowStridePx).coerceAtLeast(1f)
                val currentRow = visibleLines.firstOrNull()?.index ?: 0
                val lastRowIndex = (totalRows - 1).coerceAtLeast(0)

                currentScrollPx = (
                    gridMetricsTracker.distanceBeforeIndex(
                        index = currentRow,
                        representativeStridePx = rowStridePx
                    ) + gridState.firstVisibleItemScrollOffset
                    ).coerceAtLeast(0f)
                totalScrollableContentPx = (
                    layoutInfo.beforeContentPadding +
                        layoutInfo.afterContentPadding
                    ).toFloat()
                    .plus(
                        gridMetricsTracker.distanceBeforeIndex(
                            index = lastRowIndex,
                            representativeStridePx = rowStridePx
                        ) + gridMetricsTracker.itemSizePx(
                            index = lastRowIndex,
                            representativeItemSizePx = representativeRowSizePx
                        ) - viewportHeightPx
                    )
                    .coerceAtLeast(1f)
                approximateMaxScrollIndex =
                    (((totalRows - estimatedVisibleRows).toInt().coerceAtLeast(1)) * itemsPerRow)
                        .coerceAtMost((totalItemsCount - 1).coerceAtLeast(1))
            } else {
                return ScrollMetrics(
                    progress = 0f,
                    totalItemsCount = 0,
                    maxScrollIndex = 1,
                    scrollableHeight = 1f
                )
            }

            if (totalItemsCount == 0) {
                return ScrollMetrics(
                    progress = 0f,
                    totalItemsCount = 0,
                    maxScrollIndex = 1,
                    scrollableHeight = 1f
                )
            }

            val forward = listState?.canScrollForward ?: gridState?.canScrollForward ?: false
            val backward = listState?.canScrollBackward ?: gridState?.canScrollBackward ?: false

            val boundedScrollPx = currentScrollPx.coerceIn(0f, totalScrollableContentPx)
            val realProgress = if (!forward && totalItemsCount > 0) {
                1f
            } else if (!backward) {
                0f
            } else {
                (boundedScrollPx / totalScrollableContentPx).coerceIn(0f, 0.999f)
            }

            val availableHeight = with(density) { constraintsMaxHeight.toPx() }
            val handleHeightPx = with(density) { minHeight.toPx() }
            val scrollableHeight = (availableHeight - handleHeightPx).coerceAtLeast(1f)

            return ScrollMetrics(
                progress = realProgress,
                totalItemsCount = totalItemsCount,
                maxScrollIndex = approximateMaxScrollIndex,
                scrollableHeight = scrollableHeight
            )
        }

        fun updateProgressFromTouch(touchY: Float, grabOffset: Float) {
            val stats = getScrollStats()
            val scrollableHeight = stats.scrollableHeight

            val targetHandleTop = touchY - grabOffset
            val newProgress = (targetHandleTop / scrollableHeight).coerceIn(0f, 1f)

            dragProgress = newProgress
            pendingScrollIndex = resolveDragTargetIndex(
                progress = newProgress,
                maxScrollIndex = stats.maxScrollIndex,
                totalItemsCount = stats.totalItemsCount
            )
        }

        LaunchedEffect(Unit) {
            snapshotFlow { pendingScrollIndex }
                .distinctUntilChanged()
                .collectLatest { index ->
                    if (index >= 0) {
                        listState?.scrollToItem(index)
                        gridState?.scrollToItem(index)
                    }
                }
        }

        LaunchedEffect(listState, gridState, constraintsMaxHeight, minHeight, isDragging) {
            if (isDragging) return@LaunchedEffect

            snapshotFlow { getScrollStats() }
                .distinctUntilChanged()
                .collectLatest { stats ->
                    val targetProgress = stats.progress
                    if (!hasSyncedDisplayedProgress) {
                        displayedProgress.snapTo(targetProgress)
                        hasSyncedDisplayedProgress = true
                    } else {
                        val sourceIsScrolling =
                            listState?.isScrollInProgress == true ||
                                gridState?.isScrollInProgress == true
                        val handleDeltaPx =
                            abs(targetProgress - displayedProgress.value) * stats.scrollableHeight
                        val estimatedStepPx =
                            stats.scrollableHeight / stats.maxScrollIndex.coerceAtLeast(1).toFloat()
                        val shouldSmoothJump =
                            !sourceIsScrolling &&
                                estimatedStepPx >= coarseJumpThresholdPx &&
                                handleDeltaPx >= smoothJumpMinDistancePx

                        if (shouldSmoothJump) {
                            displayedProgress.animateTo(
                                targetValue = targetProgress,
                                animationSpec = tween(
                                    durationMillis = 70,
                                    easing = FastOutSlowInEasing
                                )
                            )
                        } else {
                            displayedProgress.snapTo(targetProgress)
                        }
                    }
                }
        }

        LaunchedEffect(isDragging, dragProgress) {
            if (isDragging && dragProgress >= 0f) {
                displayedProgress.snapTo(dragProgress)
                hasSyncedDisplayedProgress = true
            }
        }

        val dragLabelTargetIndex = when {
            pendingScrollIndex >= 0 -> pendingScrollIndex
            listState != null -> listState.firstVisibleItemIndex
            gridState != null -> gridState.firstVisibleItemIndex
            else -> -1
        }
        val activeDragLabel =
            if (isDragging && dragLabelProvider != null && dragLabelTargetIndex >= 0) {
                dragLabelProvider(dragLabelTargetIndex)
            } else {
                null
            }
        val showDragLabel = isDragging && !activeDragLabel.isNullOrBlank()

        LaunchedEffect(activeDragLabel) {
            if (!activeDragLabel.isNullOrBlank()) {
                retainedDragLabel = activeDragLabel
            }
        }

        val dragLabelAlpha by animateFloatAsState(
            targetValue = if (showDragLabel) 1f else 0f,
            animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
            label = "DragLabelAlpha"
        )
        val dragLabelScale by animateFloatAsState(
            targetValue = if (showDragLabel) 1f else 0.82f,
            animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
            label = "DragLabelScale"
        )
        val dragLabelSlide by animateDpAsState(
            // B57.5 3: the bubble rises into place (it used to slide in from the side)
            targetValue = if (showDragLabel) 0.dp else 8.dp,
            animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
            label = "DragLabelSlide"
        )

        val indicatorPath = remember { Path() }

        // One gesture for the whole 48 dp target. A press is the bar's only where it grabs something: anywhere along the thin strip at the
        // end edge (the track: jump there, or take the thumb), or on the thumb (a little above and below it) while it can be seen. Any other
        // press is not looked at again: nothing is consumed, so a row's trailing control gets its tap and a list gets the scroll that starts
        // near the edge, as if the bar were not there. It runs from the outer box's input (see [ScrollbarGestures]), which is where sharing the hit
        // with the list under the bar works.
        SideEffect {
            gestures.gesture = object : ScrollbarGesture {
                override suspend fun AwaitPointerEventScope.run(down: PointerInputChange) {
                    val stats = getScrollStats()
                    val scrollableHeight = stats.scrollableHeight
                    val handleHeightPx = minHeight.toPx()
                    val visualProgress = displayedProgress.value
                    val handleY = visualProgress * scrollableHeight
                    val inStrip = down.position.x >= size.width - ScrollbarGutter.JumpStripWidth.toPx()
                    val slackPx = ScrollbarGutter.GrabSlack.toPx()
                    val onHandle = down.position.y >= handleY - slackPx && down.position.y <= handleY + handleHeightPx + slackPx
                    val visible = thumbAlpha > 0.3f
                    if (!inStrip && !(onHandle && visible)) return

                    isPressed = true
                    try {
                        // Read in the Initial pass, which the bar (it is above the list in the hit path) gets before the list does: the moves of
                        // a drag it has taken are consumed there, so the list under it, which gives up a drag whose changes are consumed, never scrolls.
                        var grabOffset = 0f
                        var started = false
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val change = event.changes.fastFirstOrNull { it.id == down.id } ?: return
                            if (!change.pressed) return
                            if (!started) {
                                if ((change.position - down.position).getDistance() < viewConfiguration.touchSlop) continue
                                started = true
                                isDragging = true
                                if (down.position.y >= handleY && down.position.y <= handleY + handleHeightPx) {
                                    grabOffset = down.position.y - handleY
                                    dragProgress = visualProgress
                                    pendingScrollIndex =
                                        listState?.firstVisibleItemIndex
                                            ?: gridState?.firstVisibleItemIndex
                                            ?: 0
                                } else {
                                    grabOffset = handleHeightPx / 2f
                                    updateProgressFromTouch(down.position.y, grabOffset)
                                }
                            }
                            change.consume()
                            updateProgressFromTouch(change.position.y, grabOffset)
                        }
                    } finally {
                        isPressed = false
                        isDragging = false
                        dragProgress = -1f
                        pendingScrollIndex = -1
                    }
                }
            }
        }

        Box(
            modifier = Modifier.fillMaxSize()
        ) {
            val rightAnchorX = with(density) { (constraintsMaxWidth - paddingEnd).toPx() }

            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = thumbAlphaState.value }
            ) {
                val stats = getScrollStats()
                val scrollableHeight = stats.scrollableHeight

                val visualProgress = displayedProgress.value
                val displayProgress = if (isDragging && dragProgress >= 0f) dragProgress else visualProgress
                val handleY = displayProgress * scrollableHeight
                val handleHeightPx = minHeight.toPx()

                val indicatorWidthPx = animatedWidth.toPx()
                val indicatorLeftCornerRadius = indicatorWidthPx / 2f
                val maxAllowedRightCornerRadius = minOf(indicatorWidthPx / 2f, handleHeightPx / 2f)
                val resolvedRightCornerRadius = indicatorRightCornerRadiusPx
                    .coerceIn(0f, maxAllowedRightCornerRadius)

                val currentIndicatorX = rightAnchorX - indicatorWidthPx

                indicatorPath.reset()
                indicatorPath.addRoundRect(
                    RoundRect(
                        rect = Rect(
                            offset = Offset(currentIndicatorX, handleY),
                            size = Size(indicatorWidthPx, handleHeightPx)
                        ),
                        topLeft = CornerRadius(indicatorLeftCornerRadius, indicatorLeftCornerRadius),
                        topRight = CornerRadius(resolvedRightCornerRadius, resolvedRightCornerRadius),
                        bottomRight = CornerRadius(resolvedRightCornerRadius, resolvedRightCornerRadius),
                        bottomLeft = CornerRadius(indicatorLeftCornerRadius, indicatorLeftCornerRadius)
                    )
                )
                drawPath(
                    path = indicatorPath,
                    color = primaryColor
                )
            }
            
            // The control signals that it is held by widening from a hairline to a slightly
            // heavier bar. There is no glyph inside it: the DAP icon set has no "unfold" mark, and
            // a Material glyph here would be the only Material asset left in the control.

            val displayedDragLabel = activeDragLabel ?: retainedDragLabel
            if (dragLabelAlpha > 0f && !displayedDragLabel.isNullOrBlank()) {
                // B57.5 3: a big bubble above the finger (see [ScrollBubble]). Drawn by the one bar every list shares, so every list that passes a provider has it. It is a plain box with a
                // background: nothing in it takes a touch (the bar's own input is the only one on this node, and it is not changed).
                val accent = com.lostf1sh.pixelplayeross.ui.ds.LocalDapAccent.current
                Box(
                    modifier = Modifier
                        // B29-fix1 F5: the scrollbar's own box is 9 dp wide, and a child inherits its parent's maximum width, so a disc came out 9 dp wide, a capsule with no room for the letter.
                        // It is measured at its own size whatever the box allows and placed at explicit coordinates (it draws outside the box, to the left of the thumb); the box is told it
                        // takes no room.
                        .layout { measurable, _ ->
                            val side = dragLabelSize.roundToPx()
                            val placeable = measurable.measure(androidx.compose.ui.unit.Constraints.fixed(side, side))
                            layout(0, 0) {
                                val stats = getScrollStats()
                                val scrollableHeight = stats.scrollableHeight
                                val visualProgress = displayedProgress.value
                                val displayProgress = if (isDragging && dragProgress >= 0f) dragProgress else visualProgress
                                val handleY = displayProgress * scrollableHeight
                                val placement = ScrollBubble.place(
                                    barWidth = constraintsMaxWidth.toPx(),
                                    barHeight = constraintsMaxHeight.toPx(),
                                    thumbTop = handleY,
                                    thumbHeight = minHeight.toPx(),
                                    side = side.toFloat(),
                                    gap = dragLabelGap.toPx(),
                                    inset = ScrollBubble.EdgeInset.toPx(),
                                    slideTravel = ScrollBubble.SlideTravel.toPx(),
                                )
                                placeable.place(placement.x.toInt(), (placement.y + dragLabelSlide.toPx()).toInt())
                            }
                        }
                        .size(dragLabelSize)
                        .testTag(ScrollBubble.TAG)
                        .graphicsLayer {
                            alpha = dragLabelAlpha
                            scaleX = dragLabelScale
                            scaleY = dragLabelScale
                        }
                        .background(Dap.surfaceRaised, CircleShape),
                    contentAlignment = androidx.compose.ui.Alignment.Center
                ) {
                    Text(
                        text = displayedDragLabel,
                        style = ScrollBubble.textStyleFor(displayedDragLabel),
                        color = accent,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = DapSpacing.Sm)
                    )
                }
            }
        }
    }
}
