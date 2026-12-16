package com.example.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.audio.AudioRouteState
import com.example.audio.InjectionMode
import com.example.audio.InjectionStatus
import com.example.data.db.SoundCardEntity
import com.example.system.RootAccessState
import com.example.ui.components.SoundGridCard
import com.example.ui.components.pressScale
import com.example.ui.theme.AmberHighlight
import com.example.ui.theme.CyanVoice
import com.example.ui.theme.EmeraldActive
import com.example.ui.theme.MutedBorder
import com.example.ui.theme.MutedCard
import com.example.ui.theme.MutedSurface
import com.example.ui.theme.MutedText
import com.example.ui.theme.SoftRedStop
import com.example.ui.theme.VioletPlaying
import kotlin.math.roundToInt

@Composable
fun DashboardScreen(
    rootState: RootAccessState,
    injectionStatus: InjectionStatus,
    hasOverlayPermission: Boolean,
    isOverlayRunning: Boolean,
    myVoiceEnabled: Boolean,
    routeState: AudioRouteState,
    playingCardId: Long?,
    playingCardTitle: String?,
    playbackProgress: Float,
    volume: Float,
    normalizeVolume: Boolean,
    isImporting: Boolean,
    searchQuery: String,
    pinnedOnly: Boolean,
    cards: List<SoundCardEntity>,
    onRetryRoot: () -> Unit,
    onOpenDeveloperLink: () -> Unit,
    onOpenSettings: () -> Unit,
    onRequestOverlayPermission: () -> Unit,
    onToggleOverlay: () -> Unit,
    onToggleInjection: () -> Unit,
    onMyVoiceChange: (Boolean) -> Unit,
    onStopAll: () -> Unit,
    onVolumeChange: (Float) -> Unit,
    onImportAudioFilesClick: () -> Unit,
    onExtractVideoAudioClick: () -> Unit,
    onSearchChange: (String) -> Unit,
    onPinnedFilterChange: (Boolean) -> Unit,
    onPlayStopCard: (SoundCardEntity) -> Unit,
    onTogglePinCard: (SoundCardEntity) -> Unit,
    onPickCardThumbnail: (SoundCardEntity) -> Unit,
    onClearCardThumbnail: (SoundCardEntity) -> Unit,
    onRenameCard: (Long, String) -> Unit,
    onDeleteCard: (SoundCardEntity) -> Unit,
    modifier: Modifier = Modifier
) {
    val isRootGranted = rootState == RootAccessState.GRANTED
    var renamingCard by remember { mutableStateOf<SoundCardEntity?>(null) }
    var renameInput by remember { mutableStateOf("") }
    var showAddAudioDialog by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        TopBarSection(
            rootState = rootState,
            onRetryRoot = onRetryRoot,
            onOpenDeveloperLink = onOpenDeveloperLink,
            onOpenSettings = onOpenSettings
        )

        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    AnimatedVisibility(
                        visible = !isRootGranted,
                        enter = fadeIn(tween(180)) + expandVertically(tween(200)),
                        exit = fadeOut(tween(140)) + shrinkVertically(tween(180))
                    ) {
                        RootRequiredBanner(
                            isChecking = rootState == RootAccessState.CHECKING,
                            onRetryRoot = onRetryRoot
                        )
                    }

                    AnimatedVisibility(
                        visible = isRootGranted && !hasOverlayPermission,
                        enter = fadeIn(tween(180)) + expandVertically(tween(200)),
                        exit = fadeOut(tween(140)) + shrinkVertically(tween(180))
                    ) {
                        OverlayPermissionBanner(
                            onRequestOverlayPermission = onRequestOverlayPermission
                        )
                    }

                    ControlDeckCard(
                        isRootGranted = isRootGranted,
                        injectionStatus = injectionStatus,
                        isOverlayRunning = isOverlayRunning,
                        myVoiceEnabled = myVoiceEnabled,
                        routeState = routeState,
                        playingCardTitle = playingCardTitle,
                        playbackProgress = playbackProgress,
                        onToggleOverlay = onToggleOverlay,
                        onToggleInjection = onToggleInjection,
                        onMyVoiceChange = onMyVoiceChange,
                        onStopAll = onStopAll
                    )

                    SoundLibraryHeader(
                        volume = volume,
                        normalizeVolume = normalizeVolume,
                        isImporting = isImporting,
                        searchQuery = searchQuery,
                        pinnedOnly = pinnedOnly,
                        totalVisibleCount = cards.size,
                        onVolumeChange = onVolumeChange,
                        onAddAudioClick = { showAddAudioDialog = true },
                        onSearchChange = onSearchChange,
                        onPinnedFilterChange = onPinnedFilterChange
                    )
                }
            }

            if (cards.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    EmptyLibraryCard(onAddAudioClick = { showAddAudioDialog = true })
                }
            } else {
                items(cards, key = { it.id }) { card ->
                    SoundGridCard(
                        card = card,
                        isPlaying = card.id == playingCardId,
                        playbackProgress = if (card.id == playingCardId) playbackProgress else 0f,
                        isRootGranted = isRootGranted,
                        onPlayStop = { onPlayStopCard(card) },
                        onTogglePin = { onTogglePinCard(card) },
                        onSetCoverClick = { onPickCardThumbnail(card) },
                        onRemoveCoverClick = { onClearCardThumbnail(card) },
                        onRenameClick = {
                            renamingCard = card
                            renameInput = card.title
                        },
                        onDeleteClick = { onDeleteCard(card) },
                        modifier = Modifier.animateItem()
                    )
                }
            }
        }
    }

    if (showAddAudioDialog) {
        AddAudioDialog(
            onDismiss = { showAddAudioDialog = false },
            onImportAudioFiles = {
                showAddAudioDialog = false
                onImportAudioFilesClick()
            },
            onExtractFromVideo = {
                showAddAudioDialog = false
                onExtractVideoAudioClick()
            }
        )
    }

    val target = renamingCard
    if (target != null) {
        AlertDialog(
            onDismissRequest = { renamingCard = null },
            containerColor = MutedSurface,
            title = { Text("Rename Sound") },
            text = {
                OutlinedTextField(
                    value = renameInput,
                    onValueChange = { renameInput = it },
                    singleLine = true,
                    label = { Text("Sound Name") },
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onRenameCard(target.id, renameInput)
                        renamingCard = null
                    }
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { renamingCard = null }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun TopBarSection(
    rootState: RootAccessState,
    onRetryRoot: () -> Unit,
    onOpenDeveloperLink: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val badgeInteraction = remember { MutableInteractionSource() }
    val webInteraction = remember { MutableInteractionSource() }
    val settingsInteraction = remember { MutableInteractionSource() }

    val badgeTargetColor = when (rootState) {
        RootAccessState.GRANTED -> EmeraldActive
        RootAccessState.CHECKING -> AmberHighlight
        RootAccessState.DENIED -> SoftRedStop
    }
    val badgeColor by animateColorAsState(
        targetValue = badgeTargetColor,
        animationSpec = tween(200),
        label = "root_badge_color"
    )
    val badgeText = when (rootState) {
        RootAccessState.GRANTED -> "ROOT OK"
        RootAccessState.CHECKING -> "CHECKING"
        RootAccessState.DENIED -> "NO ROOT"
    }

    Surface(
        color = MutedSurface,
        border = BorderStroke(1.dp, MutedBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "JRS FF Voice",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )

                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = badgeColor.copy(alpha = 0.16f),
                        border = BorderStroke(1.dp, badgeColor),
                        modifier = Modifier
                            .pressScale(badgeInteraction, pressedScale = 0.93f)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(
                                interactionSource = badgeInteraction,
                                indication = androidx.compose.material3.ripple(),
                                onClick = onRetryRoot
                            )
                            .testTag("root_status_badge")
                    ) {
                        Text(
                            text = badgeText,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = badgeColor,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "Md Jakariya Hasan",
                    style = MaterialTheme.typography.labelMedium,
                    color = MutedText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                // Clean icon button that opens developer link with zero visible URL text
                IconButton(
                    onClick = onOpenDeveloperLink,
                    interactionSource = webInteraction,
                    modifier = Modifier
                        .size(48.dp)
                        .pressScale(webInteraction, pressedScale = 0.90f)
                        .clip(CircleShape)
                        .background(MutedCard)
                        .testTag("developer_link_icon_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Public,
                        contentDescription = "Md Jakariya Hasan",
                        tint = CyanVoice
                    )
                }

                IconButton(
                    onClick = onOpenSettings,
                    interactionSource = settingsInteraction,
                    modifier = Modifier
                        .size(48.dp)
                        .pressScale(settingsInteraction, pressedScale = 0.90f)
                        .clip(CircleShape)
                        .background(MutedCard)
                        .testTag("open_settings_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Settings,
                        contentDescription = "Settings",
                        tint = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
    }
}

@Composable
private fun RootRequiredBanner(
    isChecking: Boolean,
    onRetryRoot: () -> Unit
) {
    val retryInteraction = remember { MutableInteractionSource() }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = SoftRedStop.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, SoftRedStop),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("root_required_banner")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Filled.Security,
                    contentDescription = "Root Required",
                    tint = SoftRedStop
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (isChecking) "Checking Root (su) Access..." else "Root Access Required",
                    style = MaterialTheme.typography.titleMedium,
                    color = SoftRedStop
                )
            }
            Text(
                text = "Overlay panel and Free Fire voice/soundboard routing are blocked until superuser (su) permission is granted.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Button(
                onClick = onRetryRoot,
                interactionSource = retryInteraction,
                colors = ButtonDefaults.buttonColors(containerColor = SoftRedStop),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .pressScale(retryInteraction)
                    .testTag("retry_root_button")
            ) {
                Icon(Icons.Filled.Refresh, contentDescription = "Check Root")
                Spacer(modifier = Modifier.width(6.dp))
                Text("Check Root")
            }
        }
    }
}

@Composable
private fun OverlayPermissionBanner(
    onRequestOverlayPermission: () -> Unit
) {
    val grantInteraction = remember { MutableInteractionSource() }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = AmberHighlight.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, AmberHighlight),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Filled.Warning,
                    contentDescription = "Overlay Permission",
                    tint = AmberHighlight
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Display over other apps permission required for floating panel.",
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Button(
                onClick = onRequestOverlayPermission,
                interactionSource = grantInteraction,
                colors = ButtonDefaults.buttonColors(
                    containerColor = AmberHighlight,
                    contentColor = Color(0xFF11151B)
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .pressScale(grantInteraction)
                    .testTag("grant_overlay_permission_button")
            ) {
                Text("Grant", fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun ControlDeckCard(
    isRootGranted: Boolean,
    injectionStatus: InjectionStatus,
    isOverlayRunning: Boolean,
    myVoiceEnabled: Boolean,
    routeState: AudioRouteState,
    playingCardTitle: String?,
    playbackProgress: Float,
    onToggleOverlay: () -> Unit,
    onToggleInjection: () -> Unit,
    onMyVoiceChange: (Boolean) -> Unit,
    onStopAll: () -> Unit
) {
    val injectionInteraction = remember { MutableInteractionSource() }
    val overlayInteraction = remember { MutableInteractionSource() }
    val stopInteraction = remember { MutableInteractionSource() }

    val targetStatusColor = when (routeState) {
        AudioRouteState.PLAYING_SOUNDBOARD -> VioletPlaying
        AudioRouteState.MY_VOICE_ON -> CyanVoice
        AudioRouteState.IDLE_MIC_BLOCKED -> MutedText
    }
    val statusColor by animateColorAsState(
        targetValue = targetStatusColor,
        animationSpec = tween(200),
        label = "status_color"
    )
    val statusBg by animateColorAsState(
        targetValue = if (routeState == AudioRouteState.IDLE_MIC_BLOCKED) MutedCard else targetStatusColor.copy(alpha = 0.16f),
        animationSpec = tween(200),
        label = "status_bg"
    )
    val statusBorder by animateColorAsState(
        targetValue = if (routeState == AudioRouteState.IDLE_MIC_BLOCKED) MutedBorder else targetStatusColor,
        animationSpec = tween(200),
        label = "status_border"
    )

    val injBadgeColor by animateColorAsState(
        targetValue = when (injectionStatus.mode) {
            InjectionMode.ACTIVE_AUDIOPOLICY, InjectionMode.ACTIVE_ALSA_LOOPBACK -> EmeraldActive
            InjectionMode.STARTING -> AmberHighlight
            InjectionMode.FAILED -> SoftRedStop
            InjectionMode.OFF, InjectionMode.SPEAKER_FALLBACK -> MutedText
        },
        animationSpec = tween(180),
        label = "inj_badge_color"
    )
    val injBtnBg by animateColorAsState(
        targetValue = when (injectionStatus.mode) {
            InjectionMode.ACTIVE_AUDIOPOLICY, InjectionMode.ACTIVE_ALSA_LOOPBACK -> EmeraldActive
            InjectionMode.STARTING -> AmberHighlight
            InjectionMode.FAILED -> SoftRedStop.copy(alpha = 0.22f)
            InjectionMode.OFF, InjectionMode.SPEAKER_FALLBACK -> MutedCard
        },
        animationSpec = tween(180),
        label = "inj_btn_bg"
    )
    val injBtnContent by animateColorAsState(
        targetValue = when (injectionStatus.mode) {
            InjectionMode.ACTIVE_AUDIOPOLICY, InjectionMode.ACTIVE_ALSA_LOOPBACK, InjectionMode.STARTING -> Color(0xFF051A12)
            InjectionMode.FAILED -> SoftRedStop
            InjectionMode.OFF, InjectionMode.SPEAKER_FALLBACK -> MaterialTheme.colorScheme.onSurface
        },
        animationSpec = tween(180),
        label = "inj_btn_content"
    )

    val myVoiceBg by animateColorAsState(
        targetValue = if (myVoiceEnabled) CyanVoice.copy(alpha = 0.14f) else MutedCard,
        animationSpec = tween(180),
        label = "my_voice_bg"
    )
    val myVoiceBorder by animateColorAsState(
        targetValue = if (myVoiceEnabled) EmeraldActive else MutedBorder,
        animationSpec = tween(180),
        label = "my_voice_border"
    )
    val overlayBtnBg by animateColorAsState(
        targetValue = if (isOverlayRunning) EmeraldActive else MutedCard,
        animationSpec = tween(180),
        label = "overlay_btn_bg"
    )
    val overlayBtnContent by animateColorAsState(
        targetValue = if (isOverlayRunning) Color(0xFF051A12) else MaterialTheme.colorScheme.onSurface,
        animationSpec = tween(180),
        label = "overlay_btn_content"
    )

    val statusText = when (routeState) {
        AudioRouteState.PLAYING_SOUNDBOARD -> {
            val micSuffix = if (myVoiceEnabled) " + My Voice" else " (Mic Off)"
            when (injectionStatus.mode) {
                InjectionMode.ACTIVE_AUDIOPOLICY -> "Root Injection$micSuffix: ${playingCardTitle ?: "Sound"}"
                InjectionMode.ACTIVE_ALSA_LOOPBACK -> "ALSA Loopback$micSuffix: ${playingCardTitle ?: "Sound"}"
                InjectionMode.STARTING -> "Starting Injection: ${playingCardTitle ?: "Sound"}"
                InjectionMode.OFF, InjectionMode.SPEAKER_FALLBACK, InjectionMode.FAILED ->
                    "Speaker Mode: ${playingCardTitle ?: "Sound"}"
            }
        }
        AudioRouteState.MY_VOICE_ON -> {
            if (injectionStatus.mode == InjectionMode.ACTIVE_AUDIOPOLICY || injectionStatus.mode == InjectionMode.ACTIVE_ALSA_LOOPBACK) {
                "Live Mic ON — Mixing into Free Fire VC"
            } else {
                "My Voice ON (Enable Injection for VC)"
            }
        }
        AudioRouteState.IDLE_MIC_BLOCKED -> {
            if (injectionStatus.mode == InjectionMode.ACTIVE_AUDIOPOLICY) {
                "Root AudioPolicy Ready — Live Mic Isolated"
            } else {
                "Idle — Mic Normal / Soundboard Ready"
            }
        }
    }

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MutedSurface,
        border = BorderStroke(1.dp, MutedBorder),
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(animationSpec = tween(180))
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = statusBg,
                border = BorderStroke(1.dp, statusBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    AnimatedContent(
                        targetState = routeState to statusText,
                        transitionSpec = {
                            fadeIn(tween(150)).togetherWith(fadeOut(tween(120)))
                        },
                        label = "route_status_content"
                    ) { (state, labelText) ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = when (state) {
                                    AudioRouteState.PLAYING_SOUNDBOARD -> Icons.Filled.GraphicEq
                                    AudioRouteState.MY_VOICE_ON -> Icons.Filled.Mic
                                    AudioRouteState.IDLE_MIC_BLOCKED -> Icons.Filled.MicOff
                                },
                                contentDescription = labelText,
                                tint = statusColor,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = labelText,
                                style = MaterialTheme.typography.labelLarge,
                                color = statusColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = injectionStatus.label,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = injBadgeColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("injection_status_badge")
                    )

                    if (!injectionStatus.diagnosticReason.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = injectionStatus.diagnosticReason,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (injectionStatus.mode == InjectionMode.FAILED) SoftRedStop else MutedText,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    AnimatedVisibility(
                        visible = routeState == AudioRouteState.PLAYING_SOUNDBOARD,
                        enter = fadeIn(tween(150)) + expandVertically(tween(160)),
                        exit = fadeOut(tween(120)) + shrinkVertically(tween(140))
                    ) {
                        Column {
                            Spacer(modifier = Modifier.height(8.dp))
                            LinearProgressIndicator(
                                progress = { playbackProgress },
                                color = VioletPlaying,
                                trackColor = MutedBorder,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(3.dp))
                            )
                        }
                    }
                }
            }

            // Dedicated Injection: OFF / ON toggle button
            Button(
                onClick = onToggleInjection,
                interactionSource = injectionInteraction,
                enabled = isRootGranted && injectionStatus.mode != InjectionMode.STARTING,
                colors = ButtonDefaults.buttonColors(
                    containerColor = injBtnBg,
                    contentColor = injBtnContent,
                    disabledContainerColor = MutedCard.copy(alpha = 0.5f),
                    disabledContentColor = MutedText
                ),
                border = BorderStroke(
                    1.dp,
                    when (injectionStatus.mode) {
                        InjectionMode.ACTIVE_AUDIOPOLICY, InjectionMode.ACTIVE_ALSA_LOOPBACK -> EmeraldActive
                        InjectionMode.STARTING -> AmberHighlight
                        InjectionMode.FAILED -> SoftRedStop
                        InjectionMode.OFF, InjectionMode.SPEAKER_FALLBACK -> MutedBorder
                    }
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 50.dp)
                    .pressScale(injectionInteraction)
                    .testTag("injection_toggle_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.GraphicEq,
                    contentDescription = "Free Fire Voice Injection",
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = when (injectionStatus.mode) {
                        InjectionMode.ACTIVE_AUDIOPOLICY, InjectionMode.ACTIVE_ALSA_LOOPBACK -> "Injection: ON"
                        InjectionMode.STARTING -> "Injection: Starting..."
                        InjectionMode.FAILED -> "Injection: FAILED (Tap to Reset)"
                        InjectionMode.OFF, InjectionMode.SPEAKER_FALLBACK -> "Injection: OFF"
                    },
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = myVoiceBg,
                border = BorderStroke(1.dp, myVoiceBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "My Voice",
                            style = MaterialTheme.typography.titleMedium,
                            color = if (myVoiceEnabled) CyanVoice else MaterialTheme.colorScheme.onSurface
                        )
                        AnimatedContent(
                            targetState = myVoiceEnabled,
                            transitionSpec = { fadeIn(tween(140)).togetherWith(fadeOut(tween(100))) },
                            label = "my_voice_subtitle"
                        ) { enabled ->
                            Text(
                                text = if (enabled) "Live microphone mixed into injected stream"
                                else "Isolated — only soundboard audio goes to Free Fire VC",
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (enabled) EmeraldActive else MutedText
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Switch(
                        checked = myVoiceEnabled,
                        onCheckedChange = onMyVoiceChange,
                        enabled = isRootGranted,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color(0xFF061318),
                            checkedTrackColor = CyanVoice,
                            uncheckedThumbColor = MutedText,
                            uncheckedTrackColor = MutedSurface,
                            uncheckedBorderColor = MutedBorder
                        ),
                        modifier = Modifier.testTag("my_voice_switch")
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = onToggleOverlay,
                    interactionSource = overlayInteraction,
                    enabled = isRootGranted,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = overlayBtnBg,
                        contentColor = overlayBtnContent,
                        disabledContainerColor = MutedCard.copy(alpha = 0.5f),
                        disabledContentColor = MutedText
                    ),
                    border = BorderStroke(1.dp, if (isOverlayRunning) EmeraldActive else MutedBorder),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .weight(1.35f)
                        .heightIn(min = 50.dp)
                        .pressScale(overlayInteraction)
                        .testTag("floating_panel_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Layers,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (isOverlayRunning) "Stop Overlay" else "Start Floating Panel",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Button(
                    onClick = onStopAll,
                    interactionSource = stopInteraction,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = SoftRedStop,
                        contentColor = Color.White
                    ),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .weight(0.95f)
                        .heightIn(min = 50.dp)
                        .pressScale(stopInteraction)
                        .testTag("stop_all_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Stop,
                        contentDescription = "Stop All",
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Stop All", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun SoundLibraryHeader(
    volume: Float,
    normalizeVolume: Boolean,
    isImporting: Boolean,
    searchQuery: String,
    pinnedOnly: Boolean,
    totalVisibleCount: Int,
    onVolumeChange: (Float) -> Unit,
    onAddAudioClick: () -> Unit,
    onSearchChange: (String) -> Unit,
    onPinnedFilterChange: (Boolean) -> Unit
) {
    val addAudioInteraction = remember { MutableInteractionSource() }
    val allTabInteraction = remember { MutableInteractionSource() }
    val pinnedTabInteraction = remember { MutableInteractionSource() }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MutedSurface,
        border = BorderStroke(1.dp, MutedBorder),
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(tween(160))
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Sound Library ($totalVisibleCount)",
                        style = MaterialTheme.typography.titleMedium
                    )
                    AnimatedVisibility(
                        visible = normalizeVolume,
                        enter = fadeIn(tween(150)),
                        exit = fadeOut(tween(120))
                    ) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = EmeraldActive.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, EmeraldActive.copy(alpha = 0.55f))
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Equalizer,
                                    contentDescription = "Steady Volume",
                                    tint = EmeraldActive,
                                    modifier = Modifier.size(12.dp)
                                )
                                Spacer(modifier = Modifier.width(3.dp))
                                Text(
                                    text = "Steady",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = EmeraldActive
                                )
                            }
                        }
                    }
                }

                Button(
                    onClick = onAddAudioClick,
                    interactionSource = addAudioInteraction,
                    enabled = !isImporting,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = VioletPlaying,
                        contentColor = Color.White
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .pressScale(addAudioInteraction)
                        .testTag("add_audio_button")
                ) {
                    if (isImporting) {
                        CircularProgressIndicator(
                            color = Color.White,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(16.dp)
                        )
                    } else {
                        Icon(Icons.Filled.Add, contentDescription = "Add Audio", modifier = Modifier.size(18.dp))
                    }
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Add Audio")
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                    contentDescription = "Volume",
                    tint = CyanVoice
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "${(volume * 100).roundToInt()}%",
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.width(44.dp)
                )
                Slider(
                    value = volume,
                    onValueChange = onVolumeChange,
                    valueRange = 0f..1f,
                    colors = SliderDefaults.colors(
                        thumbColor = CyanVoice,
                        activeTrackColor = CyanVoice,
                        inactiveTrackColor = MutedCard
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("volume_slider")
                )
            }

            OutlinedTextField(
                value = searchQuery,
                onValueChange = onSearchChange,
                placeholder = { Text("Search MP3 / OGG / WAV clips...", color = MutedText) },
                leadingIcon = {
                    Icon(Icons.Filled.Search, contentDescription = "Search", tint = MutedText)
                },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { onSearchChange("") }) {
                            Icon(Icons.Filled.Close, contentDescription = "Clear", tint = MutedText)
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = CyanVoice,
                    unfocusedBorderColor = MutedBorder,
                    focusedContainerColor = MutedCard,
                    unfocusedContainerColor = MutedCard
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("sound_search_input")
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = !pinnedOnly,
                    onClick = { onPinnedFilterChange(false) },
                    interactionSource = allTabInteraction,
                    label = { Text("All Sounds") },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = CyanVoice,
                        selectedLabelColor = Color(0xFF061318)
                    ),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .pressScale(allTabInteraction, pressedScale = 0.96f)
                )
                FilterChip(
                    selected = pinnedOnly,
                    onClick = { onPinnedFilterChange(true) },
                    interactionSource = pinnedTabInteraction,
                    label = { Text("Pinned to Overlay") },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = AmberHighlight,
                        selectedLabelColor = Color(0xFF11151B)
                    ),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .pressScale(pinnedTabInteraction, pressedScale = 0.96f)
                )
            }
        }
    }
}

