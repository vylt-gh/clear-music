package dev.clearmusic.core.data

enum class AppTheme {
    SYSTEM,
    DARK,
    LIGHT,
}

enum class TrackSortOrder {
    TITLE,
    ARTIST,
    ALBUM,
    DATE_ADDED,
    DURATION,
}

enum class RepeatMode {
    OFF,
    ALL,
    ONE,
}

data class MusicSettings(
    val onboardingCompleted: Boolean = false,
    val appTheme: AppTheme = AppTheme.SYSTEM,
    val liquidGlassBlur: Int = 70,
    val curvedPillProgressEnabled: Boolean = true,
    val livingBackgroundEnabled: Boolean = true,
    val skipShortClips: Boolean = true,
    val minTrackDurationMs: Long = 30_000L,
    val excludedFolders: Set<String> = emptySet(),
    val includedFolders: Set<String> = emptySet(),
    val lrclibEnabled: Boolean = false,
    val sortOrder: TrackSortOrder = TrackSortOrder.TITLE,
)

data class Track(
    val id: Long,
    val contentUri: String,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: Long,
    val albumArtUri: String,
    val durationMs: Long,
    val trackNumber: Int,
    val year: Int,
    val dateAddedSec: Long,
    val mimeType: String,
    val folderPath: String,
    val filePath: String,
    val displayArtist: String = LibraryFilter.formatDisplayArtist(artist),
    val formattedDuration: String = formatDuration(durationMs),
) {
    /** Multi-artist list split on `~`. */
    val artists: List<String>
        get() = LibraryFilter.splitArtists(artist)

    /** Primary artist for LRCLIB lookups. */
    val primaryArtist: String
        get() = artists.firstOrNull().orEmpty().ifBlank { artist }
}

data class Album(
    val id: Long,
    val name: String,
    val artist: String,
    val albumArtUri: String,
    val year: Int,
    val trackCount: Int,
    val representativeTrackUri: String = "",
)

data class Artist(
    val name: String,
    val albumCount: Int,
    val trackCount: Int,
    val representativeArtUri: String,
    val representativeTrackUri: String = "",
)

data class MusicFolder(
    val path: String,
    val displayName: String,
    val trackCount: Int,
)

data class SearchResults(
    val tracks: List<Track> = emptyList(),
    val albums: List<Album> = emptyList(),
    val artists: List<Artist> = emptyList(),
) {
    val isEmpty: Boolean get() = tracks.isEmpty() && albums.isEmpty() && artists.isEmpty()
}

/** Zero-allocation integer math duration formatter (avoids java.util.Formatter regex on scroll). */
fun formatDuration(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val hours = totalSec / 3600L
    val mins = (totalSec % 3600L) / 60L
    val secs = totalSec % 60L
    val sb = StringBuilder(8)
    if (hours > 0L) {
        sb.append(hours).append(':')
        if (mins < 10L) sb.append('0')
    }
    sb.append(mins).append(':')
    if (secs < 10L) sb.append('0')
    sb.append(secs)
    return sb.toString()
}
