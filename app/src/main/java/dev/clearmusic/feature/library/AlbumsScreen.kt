package dev.clearmusic.feature.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CalendarToday
import androidx.compose.material.icons.rounded.FormatListNumbered
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.SortByAlpha
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.clearmusic.core.data.Album
import dev.clearmusic.core.data.AlbumArtLoader
import dev.clearmusic.core.data.AlbumSortOrder
import dev.clearmusic.core.data.SortDirection
import dev.clearmusic.core.data.Track
import dev.clearmusic.feature.common.AlbumArtImage
import dev.clearmusic.feature.common.BOTTOM_PILL_CLEARANCE
import dev.clearmusic.feature.common.ClearIcons
import dev.clearmusic.feature.common.ClearSortSheet
import dev.clearmusic.feature.common.FloatingGradientHeader
import dev.clearmusic.feature.common.SortOption
import dev.clearmusic.feature.common.StatusBarGradientScrim
import dev.clearmusic.feature.common.TrackRow
import dev.clearmusic.feature.common.gradientHeaderTopPadding
import dev.clearmusic.feature.common.topEdgeFade

private val ALBUM_SORT_OPTIONS = listOf(
    SortOption(AlbumSortOrder.NAME, "Name", Icons.Rounded.SortByAlpha, AlbumSortOrder.NAME.defaultDirection),
    SortOption(AlbumSortOrder.ARTIST, "Artist", Icons.Rounded.Person, AlbumSortOrder.ARTIST.defaultDirection),
    SortOption(AlbumSortOrder.YEAR, "Release year", Icons.Rounded.CalendarToday, AlbumSortOrder.YEAR.defaultDirection),
    SortOption(AlbumSortOrder.TRACK_COUNT, "Track count", Icons.Rounded.FormatListNumbered, AlbumSortOrder.TRACK_COUNT.defaultDirection),
    SortOption(AlbumSortOrder.DURATION, "Total duration", Icons.Rounded.Timer, AlbumSortOrder.DURATION.defaultDirection),
    SortOption(AlbumSortOrder.DATE_ADDED, "Date added", Icons.Rounded.Schedule, AlbumSortOrder.DATE_ADDED.defaultDirection),
)

@Composable
fun AlbumsScreen(
    albums: List<Album>,
    selectedAlbum: Album?,
    selectedAlbumTracks: List<Track>,
    currentTrackId: Long?,
    isPlaying: Boolean,
    sortOrder: AlbumSortOrder,
    sortDirection: SortDirection,
    albumArtLoader: AlbumArtLoader,
    onSortChange: (AlbumSortOrder, SortDirection) -> Unit,
    onSelectAlbum: (Album?) -> Unit,
    onPlayTracks: (List<Track>, Int, Boolean) -> Unit,
    onPlayNext: (Track) -> Unit,
    onAddToQueue: (Track) -> Unit,
) {
    if (selectedAlbum != null) {
        AlbumDetailScreen(
            album = selectedAlbum,
            tracks = selectedAlbumTracks,
            currentTrackId = currentTrackId,
            isPlaying = isPlaying,
            albumArtLoader = albumArtLoader,
            onBack = { onSelectAlbum(null) },
            onPlayTracks = onPlayTracks,
            onPlayNext = onPlayNext,
            onAddToQueue = onAddToQueue,
        )
        return
    }

    var sortSheetOpen by remember { mutableStateOf(false) }
    val gridState = rememberLazyGridState()
    val sortKey = sortOrder to sortDirection
    var prevSortKey by remember { mutableStateOf(sortKey) }
    var pendingScrollToTop by remember { mutableStateOf(false) }
    LaunchedEffect(sortKey) {
        if (sortKey != prevSortKey) {
            prevSortKey = sortKey
            if (albums.size > 1) pendingScrollToTop = true
        }
    }
    LaunchedEffect(pendingScrollToTop) {
        if (pendingScrollToTop) {
            kotlinx.coroutines.delay(500L)
            pendingScrollToTop = false
        }
    }
    LaunchedEffect(albums) {
        if (pendingScrollToTop) {
            pendingScrollToTop = false
            gridState.scrollToItem(0)
        }
    }

    if (sortSheetOpen) {
        ClearSortSheet(
            title = "Sort albums",
            options = ALBUM_SORT_OPTIONS,
            selected = sortOrder,
            direction = sortDirection,
            onDismiss = { sortSheetOpen = false },
            onSelect = onSortChange,
        )
    }

    val topPad = gradientHeaderTopPadding(extra = 96.dp)

    Box(modifier = Modifier.fillMaxSize()) {
        if (albums.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = topPad, bottom = BOTTOM_PILL_CLEARANCE),
                contentAlignment = Alignment.Center,
            ) {
                Text("No albums", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyVerticalGrid(
                state = gridState,
                columns = GridCells.Fixed(2),
                modifier = Modifier
                    .fillMaxSize()
                    .topEdgeFade(headerBottom = topPad)
                    .navigationBarsPadding(),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = topPad,
                    bottom = BOTTOM_PILL_CLEARANCE,
                ),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                items(items = albums, key = { it.id }) { album ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .clickable { onSelectAlbum(album) },
                    ) {
                        AlbumArtImage(
                            contentUri = album.representativeTrackUri,
                            albumArtUri = album.albumArtUri,
                            albumArtLoader = albumArtLoader,
                            sizePx = 360,
                            cornerRadius = 16.dp,
                            contentDescription = album.name,
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(1f),
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = album.name,
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 2.dp),
                        )
                        Text(
                            text = album.artist,
                            fontSize = 12.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 2.dp),
                        )
                    }
                }
            }
        }

        val isDefaultSort = sortOrder == AlbumSortOrder.NAME && sortDirection == SortDirection.ASCENDING
        FloatingGradientHeader(
            title = "Albums",
            subtitle = when {
                albums.size == 1 -> "1 album"
                albums.isNotEmpty() -> "${albums.size} albums"
                else -> null
            },
            actions = {
                IconButton(onClick = { sortSheetOpen = true }) {
                    Icon(
                        imageVector = ClearIcons.Sort,
                        contentDescription = "Sort",
                        tint = if (isDefaultSort) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                    )
                }
            },
            modifier = Modifier.align(Alignment.TopCenter),
        )
    }
}

