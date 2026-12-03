@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.lostf1sh.pixelplayeross.presentation.screens

import com.lostf1sh.pixelplayeross.data.stats.ListenSource
import com.lostf1sh.pixelplayeross.data.stats.ListenSourceKind
import com.lostf1sh.pixelplayeross.utils.currentLocale
import com.lostf1sh.pixelplayeross.presentation.components.player.TrackDetailsHost
import com.lostf1sh.pixelplayeross.presentation.navigation.navigateSafely
import com.lostf1sh.pixelplayeross.presentation.navigation.navigateSafelyReplacing

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import com.lostf1sh.pixelplayeross.ui.ds.LocalDapAccent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.animation.core.animate
import androidx.compose.runtime.mutableFloatStateOf
import com.lostf1sh.pixelplayeross.presentation.components.ArtworkViewer
import com.lostf1sh.pixelplayeross.presentation.components.DetailArtwork
import com.lostf1sh.pixelplayeross.presentation.components.AlbumHeaderScrollConnection
import com.lostf1sh.pixelplayeross.ui.animatedcover.AnimatedCoverHost
import com.lostf1sh.pixelplayeross.ui.animatedcover.rememberAnimatedCoverHost
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.lostf1sh.pixelplayeross.ui.theme.LocalPixelPlayerDarkTheme
import com.lostf1sh.pixelplayeross.ui.theme.PixelPlayerStatusBarStyle
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.media3.common.util.UnstableApi
import androidx.navigation.NavController
import coil.compose.AsyncImagePainter
import coil.size.Size
import com.lostf1sh.pixelplayeross.R
import com.lostf1sh.pixelplayeross.data.model.Album
import com.lostf1sh.pixelplayeross.presentation.components.ExpressiveScrollBar
import com.lostf1sh.pixelplayeross.presentation.components.ScrollbarGutter
import com.lostf1sh.pixelplayeross.presentation.components.subcomps.AlbumSongListStartPadding
import com.lostf1sh.pixelplayeross.presentation.components.MiniPlayerHeight
import com.lostf1sh.pixelplayeross.presentation.components.PlaylistBottomSheet
import com.lostf1sh.pixelplayeross.presentation.components.SmartImage
import com.lostf1sh.pixelplayeross.presentation.components.SongInfoBottomSheet
import com.lostf1sh.pixelplayeross.presentation.components.resolveNavBarOccupiedHeight
import com.lostf1sh.pixelplayeross.presentation.components.subcomps.EnhancedSongListItem
import com.lostf1sh.pixelplayeross.presentation.navigation.Screen
import com.lostf1sh.pixelplayeross.presentation.viewmodel.AlbumDetailViewModel
import com.lostf1sh.pixelplayeross.presentation.viewmodel.PlayerViewModel
import com.lostf1sh.pixelplayeross.presentation.viewmodel.PlaylistViewModel
import com.lostf1sh.pixelplayeross.utils.formatSongCountLabel
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import androidx.compose.ui.res.stringResource
import com.lostf1sh.pixelplayeross.ui.ds.Dap
import com.lostf1sh.pixelplayeross.ui.ds.DapCollectionActions
import com.lostf1sh.pixelplayeross.ui.ds.DapSpacing
import com.lostf1sh.pixelplayeross.ui.ds.DapTopBar
import com.lostf1sh.pixelplayeross.ui.ds.DapSecondaryButton
import com.lostf1sh.pixelplayeross.ui.ds.DapSectionHeader
import com.lostf1sh.pixelplayeross.ui.ds.DapSkeletonList
import java.util.Locale
import com.lostf1sh.pixelplayeross.ui.ds.DapType
import kotlinx.collections.immutable.persistentListOf
import com.lostf1sh.pixelplayeross.presentation.components.albumTitleLabel
import com.lostf1sh.pixelplayeross.presentation.components.albumArtistLabel
import com.lostf1sh.pixelplayeross.presentation.components.BackRowHeight
import com.lostf1sh.pixelplayeross.presentation.components.DapBackScaffold

private const val UseSharedCollapsibleTopBarProbe = true

