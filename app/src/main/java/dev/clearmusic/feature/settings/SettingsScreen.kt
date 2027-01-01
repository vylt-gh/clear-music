package dev.clearmusic.feature.settings

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOff
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import dev.clearmusic.BuildConfig
import dev.clearmusic.core.automix.AutomixUiState
import dev.clearmusic.core.automix.ModelPackId
import dev.clearmusic.core.automix.PackDownloadState
import dev.clearmusic.core.data.AppTheme
import dev.clearmusic.core.data.AutomixBeatEngine
import dev.clearmusic.core.data.AutomixStyle
import dev.clearmusic.core.data.FolderFilterMode
import dev.clearmusic.core.data.FolderUriResolver
import dev.clearmusic.core.data.LibraryFilter
import dev.clearmusic.core.data.LyricsSource
import dev.clearmusic.core.data.MusicFolder
import dev.clearmusic.core.data.MusicSettings
import dev.clearmusic.feature.common.BOTTOM_PILL_CLEARANCE
import dev.clearmusic.feature.common.FloatingGradientHeader
import dev.clearmusic.feature.common.gradientHeaderTopPadding
import dev.clearmusic.feature.common.topEdgeFade
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    settings: MusicSettings,
    folders: List<MusicFolder>,
    automixUiState: AutomixUiState,
    automixModelStates: Map<ModelPackId, PackDownloadState>,
    automixCachedTracks: Int,
    automixCacheBytes: Long,
    totalTrackCount: Int,
    onUpdateSettings: ((MusicSettings) -> MusicSettings) -> Unit,
    onRescanLibrary: () -> Unit,
    onClearLyricsCache: () -> Unit,
    onDownloadModelPack: (ModelPackId) -> Unit,
    onDownloadAllModels: () -> Unit,
    onCancelModelDownload: (ModelPackId) -> Unit,
    onDeleteModelPack: (ModelPackId) -> Unit,
    onAnalyzeLibrary: () -> Unit,
    onCancelAnalyzeLibrary: () -> Unit,
    onClearAutomixCache: () -> Unit,
    onRerunOnboarding: () -> Unit,
) {
    val context = LocalContext.current
    var showFolderPicker by rememberSaveable { mutableStateOf(false) }
    var showLyricsPriority by rememberSaveable { mutableStateOf(false) }
    var showAutomixModels by rememberSaveable { mutableStateOf(false) }
    var folderPickerError by rememberSaveable { mutableStateOf<String?>(null) }

    val documentTreeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val resolved = FolderUriResolver.resolveTreeUri(context, uri)
        if (resolved.isNullOrBlank()) {
            folderPickerError = "That folder location isn't supported. Choose a folder from internal storage or SD card."
            return@rememberLauncherForActivityResult
        }
        folderPickerError = null
        val normalized = LibraryFilter.normalizeFolder(resolved)
        onUpdateSettings { cur ->
            when (cur.folderFilterMode) {
                FolderFilterMode.BLACKLIST -> cur.copy(excludedFolders = cur.excludedFolders + normalized)
                FolderFilterMode.WHITELIST -> cur.copy(includedFolders = cur.includedFolders + normalized)
            }
        }
    }

    if (showFolderPicker) {
        FolderFilterSheet(
            mode = settings.folderFilterMode,
            folders = folders,
            errorText = folderPickerError,
            onModeChange = { nextMode ->
                folderPickerError = null
                onUpdateSettings { it.copy(folderFilterMode = nextMode) }
            },
            onAddFolder = {
                folderPickerError = null
                documentTreeLauncher.launch(null)
            },
            onRemoveFolder = { path ->
                onUpdateSettings { cur ->
                    when (cur.folderFilterMode) {
                        FolderFilterMode.BLACKLIST -> cur.copy(excludedFolders = cur.excludedFolders - path)
                        FolderFilterMode.WHITELIST -> cur.copy(includedFolders = cur.includedFolders - path)
                    }
                }
            },
            onClearAll = {
                folderPickerError = null
                onUpdateSettings { cur ->
                    when (cur.folderFilterMode) {
                        FolderFilterMode.BLACKLIST -> cur.copy(excludedFolders = emptySet())
                        FolderFilterMode.WHITELIST -> cur.copy(includedFolders = emptySet())
                    }
                }
            },
            onDismiss = {
                folderPickerError = null
                showFolderPicker = false
            },
        )
    }

    if (showLyricsPriority) {
        LyricsPrioritySheet(
            currentOrder = settings.lyricsSourceOrder,
            onlineEnabled = settings.lrclibEnabled,
            onOrderChange = { nextOrder ->
                onUpdateSettings { it.copy(lyricsSourceOrder = nextOrder) }
            },
            onDismiss = { showLyricsPriority = false },
        )
    }

    if (showAutomixModels) {
        AutomixModelsSheet(
            modelStates = automixModelStates,
            automixUiState = automixUiState,
            cachedTracks = automixCachedTracks,
            cacheBytes = automixCacheBytes,
            totalTrackCount = totalTrackCount,
            onDownloadPack = onDownloadModelPack,
            onDownloadAll = onDownloadAllModels,
            onCancelDownload = onCancelModelDownload,
            onDeletePack = onDeleteModelPack,
            onAnalyzeLibrary = onAnalyzeLibrary,
            onCancelAnalyzeLibrary = onCancelAnalyzeLibrary,
            onClearCache = onClearAutomixCache,
            onDismiss = { showAutomixModels = false },
        )
    }

    val topPad = gradientHeaderTopPadding(extra = 96.dp)
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    var blurDraft by remember(settings.liquidGlassBlur) { mutableFloatStateOf(settings.liquidGlassBlur.toFloat()) }
    var stretchDraft by remember(settings.automixMaxStretchPct) { mutableFloatStateOf(settings.automixMaxStretchPct.toFloat()) }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .topEdgeFade(headerBottom = topPad),
            contentPadding = PaddingValues(
                start = 18.dp,
                end = 18.dp,
                top = topPad,
                bottom = BOTTOM_PILL_CLEARANCE + navBottom,
            ),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                SettingsCard(title = "Appearance") {
                    Text("Theme", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Spacer(modifier = Modifier.height(6.dp))
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        AppTheme.entries.forEachIndexed { idx, mode ->
                            SegmentedButton(
                                selected = settings.appTheme == mode,
                                onClick = { onUpdateSettings { it.copy(appTheme = mode) } },
                                shape = SegmentedButtonDefaults.itemShape(idx, AppTheme.entries.size),
                                colors = SegmentedButtonDefaults.colors(
                                    activeContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.20f),
                                    activeContentColor = MaterialTheme.colorScheme.onSurface,
                                    inactiveContainerColor = Color.Transparent,
                                    inactiveContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                ),
                                icon = {},
                            ) {
                                Text(
                                    text = when (mode) {
                                        AppTheme.SYSTEM -> "System"
                                        AppTheme.DARK -> "Dark"
                                        AppTheme.LIGHT -> "Light"
                                    },
                                    fontSize = 13.5.sp,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }

                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        Spacer(modifier = Modifier.height(14.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("Blur", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            Text("${blurDraft.roundToInt()}%", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Slider(
                            value = blurDraft,
                            onValueChange = { blurDraft = it },
                            onValueChangeFinished = {
                                val next = blurDraft.roundToInt()
                                onUpdateSettings { it.copy(liquidGlassBlur = next) }
                            },
                            valueRange = 0f..100f,
                        )
                    } else {
                        Spacer(modifier = Modifier.height(8.dp))
                    }

                    ToggleRow(
                        title = "Curved pill progress bar",
                        subtitle = null,
                        checked = settings.curvedPillProgressEnabled,
                        onCheckedChange = { enabled -> onUpdateSettings { it.copy(curvedPillProgressEnabled = enabled) } },
                    )

                    ToggleRow(
                        title = "Living background",
                        subtitle = null,
                        checked = settings.livingBackgroundEnabled,
                        onCheckedChange = { enabled -> onUpdateSettings { it.copy(livingBackgroundEnabled = enabled) } },
                    )
                }
            }

            item {
                SettingsCard(title = "Automix") {
                    val beatInstalled = automixModelStates[ModelPackId.BEAT_THIS_SMALL] is PackDownloadState.Installed ||
                        automixModelStates[ModelPackId.BEAT_THIS_FAST] is PackDownloadState.Installed
                    val selectedBeatInstalled = when (settings.automixBeatEngine) {
                        AutomixBeatEngine.SMALL -> automixModelStates[ModelPackId.BEAT_THIS_SMALL] is PackDownloadState.Installed
                        AutomixBeatEngine.FAST -> automixModelStates[ModelPackId.BEAT_THIS_FAST] is PackDownloadState.Installed
                    }
                    val vocalInstalled = automixModelStates[ModelPackId.VOCAL_GUARD_UMX] is PackDownloadState.Installed

                    ToggleRow(
                        title = "AI Automix",
                        subtitle = "Beat-matched transitions with Rubber Band R3 & bass-swap EQ",
                        checked = settings.automixEnabled,
                        onCheckedChange = { enabled -> onUpdateSettings { it.copy(automixEnabled = enabled) } },
                    )

                    if (settings.automixEnabled) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Text("Transition style", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        Spacer(modifier = Modifier.height(6.dp))
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            AutomixStyle.entries.forEachIndexed { idx, style ->
                                SegmentedButton(
                                    selected = settings.automixStyle == style,
                                    onClick = { onUpdateSettings { it.copy(automixStyle = style) } },
                                    shape = SegmentedButtonDefaults.itemShape(idx, AutomixStyle.entries.size),
                                    colors = SegmentedButtonDefaults.colors(
                                        activeContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.20f),
                                        activeContentColor = MaterialTheme.colorScheme.onSurface,
                                        inactiveContainerColor = Color.Transparent,
                                        inactiveContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    ),
                                    icon = {},
                                ) {
                                    Text(
                                        text = style.displayName,
                                        fontSize = 13.sp,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(12.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("Max tempo match", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            Text(
                                text = "±${stretchDraft.roundToInt()}%",
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Slider(
                            value = stretchDraft,
                            onValueChange = { stretchDraft = it },
                            onValueChangeFinished = {
                                val next = stretchDraft.roundToInt().coerceIn(3, 12)
                                onUpdateSettings { it.copy(automixMaxStretchPct = next) }
                            },
                            valueRange = 3f..12f,
                            steps = 8,
                        )

                        ToggleRow(
                            title = "Vocal-clash guard",
                            subtitle = if (vocalInstalled) {
                                "Avoids overlapping lead vocals via Open-Unmix HQ"
                            } else {
                                "Open AI models below to download Vocal Guard"
                            },
                            checked = settings.automixVocalGuardEnabled && vocalInstalled,
                            enabled = vocalInstalled,
                            onCheckedChange = { enabled ->
                                if (vocalInstalled) onUpdateSettings { it.copy(automixVocalGuardEnabled = enabled) }
                            },
                        )

                        Spacer(modifier = Modifier.height(6.dp))
                        Text("Beat model", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        Spacer(modifier = Modifier.height(6.dp))
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            val engines = listOf(
                                AutomixBeatEngine.SMALL to "Small · 15 MB",
                                AutomixBeatEngine.FAST to "Fast · 87 MB",
                            )
                            engines.forEachIndexed { idx, (engine, label) ->
                                SegmentedButton(
                                    selected = settings.automixBeatEngine == engine,
                                    onClick = { onUpdateSettings { it.copy(automixBeatEngine = engine) } },
                                    shape = SegmentedButtonDefaults.itemShape(idx, engines.size),
                                    colors = SegmentedButtonDefaults.colors(
                                        activeContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.20f),
                                        activeContentColor = MaterialTheme.colorScheme.onSurface,
                                        inactiveContainerColor = Color.Transparent,
                                        inactiveContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    ),
                                    icon = {},
                                ) {
                                    Text(
                                        text = label,
                                        fontSize = 12.5.sp,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }

                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                    val selectedPack = if (settings.automixBeatEngine == AutomixBeatEngine.SMALL) {
                        ModelPackId.BEAT_THIS_SMALL
                    } else {
                        ModelPackId.BEAT_THIS_FAST
                    }
                    val selectedSizeMb = selectedPack.totalSizeBytes / 1_000_000.0
                    val activeDownload = automixModelStates.values.filterIsInstance<PackDownloadState.Downloading>().firstOrNull()
                    val activeError = automixModelStates.values.filterIsInstance<PackDownloadState.Error>().firstOrNull()
                    val modelStatusSummary = when {
                        automixUiState.libraryAnalyzing ->
                            "Analyzing library (${automixUiState.libraryProgressDone}/${automixUiState.libraryProgressTotal})…"
                        activeDownload != null ->
                            "Downloading models (${(activeDownload.progress * 100f).roundToInt()}%)…"
                        activeError != null ->
                            "Model download failed — tap to retry"
                        !beatInstalled -> String.format(Locale.US, "Tap to download AI beat model (%.1f MB)", selectedSizeMb)
                        !selectedBeatInstalled -> String.format(Locale.US, "Tap to download %s beat model (%.1f MB)", settings.automixBeatEngine.name.lowercase(), selectedSizeMb)
                        vocalInstalled -> "All models ready · $automixCachedTracks tracks cached"
                        else -> "Beat model ready · $automixCachedTracks tracks cached"
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { showAutomixModels = true }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "AI models & library cache",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = modelStatusSummary,
                                fontSize = 12.5.sp,
                                color = if (!beatInstalled && settings.automixEnabled) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Icon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = "Manage Automix AI models",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            item {
                SettingsCard(title = "Library") {
                    ToggleRow(
                        title = "Skip short clips",
                        subtitle = "Under 30 seconds",
                        checked = settings.skipShortClips,
                        onCheckedChange = { enabled -> onUpdateSettings { it.copy(skipShortClips = enabled) } },
                    )
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        FilledTonalButton(
                            onClick = { showFolderPicker = true },
                            modifier = Modifier.weight(1f),
                        ) {
                            val activeCount = when (settings.folderFilterMode) {
                                FolderFilterMode.BLACKLIST -> settings.excludedFolders.size
                                FolderFilterMode.WHITELIST -> settings.includedFolders.size
                            }
                            val label = when {
                                activeCount == 0 -> "Folders"
                                settings.folderFilterMode == FolderFilterMode.BLACKLIST -> "Folders ($activeCount hidden)"
                                else -> "Folders ($activeCount allowed)"
                            }
                            Text(
                                text = label,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        FilledTonalButton(
                            onClick = onRescanLibrary,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Rescan")
                        }
                    }
                }
            }

            item {
                SettingsCard(title = "Lyrics") {
                    ToggleRow(
                        title = "Online lyrics",
                        subtitle = "Binimum/lrc.red, Unison, LRCLIB, KuGou, NetEase",
                        checked = settings.lrclibEnabled,
                        onCheckedChange = { enabled -> onUpdateSettings { it.copy(lrclibEnabled = enabled) } },
                    )
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                    val topSummary = LyricsSource.normalizeOrder(settings.lyricsSourceOrder)
                        .take(3)
                        .joinToString(" → ") { it.displayName.substringBefore(" /") }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { showLyricsPriority = true }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Source priority",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = "$topSummary…",
                                fontSize = 12.5.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Icon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = "Configure source priority",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    TextButton(onClick = onClearLyricsCache) {
                        Text("Clear cache")
                    }
                }
            }

            item {
                SettingsCard(title = "About") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column {
                            Text("Clear Music", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                            Text(
                                text = "v${BuildConfig.VERSION_NAME}",
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(onClick = onRerunOnboarding) {
                            Text("Onboarding")
                        }
                    }
                }
            }
        }

        FloatingGradientHeader(
            title = "Settings",
            modifier = Modifier.align(Alignment.TopCenter),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FolderFilterSheet(
    mode: FolderFilterMode,
    folders: List<MusicFolder>,
    errorText: String?,
    onModeChange: (FolderFilterMode) -> Unit,
    onAddFolder: () -> Unit,
    onRemoveFolder: (String) -> Unit,
    onClearAll: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Folders", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                if (folders.isNotEmpty()) {
                    TextButton(onClick = onClearAll) {
                        Text("Clear all")
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                val modes = listOf(
                    FolderFilterMode.BLACKLIST to "Blacklist",
                    FolderFilterMode.WHITELIST to "Whitelist",
                )
                modes.forEachIndexed { idx, (m, label) ->
                    SegmentedButton(
                        selected = mode == m,
                        onClick = { onModeChange(m) },
                        shape = SegmentedButtonDefaults.itemShape(idx, modes.size),
                        colors = SegmentedButtonDefaults.colors(
                            activeContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.20f),
                            activeContentColor = MaterialTheme.colorScheme.onSurface,
                            inactiveContainerColor = Color.Transparent,
                            inactiveContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        ),
                        icon = {},
                    ) {
                        Text(label, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = when (mode) {
                    FolderFilterMode.BLACKLIST -> "Selected folders and all their subfolders are hidden."
                    FolderFilterMode.WHITELIST -> "Only selected folders and all their subfolders are shown."
                },
                fontSize = 12.5.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (!errorText.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = errorText,
                    fontSize = 12.5.sp,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            if (folders.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.6f))
                        .padding(horizontal = 16.dp, vertical = 22.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = when (mode) {
                            FolderFilterMode.BLACKLIST -> "No excluded folders — all music is shown."
                            FolderFilterMode.WHITELIST -> "No allowed folders yet — all music is shown until you add one."
                        },
                        fontSize = 13.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(items = folders, key = { it.path }) { folder ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.72f))
                                .padding(start = 12.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = if (mode == FolderFilterMode.BLACKLIST) {
                                        Icons.Rounded.FolderOff
                                    } else {
                                        Icons.Rounded.Folder
                                    },
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = folder.displayName,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val trackLabel = if (folder.trackCount == 1) "1 track" else "${folder.trackCount} tracks"
                                val countSummary = when {
                                    folder.subfolderCount == 1 -> "$trackLabel · 1 subfolder"
                                    folder.subfolderCount > 1 -> "$trackLabel · ${folder.subfolderCount} subfolders"
                                    else -> trackLabel
                                }
                                Text(
                                    text = countSummary,
                                    fontSize = 12.5.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            IconButton(
                                onClick = { onRemoveFolder(folder.path) },
                                modifier = Modifier.size(48.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "Remove ${folder.displayName}",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            FilledTonalButton(
                onClick = onAddFolder,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
                shape = RoundedCornerShape(16.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = null,
                    modifier = Modifier.size(19.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (mode == FolderFilterMode.BLACKLIST) "Exclude folder" else "Allow folder",
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            Spacer(modifier = Modifier.height(20.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LyricsPrioritySheet(
    currentOrder: List<LyricsSource>,
    onlineEnabled: Boolean,
    onOrderChange: (List<LyricsSource>) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val rowHeightDp = 56.dp
    val rowGapDp = 6.dp
    val defaultRowHeightPx = with(density) { rowHeightDp.toPx() }
    val rowGapPx = with(density) { rowGapDp.toPx() }
    var measuredRowHeightPx by remember { mutableIntStateOf(0) }
    val rowStepPx = (if (measuredRowHeightPx > 0) measuredRowHeightPx.toFloat() else defaultRowHeightPx) + rowGapPx

    val draftOrder = remember {
        mutableStateListOf<LyricsSource>().apply {
            addAll(LyricsSource.normalizeOrder(currentOrder))
        }
    }
    var draggedSource by remember { mutableStateOf<LyricsSource?>(null) }
    var preDragOrder by remember { mutableStateOf<List<LyricsSource>>(emptyList()) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(currentOrder, draggedSource) {
        if (draggedSource == null) {
            val normalized = LyricsSource.normalizeOrder(currentOrder)
            if (draftOrder.toList() != normalized) {
                draftOrder.clear()
                draftOrder.addAll(normalized)
            }
        }
    }

    val isDefault = draftOrder.toList() == LyricsSource.DEFAULT_ORDER

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState(), enabled = draggedSource == null)
                .padding(horizontal = 20.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Lyrics priority", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                if (!isDefault) {
                    TextButton(
                        onClick = {
                            draftOrder.clear()
                            draftOrder.addAll(LyricsSource.DEFAULT_ORDER)
                            onOrderChange(LyricsSource.DEFAULT_ORDER)
                        },
                    ) {
                        Text("Reset")
                    }
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            Text(
                text = if (onlineEnabled) {
                    "Drag handles to change lookup order. Top source wins when found."
                } else {
                    "Drag handles to reorder. Online sources are skipped until Online lyrics is turned on."
                },
                fontSize = 12.5.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(modifier = Modifier.height(14.dp))

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(rowGapDp),
            ) {
                draftOrder.forEachIndexed { index, source ->
                    key(source) {
                        val isDragging = draggedSource == source
                        val isDimmed = source.isOnline && !onlineEnabled
                        val scale by animateFloatAsState(
                            targetValue = if (isDragging) 1.025f else 1f,
                            animationSpec = tween(120),
                            label = "dragScale",
                        )
                        val rowBg by animateColorAsState(
                            targetValue = if (isDragging) {
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.92f)
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.72f)
                            },
                            animationSpec = tween(120),
                            label = "dragBg",
                        )

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = rowHeightDp)
                                .onSizeChanged { if (it.height > 0 && it.height != measuredRowHeightPx) measuredRowHeightPx = it.height }
                                .zIndex(if (isDragging) 1f else 0f)
                                .graphicsLayer {
                                    translationY = if (isDragging) dragOffsetY else 0f
                                    scaleX = scale
                                    scaleY = scale
                                }
                                .shadow(if (isDragging) 10.dp else 0.dp, RoundedCornerShape(16.dp))
                                .clip(RoundedCornerShape(16.dp))
                                .background(rowBg)
                                .alpha(if (isDimmed && !isDragging) 0.55f else 1f)
                                .padding(start = 4.dp, end = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .pointerInput(source, rowStepPx) {
                                        var ownsDrag = false
                                        try {
                                            detectDragGestures(
                                                onDragStart = {
                                                    if (draggedSource != null) return@detectDragGestures
                                                    ownsDrag = true
                                                    preDragOrder = draftOrder.toList()
                                                    draggedSource = source
                                                    dragOffsetY = 0f
                                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                                },
                                                onDragEnd = {
                                                    if (!ownsDrag) return@detectDragGestures
                                                    ownsDrag = false
                                                    val committed = draftOrder.toList()
                                                    draggedSource = null
                                                    preDragOrder = emptyList()
                                                    dragOffsetY = 0f
                                                    onOrderChange(committed)
                                                },
                                                onDragCancel = {
                                                    if (!ownsDrag) return@detectDragGestures
                                                    ownsDrag = false
                                                    if (preDragOrder.isNotEmpty()) {
                                                        draftOrder.clear()
                                                        draftOrder.addAll(preDragOrder)
                                                    }
                                                    draggedSource = null
                                                    preDragOrder = emptyList()
                                                    dragOffsetY = 0f
                                                },
                                                onDrag = { change, dragAmount ->
                                                    if (!ownsDrag || draggedSource != source) return@detectDragGestures
                                                    change.consume()
                                                    dragOffsetY += dragAmount.y
                                                    var curIdx = draftOrder.indexOf(source)
                                                    if (curIdx < 0) return@detectDragGestures
                                                    while (dragOffsetY > rowStepPx * 0.5f && curIdx < draftOrder.lastIndex) {
                                                        val next = draftOrder[curIdx + 1]
                                                        draftOrder[curIdx + 1] = source
                                                        draftOrder[curIdx] = next
                                                        curIdx += 1
                                                        dragOffsetY -= rowStepPx
                                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    }
                                                    while (dragOffsetY < -rowStepPx * 0.5f && curIdx > 0) {
                                                        val prev = draftOrder[curIdx - 1]
                                                        draftOrder[curIdx - 1] = source
                                                        draftOrder[curIdx] = prev
                                                        curIdx -= 1
                                                        dragOffsetY += rowStepPx
                                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    }
                                                    if (curIdx == 0) dragOffsetY = dragOffsetY.coerceAtLeast(-rowStepPx * 0.2f)
                                                    if (curIdx == draftOrder.lastIndex) dragOffsetY = dragOffsetY.coerceAtMost(rowStepPx * 0.2f)
                                                },
                                            )
                                        } finally {
                                            if (ownsDrag && draggedSource == source) {
                                                if (preDragOrder.isNotEmpty()) {
                                                    draftOrder.clear()
                                                    draftOrder.addAll(preDragOrder)
                                                }
                                                draggedSource = null
                                                preDragOrder = emptyList()
                                                dragOffsetY = 0f
                                            }
                                        }
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.DragHandle,
                                    contentDescription = "Reorder ${source.displayName}",
                                    tint = if (isDragging) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                )
                            }

                            Box(
                                modifier = Modifier
                                    .size(24.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "${index + 1}",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }

                            Spacer(modifier = Modifier.width(12.dp))

                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = source.displayName,
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = source.formatHint,
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }

                            if (isDimmed) {
                                Text(
                                    text = "Off",
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                                        .padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(22.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AutomixModelsSheet(
    modelStates: Map<ModelPackId, PackDownloadState>,
    automixUiState: AutomixUiState,
    cachedTracks: Int,
    cacheBytes: Long,
    totalTrackCount: Int,
    onDownloadPack: (ModelPackId) -> Unit,
    onDownloadAll: () -> Unit,
    onCancelDownload: (ModelPackId) -> Unit,
    onDeletePack: (ModelPackId) -> Unit,
    onAnalyzeLibrary: () -> Unit,
    onCancelAnalyzeLibrary: () -> Unit,
    onClearCache: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val anyMissing = listOf(ModelPackId.BEAT_THIS_SMALL, ModelPackId.VOCAL_GUARD_UMX)
        .any { modelStates[it] !is PackDownloadState.Installed && modelStates[it] !is PackDownloadState.Downloading }
    val beatInstalled = modelStates[ModelPackId.BEAT_THIS_SMALL] is PackDownloadState.Installed ||
        modelStates[ModelPackId.BEAT_THIS_FAST] is PackDownloadState.Installed

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Automix AI models", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                if (anyMissing) {
                    TextButton(onClick = onDownloadAll) {
                        Text("Download all")
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Models are downloaded on demand and run 100% locally. Analysis runs once per track and is cached permanently.",
                fontSize = 12.5.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(modifier = Modifier.height(14.dp))

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ModelPackId.entries.forEach { pack ->
                    val state = modelStates[pack] ?: PackDownloadState.NotInstalled
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.72f))
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = pack.title,
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = pack.subtitle,
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            when (state) {
                                PackDownloadState.NotInstalled -> {
                                    IconButton(onClick = { onDownloadPack(pack) }) {
                                        Icon(
                                            imageVector = Icons.Rounded.Download,
                                            contentDescription = "Download ${pack.title}",
                                            tint = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                }
                                is PackDownloadState.Downloading -> {
                                    IconButton(onClick = { onCancelDownload(pack) }) {
                                        Icon(
                                            imageVector = Icons.Rounded.Close,
                                            contentDescription = "Cancel download",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                PackDownloadState.Installed -> {
                                    IconButton(
                                        onClick = { onDeletePack(pack) },
                                        enabled = !automixUiState.libraryAnalyzing,
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.DeleteOutline,
                                            contentDescription = "Delete ${pack.title}",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                is PackDownloadState.Error -> {
                                    TextButton(onClick = { onDownloadPack(pack) }) {
                                        Text("Retry")
                                    }
                                }
                            }
                        }

                        when (state) {
                            is PackDownloadState.Downloading -> {
                                Spacer(modifier = Modifier.height(8.dp))
                                LinearProgressIndicator(
                                    progress = { state.progress.coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                val doneMb = state.bytesDone / 1_000_000.0
                                val totMb = state.bytesTotal / 1_000_000.0
                                Text(
                                    text = String.format(Locale.US, "%.1f / %.1f MB", doneMb, totMb),
                                    fontSize = 11.5.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            PackDownloadState.Installed -> {
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "Installed & verified",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            is PackDownloadState.Error -> {
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = state.message,
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                            PackDownloadState.NotInstalled -> Unit
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
            Spacer(modifier = Modifier.height(14.dp))

            Text("Library analysis cache", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Spacer(modifier = Modifier.height(4.dp))
            val cacheMb = cacheBytes / 1_000_000.0
            val countText = if (cachedTracks <= totalTrackCount) {
                "$cachedTracks of $totalTrackCount tracks analyzed"
            } else {
                "$cachedTracks tracks cached ($totalTrackCount in library)"
            }
            Text(
                text = String.format(
                    Locale.US,
                    "%s (%.2f MB). Upcoming tracks analyze automatically; pre-analyzing makes shuffle instant.",
                    countText,
                    cacheMb,
                ),
                fontSize = 12.5.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (automixUiState.libraryAnalyzing) {
                Spacer(modifier = Modifier.height(10.dp))
                val frac = if (automixUiState.libraryProgressTotal > 0) {
                    automixUiState.libraryProgressDone.toFloat() / automixUiState.libraryProgressTotal.toFloat()
                } else {
                    0f
                }
                LinearProgressIndicator(
                    progress = { frac.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Analyzing ${automixUiState.libraryProgressDone} / ${automixUiState.libraryProgressTotal}…",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                FilledTonalButton(
                    onClick = if (automixUiState.libraryAnalyzing) onCancelAnalyzeLibrary else onAnalyzeLibrary,
                    enabled = automixUiState.libraryAnalyzing || (beatInstalled && totalTrackCount > 0),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (automixUiState.libraryAnalyzing) "Stop" else "Analyze library")
                }
                TextButton(
                    onClick = onClearCache,
                    enabled = cachedTracks > 0 && !automixUiState.libraryAnalyzing,
                ) {
                    Text("Clear cache")
                }
            }

            Spacer(modifier = Modifier.height(22.dp))
        }
    }
}

@Composable
private fun SettingsCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.85f))
            .padding(16.dp),
    ) {
        Text(
            text = title,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(bottom = 10.dp),
        )
        content()
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String?,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .alpha(if (enabled) 1f else 0.55f)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    fontSize = 12.5.sp,
                    lineHeight = 17.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}
