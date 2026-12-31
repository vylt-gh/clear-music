package dev.clearmusic.feature.onboarding

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.clearmusic.core.data.MusicSettings
import dev.clearmusic.core.theme.SfProDisplayFontFamily
import dev.clearmusic.feature.chrome.rememberFrostedSurfaceStyle

@Composable
fun OnboardingScreen(
    settings: MusicSettings,
    isDark: Boolean,
    hasAudioPermission: Boolean,
    hasNotificationPermission: Boolean,
    onRequestAudioPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onLrclibChange: (Boolean) -> Unit,
    onCurvedProgressChange: (Boolean) -> Unit,
    onComplete: () -> Unit,
) {
    var step by rememberSaveable { mutableIntStateOf(0) }
    BackHandler(enabled = step > 0) {
        step--
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 24.dp, vertical = 20.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                repeat(3) { index ->
                    val active = index == step
                    Box(
                        modifier = Modifier
                            .height(6.dp)
                            .width(if (active) 26.dp else 8.dp)
                            .clip(CircleShape)
                            .background(
                                if (active) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.22f)
                                },
                            ),
                    )
                }
            }
            if (step < 2) {
                TextButton(onClick = onComplete) {
                    Text("Skip")
                }
            } else {
                Spacer(modifier = Modifier.size(48.dp))
            }
        }

        Spacer(modifier = Modifier.height(28.dp))

        Box(modifier = Modifier.weight(1f)) {
            AnimatedContent(
                targetState = step,
                transitionSpec = {
                    if (targetState > initialState) {
                        (slideInHorizontally { it / 3 } + fadeIn()) togetherWith
                            (slideOutHorizontally { -it / 3 } + fadeOut())
                    } else {
                        (slideInHorizontally { -it / 3 } + fadeIn()) togetherWith
                            (slideOutHorizontally { it / 3 } + fadeOut())
                    }
                },
                label = "onboardingStep",
            ) { page ->
                when (page) {
                    0 -> WelcomeStep(isDark = isDark)
                    1 -> PermissionsStep(
                        isDark = isDark,
                        hasAudioPermission = hasAudioPermission,
                        hasNotificationPermission = hasNotificationPermission,
                        onRequestAudioPermission = onRequestAudioPermission,
                        onRequestNotificationPermission = onRequestNotificationPermission,
                    )
                    else -> OptionalExtrasStep(
                        isDark = isDark,
                        settings = settings,
                        onLrclibChange = onLrclibChange,
                        onCurvedProgressChange = onCurvedProgressChange,
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (step > 0) {
                FilledTonalButton(onClick = { step-- }) {
                    Text("Back")
                }
            } else {
                Spacer(modifier = Modifier.width(1.dp))
            }

            Button(
                onClick = {
                    if (step < 2) step++ else onComplete()
                },
            ) {
                Text(if (step < 2) "Next" else "Done")
                Spacer(modifier = Modifier.width(6.dp))
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun WelcomeStep(isDark: Boolean) {
    val (glassBg, glassBorder) = rememberFrostedSurfaceStyle(isDark)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier
                .size(72.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(glassBg)
                .border(glassBorder, RoundedCornerShape(22.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.MusicNote,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(36.dp),
            )
        }

        Spacer(modifier = Modifier.height(24.dp))

        Text(
            text = "Clear Music",
            fontFamily = SfProDisplayFontFamily,
            fontSize = 34.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.8).sp,
            color = MaterialTheme.colorScheme.onBackground,
        )

        Spacer(modifier = Modifier.height(24.dp))

        OnboardingHintCard(
            isDark = isDark,
            title = "Swipe up on the bottom pill",
            body = "Open Queue, Tracks, Albums, Artists, Search, and Settings.",
        )
        Spacer(modifier = Modifier.height(10.dp))
        OnboardingHintCard(
            isDark = isDark,
            title = "Controls",
            body = "Swipe left/right on the pill to skip tracks. Tap the cover in Now Playing for lyrics.",
        )
    }
}

@Composable
private fun PermissionsStep(
    isDark: Boolean,
    hasAudioPermission: Boolean,
    hasNotificationPermission: Boolean,
    onRequestAudioPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            text = "Permissions",
            fontFamily = SfProDisplayFontFamily,
            fontSize = 30.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.6).sp,
            color = MaterialTheme.colorScheme.onBackground,
        )

        Spacer(modifier = Modifier.height(6.dp))

        PermissionCard(
            isDark = isDark,
            icon = Icons.Rounded.Folder,
            title = "Music & audio",
            subtitle = "Read local audio files",
            granted = hasAudioPermission,
            onRequest = onRequestAudioPermission,
        )

        PermissionCard(
            isDark = isDark,
            icon = Icons.Rounded.Notifications,
            title = "Notifications",
            subtitle = "Playback controls",
            granted = hasNotificationPermission,
            onRequest = onRequestNotificationPermission,
        )
    }
}

@Composable
private fun OptionalExtrasStep(
    isDark: Boolean,
    settings: MusicSettings,
    onLrclibChange: (Boolean) -> Unit,
    onCurvedProgressChange: (Boolean) -> Unit,
) {
    val (glassBg, glassBorder) = rememberFrostedSurfaceStyle(isDark)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            text = "Extras",
            fontFamily = SfProDisplayFontFamily,
            fontSize = 30.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.6).sp,
            color = MaterialTheme.colorScheme.onBackground,
        )

        Spacer(modifier = Modifier.height(6.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(glassBg)
                .border(glassBorder, RoundedCornerShape(20.dp))
                .toggleable(
                    value = settings.lrclibEnabled,
                    role = Role.Switch,
                    onValueChange = onLrclibChange,
                )
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Online lyrics", fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    text = "Binimum/lrc.red, Unison, LRCLIB, KuGou, NetEase",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = settings.lrclibEnabled, onCheckedChange = null)
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(glassBg)
                .border(glassBorder, RoundedCornerShape(20.dp))
                .toggleable(
                    value = settings.curvedPillProgressEnabled,
                    role = Role.Switch,
                    onValueChange = onCurvedProgressChange,
                )
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Curved pill progress bar", fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    text = "Progress line around the pill edge",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = settings.curvedPillProgressEnabled, onCheckedChange = null)
        }
    }
}

@Composable
private fun OnboardingHintCard(
    isDark: Boolean,
    title: String,
    body: String,
) {
    val (glassBg, glassBorder) = rememberFrostedSurfaceStyle(isDark)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(glassBg)
            .border(glassBorder, RoundedCornerShape(20.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = title,
            fontSize = 14.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = body,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun PermissionCard(
    isDark: Boolean,
    icon: ImageVector,
    title: String,
    subtitle: String,
    granted: Boolean,
    onRequest: () -> Unit,
) {
    val (glassBg, glassBorder) = rememberFrostedSurfaceStyle(isDark)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(glassBg)
            .border(glassBorder, RoundedCornerShape(20.dp))
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(26.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
            Text(
                text = subtitle,
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (granted) {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = "Granted",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(26.dp),
            )
        } else {
            FilledTonalButton(onClick = onRequest) {
                Text("Allow")
            }
        }
    }
}
