package dev.clearmusic.core.data

import org.junit.Assert.assertEquals
import org.junit.Test

class LibraryFilterTest {

    private fun track(
        id: Long,
        title: String,
        artist: String = "Klara Sol",
        album: String = "Quiet Harbors",
        durationMs: Long = 200_000L,
        folder: String = "/storage/emulated/0/Music",
    ) = Track(
        id = id,
        contentUri = "content://media/$id",
        title = title,
        artist = artist,
        album = album,
        albumId = album.hashCode().toLong(),
        albumArtUri = "",
        durationMs = durationMs,
        trackNumber = id.toInt(),
        year = 2025,
        dateAddedSec = id * 100,
        mimeType = "audio/flac",
        folderPath = folder,
        filePath = "$folder/$title.flac",
    )

    @Test
    fun filtersShortClipsAndExcludedFolders() {
        val items = listOf(
            track(1, "Midnight Tide", durationMs = 220_000L, folder = "/Music"),
            track(2, "Voice Note", durationMs = 12_000L, folder = "/Music"),
            track(3, "WhatsApp Clip", durationMs = 90_000L, folder = "/WhatsApp"),
        )
        val filtered = LibraryFilter.filterTracks(
            tracks = items,
            skipShortClips = true,
            excludedFolders = setOf("/WhatsApp"),
        )
        assertEquals(listOf(1L), filtered.map { it.id })
    }

    @Test
    fun sortsIgnoringLeadingThe() {
        val items = listOf(
            track(1, "The Bay"),
            track(2, "Anchor"),
            track(3, "Cold Horizon"),
        )
        val sorted = LibraryFilter.sortTracks(items, TrackSortOrder.TITLE)
        assertEquals(listOf("Anchor", "The Bay", "Cold Horizon"), sorted.map { it.title })
    }

    @Test
    fun searchesAcrossTracksAlbumsAndArtists() {
        val items = listOf(
            track(1, "Midnight Tide", artist = "Klara Sol", album = "Quiet Harbors"),
            track(2, "Salt & Glass", artist = "Nora Vance", album = "North Sea"),
        )
        val albums = LibraryFilter.buildAlbums(items)
        val artists = LibraryFilter.buildArtists(items)
        val res = LibraryFilter.search("klara", items, albums, artists)
        assertEquals(1, res.tracks.size)
        assertEquals(1, res.albums.size)
        assertEquals(1, res.artists.size)
    }

    @Test
    fun splitsArtistsSeparatedByTilde() {
        val items = listOf(
            track(1, "A LA CARTE", artist = "Quadeca~brakence", album = "SCRAPYARD"),
            track(2, "FORGONE", artist = "Quadeca", album = "Vanisher"),
            track(3, "2T1L!", artist = "ISSBROKIE~MAGSCYTHE", album = "Mixtape"),
        )
        assertEquals(listOf("Quadeca", "brakence"), LibraryFilter.splitArtists("Quadeca~brakence"))
        assertEquals("Quadeca, brakence", items[0].displayArtist)

        val artists = LibraryFilter.buildArtists(items)
        assertEquals(listOf("brakence", "ISSBROKIE", "MAGSCYTHE", "Quadeca"), artists.map { it.name })
        val quadeca = artists.first { it.name == "Quadeca" }
        assertEquals(2, quadeca.trackCount)
        assertEquals(2, quadeca.albumCount)
        val brakence = artists.first { it.name == "brakence" }
        assertEquals(1, brakence.trackCount)
    }

    @Test
    fun filtersSubfoldersRecursivelyWithoutPrefixCollision() {
        val items = listOf(
            track(1, "Root", folder = "/storage/emulated/0/Music"),
            track(2, "Nested", folder = "/storage/emulated/0/Music/FLAC/2026"),
            track(3, "Sibling", folder = "/storage/emulated/0/Music2"),
            track(4, "Other", folder = "/storage/emulated/0/Downloads"),
        )
        val blacklisted = LibraryFilter.filterTracks(
            tracks = items,
            skipShortClips = false,
            excludedFolders = setOf("/storage/emulated/0/Music/"),
            folderFilterMode = FolderFilterMode.BLACKLIST,
        )
        assertEquals(listOf(3L, 4L), blacklisted.map { it.id })

        val whitelisted = LibraryFilter.filterTracks(
            tracks = items,
            skipShortClips = false,
            includedFolders = setOf("/storage/emulated/0/Music"),
            folderFilterMode = FolderFilterMode.WHITELIST,
        )
        assertEquals(listOf(1L, 2L), whitelisted.map { it.id })
    }

