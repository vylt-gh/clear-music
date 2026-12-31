package dev.clearmusic.core.data

import kotlinx.coroutines.flow.StateFlow

/**
 * Clean source abstraction so remote sources can be added in the future without touching UI/player.
 */
interface MusicRepository {
    val tracks: StateFlow<List<Track>>
    val albums: StateFlow<List<Album>>
    val artists: StateFlow<List<Artist>>
    val folders: StateFlow<List<MusicFolder>>
    val isScanning: StateFlow<Boolean>

    suspend fun rescan()
    fun tracksForAlbum(albumId: Long): List<Track>
    fun tracksForArtist(artistName: String): List<Track>
    fun albumsForArtist(artistName: String): List<Album>
    fun search(query: String): SearchResults
}
