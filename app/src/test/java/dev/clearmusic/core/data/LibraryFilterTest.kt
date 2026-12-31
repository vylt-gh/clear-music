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
}
