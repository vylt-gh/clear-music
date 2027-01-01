package dev.clearmusic.feature.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.FormatListNumbered
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.SortByAlpha
import androidx.compose.material.icons.rounded.Timer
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.clearmusic.core.data.Album
import dev.clearmusic.core.data.AlbumArtLoader
import dev.clearmusic.core.data.Artist
import dev.clearmusic.core.data.ArtistSortOrder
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

private val ARTIST_SORT_OPTIONS = listOf(
    SortOption(ArtistSortOrder.NAME, "Name", Icons.Rounded.SortByAlpha, ArtistSortOrder.NAME.defaultDirection),
    SortOption(ArtistSortOrder.ALBUM_COUNT, "Album count", Icons.Rounded.Album, ArtistSortOrder.ALBUM_COUNT.defaultDirection),
    SortOption(ArtistSortOrder.TRACK_COUNT, "Track count", Icons.Rounded.FormatListNumbered, ArtistSortOrder.TRACK_COUNT.defaultDirection),
    SortOption(ArtistSortOrder.DURATION, "Total duration", Icons.Rounded.Timer, ArtistSortOrder.DURATION.defaultDirection),
    SortOption(ArtistSortOrder.DATE_ADDED, "Recently added", Icons.Rounded.Schedule, ArtistSortOrder.DATE_ADDED.defaultDirection),
)

@Composable
fun ArtistsScreen(
    artists: List<Artist>,
    selectedArtist: Artist?,
    selectedArtistAlbums: List<Album>,
    selectedArtistTracks: List<Track>,
    currentTrackId: Long?,
    isPlaying: Boolean,
    sortOrder: ArtistSortOrder,
    sortDirection: SortDirection,
    albumArtLoader: AlbumArtLoader,
    onSortChange: (ArtistSortOrder, SortDirection) -> Unit,
    onSelectArtist: (Artist?) -> Unit,
    onOpenAlbum: (Album) -> Unit,
    onPlayTracks: (List<Track>, Int, Boolean) -> Unit,
    onPlayNext: (Track) -> Unit,
    onAddToQueue: (Track) -> Unit,
) {
    if (selectedArtist != null) {
        ArtistDetailScreen(
            artist = selectedArtist,
            albums = selectedArtistAlbums,
            tracks = selectedArtistTracks,
            currentTrackId = currentTrackId,
            isPlaying = isPlaying,
            albumArtLoader = albumArtLoader,
            onBack = { onSelectArtist(null) },
            onOpenAlbum = onOpenAlbum,
            onPlayTracks = onPlayTracks,
            onPlayNext = onPlayNext,
            onAddToQueue = onAddToQueue,
        )
        return
    }

    var sortSheetOpen by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val sortKey = sortOrder to sortDirection
    var prevSortKey by remember { mutableStateOf(sortKey) }
    var pendingScrollToTop by remember { mutableStateOf(false) }
    LaunchedEffect(sortKey) {
        if (sortKey != prevSortKey) {
            prevSortKey = sortKey
            if (artists.size > 1) pendingScrollToTop = true
        }
    }
    LaunchedEffect(pendingScrollToTop) {
        if (pendingScrollToTop) {
            kotlinx.coroutines.delay(500L)
            pendingScrollToTop = false
        }
    }
    LaunchedEffect(artists) {
        if (pendingScrollToTop) {
            pendingScrollToTop = false
            listState.scrollToItem(0)
        }
    }

    if (sortSheetOpen) {
        ClearSortSheet(
            title = "Sort artists",
            options = ARTIST_SORT_OPTIONS,
            selected = sortOrder,
            direction = sortDirection,
            onDismiss = { sortSheetOpen = false },
            onSelect = onSortChange,
        )
    }

    val topPad = gradientHeaderTopPadding(extra = 96.dp)

    Box(modifier = Modifier.fillMaxSize()) {
        if (artists.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = topPad, bottom = BOTTOM_PILL_CLEARANCE),
                contentAlignment = Alignment.Center,
            ) {
                Text("No artists", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .topEdgeFade(headerBottom = topPad)
                    .navigationBarsPadding(),
                contentPadding = PaddingValues(top = topPad, bottom = BOTTOM_PILL_CLEARANCE),
            ) {
                items(items = artists, key = { it.name }) { artist ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 2.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .clickable { onSelectArtist(artist) }
                            .padding(horizontal = 10.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AlbumArtImage(
                            contentUri = artist.representativeTrackUri,
                            albumArtUri = artist.representativeArtUri,
                            albumArtLoader = albumArtLoader,
                            sizePx = 144,
                            cornerRadius = 24.dp,
                            contentDescription = artist.name,
                            modifier = Modifier.size(48.dp),
                        )
                        Spacer(modifier = Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = artist.name,
                                fontSize = 15.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val albumLabel = if (artist.albumCount == 1) "1 album" else "${artist.albumCount} albums"
                            val trackLabel = if (artist.trackCount == 1) "1 track" else "${artist.trackCount} tracks"
                            Text(
                                text = "$albumLabel · $trackLabel",
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        val isDefaultSort = sortOrder == ArtistSortOrder.NAME && sortDirection == SortDirection.ASCENDING
        FloatingGradientHeader(
            title = "Artists",
            subtitle = when {
                artists.size == 1 -> "1 artist"
                artists.isNotEmpty() -> "${artists.size} artists"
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
private fun ArtistDetailScreen(
    artist: Artist,
    albums: List<Album>,
    tracks: List<Track>,
    currentTrackId: Long?,
    isPlaying: Boolean,
    albumArtLoader: AlbumArtLoader,
    onBack: () -> Unit,
    onOpenAlbum: (Album) -> Unit,
    onPlayTracks: (List<Track>, Int, Boolean) -> Unit,
    onPlayNext: (Track) -> Unit,
    onAddToQueue: (Track) -> Unit,
) {
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .topEdgeFade(headerBottom = statusTop + 64.dp)
                .navigationBarsPadding(),
            contentPadding = PaddingValues(top = statusTop + 68.dp, bottom = BOTTOM_PILL_CLEARANCE),
        ) {
            if (albums.isNotEmpty()) {
                item {
                    Text(
                        text = "Albums",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 22.dp, vertical = 8.dp),
                    )
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 18.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(items = albums, key = { it.id }) { album ->
                            Column(
                                modifier = Modifier
                                    .width(132.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable { onOpenAlbum(album) },
                            ) {
                                AlbumArtImage(
                                    contentUri = album.representativeTrackUri,
                                    albumArtUri = album.albumArtUri,
                                    albumArtLoader = albumArtLoader,
                                    sizePx = 280,
                                    cornerRadius = 14.dp,
                                    contentDescription = album.name,
                                    modifier = Modifier.size(132.dp),
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = album.name,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(14.dp))
                }
            }

            item {
                Text(
                    text = "Tracks",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 22.dp, vertical = 6.dp),
                )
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
            extraHeight = 64.dp,
            modifier = Modifier.align(Alignment.TopCenter),
        )
        Row(
            modifier = Modifier
                .align(Alignment.TopStart)
                .fillMaxWidth()
                .pointerInput(Unit) { detectTapGestures {} }
                .statusBarsPadding()
                .padding(start = 8.dp, end = 22.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
            }
            Text(
                text = artist.name,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
