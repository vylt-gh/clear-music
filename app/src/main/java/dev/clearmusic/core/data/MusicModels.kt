package dev.clearmusic.core.data

enum class AppTheme {
    SYSTEM,
    DARK,
    LIGHT,
}

enum class FolderFilterMode {
    BLACKLIST,
    WHITELIST,
}

enum class SortDirection {
    ASCENDING,
    DESCENDING,
}

enum class TrackSortOrder(val defaultDirection: SortDirection) {
    TITLE(SortDirection.ASCENDING),
    ARTIST(SortDirection.ASCENDING),
    ALBUM(SortDirection.ASCENDING),
    DATE_ADDED(SortDirection.DESCENDING),
    DURATION(SortDirection.DESCENDING),
    YEAR(SortDirection.DESCENDING),
    TRACK_NUMBER(SortDirection.ASCENDING),
    FOLDER(SortDirection.ASCENDING),
    FILE_TYPE(SortDirection.ASCENDING),
}

enum class AlbumSortOrder(val defaultDirection: SortDirection) {
    NAME(SortDirection.ASCENDING),
    ARTIST(SortDirection.ASCENDING),
    YEAR(SortDirection.DESCENDING),
    TRACK_COUNT(SortDirection.DESCENDING),
    DURATION(SortDirection.DESCENDING),
    DATE_ADDED(SortDirection.DESCENDING),
}

enum class ArtistSortOrder(val defaultDirection: SortDirection) {
    NAME(SortDirection.ASCENDING),
    ALBUM_COUNT(SortDirection.DESCENDING),
    TRACK_COUNT(SortDirection.DESCENDING),
    DURATION(SortDirection.DESCENDING),
    DATE_ADDED(SortDirection.DESCENDING),
}

enum class LyricsSource(
    val displayName: String,
    val formatHint: String,
    val isOnline: Boolean,
) {
    LOCAL("Local files", ".ttml / .lrc", isOnline = false),
    EMBEDDED("Embedded tags", "FLAC / Opus / ID3", isOnline = false),
    BINIMUM("Binimum / lrc.red", "Word-synced TTML", isOnline = true),
    UNISON("Unison", "Word-synced TTML / LRC", isOnline = true),
    LRCLIB("LRCLIB", "Synced LRC", isOnline = true),
    KUGOU("KuGou", "Synced LRC", isOnline = true),
    NETEASE("NetEase", "Synced LRC", isOnline = true),
    LYRICS_OVH("lyrics.ovh", "Plain text", isOnline = true);

    companion object {
        val DEFAULT_ORDER: List<LyricsSource> = listOf(
            LOCAL,
            EMBEDDED,
            BINIMUM,
            UNISON,
            LRCLIB,
            KUGOU,
            NETEASE,
            LYRICS_OVH,
        )

        fun normalizeOrder(raw: List<LyricsSource>): List<LyricsSource> {
            val out = LinkedHashSet<LyricsSource>(DEFAULT_ORDER.size)
            out.addAll(raw)
            out.addAll(DEFAULT_ORDER)
            return out.toList()
        }
    }
}

enum class RepeatMode {
    OFF,
    ALL,
    ONE,
}

enum class AutomixStyle(
    val displayName: String,
    val targetBars: Int,
    val minBars: Int,
) {
    CONSERVATIVE("Conservative", targetBars = 4, minBars = 4),
    BALANCED("Balanced", targetBars = 8, minBars = 4),
    CLUB("Club", targetBars = 16, minBars = 8),
}

enum class AutomixBeatEngine {
    SMALL,
    FAST,
    DIFFUSION,
}

data class MusicSettings(
    val onboardingCompleted: Boolean = false,
    val appTheme: AppTheme = AppTheme.SYSTEM,
    val liquidGlassBlur: Int = 70,
    val curvedPillProgressEnabled: Boolean = true,
    val livingBackgroundEnabled: Boolean = true,
    val skipShortClips: Boolean = true,
    val minTrackDurationMs: Long = 30_000L,
    val folderFilterMode: FolderFilterMode = FolderFilterMode.BLACKLIST,
    val excludedFolders: Set<String> = emptySet(),
    val includedFolders: Set<String> = emptySet(),
    val lrclibEnabled: Boolean = false,
    val lyricsSourceOrder: List<LyricsSource> = LyricsSource.DEFAULT_ORDER,
    val automixEnabled: Boolean = false,
    val automixStyle: AutomixStyle = AutomixStyle.BALANCED,
    val automixMaxStretchPct: Int = 7,
    val automixVocalGuardEnabled: Boolean = true,
    val automixBeatEngine: AutomixBeatEngine = AutomixBeatEngine.SMALL,
    val sortOrder: TrackSortOrder = TrackSortOrder.TITLE,
    val trackSortDirection: SortDirection = SortDirection.ASCENDING,
    val albumSortOrder: AlbumSortOrder = AlbumSortOrder.NAME,
    val albumSortDirection: SortDirection = SortDirection.ASCENDING,
    val artistSortOrder: ArtistSortOrder = ArtistSortOrder.NAME,
    val artistSortDirection: SortDirection = SortDirection.ASCENDING,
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

    /** Short uppercase file format label (e.g. FLAC, OPUS, MP3). */
    val formatLabel: String
        get() {
            val ext = filePath.substringAfterLast('.', "").substringBefore('?').uppercase()
            if (ext.isNotBlank() && ext.length <= 5 && ext.all { it.isLetterOrDigit() }) return ext
            return mimeType.substringAfter('/', mimeType).removePrefix("x-").uppercase().take(5)
        }
}

data class Album(
    val id: Long,
    val name: String,
    val artist: String,
    val albumArtUri: String,
    val year: Int,
    val trackCount: Int,
    val representativeTrackUri: String = "",
    val totalDurationMs: Long = 0L,
    val latestDateAddedSec: Long = 0L,
)

data class Artist(
    val name: String,
    val albumCount: Int,
    val trackCount: Int,
    val representativeArtUri: String,
    val representativeTrackUri: String = "",
    val totalDurationMs: Long = 0L,
    val latestDateAddedSec: Long = 0L,
)

data class MusicFolder(
    val path: String,
    val displayName: String,
    val trackCount: Int,
    val subfolderCount: Int = 0,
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
