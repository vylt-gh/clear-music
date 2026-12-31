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
                remove(KEY_BOOT_SEED_PRIMARY).remove(KEY_BOOT_SEED_ACCENT)
            } else {
                putInt(KEY_BOOT_SEED_PRIMARY, seed.primaryArgb)
                    .putInt(KEY_BOOT_SEED_ACCENT, seed.accentArgb)
            }
        }
    }

    fun loadBootVibrantSeed(): dev.clearmusic.core.theme.VibrantPaletteSeed? {
        if (!prefs.contains(KEY_BOOT_SEED_PRIMARY)) return null
        val primary = prefs.getInt(KEY_BOOT_SEED_PRIMARY, 0)
        val accent = prefs.getInt(KEY_BOOT_SEED_ACCENT, primary)
        return dev.clearmusic.core.theme.VibrantPaletteSeed(primaryArgb = primary, accentArgb = accent)
    }

    private fun load(): MusicSettings {
        val themeName = prefs.getString(KEY_APP_THEME, AppTheme.SYSTEM.name)
        val sortName = prefs.getString(KEY_SORT_ORDER, TrackSortOrder.TITLE.name)
        return MusicSettings(
            onboardingCompleted = prefs.getBoolean(KEY_ONBOARDING_DONE, false),
            appTheme = AppTheme.entries.firstOrNull { it.name == themeName } ?: AppTheme.SYSTEM,
            liquidGlassBlur = prefs.getInt(KEY_GLASS_BLUR, 70).coerceIn(0, 100),
            curvedPillProgressEnabled = prefs.getBoolean(KEY_CURVED_PROGRESS, true),
            livingBackgroundEnabled = prefs.getBoolean(KEY_LIVING_BG, true),
            skipShortClips = prefs.getBoolean(KEY_SKIP_SHORT, true),
            minTrackDurationMs = prefs.getLong(KEY_MIN_DURATION, 30_000L).coerceAtLeast(0L),
            excludedFolders = prefs.getStringSet(KEY_EXCLUDED_FOLDERS, emptySet())?.toSet().orEmpty(),
            includedFolders = prefs.getStringSet(KEY_INCLUDED_FOLDERS, emptySet())?.toSet().orEmpty(),
            lrclibEnabled = prefs.getBoolean(KEY_LRCLIB_ENABLED, false),
            sortOrder = TrackSortOrder.entries.firstOrNull { it.name == sortName } ?: TrackSortOrder.TITLE,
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
                .putStringSet(KEY_EXCLUDED_FOLDERS, s.excludedFolders)
                .putStringSet(KEY_INCLUDED_FOLDERS, s.includedFolders)
                .putBoolean(KEY_LRCLIB_ENABLED, s.lrclibEnabled)
                .putString(KEY_SORT_ORDER, s.sortOrder.name)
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
        private const val KEY_EXCLUDED_FOLDERS = "excluded_folders"
        private const val KEY_INCLUDED_FOLDERS = "included_folders"
        private const val KEY_LRCLIB_ENABLED = "lrclib_enabled"
        private const val KEY_SORT_ORDER = "sort_order"
        private const val KEY_BOOT_SEED_PRIMARY = "boot_seed_primary"
        private const val KEY_BOOT_SEED_ACCENT = "boot_seed_accent"
    }
}
