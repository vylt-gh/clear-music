package dev.clearmusic.core.data

import android.content.ContentUris
import android.content.Context
import android.os.Build
import android.provider.MediaStore
import androidx.core.net.toUri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Local MediaStore music repository with atomic disk caching (`library_cache.json`) so cold
 * boot shows the full track list and restored paused track immediately before refreshing
 * silently from MediaStore.
 */
class LocalMediaStoreRepo(
    context: Context,
    private val settingsStore: SettingsStore,
) : MusicRepository {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val appContext = context.applicationContext
    private val cacheFile = File(appContext.filesDir, "library_cache.json")
    private val scanMutex = Mutex()
    private val stateLock = Any()
    private val hasCompletedLiveScan = AtomicBoolean(false)

    private val rawTracks = MutableStateFlow<List<Track>>(emptyList())

    private val _tracks = MutableStateFlow<List<Track>>(emptyList())
    override val tracks: StateFlow<List<Track>> = _tracks.asStateFlow()

    private val _albums = MutableStateFlow<List<Album>>(emptyList())
    override val albums: StateFlow<List<Album>> = _albums.asStateFlow()

    private val _artists = MutableStateFlow<List<Artist>>(emptyList())
    override val artists: StateFlow<List<Artist>> = _artists.asStateFlow()

    private val _folders = MutableStateFlow<List<MusicFolder>>(emptyList())
    override val folders: StateFlow<List<MusicFolder>> = _folders.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    override val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    init {
        scope.launch {
            val cached = loadCache()
            if (cached.isNotEmpty()) {
                synchronized(stateLock) {
                    if (!hasCompletedLiveScan.get() && rawTracks.value.isEmpty()) {
                        rawTracks.value = cached
                    }
                }
            }
        }
        scope.launch {
            val filterFlow = settingsStore.settings
                .map {
                    FilterKey(
                        skipShort = it.skipShortClips,
                        minDurationMs = it.minTrackDurationMs,
                        folderMode = it.folderFilterMode,
                        included = it.includedFolders,
                        excluded = it.excludedFolders,
                        trackSort = it.sortOrder,
                        trackDir = it.trackSortDirection,
                        albumSort = it.albumSortOrder,
                        albumDir = it.albumSortDirection,
                        artistSort = it.artistSortOrder,
                        artistDir = it.artistSortDirection,
                    )
                }
                .distinctUntilChanged()
            combine(rawTracks, filterFlow) { source, filter -> source to filter }
                .collect { (source, filter) ->
                    val activeFolders = when (filter.folderMode) {
                        FolderFilterMode.BLACKLIST -> filter.excluded
                        FolderFilterMode.WHITELIST -> filter.included
                    }
                    _folders.value = LibraryFilter.summarizeFolders(activeFolders, source)
                    recomputeDerived(source, filter)
                }
        }
    }

    override suspend fun rescan() {
        scanMutex.withLock {
            _isScanning.value = true
            try {
                val queried = withContext(Dispatchers.IO) { queryMediaStore() }
                if (queried != null) {
                    val shouldSave = synchronized(stateLock) {
                        val firstLiveScan = hasCompletedLiveScan.compareAndSet(false, true)
                        if (queried != rawTracks.value || (firstLiveScan && queried.isEmpty())) {
                            rawTracks.value = queried
                            true
                        } else {
                            false
                        }
                    }
                    if (shouldSave) {
                        withContext(Dispatchers.IO) { saveCache(queried) }
                    }
                }
            } finally {
                _isScanning.value = false
            }
        }
    }

    private fun recomputeDerived(source: List<Track>, filter: FilterKey) {
        val filtered = LibraryFilter.filterTracks(
            tracks = source,
            skipShortClips = filter.skipShort,
            minDurationMs = filter.minDurationMs,
            includedFolders = filter.included,
            excludedFolders = filter.excluded,
            folderFilterMode = filter.folderMode,
        )
        _tracks.value = LibraryFilter.sortTracks(filtered, filter.trackSort, filter.trackDir)
        _albums.value = LibraryFilter.buildAlbums(filtered, filter.albumSort, filter.albumDir)
        _artists.value = LibraryFilter.buildArtists(filtered, filter.artistSort, filter.artistDir)
    }

    override fun tracksForAlbum(albumId: Long): List<Track> =
        _tracks.value
            .filter { it.albumId == albumId }
            .sortedWith(
                compareBy<Track> { if (it.trackNumber > 0) it.trackNumber else Int.MAX_VALUE }
                    .thenBy { LibraryFilter.sortKey(it.title) },
            )

    override fun tracksForArtist(artistName: String): List<Track> =
        _tracks.value
            .filter { LibraryFilter.trackHasArtist(it, artistName) }
            .sortedWith(
                compareBy<Track> { LibraryFilter.sortKey(it.album) }
                    .thenBy { if (it.trackNumber > 0) it.trackNumber else Int.MAX_VALUE }
                    .thenBy { LibraryFilter.sortKey(it.title) },
            )

    override fun albumsForArtist(artistName: String): List<Album> =
        LibraryFilter.buildAlbums(_tracks.value.filter { LibraryFilter.trackHasArtist(it, artistName) })

    override fun search(query: String): SearchResults =
        LibraryFilter.search(query, _tracks.value, _albums.value, _artists.value)

    private fun loadCache(): List<Track> {
        val raw = AtomicJsonFile.readTextOrNull(cacheFile) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                Track(
                    id = o.optLong("id", 0L),
                    contentUri = o.optString("u"),
                    title = o.optString("t"),
                    artist = o.optString("ar"),
                    album = o.optString("al"),
                    albumId = o.optLong("aid", 0L),
                    albumArtUri = o.optString("art"),
                    durationMs = o.optLong("d", 0L),
                    trackNumber = o.optInt("n", 0),
                    year = o.optInt("y", 0),
                    dateAddedSec = o.optLong("da", 0L),
                    mimeType = o.optString("m"),
                    folderPath = o.optString("fp"),
                    filePath = o.optString("f"),
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun saveCache(tracks: List<Track>) {
        runCatching {
            val arr = JSONArray()
            for (t in tracks) {
                arr.put(
                    JSONObject()
                        .put("id", t.id)
                        .put("u", t.contentUri)
                        .put("t", t.title)
                        .put("ar", t.artist)
                        .put("al", t.album)
                        .put("aid", t.albumId)
                        .put("art", t.albumArtUri)
                        .put("d", t.durationMs)
                        .put("n", t.trackNumber)
                        .put("y", t.year)
                        .put("da", t.dateAddedSec)
                        .put("m", t.mimeType)
                        .put("fp", t.folderPath)
                        .put("f", t.filePath),
                )
            }
            AtomicJsonFile.write(cacheFile, arr.toString())
        }
    }

    private fun queryMediaStore(): List<Track>? {
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        }

        val projection = buildList {
            add(MediaStore.Audio.Media._ID)
            add(MediaStore.Audio.Media.TITLE)
            add(MediaStore.Audio.Media.ARTIST)
            add(MediaStore.Audio.Media.ALBUM)
            add(MediaStore.Audio.Media.ALBUM_ID)
            add(MediaStore.Audio.Media.DURATION)
            add(MediaStore.Audio.Media.TRACK)
            add(MediaStore.Audio.Media.YEAR)
            add(MediaStore.Audio.Media.DATE_ADDED)
            add(MediaStore.Audio.Media.MIME_TYPE)
            @Suppress("DEPRECATION")
            add(MediaStore.Audio.Media.DATA)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.Audio.Media.RELATIVE_PATH)
            }
        }.toTypedArray()

        val selection = buildString {
            append("${MediaStore.Audio.Media.IS_RINGTONE} = 0")
            append(" AND ${MediaStore.Audio.Media.IS_ALARM} = 0")
            append(" AND ${MediaStore.Audio.Media.IS_NOTIFICATION} = 0")
        }

        val results = ArrayList<Track>()
        val albumArtBase = "content://media/external/audio/albumart".toUri()

        try {
            val cursor = appContext.contentResolver.query(
                collection,
                projection,
                selection,
                null,
                "${MediaStore.Audio.Media.TITLE} ASC",
            ) ?: return null
            cursor.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val albumCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                val albumIdCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
                val durCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val trackCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TRACK)
                val yearCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.YEAR)
                val addedCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
                val mimeCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.MIME_TYPE)
                @Suppress("DEPRECATION")
                val dataCol = c.getColumnIndex(MediaStore.Audio.Media.DATA)
                val relCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    c.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH)
                } else {
                    -1
                }

                while (c.moveToNext()) {
                    val id = c.getLong(idCol)
                    val title = c.getString(titleCol)?.trim().orEmpty()
                    val artistRaw = c.getString(artistCol)?.trim().orEmpty()
                    val artist = if (artistRaw.isBlank() || artistRaw == "<unknown>") "Unknown Artist" else artistRaw
                    val albumRaw = c.getString(albumCol)?.trim().orEmpty()
                    val album = if (albumRaw.isBlank() || albumRaw == "<unknown>") "Unknown Album" else albumRaw
                    val albumId = c.getLong(albumIdCol)
                    val durationMs = c.getLong(durCol).coerceAtLeast(0L)
                    val trackNum = c.getInt(trackCol)
                    val year = c.getInt(yearCol)
                    val dateAdded = c.getLong(addedCol)
                    val mimeType = c.getString(mimeCol).orEmpty()
                    val filePath = if (dataCol >= 0) c.getString(dataCol).orEmpty() else ""
                    val relPath = if (relCol >= 0) c.getString(relCol).orEmpty() else ""

                    val folderPath = when {
                        filePath.isNotBlank() -> File(filePath).parent.orEmpty()
                        relPath.isNotBlank() -> {
                            @Suppress("DEPRECATION")
                            val root = android.os.Environment.getExternalStorageDirectory().absolutePath.trimEnd('/')
                            "$root/${relPath.trim('/')}"
                        }
                        else -> ""
                    }

                    val contentUri = ContentUris.withAppendedId(collection, id).toString()
                    val albumArtUri = if (albumId > 0L) {
                        ContentUris.withAppendedId(albumArtBase, albumId).toString()
                    } else {
                        ""
                    }

                    val displayTitle = title.ifBlank {
                        filePath.substringAfterLast('/').substringBeforeLast('.').ifBlank { "Track $id" }
                    }

                    results.add(
                        Track(
                            id = id,
                            contentUri = contentUri,
                            title = displayTitle,
                            artist = artist,
                            album = album,
                            albumId = albumId,
                            albumArtUri = albumArtUri,
                            durationMs = durationMs,
                            trackNumber = trackNum,
                            year = year,
                            dateAddedSec = dateAdded,
                            mimeType = mimeType,
                            folderPath = LibraryFilter.normalizeFolder(folderPath),
                            filePath = filePath,
                        ),
                    )
                }
            }
            return results
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            // Preserve existing cache on transient permission/Binder/OEM query failures.
            return null
        }
    }

    private data class FilterKey(
        val skipShort: Boolean,
        val minDurationMs: Long,
        val folderMode: FolderFilterMode,
        val included: Set<String>,
        val excluded: Set<String>,
        val trackSort: TrackSortOrder,
        val trackDir: SortDirection,
        val albumSort: AlbumSortOrder,
        val albumDir: SortDirection,
        val artistSort: ArtistSortOrder,
        val artistDir: SortDirection,
    )
}