    @Test
    fun summarizesSelectedFoldersWithSubfolderCountsOnly() {
        val items = listOf(
            track(1, "A", folder = "/Music"),
            track(2, "B", folder = "/Music/Rock"),
            track(3, "C", folder = "/Music/Rock/Live"),
            track(4, "D", folder = "/Music/Jazz"),
            track(5, "E", folder = "/Music2"),
        )
        val summary = LibraryFilter.summarizeFolders(setOf("/Music", "/Empty"), items)
        assertEquals(2, summary.size)
        val empty = summary.first { it.path == "/Empty" }
        assertEquals(0, empty.trackCount)
        assertEquals(0, empty.subfolderCount)
        val music = summary.first { it.path == "/Music" }
        assertEquals(4, music.trackCount)
        assertEquals(3, music.subfolderCount)
    }

    @Test
    fun sortsTracksAlbumsAndArtistsInBothDirections() {
        val items = listOf(
            track(1, "Alpha", artist = "B", album = "Zed", durationMs = 100_000L, folder = "/Pop").copy(year = 2020, trackNumber = 2, filePath = "/Pop/a.mp3"),
            track(2, "Beta", artist = "A", album = "Air", durationMs = 300_000L, folder = "/Ambient").copy(year = 0, trackNumber = 0, filePath = "/Ambient/b.flac"),
            track(3, "Gamma", artist = "A", album = "Air", durationMs = 200_000L, folder = "/Ambient").copy(year = 2025, trackNumber = 1, filePath = "/Ambient/c.opus"),
        )
        assertEquals(listOf("Beta", "Gamma", "Alpha"), LibraryFilter.sortTracks(items, TrackSortOrder.DURATION, SortDirection.DESCENDING).map { it.title })
        assertEquals(listOf("Gamma", "Alpha", "Beta"), LibraryFilter.sortTracks(items, TrackSortOrder.YEAR, SortDirection.DESCENDING).map { it.title })
        assertEquals(listOf("Gamma", "Alpha", "Beta"), LibraryFilter.sortTracks(items, TrackSortOrder.TRACK_NUMBER, SortDirection.ASCENDING).map { it.title })
        assertEquals(listOf("Beta", "Alpha", "Gamma"), LibraryFilter.sortTracks(items, TrackSortOrder.FILE_TYPE, SortDirection.ASCENDING).map { it.title })
        assertEquals(listOf("Beta", "Gamma", "Alpha"), LibraryFilter.sortTracks(items, TrackSortOrder.FOLDER, SortDirection.ASCENDING).map { it.title })

        val albums = LibraryFilter.buildAlbums(items, AlbumSortOrder.TRACK_COUNT, SortDirection.DESCENDING)
        assertEquals(listOf("Air", "Zed"), albums.map { it.name })
        assertEquals(500_000L, albums.first().totalDurationMs)

        val artists = LibraryFilter.buildArtists(items, ArtistSortOrder.DURATION, SortDirection.DESCENDING)
        assertEquals(listOf("A", "B"), artists.map { it.name })
    }

    @Test
    fun normalizesLyricsSourceOrderWithoutDuplicatesOrMissingSources() {
        val custom = listOf(LyricsSource.LRCLIB, LyricsSource.LRCLIB, LyricsSource.UNISON)
        val normalized = LyricsSource.normalizeOrder(custom)
        assertEquals(LyricsSource.DEFAULT_ORDER.size, normalized.size)
        assertEquals(LyricsSource.LRCLIB, normalized[0])
        assertEquals(LyricsSource.UNISON, normalized[1])
        assertEquals(LyricsSource.DEFAULT_ORDER.toSet(), normalized.toSet())
    }
}
