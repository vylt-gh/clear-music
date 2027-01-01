package dev.clearmusic.feature.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.clearmusic.core.data.Album
import dev.clearmusic.core.data.AlbumArtLoader
import dev.clearmusic.core.data.Artist
import dev.clearmusic.core.data.SearchResults
import dev.clearmusic.core.data.Track
import dev.clearmusic.core.theme.SfProDisplayFontFamily
import dev.clearmusic.feature.common.AlbumArtImage
import dev.clearmusic.feature.common.BOTTOM_PILL_CLEARANCE
import dev.clearmusic.feature.common.TrackRow
import dev.clearmusic.feature.common.gradientHeaderTopPadding
import dev.clearmusic.feature.common.topEdgeFade

@Composable
fun SearchScreen(
    currentTrackId: Long?,
    isPlaying: Boolean,
    albumArtLoader: AlbumArtLoader,
    tracks: List<Track>,
    albums: List<Album>,
    artists: List<Artist>,
    onSearch: (String) -> SearchResults,
    onPlayTracks: (List<Track>, Int) -> Unit,
    onOpenAlbum: (Album) -> Unit,
    onOpenArtist: (Artist) -> Unit,
    onPlayNext: (Track) -> Unit,
    onAddToQueue: (Track) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var settledQuery by remember { mutableStateOf("") }
    var results by remember { mutableStateOf(SearchResults()) }
    LaunchedEffect(query, tracks, albums, artists) {
        if (query.isBlank()) {
            results = SearchResults()
            settledQuery = query
            return@LaunchedEffect
        }
        kotlinx.coroutines.delay(90L)
        val computed = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            onSearch(query)
        }
        results = computed
        settledQuery = query
    }
    val topPad = gradientHeaderTopPadding(extra = 148.dp)
    val focusManager = LocalFocusManager.current

    val imeOpen = WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current) > 0
    val listBottomPad = if (imeOpen) 12.dp else BOTTOM_PILL_CLEARANCE
    val bottomInset = WindowInsets.navigationBars.union(WindowInsets.ime).asPaddingValues().calculateBottomPadding()
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(bottom = bottomInset),
    ) {
        when {
            query.isBlank() -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(top = topPad, bottom = listBottomPad),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "Search tracks, albums, artists",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 14.5.sp,
                    )
                }
            }
            settledQuery == query && results.isEmpty -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(top = topPad, bottom = listBottomPad),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "No results",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 14.5.sp,
                    )
                }
            }
            else -> {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .topEdgeFade(headerBottom = topPad),
                    contentPadding = PaddingValues(top = topPad, bottom = listBottomPad),
                ) {
                    if (results.tracks.isNotEmpty()) {
                        item { SectionLabel("Tracks (${results.tracks.size})") }
                        itemsIndexed(items = results.tracks, key = { _, t -> "t_${t.id}" }) { idx, track ->
                            TrackRow(
                                track = track,
                                isActive = track.id == currentTrackId,
                                isPlaying = isPlaying,
                                albumArtLoader = albumArtLoader,
                                onClick = { onPlayTracks(results.tracks, idx) },
                                onPlayNext = { onPlayNext(track) },
                                onAddToQueue = { onAddToQueue(track) },
                            )
                        }
                    }

                    if (results.albums.isNotEmpty()) {
                        item { SectionLabel("Albums (${results.albums.size})") }
                        items(items = results.albums, key = { "al_${it.id}" }) { album ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 2.dp)
                                    .clip(RoundedCornerShape(16.dp))
                                    .clickable { onOpenAlbum(album) }
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                AlbumArtImage(
                                    contentUri = album.representativeTrackUri,
                                    albumArtUri = album.albumArtUri,
                                    albumArtLoader = albumArtLoader,
                                    sizePx = 144,
                                    cornerRadius = 11.dp,
                                    modifier = Modifier.size(46.dp),
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = album.name,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = album.artist,
                                        fontSize = 13.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }

                    if (results.artists.isNotEmpty()) {
                        item { SectionLabel("Artists (${results.artists.size})") }
                        items(items = results.artists, key = { "ar_${it.name}" }) { artist ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 2.dp)
                                    .clip(RoundedCornerShape(16.dp))
                                    .clickable { onOpenArtist(artist) }
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                AlbumArtImage(
                                    contentUri = artist.representativeTrackUri,
                                    albumArtUri = artist.representativeArtUri,
                                    albumArtLoader = albumArtLoader,
                                    sizePx = 144,
                                    cornerRadius = 23.dp,
                                    modifier = Modifier.size(46.dp),
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = artist.name,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = if (artist.trackCount == 1) "1 track" else "${artist.trackCount} tracks",
                                        fontSize = 13.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Transparent floating search header (LivingBackground shines uninterrupted behind it)
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .pointerInput(Unit) { detectTapGestures {} }
                .statusBarsPadding()
                .padding(bottom = 18.dp),
        ) {
            Text(
                text = "Search",
                fontFamily = SfProDisplayFontFamily,
                fontSize = 30.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.6).sp,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.padding(start = 22.dp, end = 22.dp, top = 12.dp, bottom = 8.dp),
            )
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Tracks, albums, artists") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Clear")
                        }
                    }
                },
                shape = CircleShape,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.72f),
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.56f),
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp),
            )
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 22.dp, vertical = 8.dp),
    )
}