@Composable
private fun AlbumDetailScreen(
    album: Album,
    tracks: List<Track>,
    currentTrackId: Long?,
    isPlaying: Boolean,
    albumArtLoader: AlbumArtLoader,
    onBack: () -> Unit,
    onPlayTracks: (List<Track>, Int, Boolean) -> Unit,
    onPlayNext: (Track) -> Unit,
    onAddToQueue: (Track) -> Unit,
) {
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .topEdgeFade(headerBottom = statusTop + 60.dp)
                .navigationBarsPadding(),
            contentPadding = PaddingValues(top = statusTop + 64.dp, bottom = BOTTOM_PILL_CLEARANCE),
        ) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    val firstTrackUri = album.representativeTrackUri.ifBlank { tracks.firstOrNull()?.contentUri.orEmpty() }
                    AlbumArtImage(
                        contentUri = firstTrackUri,
                        albumArtUri = album.albumArtUri,
                        albumArtLoader = albumArtLoader,
                        sizePx = 512,
                        cornerRadius = 22.dp,
                        contentDescription = album.name,
                        modifier = Modifier.size(220.dp),
                    )
                    Spacer(modifier = Modifier.height(18.dp))
                    Text(
                        text = album.name,
                        fontSize = 23.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    val meta = buildString {
                        append(album.artist)
                        if (album.year > 0) append(" · ${album.year}")
                        append(if (tracks.size == 1) " · 1 track" else " · ${tracks.size} tracks")
                    }
                    Text(
                        text = meta,
                        fontSize = 13.5.sp,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Button(
                            onClick = { onPlayTracks(tracks, 0, false) },
                            enabled = tracks.isNotEmpty(),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Play")
                        }
                        FilledTonalButton(
                            onClick = { onPlayTracks(tracks, 0, true) },
                            enabled = tracks.isNotEmpty(),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(ClearIcons.Shuffle, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Shuffle")
                        }
                    }
                    Spacer(modifier = Modifier.height(14.dp))
                }
            }

            itemsIndexed(items = tracks, key = { _, t -> t.id }) { index, track ->
                TrackRow(
                    track = track,
                    isActive = track.id == currentTrackId,
                    isPlaying = isPlaying,
                    albumArtLoader = albumArtLoader,
                    onClick = { onPlayTracks(tracks, index, false) },
                    onPlayNext = { onPlayNext(track) },
                    onAddToQueue = { onAddToQueue(track) },
                )
            }
        }

        StatusBarGradientScrim(
            extraHeight = 56.dp,
            modifier = Modifier.align(Alignment.TopCenter),
        )
        Row(
            modifier = Modifier
                .align(Alignment.TopStart)
                .statusBarsPadding()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
            }
        }
    }
}