@androidx.annotation.OptIn(UnstableApi::class)
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AlbumDetailScreen(
    albumId: String,
    navController: NavController,
    playerViewModel: PlayerViewModel,
    viewModel: AlbumDetailViewModel = hiltViewModel(),
    playlistViewModel: PlaylistViewModel = hiltViewModel(),
    infoActions: com.lostf1sh.pixelplayeross.presentation.viewmodel.MusicInfoActionsViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val about by viewModel.about.collectAsStateWithLifecycle()
    com.lostf1sh.pixelplayeross.presentation.components.MusicInfoPageFeedback(infoActions, viewModel::downloadedInfoChanged)
    var showOfflineDownloads by remember { mutableStateOf(false) }
    // B57 1.3: the whole-album editor, opened from the page menu. Everything it needs (its view model, the save progress) lives only while it is open.
    var showEditAlbum by remember { mutableStateOf(false) }
    if (showEditAlbum) com.lostf1sh.pixelplayeross.presentation.components.EditAlbumHost(
        songs = uiState.songs,
        playerViewModel = playerViewModel,
        onClose = { showEditAlbum = false },
    )
    val stablePlayerState by playerViewModel.stablePlayerState.collectAsStateWithLifecycle()
    val playbackStates = rememberLibraryPlaybackStates(playerViewModel)
    val isMiniPlayerVisible by remember {
        derivedStateOf { stablePlayerState.currentSong != null }
    }
    val favoriteIds by playerViewModel.favoriteSongIds.collectAsStateWithLifecycle()
    val navBarCompactMode by playerViewModel.navBarCompactMode.collectAsStateWithLifecycle()

    var showSongInfoBottomSheet by remember { mutableStateOf(false) }
    // Cleared whenever the action sheet closes, by keying on its visibility: every
    // dismissal path in this file sets that flag, so this cannot go stale.
    var showTrackDetails by remember(showSongInfoBottomSheet) { mutableStateOf(false) }
    val selectedSongForInfo by playerViewModel.selectedSongForInfo.collectAsStateWithLifecycle()
    val systemNavBarInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val bottomBarHeightDp = resolveNavBarOccupiedHeight(systemNavBarInset, navBarCompactMode)
    var showPlaylistBottomSheet by remember { mutableStateOf(false) }
    val isDarkTheme = LocalPixelPlayerDarkTheme.current
    val baseColorScheme = MaterialTheme.colorScheme
    val albumArtUri = uiState.album?.albumArtUriString?.takeIf { it.isNotBlank() }
    val albumColorSchemeFlow = remember(albumArtUri) {
        albumArtUri?.let { playerViewModel.themeStateHolder.getAlbumColorSchemeFlow(it, eager = false) }
    }
    val albumColorSchemePair = albumColorSchemeFlow?.collectAsStateWithLifecycle()?.value
    val albumColorScheme = remember(albumColorSchemePair, isDarkTheme, baseColorScheme) {
        albumColorSchemePair?.let { pair -> if (isDarkTheme) pair.dark else pair.light }
            ?: baseColorScheme
    }
    var headerArtworkLoaded by remember(albumArtUri) { mutableStateOf(albumArtUri == null) }
    var themeRequestIssued by remember(albumArtUri) { mutableStateOf(albumArtUri == null) }
    LaunchedEffect(albumArtUri, headerArtworkLoaded, themeRequestIssued) {
        if (!themeRequestIssued && headerArtworkLoaded && albumArtUri != null) {
            themeRequestIssued = true
            playerViewModel.themeStateHolder.ensureAlbumColorScheme(albumArtUri)
        }
    }
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    val coroutineScope = rememberCoroutineScope()

    MaterialTheme(
        colorScheme = albumColorScheme,
        typography = MaterialTheme.typography,
        shapes = MaterialTheme.shapes
    ) {
    DapBackScaffold(onBack = { navController.popBackStack() }, overHeaderArt = true) {

        val fabBottomPadding by animateDpAsState(
            targetValue = if (isMiniPlayerVisible) MiniPlayerHeight + 16.dp else 16.dp,
            label = "fabPadding"
        )

        when {
            uiState.isLoading && uiState.album == null -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .padding(top = BackRowHeight)
                        .padding(horizontal = DapSpacing.Gutter)
                ) {
                    // Static skeletons while the album resolves. Nothing spins.
                    DapSkeletonList(count = 5, showArt = true)
                }
            }

            uiState.error != null && uiState.album == null -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = uiState.error!!,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyLarge
                        )
                        DapSecondaryButton(
                            label = stringResource(R.string.library_retry),
                            onClick = { viewModel.retry() }
                        )
                    }
                }
            }

            uiState.album != null -> {
                val album = uiState.album!!
                val songs = uiState.songs
                // B59 4 (#82): the album has a cover of its own for a disc (the last sync recorded one): the "Disc N" headers show each disc's cover
                val appContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
                val albumHasDiscCovers = remember(songs) { songs.any { com.lostf1sh.pixelplayeross.utils.AlbumArtUtils.hasDiscCover(appContext, it.id.toLongOrNull() ?: 0L) } }
                val songsByDisc = remember(songs) {
                    songs.groupBy { it.discNumber ?: 1 }
                }
                val lazyListState = rememberLazyListState()
                // B57 2.4: a title tap in the player lands here with the song to show: scrolled into view and highlighted for a few seconds. The request is taken once, by token.
                val locateRequest by com.lostf1sh.pixelplayeross.presentation.viewmodel.AlbumLocateRequests.request.collectAsStateWithLifecycle()
                var highlightedSongId by remember { mutableStateOf<String?>(null) }
                LaunchedEffect(locateRequest?.token, songs.size, about.isEmpty) {
                    highlightedSongId = null
                    val request = locateRequest ?: return@LaunchedEffect
                    if (request.albumId.toString() != albumId || songs.isEmpty()) return@LaunchedEffect
                    if (!com.lostf1sh.pixelplayeross.presentation.viewmodel.AlbumLocateRequests.isFresh(request)) {
                        com.lostf1sh.pixelplayeross.presentation.viewmodel.AlbumLocateRequests.consume(request.token)
                        return@LaunchedEffect
                    }
                    val index = com.lostf1sh.pixelplayeross.presentation.viewmodel.AlbumLocateRequests.listIndexOf(
                        request.songId, songsByDisc.map { (_, discSongs) -> discSongs.map { it.id } }, hasAbout = !about.isEmpty
                    )
                    if (index >= 0) {
                        highlightedSongId = request.songId
                        lazyListState.scrollToItem(index)
                        kotlinx.coroutines.delay(com.lostf1sh.pixelplayeross.presentation.viewmodel.LibraryLocator.DEFAULT_MARK_MS)
                        if (highlightedSongId == request.songId) highlightedSongId = null
                    } else lazyListState.scrollToItem(0)
                    com.lostf1sh.pixelplayeross.presentation.viewmodel.AlbumLocateRequests.consume(request.token)
                }

                val statusBarHeight = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
                val minTopBarHeight = 64.dp + statusBarHeight
                val maxTopBarHeight = 300.dp

                val minTopBarHeightPx = with(density) { minTopBarHeight.toPx() }
                val maxTopBarHeightPx = with(density) { maxTopBarHeight.toPx() }
                val headerImageRequestSize = remember(
                    configuration.screenWidthDp,
                    density.density,
                    maxTopBarHeightPx
                ) {
                    Size(
                        width = with(density) { configuration.screenWidthDp.dp.roundToPx() },
                        height = maxTopBarHeightPx.roundToInt()
                    )
                }

                var topBarHeight by remember { mutableFloatStateOf(maxTopBarHeightPx) }
                val collapseFraction by remember(minTopBarHeightPx, maxTopBarHeightPx) {
                    derivedStateOf {
                        1f - ((topBarHeight - minTopBarHeightPx) / (maxTopBarHeightPx - minTopBarHeightPx)).coerceIn(
                            0f,
                            1f
                        )
                    }
                }

                val pageWidthPx = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.width.toFloat()
                val nestedScrollConnection = remember(lazyListState, minTopBarHeightPx, maxTopBarHeightPx, pageWidthPx) {
                    AlbumHeaderScrollConnection(
                        height = { topBarHeight }, setHeight = { topBarHeight = it },
                        atTop = { lazyListState.firstVisibleItemIndex == 0 && lazyListState.firstVisibleItemScrollOffset == 0 },
                        min = minTopBarHeightPx, rest = maxTopBarHeightPx, pageWidth = pageWidthPx,
                    )
                }
                val playerSheetState by playerViewModel.sheetState.collectAsStateWithLifecycle()
                var showArtworkViewer by remember(albumId) { mutableStateOf(false) }
                val headerVisible by remember { derivedStateOf { collapseFraction < 0.49f } }
                val animatedCover = rememberAnimatedCoverHost(
                    songPath = songs.firstOrNull()?.path.orEmpty(), isPlaying = { true },
                    playerExpanded = playerSheetState == com.lostf1sh.pixelplayeross.presentation.viewmodel.PlayerSheetState.COLLAPSED, coverPageShowing = headerVisible || showArtworkViewer,
                    albumId = album.id, discNumber = songs.firstOrNull()?.discNumber ?: 0, albumSurface = true,
                )
                if (showArtworkViewer) ArtworkViewer(
                    album.albumArtUriString, stringResource(R.string.album_cover_for, album.title),
                    onDismiss = { showArtworkViewer = false }, animated = animatedCover,
                )

                LaunchedEffect(lazyListState.isScrollInProgress) {
                    if (!lazyListState.isScrollInProgress) {
                        val shouldExpand =
                            topBarHeight > (minTopBarHeightPx + maxTopBarHeightPx) / 2
                        val canExpand =
                            lazyListState.firstVisibleItemIndex == 0 && lazyListState.firstVisibleItemScrollOffset == 0

                        val targetValue = if (shouldExpand && canExpand) {
                            maxTopBarHeightPx
                        } else {
                            minTopBarHeightPx
                        }

                        if (topBarHeight != targetValue) {
                            animate(topBarHeight, targetValue, animationSpec = spring(stiffness = Spring.StiffnessMedium)) { value, _ -> topBarHeight = value }
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Dap.page)
                        .nestedScroll(nestedScrollConnection)
                ) {
                    val currentTopBarHeightDp = with(density) { topBarHeight.toDp() }
                    val showScrollBar =
                        collapseFraction > 0.95f &&
                            (lazyListState.canScrollForward || lazyListState.canScrollBackward)

                    LazyColumn(
                        state = lazyListState,
                        modifier = Modifier
                            .fillMaxSize()
                            .offset {
                                val extraHeight =
                                    (topBarHeight - minTopBarHeightPx).roundToInt()
                                IntOffset(0, extraHeight)
                            },
                        contentPadding = PaddingValues(
                            top = minTopBarHeight + 8.dp,
                            start = AlbumSongListStartPadding,
                            end = ScrollbarGutter.endMargin(16.dp),
                            bottom = fabBottomPadding + 80.dp
                        ),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        // B40-F4: the album's description; nothing when there is none
                        if (!about.isEmpty) {
                            item(key = "album_about") {
                                com.lostf1sh.pixelplayeross.presentation.components.MusicInfoAbout(about)
                            }
                        }
                        songsByDisc.forEach { (discNumber, discSongs) ->
                            if (songsByDisc.size > 1) {
                                item(key = "disc_header_$discNumber") {
                                    // B59 4 (#82): when the album has a cover of its own per disc (`disc1.jpg`, `disc2.jpg`), each "Disc N" header shows that disc's cover small beside it
                                    val discCover = if (albumHasDiscCovers) discSongs.firstOrNull()?.albumArtUriString else null
                                    DiscHeader(
                                        text = stringResource(R.string.disc_number_header, discNumber).uppercase(currentLocale()),
                                        cover = discCover?.let { art ->
                                            {
                                                SmartImage(
                                                    model = art,
                                                    contentDescription = null,
                                                    contentScale = ContentScale.Crop,
                                                    targetSize = com.lostf1sh.pixelplayeross.utils.ArtworkRequestSize.forCell(com.lostf1sh.pixelplayeross.ui.ds.DapSizes.ThumbRow),
                                                    modifier = Modifier.fillMaxSize(),
                                                )
                                            }
                                        },
                                        coverTag = "disc_cover_$discNumber",
                                    )
                                }
                            }
                            items(
                                items = discSongs,
                                key = { song -> "album_song_${song.id}" },
                                contentType = { "album_song" }
                            ) { song ->
                                Box(
                                    Modifier
                                        .fillMaxWidth()
                                        .then(
                                            if (song.id == highlightedSongId) Modifier.background(LocalDapAccent.current.copy(alpha = 0.18f), RoundedCornerShape(12.dp)) else Modifier
                                        )
                                ) {
                                LibraryPlaybackAwareSongItem(
                                    song = song,
                                    playback = playbackStates,
                                    showAlbumArt = false,
                                    showTrackNumber = true,
                                    onMoreOptionsClick = {
                                        playerViewModel.selectSongForInfo(song)
                                        showSongInfoBottomSheet = true
                                    },
                                    onClick = { playerViewModel.showAndPlaySong(song, songs, source = ListenSource(ListenSourceKind.ALBUM, album.id.toString())) }
                                )
                                }
                            }
                        }
                    }

                    if (showScrollBar) {
                        ExpressiveScrollBar(
                            contentEndMargin = 16.dp,
                            endInset = 0.dp,
                            listState = lazyListState,
                            modifier = Modifier
                                .align(Alignment.CenterEnd)
                                .padding(
                                    top = minTopBarHeight + 12.dp,
                                    bottom = fabBottomPadding + 80.dp
                                )
                        )
                    }

                    if (UseSharedCollapsibleTopBarProbe) {
                        SharedAlbumTopBarProbe(
                            album = album,
                            songsCount = songs.size,
                            durationMs = songs.sumOf { it.duration },
                            collapseFraction = collapseFraction,
                            headerHeight = currentTopBarHeightDp,
                            headerImageRequestSize = headerImageRequestSize,
                            animatedCover = if (showArtworkViewer) null else animatedCover,
                            onArtworkClick = { showArtworkViewer = true },
                            onHeaderArtworkState = { state ->
                                if (state is AsyncImagePainter.State.Success) {
                                    headerArtworkLoaded = true
                                }
                            },
                            onBackPressed = { navController.popBackStack() },
                            onPlayClick = {
                                if (songs.isNotEmpty()) {
                                    // In order, from the top. This used to pick a random track and
                                    // call it "shuffle"; the shuffle control beside it now does the
                                    // real thing, so play has to mean play.
                                    playerViewModel.showAndPlaySong(
                                        songs.first(),
                                        songs,
                                        queueName = album.title,
                                        source = ListenSource(ListenSourceKind.ALBUM, album.id.toString())
                                    )
                                }
                            },
                            onShuffleClick = {
                                if (songs.isNotEmpty()) {
                                    playerViewModel.playSongsShuffled(
                                        songsToPlay = songs,
                                        queueName = album.title,
                                        startAtZero = true,
                                        source = ListenSource(ListenSourceKind.ALBUM, album.id.toString()),
                                    )
                                }
                            }
                        )
                    } else {
                        CollapsingAlbumTopBar(
                            album = album,
                            songsCount = songs.size,
                            durationMs = songs.sumOf { it.duration },
                            collapseFraction = collapseFraction,
                            headerHeight = currentTopBarHeightDp,
                            headerImageRequestSize = headerImageRequestSize,
                            animatedCover = if (showArtworkViewer) null else animatedCover,
                            onArtworkClick = { showArtworkViewer = true },
                            onHeaderArtworkState = { state ->
                                if (state is AsyncImagePainter.State.Success) {
                                    headerArtworkLoaded = true
                                }
                            },
                            onBackPressed = { navController.popBackStack() },
                            onPlayClick = {
                                if (songs.isNotEmpty()) {
                                    // In order, from the top. This used to pick a random track and
                                    // call it "shuffle"; the shuffle control beside it now does the
                                    // real thing, so play has to mean play.
                                    playerViewModel.showAndPlaySong(
                                        songs.first(),
                                        songs,
                                        queueName = album.title,
                                        source = ListenSource(ListenSourceKind.ALBUM, album.id.toString())
                                    )
                                }
                            },
                            onShuffleClick = {
                                if (songs.isNotEmpty()) {
                                    playerViewModel.playSongsShuffled(
                                        songsToPlay = songs,
                                        queueName = album.title,
                                        startAtZero = true,
                                        source = ListenSource(ListenSourceKind.ALBUM, album.id.toString()),
                                    )
                                }
                            }
                        )
                    }
                    Box(Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(end = 8.dp)) {
                        val infoArtist = album.albumArtist?.takeIf { it.isNotBlank() }
                            ?: com.lostf1sh.pixelplayeross.data.musicinfo.MusicBrainzClient.firstCreditedArtist(album.artist)
                        com.lostf1sh.pixelplayeross.presentation.components.MusicInfoPageMenu(
                            onPrepare = { showOfflineDownloads = true },
                            onRefresh = { infoActions.refreshAlbum(album.title, infoArtist, songs, viewModel::downloadedInfoChanged) },
                            onDelete = { infoActions.deleteAlbum(album.title, infoArtist, songs, viewModel::downloadedInfoChanged) },
                            onEditInfo = { showEditAlbum = true },
                        )
                    }

                }
            }
        }
        if (showSongInfoBottomSheet && selectedSongForInfo != null) {
            val currentSong = selectedSongForInfo
            val isFavorite = remember(currentSong?.id, favoriteIds) {
                derivedStateOf { currentSong?.let { favoriteIds.contains(it.id) } }
            }.value ?: false

            if (currentSong != null) {
                val removeFromListTrigger = remember(uiState.songs) {
                    {
                        viewModel.update(uiState.songs.filterNot { it.id == currentSong.id })
                    }
                }
                SongInfoBottomSheet(
                    song = currentSong,
                    isFavorite = isFavorite,
                    onToggleFavorite = {
                        playerViewModel.toggleFavoriteSpecificSong(currentSong)
                    },
                    onDismiss = { showSongInfoBottomSheet = false },
                    onPlaySong = {
                        playerViewModel.showAndPlaySong(currentSong)
                        showSongInfoBottomSheet = false
                    },
                    onAddToQueue = {
                        playerViewModel.addSongToQueue(currentSong)
                        showSongInfoBottomSheet = false
                    },
                    onAddNextToQueue = {
                        playerViewModel.addSongNextToQueue(currentSong)
                        showSongInfoBottomSheet = false
                    },
                    onAddToPlayList = {
                        showPlaylistBottomSheet = true;
                    },
                    onDeleteFromDevice = playerViewModel::deleteFromDevice,
                    onNavigateToAlbum = {
                        navController.navigateSafelyReplacing(
                            route = Screen.AlbumDetail.createRoute(currentSong.albumId),
                            patternToPop = Screen.AlbumDetail.route
                        )
                        showSongInfoBottomSheet = false
                    },
                    onNavigateToArtist = {
                        navController.navigateSafelyReplacing(
                            route = Screen.ArtistDetail.createRoute(currentSong.artistId),
                            patternToPop = Screen.ArtistDetail.route
                        )
                        showSongInfoBottomSheet = false
                    },
                    onNavigateToArtistById = { artistId ->
                        navController.navigateSafelyReplacing(
                            route = Screen.ArtistDetail.createRoute(artistId),
                            patternToPop = Screen.ArtistDetail.route
                        )
                        showSongInfoBottomSheet = false
                    },
                    onViewTrackDetails = { showTrackDetails = true },
                    onNavigateToGenre = {
                        currentSong.genre?.let {
                            navController.navigateSafelyReplacing(
                                route = Screen.GenreDetail.createRoute(java.net.URLEncoder.encode(it, "UTF-8")),
                                patternToPop = Screen.GenreDetail.route
                            )
                        }
                        showSongInfoBottomSheet = false
                    },
                    onEditSong = { newTitle, newArtist, newAlbum, newAlbumArtist, newComposer, newGenre, newLyrics, newTrackNumber, newDiscNumber, replayGainTrackGainDb, replayGainAlbumGainDb, newDate, coverArtUpdate ->
                        playerViewModel.editSongMetadata(
                            currentSong,
                            newTitle,
                            newArtist,
                            newAlbum,
                            newAlbumArtist,
                            newComposer,
                            newGenre,
                            newLyrics,
                            newTrackNumber,
                            newDiscNumber,
                            replayGainTrackGainDb,
                            replayGainAlbumGainDb,
                            coverArtUpdate,
                            newDate = newDate
                        )
                    },
                    removeFromListTrigger = removeFromListTrigger
                )

                // The canonical details surface, composed above this list's own action sheet.
                // Closing it returns here, to the sheet the user actually opened.
                if (showTrackDetails) {
                    TrackDetailsHost(
                        song = currentSong,
                        playerViewModel = playerViewModel,
                        onDismiss = { showTrackDetails = false },
                    )
                }
                if (showPlaylistBottomSheet) {
                    val playlistUiState by playlistViewModel.uiState.collectAsStateWithLifecycle()

                    PlaylistBottomSheet(
                        playlistUiState = playlistUiState,
                        songs = persistentListOf(currentSong),
                        onDismiss = { showPlaylistBottomSheet = false },
                        bottomBarHeight = bottomBarHeightDp,
                        playerViewModel = playerViewModel
                    )
                }
            }
        }

    }
}
}

