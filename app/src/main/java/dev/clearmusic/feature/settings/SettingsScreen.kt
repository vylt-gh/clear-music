package dev.clearmusic.feature.settings

import android.os.Build
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.clearmusic.BuildConfig
import dev.clearmusic.core.data.AppTheme
import dev.clearmusic.core.data.MusicFolder
import dev.clearmusic.core.data.MusicSettings
import dev.clearmusic.feature.common.BOTTOM_PILL_CLEARANCE
import dev.clearmusic.feature.common.FloatingGradientHeader
import dev.clearmusic.feature.common.gradientHeaderTopPadding
import dev.clearmusic.feature.common.topEdgeFade
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    settings: MusicSettings,
    folders: List<MusicFolder>,
    onUpdateSettings: ((MusicSettings) -> MusicSettings) -> Unit,
    onRescanLibrary: () -> Unit,
    onClearLyricsCache: () -> Unit,
    onRerunOnboarding: () -> Unit,
) {
    var showFolderPicker by rememberSaveable { mutableStateOf(false) }

    if (showFolderPicker) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showFolderPicker = false },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Folders", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    if (settings.excludedFolders.isNotEmpty()) {
                        TextButton(onClick = { onUpdateSettings { it.copy(excludedFolders = emptySet()) } }) {
                            Text("Include all")
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                if (folders.isEmpty()) {
                    Text(
                        text = "No folders found.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 24.dp),
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(bottom = 20.dp),
                    ) {
                        items(count = folders.size, key = { folders[it].path }) { i ->
                            val folder = folders[i]
                            val included = folder.path !in settings.excludedFolders
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .toggleable(
                                        value = included,
                                        role = Role.Checkbox,
                                        onValueChange = { isNowIncluded ->
                                            onUpdateSettings { cur ->
                                                val nextExcluded = if (isNowIncluded) {
                                                    cur.excludedFolders - folder.path
                                                } else {
                                                    cur.excludedFolders + folder.path
                                                }
                                                cur.copy(excludedFolders = nextExcluded)
                                            }
                                        },
                                    )
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(checked = included, onCheckedChange = null)
                                Spacer(modifier = Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = folder.displayName,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val trackLabel = if (folder.trackCount == 1) "1 track" else "${folder.trackCount} tracks"
                                    Text(
                                        text = "$trackLabel · ${folder.path}",
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    val topPad = gradientHeaderTopPadding(extra = 96.dp)
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    var blurDraft by remember(settings.liquidGlassBlur) { mutableFloatStateOf(settings.liquidGlassBlur.toFloat()) }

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
                            val excluded = settings.excludedFolders.size
                            Text(
                                text = if (excluded > 0) "Folders ($excluded hidden)" else "Folders",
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
                    Spacer(modifier = Modifier.height(4.dp))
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
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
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
        Switch(checked = checked, onCheckedChange = null)
    }
}
