package dev.clearmusic.core.data

import java.util.Locale

/**
 * Pure Kotlin library filtering, sorting, grouping, and instant search logic.
 */
object LibraryFilter {

    fun filterTracks(
        tracks: List<Track>,
        skipShortClips: Boolean,
        minDurationMs: Long = 30_000L,
        includedFolders: Set<String> = emptySet(),
        excludedFolders: Set<String> = emptySet(),
    ): List<Track> {
        val normIncluded = if (includedFolders.isEmpty()) emptySet() else includedFolders.mapTo(HashSet()) { normalizeFolder(it) }
        val normExcluded = if (excludedFolders.isEmpty()) emptySet() else excludedFolders.mapTo(HashSet()) { normalizeFolder(it) }
        return tracks.filter { track ->
            if (skipShortClips && track.durationMs in 1L until minDurationMs) {
                return@filter false
            }
            val folder = normalizeFolder(track.folderPath)
            if (normIncluded.isNotEmpty() && folder !in normIncluded) {
                return@filter false
            }
            if (folder in normExcluded) {
                return@filter false
            }
            true
        }
    }

    fun sortTracks(tracks: List<Track>, sortOrder: TrackSortOrder): List<Track> {
        return when (sortOrder) {
            TrackSortOrder.TITLE -> tracks.sortedBy { sortKey(it.title) }
            TrackSortOrder.ARTIST -> tracks.sortedWith(
                compareBy<Track> { sortKey(it.artist) }
                    .thenBy { sortKey(it.album) }
                    .thenBy { it.trackNumber }
                    .thenBy { sortKey(it.title) },
            )
            TrackSortOrder.ALBUM -> tracks.sortedWith(
                compareBy<Track> { sortKey(it.album) }
                    .thenBy { it.trackNumber }
                    .thenBy { sortKey(it.title) },
            )
            TrackSortOrder.DATE_ADDED -> tracks.sortedByDescending { it.dateAddedSec }
            TrackSortOrder.DURATION -> tracks.sortedByDescending { it.durationMs }
        }
    }

    fun splitArtists(raw: String): List<String> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed == "<unknown>") return listOf("Unknown Artist")
        val seen = LinkedHashSet<String>()
        val out = ArrayList<String>(2)
        for (part in trimmed.split('~')) {
            val clean = part.trim()
            if (clean.isNotEmpty() && seen.add(clean.lowercase(Locale.US))) {
                out.add(clean)
            }
        }
        return if (out.isEmpty()) listOf("Unknown Artist") else out
    }

    fun formatDisplayArtist(raw: String): String =
        splitArtists(raw).joinToString(", ")

    fun trackHasArtist(track: Track, artistName: String): Boolean =
        splitArtists(track.artist).any { it.equals(artistName, ignoreCase = true) }

    fun buildAlbums(tracks: List<Track>): List<Album> {
        return tracks
            .groupBy { it.albumId }
            .map { (albumId, group) ->
                val first = group.first()
                val artTrack = group.firstOrNull { it.albumArtUri.isNotBlank() } ?: first
                Album(
                    id = albumId,
                    name = first.album.ifBlank { "Unknown Album" },
                    artist = formatDisplayArtist(first.artist),
                    albumArtUri = artTrack.albumArtUri,
                    year = group.maxOfOrNull { it.year } ?: 0,
                    trackCount = group.size,
                    representativeTrackUri = artTrack.contentUri,
                )
            }
            .sortedBy { sortKey(it.name) }
    }

    fun buildArtists(tracks: List<Track>): List<Artist> {
        val grouped = LinkedHashMap<String, MutableList<Track>>()
        val canonicalNames = HashMap<String, String>()
        for (track in tracks) {
            for (artistName in splitArtists(track.artist)) {
                val key = artistName.lowercase(Locale.US)
                canonicalNames.putIfAbsent(key, artistName)
                grouped.getOrPut(key) { ArrayList() }.add(track)
            }
        }
        return grouped.map { (key, group) ->
            val name = canonicalNames[key] ?: key
            val albumCount = group.map { it.albumId }.distinct().size
            val artTrack = group.firstOrNull { it.albumArtUri.isNotBlank() } ?: group.firstOrNull()
            Artist(
                name = name,
                albumCount = albumCount,
                trackCount = group.size,
                representativeArtUri = artTrack?.albumArtUri.orEmpty(),
                representativeTrackUri = artTrack?.contentUri.orEmpty(),
            )
        }.sortedBy { sortKey(it.name) }
    }

    fun buildFolders(rawTracks: List<Track>): List<MusicFolder> {
        return rawTracks
            .groupBy { normalizeFolder(it.folderPath) }
            .map { (path, group) ->
                val display = path.substringAfterLast('/').ifBlank { path.ifBlank { "Internal Storage" } }
                MusicFolder(
                    path = path,
                    displayName = display,
                    trackCount = group.size,
                )
            }
            .sortedBy { it.displayName.lowercase(Locale.US) }
    }

    fun search(
        query: String,
        tracks: List<Track>,
        albums: List<Album>,
        artists: List<Artist>,
    ): SearchResults {
        val q = query.trim().lowercase(Locale.US)
        if (q.isEmpty()) return SearchResults()
        return SearchResults(
            tracks = tracks.filter {
                it.title.lowercase(Locale.US).contains(q) ||
                    it.artist.lowercase(Locale.US).contains(q) ||
                    it.displayArtist.lowercase(Locale.US).contains(q) ||
                    it.album.lowercase(Locale.US).contains(q)
            },
            albums = albums.filter {
                it.name.lowercase(Locale.US).contains(q) ||
                    it.artist.lowercase(Locale.US).contains(q)
            },
            artists = artists.filter {
                it.name.lowercase(Locale.US).contains(q)
            },
        )
    }

    fun normalizeFolder(path: String): String =
        path.trim().trimEnd('/')

    fun sortKey(raw: String): String {
        val trimmed = raw.trim().lowercase(Locale.US)
        return when {
            trimmed.startsWith("the ") && trimmed.length > 4 -> trimmed.substring(4)
            else -> trimmed
        }
    }
}
