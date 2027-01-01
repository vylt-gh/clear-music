package dev.clearmusic.core.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * SharedPreferences-backed reactive settings store matching Clear Browser's StateFlow pattern.
 */
class SettingsStore(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<MusicSettings> = _settings.asStateFlow()

    fun update(transform: (MusicSettings) -> MusicSettings) {
        synchronized(this) {
            val current = _settings.value
            val next = transform(current)
            if (next == current) return
            _settings.value = next
            save(next)
        }
    }

    fun saveBootVibrantSeed(seed: dev.clearmusic.core.theme.VibrantPaletteSeed?) {
        prefs.edit {
            if (seed == null) {
                remove(KEY_BOOT_SEED_PRIMARY)
                    .remove(KEY_BOOT_SEED_ACCENT)
                    .remove(KEY_BOOT_SEED_PALETTE)
            } else {
                putInt(KEY_BOOT_SEED_PRIMARY, seed.primaryArgb)
                    .putInt(KEY_BOOT_SEED_ACCENT, seed.accentArgb)
                    .putString(KEY_BOOT_SEED_PALETTE, seed.livingPalette.joinToString(","))
            }
        }
    }

    fun loadBootVibrantSeed(): dev.clearmusic.core.theme.VibrantPaletteSeed? {
        if (!prefs.contains(KEY_BOOT_SEED_PRIMARY)) return null
        val primary = prefs.getInt(KEY_BOOT_SEED_PRIMARY, 0)
        val accent = prefs.getInt(KEY_BOOT_SEED_ACCENT, primary)
        val rawPal = prefs.getString(KEY_BOOT_SEED_PALETTE, null).orEmpty()
        val palette = if (rawPal.isBlank()) {
            emptyList()
        } else {
            rawPal.split(',').mapNotNull { it.trim().toIntOrNull() }
        }
        return dev.clearmusic.core.theme.VibrantPaletteSeed(
            primaryArgb = primary,
            accentArgb = accent,
            livingPalette = palette,
        )
    }

    private fun load(): MusicSettings {
        val themeName = prefs.getString(KEY_APP_THEME, AppTheme.SYSTEM.name)
        val included = prefs.getStringSet(KEY_INCLUDED_FOLDERS, emptySet())?.toSet().orEmpty()
        val excluded = prefs.getStringSet(KEY_EXCLUDED_FOLDERS, emptySet())?.toSet().orEmpty()
        val savedModeName = prefs.getString(KEY_FOLDER_FILTER_MODE, null)
        val folderMode = FolderFilterMode.entries.firstOrNull { it.name == savedModeName }
            ?: if (included.isNotEmpty() && excluded.isEmpty()) FolderFilterMode.WHITELIST else FolderFilterMode.BLACKLIST

        val sortName = prefs.getString(KEY_SORT_ORDER, TrackSortOrder.TITLE.name)
        val trackSort = TrackSortOrder.entries.firstOrNull { it.name == sortName } ?: TrackSortOrder.TITLE
        val trackDirName = prefs.getString(KEY_TRACK_SORT_DIR, trackSort.defaultDirection.name)
        val trackDir = SortDirection.entries.firstOrNull { it.name == trackDirName } ?: trackSort.defaultDirection

        val albumSortName = prefs.getString(KEY_ALBUM_SORT_ORDER, AlbumSortOrder.NAME.name)
        val albumSort = AlbumSortOrder.entries.firstOrNull { it.name == albumSortName } ?: AlbumSortOrder.NAME
        val albumDirName = prefs.getString(KEY_ALBUM_SORT_DIR, albumSort.defaultDirection.name)
        val albumDir = SortDirection.entries.firstOrNull { it.name == albumDirName } ?: albumSort.defaultDirection

        val artistSortName = prefs.getString(KEY_ARTIST_SORT_ORDER, ArtistSortOrder.NAME.name)
        val artistSort = ArtistSortOrder.entries.firstOrNull { it.name == artistSortName } ?: ArtistSortOrder.NAME
        val artistDirName = prefs.getString(KEY_ARTIST_SORT_DIR, artistSort.defaultDirection.name)
        val artistDir = SortDirection.entries.firstOrNull { it.name == artistDirName } ?: artistSort.defaultDirection

        val rawOrder = prefs.getString(KEY_LYRICS_SOURCE_ORDER, null)
        val parsedOrder = rawOrder
            ?.split(',')
            ?.mapNotNull { token -> LyricsSource.entries.firstOrNull { it.name == token.trim() } }
            .orEmpty()
        val sourceOrder = LyricsSource.normalizeOrder(parsedOrder)

        val automixStyleName = prefs.getString(KEY_AUTOMIX_STYLE, AutomixStyle.BALANCED.name)
        val automixStyle = AutomixStyle.entries.firstOrNull { it.name == automixStyleName }
            ?: AutomixStyle.BALANCED
        val automixBeatEngineName = prefs.getString(KEY_AUTOMIX_BEAT_ENGINE, null)
        val automixBeatEngine = AutomixBeatEngine.entries.firstOrNull { it.name == automixBeatEngineName }
            ?: AutomixBeatEngine.SMALL

        return MusicSettings(
            onboardingCompleted = prefs.getBoolean(KEY_ONBOARDING_DONE, false),
            appTheme = AppTheme.entries.firstOrNull { it.name == themeName } ?: AppTheme.SYSTEM,
            liquidGlassBlur = prefs.getInt(KEY_GLASS_BLUR, 70).coerceIn(0, 100),
            curvedPillProgressEnabled = prefs.getBoolean(KEY_CURVED_PROGRESS, true),
            livingBackgroundEnabled = prefs.getBoolean(KEY_LIVING_BG, true),
            skipShortClips = prefs.getBoolean(KEY_SKIP_SHORT, true),
            minTrackDurationMs = prefs.getLong(KEY_MIN_DURATION, 30_000L).coerceAtLeast(0L),
            folderFilterMode = folderMode,
            excludedFolders = excluded,
            includedFolders = included,
            lrclibEnabled = prefs.getBoolean(KEY_LRCLIB_ENABLED, false),
            lyricsSourceOrder = sourceOrder,
            automixEnabled = prefs.getBoolean(KEY_AUTOMIX_ENABLED, false),
            automixStyle = automixStyle,
            automixMaxStretchPct = prefs.getInt(KEY_AUTOMIX_MAX_STRETCH, 7).coerceIn(3, 12),
            automixVocalGuardEnabled = prefs.getBoolean(KEY_AUTOMIX_VOCAL_GUARD, true),
            automixBeatEngine = automixBeatEngine,
            sortOrder = trackSort,
            trackSortDirection = trackDir,
            albumSortOrder = albumSort,
            albumSortDirection = albumDir,
            artistSortOrder = artistSort,
            artistSortDirection = artistDir,
        )
    }

    private fun save(s: MusicSettings) {
        prefs.edit {
            putBoolean(KEY_ONBOARDING_DONE, s.onboardingCompleted)
                .putString(KEY_APP_THEME, s.appTheme.name)
                .putInt(KEY_GLASS_BLUR, s.liquidGlassBlur)
                .putBoolean(KEY_CURVED_PROGRESS, s.curvedPillProgressEnabled)
                .putBoolean(KEY_LIVING_BG, s.livingBackgroundEnabled)
                .putBoolean(KEY_SKIP_SHORT, s.skipShortClips)
                .putLong(KEY_MIN_DURATION, s.minTrackDurationMs)
                .putString(KEY_FOLDER_FILTER_MODE, s.folderFilterMode.name)
                .putStringSet(KEY_EXCLUDED_FOLDERS, s.excludedFolders)
                .putStringSet(KEY_INCLUDED_FOLDERS, s.includedFolders)
                .putBoolean(KEY_LRCLIB_ENABLED, s.lrclibEnabled)
                .putString(
                    KEY_LYRICS_SOURCE_ORDER,
                    LyricsSource.normalizeOrder(s.lyricsSourceOrder).joinToString(",") { it.name },
                )
                .putBoolean(KEY_AUTOMIX_ENABLED, s.automixEnabled)
                .putString(KEY_AUTOMIX_STYLE, s.automixStyle.name)
                .putInt(KEY_AUTOMIX_MAX_STRETCH, s.automixMaxStretchPct.coerceIn(3, 12))
                .putBoolean(KEY_AUTOMIX_VOCAL_GUARD, s.automixVocalGuardEnabled)
                .putString(KEY_AUTOMIX_BEAT_ENGINE, s.automixBeatEngine.name)
                .putString(KEY_SORT_ORDER, s.sortOrder.name)
                .putString(KEY_TRACK_SORT_DIR, s.trackSortDirection.name)
                .putString(KEY_ALBUM_SORT_ORDER, s.albumSortOrder.name)
                .putString(KEY_ALBUM_SORT_DIR, s.albumSortDirection.name)
                .putString(KEY_ARTIST_SORT_ORDER, s.artistSortOrder.name)
                .putString(KEY_ARTIST_SORT_DIR, s.artistSortDirection.name)
        }
    }

    companion object {
        private const val PREFS_NAME = "clear_music_settings"
        private const val KEY_ONBOARDING_DONE = "onboarding_completed"
        private const val KEY_APP_THEME = "app_theme"
        private const val KEY_GLASS_BLUR = "liquid_glass_blur"
        private const val KEY_CURVED_PROGRESS = "curved_pill_progress_enabled"
        private const val KEY_LIVING_BG = "living_background_enabled"
        private const val KEY_SKIP_SHORT = "skip_short_clips"
        private const val KEY_MIN_DURATION = "min_track_duration_ms"
        private const val KEY_FOLDER_FILTER_MODE = "folder_filter_mode"
        private const val KEY_EXCLUDED_FOLDERS = "excluded_folders"
        private const val KEY_INCLUDED_FOLDERS = "included_folders"
        private const val KEY_LRCLIB_ENABLED = "lrclib_enabled"
        private const val KEY_LYRICS_SOURCE_ORDER = "lyrics_source_order"
        private const val KEY_AUTOMIX_ENABLED = "automix_enabled"
        private const val KEY_AUTOMIX_STYLE = "automix_style"
        private const val KEY_AUTOMIX_MAX_STRETCH = "automix_max_stretch_pct"
        private const val KEY_AUTOMIX_VOCAL_GUARD = "automix_vocal_guard_enabled"
        private const val KEY_AUTOMIX_BEAT_ENGINE = "automix_beat_engine"
        private const val KEY_SORT_ORDER = "sort_order"
        private const val KEY_TRACK_SORT_DIR = "track_sort_direction"
        private const val KEY_ALBUM_SORT_ORDER = "album_sort_order"
        private const val KEY_ALBUM_SORT_DIR = "album_sort_direction"
        private const val KEY_ARTIST_SORT_ORDER = "artist_sort_order"
        private const val KEY_ARTIST_SORT_DIR = "artist_sort_direction"
        private const val KEY_BOOT_SEED_PRIMARY = "boot_seed_primary"
        private const val KEY_BOOT_SEED_ACCENT = "boot_seed_accent"
        private const val KEY_BOOT_SEED_PALETTE = "boot_seed_palette"
    }
}
