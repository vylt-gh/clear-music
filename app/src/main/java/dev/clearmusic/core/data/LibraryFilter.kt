package dev.clearmusic.core.data

import java.util.Locale

/**
 * Pure Kotlin library filtering, sorting, grouping, recursive folder matching, and instant search logic.
 */
object LibraryFilter {

    fun filterTracks(
        tracks: List<Track>,
        skipShortClips: Boolean,
        minDurationMs: Long = 30_000L,
        includedFolders: Set<String> = emptySet(),
        excludedFolders: Set<String> = emptySet(),
        folderFilterMode: FolderFilterMode = FolderFilterMode.BLACKLIST,
    ): List<Track> {
        val normIncluded = if (includedFolders.isEmpty()) emptySet() else includedFolders.mapNotNull { normalizeFolder(it).ifEmpty { null } }.toSet()
        val normExcluded = if (excludedFolders.isEmpty()) emptySet() else excludedFolders.mapNotNull { normalizeFolder(it).ifEmpty { null } }.toSet()
        return tracks.filter { track ->
            if (skipShortClips && track.durationMs in 1L until minDurationMs) {
                return@filter false
            }
            val folder = normalizeFolder(track.folderPath)
            when (folderFilterMode) {
                FolderFilterMode.WHITELIST -> {
                    if (normIncluded.isNotEmpty() && normIncluded.none { isFolderOrSubfolder(folder, it) }) {
                        return@filter false
                    }
                }
                FolderFilterMode.BLACKLIST -> {
                    if (normExcluded.any { isFolderOrSubfolder(folder, it) }) {
                        return@filter false
                    }
                }
            }
            true
        }
    }

    /** Returns true when [folderPath] equals [rootPath] or is nested inside any subfolder of [rootPath]. */
    fun isFolderOrSubfolder(folderPath: String, rootPath: String): Boolean {
        val folder = normalizeFolder(folderPath)
        val root = normalizeFolder(rootPath)
        if (root.isEmpty() || folder.isEmpty()) return false
        return folder == root || folder.startsWith("$root/")
    }

    /**
     * Builds display summaries for user-selected folders ONLY, counting tracks and distinct nested
     * subfolders inside each root without exposing subfolder rows.
     */
    fun summarizeFolders(selectedPaths: Set<String>, rawTracks: List<Track>): List<MusicFolder> {
        if (selectedPaths.isEmpty()) return emptyList()
        val normalizedRoots = selectedPaths
            .mapNotNull { normalizeFolder(it).ifEmpty { null } }
            .distinct()
        return normalizedRoots.map { root ->
            var trackCount = 0
            val nestedFolders = HashSet<String>()
            for (track in rawTracks) {
                val trackFolder = normalizeFolder(track.folderPath)
                if (trackFolder == root) {
                    trackCount++
                } else if (trackFolder.startsWith("$root/")) {
                    trackCount++
                    nestedFolders.add(trackFolder)
                }
            }
            val display = when {
                root == "/storage/emulated/0" || root.matches(Regex("^/storage/emulated/\\d+$")) -> "Internal storage"
                else -> root.substringAfterLast('/').ifBlank { root }
            }
            MusicFolder(
                path = root,
                displayName = display,
                trackCount = trackCount,
                subfolderCount = nestedFolders.size,
            )
        }.sortedBy { sortKey(it.displayName) }
    }

    fun sortTracks(
        tracks: List<Track>,
        sortOrder: TrackSortOrder,
        direction: SortDirection = sortOrder.defaultDirection,
    ): List<Track> {
        val base: Comparator<Track> = when (sortOrder) {
            TrackSortOrder.TITLE -> compareBy<Track> { sortKey(it.title) }
                .thenBy { sortKey(it.artist) }
            TrackSortOrder.ARTIST -> compareBy<Track> { sortKey(it.artist) }
                .thenBy { sortKey(it.album) }
                .thenBy { if (it.trackNumber > 0) it.trackNumber else Int.MAX_VALUE }
                .thenBy { sortKey(it.title) }
            TrackSortOrder.ALBUM -> compareBy<Track> { sortKey(it.album) }
                .thenBy { if (it.trackNumber > 0) it.trackNumber else Int.MAX_VALUE }
                .thenBy { sortKey(it.title) }
            TrackSortOrder.DATE_ADDED -> compareBy<Track> { it.dateAddedSec }
                .thenBy { sortKey(it.title) }
            TrackSortOrder.DURATION -> compareBy<Track> { it.durationMs }
                .thenBy { sortKey(it.title) }
            TrackSortOrder.YEAR -> Comparator { a, b ->
                val aKnown = a.year > 0
                val bKnown = b.year > 0
                when {
                    aKnown && !bKnown -> if (direction == SortDirection.ASCENDING) -1 else 1
                    !aKnown && bKnown -> if (direction == SortDirection.ASCENDING) 1 else -1
                    else -> {
                        val yc = a.year.compareTo(b.year)
                        if (yc != 0) yc else sortKey(a.title).compareTo(sortKey(b.title))
                    }
                }
            }
            TrackSortOrder.TRACK_NUMBER -> Comparator { a, b ->
                val aNum = if (a.trackNumber > 0) a.trackNumber else Int.MAX_VALUE
                val bNum = if (b.trackNumber > 0) b.trackNumber else Int.MAX_VALUE
                when {
                    a.trackNumber > 0 && b.trackNumber <= 0 -> if (direction == SortDirection.ASCENDING) -1 else 1
                    a.trackNumber <= 0 && b.trackNumber > 0 -> if (direction == SortDirection.ASCENDING) 1 else -1
                    else -> {
                        val nc = aNum.compareTo(bNum)
                        if (nc != 0) nc else sortKey(a.album).compareTo(sortKey(b.album))
                            .takeIf { it != 0 } ?: sortKey(a.title).compareTo(sortKey(b.title))
                    }
                }
            }
            TrackSortOrder.FOLDER -> compareBy<Track> { sortKey(it.folderPath.substringAfterLast('/')) }
                .thenBy { sortKey(it.folderPath) }
                .thenBy { sortKey(it.title) }
            TrackSortOrder.FILE_TYPE -> compareBy<Track> { it.formatLabel.lowercase(Locale.US) }
                .thenBy { sortKey(it.title) }
        }
        val finalComparator = if (direction == SortDirection.DESCENDING) base.reversed() else base
        return tracks.sortedWith(finalComparator)
    }