@Composable
private fun AddAudioDialog(
    onDismiss: () -> Unit,
    onImportAudioFiles: () -> Unit,
    onExtractFromVideo: () -> Unit
) {
    val audioInteraction = remember { MutableInteractionSource() }
    val videoInteraction = remember { MutableInteractionSource() }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MutedSurface,
        title = { Text("Add Audio") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MutedCard,
                    border = BorderStroke(1.dp, MutedBorder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .pressScale(audioInteraction)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable(
                            interactionSource = audioInteraction,
                            indication = androidx.compose.material3.ripple(),
                            onClick = onImportAudioFiles
                        )
                        .testTag("import_multi_audio_option")
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.AudioFile,
                            contentDescription = "Import Audio Files",
                            tint = CyanVoice
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text("Import Audio Files", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Select one or multiple MP3 / OGG / WAV files",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MutedText
                            )
                        }
                    }
                }

                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MutedCard,
                    border = BorderStroke(1.dp, MutedBorder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .pressScale(videoInteraction)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable(
                            interactionSource = videoInteraction,
                            indication = androidx.compose.material3.ripple(),
                            onClick = onExtractFromVideo
                        )
                        .testTag("extract_video_audio_option")
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.VideoFile,
                            contentDescription = "Extract Audio from Video",
                            tint = VioletPlaying
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text("Extract Audio from Video", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Pick a video file and save its audio track",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MutedText
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

@Composable
private fun EmptyLibraryCard(onAddAudioClick: () -> Unit) {
    val addInteraction = remember { MutableInteractionSource() }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MutedCard,
        border = BorderStroke(1.dp, MutedBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "No Audio Clips Found",
                style = MaterialTheme.typography.titleMedium
            )
            Text(
                text = "Import single/multiple audio files or extract audio from video.",
                style = MaterialTheme.typography.bodyMedium,
                color = MutedText
            )
            OutlinedButton(
                onClick = onAddAudioClick,
                interactionSource = addInteraction,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .pressScale(addInteraction)
            ) {
                Icon(Icons.Filled.Add, contentDescription = null)
                Spacer(modifier = Modifier.width(6.dp))
                Text("Add Audio")
            }
        }
    }
}