@Composable
internal fun SharedAlbumTopBarProbe(
    album: Album,
    songsCount: Int,
    durationMs: Long = 0L,
    collapseFraction: Float,
    headerHeight: Dp,
    headerImageRequestSize: Size,
    onHeaderArtworkState: ((AsyncImagePainter.State) -> Unit)? = null,
    onBackPressed: () -> Unit,
    onPlayClick: () -> Unit,
    onShuffleClick: () -> Unit,
    animatedCover: AnimatedCoverHost? = null,
    onArtworkClick: () -> Unit = {},
) {
    // The page ground the artwork fades into; the scrim and the list below resolve to the same one.
    val backgroundColor = Dap.background
    val statusBarColor =
        if (LocalPixelPlayerDarkTheme.current) Color.Black.copy(alpha = 0.6f)
        else Color.White.copy(alpha = 0.4f)
    val solidAlpha = (collapseFraction * 2f).coerceIn(0f, 1f)
    val expandedContentAlpha = 1f - solidAlpha
    val showExpandedContent = expandedContentAlpha > 0.01f
    val fadeEdge = Dap.fadeEdge
    val headerOverlayBrush = remember(backgroundColor, fadeEdge, expandedContentAlpha) {
        Brush.verticalGradient(
            colors = listOf(
                Color.Transparent,
                backgroundColor.copy(alpha = 0.22f * expandedContentAlpha),
                backgroundColor.copy(alpha = 0.82f * expandedContentAlpha),
                fadeEdge
            )
        )
    }
    val statusBarBrush = remember(statusBarColor) {
        Brush.verticalGradient(colors = listOf(statusBarColor, Color.Transparent))
    }
    val expandedStatusBarFallback = remember(statusBarColor, backgroundColor) {
        statusBarColor.compositeOver(backgroundColor)
    }
    val fallbackStatusBarColor =
        remember(expandedStatusBarFallback, backgroundColor, solidAlpha) {
            lerpColor(expandedStatusBarFallback, backgroundColor, solidAlpha)
        }

    PixelPlayerStatusBarStyle(color = Dap.background)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(headerHeight)
            .clipToBounds()
    ) {
        if (showExpandedContent) {
            DetailArtwork(
                model = album.albumArtUriString, animated = animatedCover, onClick = onArtworkClick,
                description = stringResource(R.string.album_cover_for, album.title),
                targetSize = headerImageRequestSize,
                alpha = expandedContentAlpha,
                onState = onHeaderArtworkState,
                modifier = Modifier.fillMaxSize()
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(headerOverlayBrush)
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(80.dp)
                .background(statusBarBrush)
                .align(Alignment.TopCenter)
        )

        // The back affordance over the artwork: one floating glyph, no bar. This was already only a
        // back glyph with no container, so nothing is lost by dropping the bar that carried it —
        // and one thing is gained, because DapTopBar drew its chevron in every Back mode while the
        // overlay honours them.

        // The album's identity and its one action, anchored to the foot of the artwork and gone by
        // the time the header is half collapsed.
        if (showExpandedContent) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .padding(
                        start = DapSpacing.Gutter,
                        end = DapSpacing.Gutter,
                        bottom = DapSpacing.Lg
                    )
                    .graphicsLayer { alpha = expandedContentAlpha },
                verticalArrangement = Arrangement.spacedBy(DapSpacing.Lg)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(DapSpacing.Xs)) {
                    Text(
                        text = albumTitleLabel(album),
                        style = DapType.Title,
                        color = Dap.primaryText,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    // Artist and track count: an observed value, in mono.
                    //
                    // With no artist the line is the count alone, not a separator with nothing in
                    // front of it. The resource still formats the two-part case, so the separator
                    // stays the translator's to choose.
                    // B57 4.3: three lines, the album name big, the artist a little smaller, and the data (year · N songs · duration) the smallest and dimmest
                    Text(
                        text = albumArtistLabel(album).orEmpty(),
                        style = DapType.Row,
                        color = Dap.secondaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = com.lostf1sh.pixelplayeross.utils.albumInfoLine(album.year, songsCount, durationMs),
                        style = DapType.Caption,
                        color = Dap.tertiaryText.copy(alpha = 0.85f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                DapCollectionActions(
                    playLabel = stringResource(R.string.play_playback),
                    shuffleLabel = stringResource(R.string.shortcut_shuffle_short),
                    onPlay = onPlayClick,
                    onShuffle = onShuffleClick,
                )
            }
        }
    }
}

@Composable
private fun CollapsingAlbumTopBar(
    album: Album,
    songsCount: Int,
    durationMs: Long = 0L,
    collapseFraction: Float,
    headerHeight: Dp,
    headerImageRequestSize: Size,
    onHeaderArtworkState: ((AsyncImagePainter.State) -> Unit)? = null,
    onBackPressed: () -> Unit,
    onPlayClick: () -> Unit,
    onShuffleClick: () -> Unit,
    animatedCover: AnimatedCoverHost? = null,
    onArtworkClick: () -> Unit = {},
) {
    val backgroundColor = Dap.background
    val statusBarColor =
        if (LocalPixelPlayerDarkTheme.current) Color.Black.copy(alpha = 0.6f)
        else Color.White.copy(alpha = 0.4f)

    val backgroundAlpha = collapseFraction
    val headerContentAlpha = 1f - (collapseFraction * 2).coerceAtMost(1f)
    val showExpandedContent = headerContentAlpha > 0.01f
    val fadeEdge = Dap.fadeEdge
    val headerOverlayBrush = remember(backgroundColor, fadeEdge, headerContentAlpha) {
        Brush.verticalGradient(
            colors = listOf(
                Color.Transparent,
                backgroundColor.copy(alpha = 0.30f * headerContentAlpha),
                backgroundColor.copy(alpha = 0.90f * headerContentAlpha),
                fadeEdge.copy(alpha = headerContentAlpha)
            )
        )
    }
    val statusBarBrush = remember(statusBarColor) {
        Brush.verticalGradient(colors = listOf(statusBarColor, Color.Transparent))
    }
    val solidAlpha = (collapseFraction * 2f).coerceIn(0f, 1f)
    val expandedStatusBarFallback = remember(statusBarColor, backgroundColor) {
        statusBarColor.compositeOver(backgroundColor)
    }
    val fallbackStatusBarColor =
        remember(expandedStatusBarFallback, backgroundColor, solidAlpha) {
            lerpColor(expandedStatusBarFallback, backgroundColor, solidAlpha)
        }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(headerHeight)
            .clipToBounds()
    ) {
        PixelPlayerStatusBarStyle(color = Dap.background)

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(headerHeight)
                // B42-fix3 (item 8): once collapsed the bar is frosted over the cover glass (`Dap.bar`), the theme's own ground otherwise
                .background(Dap.bar.let { it.copy(alpha = it.alpha * backgroundAlpha) })
        ) {
            if (showExpandedContent) {
                DetailArtwork(
                    model = album.albumArtUriString, animated = animatedCover, onClick = onArtworkClick,
                    description = stringResource(R.string.album_cover_for, album.title),
                    targetSize = headerImageRequestSize,
                    alpha = headerContentAlpha,
                    onState = onHeaderArtworkState,
                    modifier = Modifier.fillMaxSize()
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(headerOverlayBrush)
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(80.dp)
                    .background(statusBarBrush)
                    .align(Alignment.TopCenter)
            )

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
            ) {

                if (showExpandedContent) {
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .fillMaxWidth()
                            .padding(
                                start = DapSpacing.Gutter,
                                end = DapSpacing.Gutter,
                                bottom = DapSpacing.Lg
                            )
                            .graphicsLayer { alpha = headerContentAlpha },
                        verticalArrangement = Arrangement.spacedBy(DapSpacing.Lg)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(DapSpacing.Xs)) {
                            Text(
                                text = albumTitleLabel(album),
                                style = DapType.Title,
                                color = Dap.primaryText,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            // B57 4.3: three lines, the album name big, the artist a little smaller, and the data (year · N songs · duration) the smallest and dimmest
                            Text(
                                text = albumArtistLabel(album).orEmpty(),
                                style = DapType.Row,
                                color = Dap.secondaryText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = com.lostf1sh.pixelplayeross.utils.albumInfoLine(album.year, songsCount, durationMs),
                                style = DapType.Caption,
                                color = Dap.tertiaryText.copy(alpha = 0.85f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        DapCollectionActions(
                            playLabel = stringResource(R.string.play_playback),
                            shuffleLabel = stringResource(R.string.shortcut_shuffle_short),
                            onPlay = onPlayClick,
                            onShuffle = onShuffleClick,
                        )
                    }
                }
            }
        }
    }
}

/**
 * B59 4 (#82): the "Disc N" header of an album page, with that disc's cover small beside it when the album has a cover of its own per disc ([cover] is null otherwise: the header is
 * the text alone, as before). The cover is a `ui/ds` thumbnail ([com.lostf1sh.pixelplayeross.ui.ds.DapSizes.ThumbRow]) with the surface radius.
 */
@Composable
internal fun DiscHeader(text: String, cover: (@Composable () -> Unit)?, coverTag: String = "disc_cover") {
    androidx.compose.foundation.layout.Row(
        Modifier.padding(top = DapSpacing.Lg),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DapSpacing.Md),
    ) {
        if (cover != null) {
            Box(
                Modifier
                    .size(com.lostf1sh.pixelplayeross.ui.ds.DapSizes.ThumbRow)
                    .clip(RoundedCornerShape(com.lostf1sh.pixelplayeross.ui.ds.DapRadius.Surface))
                    .testTag(coverTag),
            ) { cover() }
        }
        DapSectionHeader(text = text, modifier = Modifier.weight(1f))
    }
}