    fun sortAlbums(
        albums: List<Album>,
        sortOrder: AlbumSortOrder,
        direction: SortDirection = sortOrder.defaultDirection,
    ): List<Album> {
        val base: Comparator<Album> = when (sortOrder) {
            AlbumSortOrder.NAME -> compareBy<Album> { sortKey(it.name) }
                .thenBy { sortKey(it.artist) }
            AlbumSortOrder.ARTIST -> compareBy<Album> { sortKey(it.artist) }
                .thenBy { sortKey(it.name) }
            AlbumSortOrder.YEAR -> Comparator { a, b ->
                val aKnown = a.year > 0
                val bKnown = b.year > 0
                when {
                    aKnown && !bKnown -> if (direction == SortDirection.ASCENDING) -1 else 1
                    !aKnown && bKnown -> if (direction == SortDirection.ASCENDING) 1 else -1
                    else -> {
                        val yc = a.year.compareTo(b.year)
                        if (yc != 0) yc else sortKey(a.name).compareTo(sortKey(b.name))
                    }
                }
            }
            AlbumSortOrder.TRACK_COUNT -> compareBy<Album> { it.trackCount }
                .thenBy { sortKey(it.name) }
            AlbumSortOrder.DURATION -> compareBy<Album> { it.totalDurationMs }
                .thenBy { sortKey(it.name) }
            AlbumSortOrder.DATE_ADDED -> compareBy<Album> { it.latestDateAddedSec }
                .thenBy { sortKey(it.name) }
        }
        val finalComparator = if (direction == SortDirection.DESCENDING) base.reversed() else base
        return albums.sortedWith(finalComparator)
    }

    fun sortArtists(
        artists: List<Artist>,
        sortOrder: ArtistSortOrder,
        direction: SortDirection = sortOrder.defaultDirection,
    ): List<Artist> {
        val base: Comparator<Artist> = when (sortOrder) {
            ArtistSortOrder.NAME -> compareBy { sortKey(it.name) }
            ArtistSortOrder.ALBUM_COUNT -> compareBy<Artist> { it.albumCount }
                .thenBy { sortKey(it.name) }
            ArtistSortOrder.TRACK_COUNT -> compareBy<Artist> { it.trackCount }
                .thenBy { sortKey(it.name) }
            ArtistSortOrder.DURATION -> compareBy<Artist> { it.totalDurationMs }
                .thenBy { sortKey(it.name) }
            ArtistSortOrder.DATE_ADDED -> compareBy<Artist> { it.latestDateAddedSec }
                .thenBy { sortKey(it.name) }
        }
        val finalComparator = if (direction == SortDirection.DESCENDING) base.reversed() else base
        return artists.sortedWith(finalComparator)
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

    fun buildAlbums(
        tracks: List<Track>,
        sortOrder: AlbumSortOrder = AlbumSortOrder.NAME,
        sortDirection: SortDirection = sortOrder.defaultDirection,
    ): List<Album> {
        val albums = tracks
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
                    totalDurationMs = group.sumOf { it.durationMs.coerceAtLeast(0L) },
                    latestDateAddedSec = group.maxOfOrNull { it.dateAddedSec } ?: 0L,
                )
            }
        return sortAlbums(albums, sortOrder, sortDirection)
    }

    fun buildArtists(
        tracks: List<Track>,
        sortOrder: ArtistSortOrder = ArtistSortOrder.NAME,
        sortDirection: SortDirection = sortOrder.defaultDirection,
    ): List<Artist> {
        val grouped = LinkedHashMap<String, MutableList<Track>>()
        val canonicalNames = HashMap<String, String>()
        for (track in tracks) {
            for (artistName in splitArtists(track.artist)) {
                val key = artistName.lowercase(Locale.US)
                canonicalNames.putIfAbsent(key, artistName)
                grouped.getOrPut(key) { ArrayList() }.add(track)
            }
        }
        val artists = grouped.map { (key, group) ->
            val name = canonicalNames[key] ?: key
            val albumCount = group.map { it.albumId }.distinct().size
            val artTrack = group.firstOrNull { it.albumArtUri.isNotBlank() } ?: group.firstOrNull()
            Artist(
                name = name,
                albumCount = albumCount,
                trackCount = group.size,
                representativeArtUri = artTrack?.albumArtUri.orEmpty(),
                representativeTrackUri = artTrack?.contentUri.orEmpty(),
                totalDurationMs = group.sumOf { it.durationMs.coerceAtLeast(0L) },
                latestDateAddedSec = group.maxOfOrNull { it.dateAddedSec } ?: 0L,
            )
        }
        return sortArtists(artists, sortOrder, sortDirection)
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
