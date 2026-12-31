package dev.clearmusic.feature.library

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.clearmusic.core.data.AlbumArtLoader
import dev.clearmusic.core.data.Track
import dev.clearmusic.core.data.TrackSortOrder
import dev.clearmusic.feature.common.BOTTOM_PILL_CLEARANCE
import dev.clearmusic.feature.common.ClearIcons
import dev.clearmusic.feature.common.FloatingGradientHeader
import dev.clearmusic.feature.common.TrackRow
import dev.clearmusic.feature.common.gradientHeaderTopPadding
import dev.clearmusic.feature.common.topEdgeFade

@Composable
fun TracksScreen(
    tracks: List<Track>,
    currentTrackId: Long?,
    isPlaying: Boolean,
    isScanning: Boolean,
    hasAudioPermission: Boolean,
    sortOrder: TrackSortOrder,
    albumArtLoader: AlbumArtLoader,
    onRequestPermission: () -> Unit,
    onRescan: () -> Unit,
    onSortOrderChange: (TrackSortOrder) -> Unit,
    onPlayTrack: (List<Track>, Int) -> Unit,
    onShuffleTracks: (List<Track>) -> Unit,
    onPlayNext: (Track) -> Unit,
    onAddToQueue: (Track) -> Unit,
) {
    var sortMenuOpen by remember { mutableStateOf(false) }
    val topPad = gradientHeaderTopPadding(extra = 96.dp)
    val listState = rememberLazyListState()
    var prevSort by remember { mutableStateOf(sortOrder) }
    var pendingScrollToTop by remember { mutableStateOf(false) }
    LaunchedEffect(sortOrder) {
        if (sortOrder != prevSort) {
            prevSort = sortOrder
            if (tracks.size > 1) {
                pendingScrollToTop = true
            }
        }
    }
    LaunchedEffect(pendingScrollToTop) {
        if (pendingScrollToTop) {
            kotlinx.coroutines.delay(500L)
            pendingScrollToTop = false
        }
    }
    LaunchedEffect(tracks) {
        if (pendingScrollToTop) {
            pendingScrollToTop = false
            listState.scrollToItem(0)
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        when {
            !hasAudioPermission -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp)
                        .padding(top = topPad, bottom = BOTTOM_PILL_CLEARANCE),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(text = "Audio permission required", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(modifier = Modifier.height(14.dp))
                        Button(onClick = onRequestPermission) {
                            Text("Grant permission")
                        }
                    }
                }
            }
            isScanning && tracks.isEmpty() -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(top = topPad, bottom = BOTTOM_PILL_CLEARANCE),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
            }
            tracks.isEmpty() -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp)
                        .padding(top = topPad, bottom = BOTTOM_PILL_CLEARANCE),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(text = "No tracks", fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            else -> {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .topEdgeFade(headerBottom = topPad)
                        .navigationBarsPadding(),
                    contentPadding = PaddingValues(top = topPad, bottom = BOTTOM_PILL_CLEARANCE),
                ) {
                    itemsIndexed(
                        items = tracks,
                        key = { _, track -> track.id },
                    ) { index, track ->
                        TrackRow(
                            track = track,
                            isActive = track.id == currentTrackId,
                            isPlaying = isPlaying,
                            albumArtLoader = albumArtLoader,
                            onClick = { onPlayTrack(tracks, index) },
                            onPlayNext = { onPlayNext(track) },
                            onAddToQueue = { onAddToQueue(track) },
                        )
                    }
                }
            }
        }

        FloatingGradientHeader(
            title = "Tracks",
            subtitle = when {
                tracks.size == 1 -> "1 track"
                tracks.isNotEmpty() -> "${tracks.size} tracks"
                else -> null
            },
            actions = {
                if (tracks.isNotEmpty()) {
                    IconButton(onClick = { onShuffleTracks(tracks) }) {
                        Icon(
                            imageVector = ClearIcons.Shuffle,
                            contentDescription = "Shuffle",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                IconButton(onClick = onRescan, enabled = !isScanning) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "Rescan",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (isScanning) 0.4f else 1f),
                    )
                }
                Box {
                    IconButton(onClick = { sortMenuOpen = true }) {
                        Icon(
                            imageVector = ClearIcons.Sort,
                            contentDescription = "Sort",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    DropdownMenu(
                        expanded = sortMenuOpen,
                        onDismissRequest = { sortMenuOpen = false },
                    ) {
                        TrackSortOrder.entries.forEach { order ->
                            val label = when (order) {
                                TrackSortOrder.TITLE -> "Title"
                                TrackSortOrder.ARTIST -> "Artist"
                                TrackSortOrder.ALBUM -> "Album"
                                TrackSortOrder.DATE_ADDED -> "Recently added"
                                TrackSortOrder.DURATION -> "Duration"
                            }
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = if (order == sortOrder) "• $label" else label,
                                        fontWeight = if (order == sortOrder) FontWeight.SemiBold else FontWeight.Normal,
                                    )
                                },
                                onClick = {
                                    sortMenuOpen = false
                                    onSortOrderChange(order)
                                },
                            )
                        }
                    }
                }
            },
            modifier = Modifier.align(Alignment.TopCenter),
        )
    }
}
