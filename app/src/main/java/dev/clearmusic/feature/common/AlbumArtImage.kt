package dev.clearmusic.feature.common

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.clearmusic.core.data.AlbumArtLoader
import dev.clearmusic.core.data.Track
import kotlinx.coroutines.delay

/** Bottom content padding so lists scroll cleanly above the persistent Liquid Glass pill. */
val BOTTOM_PILL_CLEARANCE: Dp = 104.dp

private enum class ArtLoadState {
    LOADING,
    LOADED,
    EMPTY,
}

/**
 * 120Hz-optimized async album art tile:
 * - Renders an instant lightweight skeleton placeholder while decoding off-thread.
 * - Defers uncached decodes briefly (`32ms`) so rows flung past during fast scrolling cancel
 *   automatically before touching Binder/disk.
 */
@Composable
fun AlbumArtImage(
    contentUri: String,
    albumArtUri: String,
    albumArtLoader: AlbumArtLoader,
    modifier: Modifier = Modifier,
    sizePx: Int = 112,
    cornerRadius: Dp = 10.dp,
    deferForFling: Boolean = true,
    allowSlowFallback: Boolean = false,
    contentDescription: String? = null,
) {
    val cacheKey = remember(contentUri, albumArtUri, sizePx) {
        albumArtLoader.cacheKeyFor(contentUri, albumArtUri, sizePx)
    }
    val initialCached = remember(cacheKey) { albumArtLoader.cachedImage(cacheKey) }
    val knownMissing = remember(contentUri, albumArtUri, sizePx) {
        (contentUri.isBlank() && albumArtUri.isBlank()) ||
            albumArtLoader.isKnownMissing(contentUri, albumArtUri, sizePx)
    }

    var bitmap by remember(cacheKey) { mutableStateOf(initialCached) }
    var state by remember(cacheKey, contentUri, allowSlowFallback) {
        mutableStateOf(
            when {
                bitmap != null -> ArtLoadState.LOADED
                knownMissing -> ArtLoadState.EMPTY
                else -> ArtLoadState.LOADING
            },
        )
    }

    LaunchedEffect(cacheKey, contentUri, allowSlowFallback) {
        if (state != ArtLoadState.LOADING) return@LaunchedEffect
        if (deferForFling) {
            delay(32L)
        }
        val loaded = albumArtLoader.loadImage(
            contentUri = contentUri,
            albumArtUri = albumArtUri,
            targetSizePx = sizePx,
            allowSlowFallback = allowSlowFallback,
        )
        if (loaded != null) {
            bitmap = loaded
            state = ArtLoadState.LOADED
        } else {
            state = ArtLoadState.EMPTY
        }
    }

    val shape = remember(cornerRadius) { RoundedCornerShape(cornerRadius) }
    Box(
        modifier = modifier
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        contentAlignment = Alignment.Center,
    ) {
        when (state) {
            ArtLoadState.LOADED -> {
                val bmp = bitmap
                if (bmp != null) {
                    Image(
                        bitmap = bmp,
                        contentDescription = contentDescription,
                        contentScale = ContentScale.Crop,
                        filterQuality = FilterQuality.High,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            ArtLoadState.LOADING -> {
                SkeletonPulseOverlay(modifier = Modifier.fillMaxSize())
            }
            ArtLoadState.EMPTY -> {
                Icon(
                    imageVector = Icons.Rounded.MusicNote,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}

/**
 * Reference-counted skeleton pulse controller so the infinite transition runs ONLY while at least
 * one loading tile is mounted on screen (zero 120Hz clock wake-ups on loaded/idle screens).
 */
class SkeletonPulseController {
    val activeCount = mutableIntStateOf(0)
    internal val _alpha = mutableFloatStateOf(0.10f)
    val alpha: State<Float> get() = _alpha
}

val LocalSkeletonPulse = staticCompositionLocalOf<SkeletonPulseController?> { null }

@Composable
fun ProvideSharedSkeletonPulse(content: @Composable () -> Unit) {
    val controller = remember { SkeletonPulseController() }
    // Keep activeCount read in a sibling driver so root content never recomposes on 0 <-> 1
    SkeletonPulseDriver(controller)
    CompositionLocalProvider(LocalSkeletonPulse provides controller, content = content)
}

@Composable
private fun SkeletonPulseDriver(controller: SkeletonPulseController) {
    if (controller.activeCount.intValue > 0) {
        val transition = rememberInfiniteTransition(label = "sharedArtSkeleton")
        val anim = transition.animateFloat(
            initialValue = 0.06f,
            targetValue = 0.16f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 800),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "skeletonAlpha",
        )
        LaunchedEffect(Unit) {
            androidx.compose.runtime.snapshotFlow { anim.value }.collect {
                controller._alpha.floatValue = it
            }
        }
    }
}

@Composable
private fun SkeletonPulseOverlay(modifier: Modifier = Modifier) {
    val controller = LocalSkeletonPulse.current
    DisposableEffect(controller) {
        if (controller != null) controller.activeCount.intValue++
        onDispose {
            if (controller != null) controller.activeCount.intValue = (controller.activeCount.intValue - 1).coerceAtLeast(0)
        }
    }
    val tint = MaterialTheme.colorScheme.onSurface
    Box(
        modifier = modifier.drawBehind {
            val a = controller?.alpha?.value ?: 0.10f
            drawRect(tint.copy(alpha = a))
        },
    )
}

/**
 * Fixed-height (`66.dp`) track row using precomputed `displayArtist` and `formattedDuration`
 * so 120Hz scrolling performs zero string allocations and skips 2-pass intrinsic measurements.
 */
@Composable
fun TrackRow(
    track: Track,
    isActive: Boolean,
    isPlaying: Boolean,
    albumArtLoader: AlbumArtLoader,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onPlayNext: (() -> Unit)? = null,
    onAddToQueue: (() -> Unit)? = null,
) {
    var menuOpen by remember(track.id) { mutableStateOf(false) }
    val rowBg = if (isActive) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
    } else {
        Color.Transparent
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(66.dp)
            .padding(horizontal = 15.dp, vertical = 2.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(rowBg)
            .clickable(onClick = onClick)
            .padding(horizontal = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AlbumArtImage(
            contentUri = track.contentUri,
            albumArtUri = track.albumArtUri,
            albumArtLoader = albumArtLoader,
            sizePx = 144,
            cornerRadius = 11.dp,
            deferForFling = true,
            allowSlowFallback = false,
            contentDescription = track.album,
            modifier = Modifier.size(48.dp),
        )

        Spacer(modifier = Modifier.width(12.dp))

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = track.title,
                    color = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    fontSize = 15.sp,
                    fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (isActive && isPlaying) {
                    Icon(
                        imageVector = Icons.Rounded.GraphicEq,
                        contentDescription = "Playing",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            Text(
                text = track.displayArtist,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Spacer(modifier = Modifier.width(8.dp))

        Text(
            text = track.formattedDuration,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
            fontSize = 12.5.sp,
        )

        if (onPlayNext != null || onAddToQueue != null) {
            Box {
                IconButton(
                    onClick = { menuOpen = true },
                    modifier = Modifier.size(44.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "Track options",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                        modifier = Modifier.size(18.dp),
                    )
                }
                if (menuOpen) {
                    DropdownMenu(
                        expanded = true,
                        onDismissRequest = { menuOpen = false },
                    ) {
                        if (onPlayNext != null) {
                            DropdownMenuItem(
                                text = { Text("Play next") },
                                onClick = {
                                    menuOpen = false
                                    onPlayNext()
                                },
                            )
                        }
                        if (onAddToQueue != null) {
                            DropdownMenuItem(
                                text = { Text("Add to queue") },
                                onClick = {
                                    menuOpen = false
                                    onAddToQueue()
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}
