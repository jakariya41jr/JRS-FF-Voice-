package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import com.example.data.db.SoundCardEntity
import com.example.system.RootAccessState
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
    hasOverlayPermission: Boolean,
    isOverlayRunning: Boolean,
    myVoiceEnabled: Boolean,
    routeState: AudioRouteState,
    playingCardId: Long?,
    playingCardTitle: String?,
    playbackProgress: Float,
    volume: Float,
    searchQuery: String,
    pinnedOnly: Boolean,
    cards: List<SoundCardEntity>,
    onRetryRoot: () -> Unit,
    onOpenDeveloperLink: () -> Unit,
    onRequestOverlayPermission: () -> Unit,
    onToggleOverlay: () -> Unit,
    onMyVoiceChange: (Boolean) -> Unit,
    onStopAll: () -> Unit,
    onVolumeChange: (Float) -> Unit,
    onLoadAudioClick: () -> Unit,
    onSearchChange: (String) -> Unit,
    onPinnedFilterChange: (Boolean) -> Unit,
    onPlayStopCard: (SoundCardEntity) -> Unit,
    onTogglePinCard: (SoundCardEntity) -> Unit,
    onRenameCard: (Long, String) -> Unit,
    onDeleteCard: (SoundCardEntity) -> Unit,
    modifier: Modifier = Modifier
) {
    val isRootGranted = rootState == RootAccessState.GRANTED
    var renamingCard by remember { mutableStateOf<SoundCardEntity?>(null) }
    var renameInput by remember { mutableStateOf("") }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        // Top Bar: App Title ("JRS FF Voice"), Root Status Badge, Developer Credit ("Md Jakariya Hasan"), Clean Icon Button
        TopBarSection(
            rootState = rootState,
            onRetryRoot = onRetryRoot,
            onOpenDeveloperLink = onOpenDeveloperLink
        )

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Root-Required Alert (Blocks overlay & routing actions when root is missing)
            if (!isRootGranted) {
                item {
                    RootRequiredBanner(
                        isChecking = rootState == RootAccessState.CHECKING,
                        onRetryRoot = onRetryRoot
                    )
                }
            } else if (!hasOverlayPermission) {
                item {
                    OverlayPermissionBanner(
                        onRequestOverlayPermission = onRequestOverlayPermission
                    )
                }
            }

            // Control Card: Start Floating Panel / Stop Overlay, My Voice Toggle (default OFF), Stop All
            item {
                ControlDeckCard(
                    isRootGranted = isRootGranted,
                    isOverlayRunning = isOverlayRunning,
                    myVoiceEnabled = myVoiceEnabled,
                    routeState = routeState,
                    playingCardTitle = playingCardTitle,
                    playbackProgress = playbackProgress,
                    onToggleOverlay = onToggleOverlay,
                    onMyVoiceChange = onMyVoiceChange,
                    onStopAll = onStopAll
                )
            }

            // Sound Library Header + Load Audio + Volume + Search + Filter
            item {
                SoundLibraryHeader(
                    volume = volume,
                    searchQuery = searchQuery,
                    pinnedOnly = pinnedOnly,
                    onVolumeChange = onVolumeChange,
                    onLoadAudioClick = onLoadAudioClick,
                    onSearchChange = onSearchChange,
                    onPinnedFilterChange = onPinnedFilterChange
                )
            }

            if (cards.isEmpty()) {
                item {
                    EmptyLibraryCard(onLoadAudioClick = onLoadAudioClick)
                }
            } else {
                items(cards, key = { it.id }) { card ->
                    SoundLibraryRow(
                        card = card,
                        isPlaying = card.id == playingCardId,
                        playbackProgress = if (card.id == playingCardId) playbackProgress else 0f,
                        isRootGranted = isRootGranted,
                        onPlayStop = { onPlayStopCard(card) },
                        onTogglePin = { onTogglePinCard(card) },
                        onRenameClick = {
                            renamingCard = card
                            renameInput = card.title
                        },
                        onDeleteClick = { onDeleteCard(card) }
                    )
                }
            }
        }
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
    onOpenDeveloperLink: () -> Unit
) {
    Surface(
        color = MutedSurface,
        border = BorderStroke(1.dp, MutedBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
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

                    val (badgeText, badgeColor) = when (rootState) {
                        RootAccessState.GRANTED -> "ROOT OK" to EmeraldActive
                        RootAccessState.CHECKING -> "CHECKING" to AmberHighlight
                        RootAccessState.DENIED -> "NO ROOT" to SoftRedStop
                    }
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = badgeColor.copy(alpha = 0.16f),
                        border = BorderStroke(1.dp, badgeColor),
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = onRetryRoot)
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

            // Clean icon button that opens developer link without ANY visible URL or description text
            IconButton(
                onClick = onOpenDeveloperLink,
                modifier = Modifier
                    .size(48.dp)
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
        }
    }
}

@Composable
private fun RootRequiredBanner(
    isChecking: Boolean,
    onRetryRoot: () -> Unit
) {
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
                colors = ButtonDefaults.buttonColors(containerColor = SoftRedStop),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .heightIn(min = 48.dp)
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
                colors = ButtonDefaults.buttonColors(
                    containerColor = AmberHighlight,
                    contentColor = Color(0xFF11151B)
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .heightIn(min = 48.dp)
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
    isOverlayRunning: Boolean,
    myVoiceEnabled: Boolean,
    routeState: AudioRouteState,
    playingCardTitle: String?,
    playbackProgress: Float,
    onToggleOverlay: () -> Unit,
    onMyVoiceChange: (Boolean) -> Unit,
    onStopAll: () -> Unit
) {
    val statusColor = when (routeState) {
        AudioRouteState.PLAYING_SOUNDBOARD -> VioletPlaying
        AudioRouteState.MY_VOICE_ON -> CyanVoice
        AudioRouteState.IDLE_MIC_BLOCKED -> MutedText
    }

    val statusText = when (routeState) {
        AudioRouteState.PLAYING_SOUNDBOARD -> "Injecting Clip: ${playingCardTitle ?: "Sound"}"
        AudioRouteState.MY_VOICE_ON -> "Live Mic ON — Voice Passing to Stream"
        AudioRouteState.IDLE_MIC_BLOCKED -> "Live Mic Blocked — Default Safe Mode"
    }

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MutedSurface,
        border = BorderStroke(1.dp, MutedBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Routing state status bar
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = if (routeState == AudioRouteState.IDLE_MIC_BLOCKED) MutedCard else statusColor.copy(alpha = 0.16f),
                border = BorderStroke(
                    1.dp,
                    if (routeState == AudioRouteState.IDLE_MIC_BLOCKED) MutedBorder else statusColor
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = when (routeState) {
                                AudioRouteState.PLAYING_SOUNDBOARD -> Icons.Filled.GraphicEq
                                AudioRouteState.MY_VOICE_ON -> Icons.Filled.Mic
                                AudioRouteState.IDLE_MIC_BLOCKED -> Icons.Filled.MicOff
                            },
                            contentDescription = statusText,
                            tint = statusColor,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.labelLarge,
                            color = statusColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (routeState == AudioRouteState.PLAYING_SOUNDBOARD) {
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

            // Dedicated "My Voice" Toggle Row (Default OFF)
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = if (myVoiceEnabled) CyanVoice.copy(alpha = 0.14f) else MutedCard,
                border = BorderStroke(
                    1.dp,
                    if (myVoiceEnabled) EmeraldActive else MutedBorder
                ),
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
                        Text(
                            text = if (myVoiceEnabled) "Live microphone passes to Free Fire voice chat"
                            else "Blocked — direct microphone voice will not go out",
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (myVoiceEnabled) EmeraldActive else MutedText
                        )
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

            // Start Floating Panel / Stop Overlay + Stop All buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = onToggleOverlay,
                    enabled = isRootGranted,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isOverlayRunning) EmeraldActive else MutedCard,
                        contentColor = if (isOverlayRunning) Color(0xFF051A12) else MaterialTheme.colorScheme.onSurface,
                        disabledContainerColor = MutedCard.copy(alpha = 0.5f),
                        disabledContentColor = MutedText
                    ),
                    border = BorderStroke(1.dp, if (isOverlayRunning) EmeraldActive else MutedBorder),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .weight(1.35f)
                        .heightIn(min = 50.dp)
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
                    colors = ButtonDefaults.buttonColors(
                        containerColor = SoftRedStop,
                        contentColor = Color.White
                    ),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .weight(0.95f)
                        .heightIn(min = 50.dp)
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
    searchQuery: String,
    pinnedOnly: Boolean,
    onVolumeChange: (Float) -> Unit,
    onLoadAudioClick: () -> Unit,
    onSearchChange: (String) -> Unit,
    onPinnedFilterChange: (Boolean) -> Unit
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MutedSurface,
        border = BorderStroke(1.dp, MutedBorder),
        modifier = Modifier.fillMaxWidth()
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
                Text(
                    text = "Sound Library",
                    style = MaterialTheme.typography.titleMedium
                )
                Button(
                    onClick = onLoadAudioClick,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = VioletPlaying,
                        contentColor = Color.White
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("load_audio_button")
                ) {
                    Icon(Icons.Filled.Add, contentDescription = "Load Audio", modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Load Audio")
                }
            }

            // Volume Control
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

            // Search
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

            // Filter Chips: All vs Pinned
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = !pinnedOnly,
                    onClick = { onPinnedFilterChange(false) },
                    label = { Text("All Sounds") },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = CyanVoice,
                        selectedLabelColor = Color(0xFF061318)
                    ),
                    modifier = Modifier.heightIn(min = 48.dp)
                )
                FilterChip(
                    selected = pinnedOnly,
                    onClick = { onPinnedFilterChange(true) },
                    label = { Text("Pinned to Overlay") },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = AmberHighlight,
                        selectedLabelColor = Color(0xFF11151B)
                    ),
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
        }
    }
}

@Composable
private fun SoundLibraryRow(
    card: SoundCardEntity,
    isPlaying: Boolean,
    playbackProgress: Float,
    isRootGranted: Boolean,
    onPlayStop: () -> Unit,
    onTogglePin: () -> Unit,
    onRenameClick: () -> Unit,
    onDeleteClick: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (isPlaying) VioletPlaying.copy(alpha = 0.22f) else MutedCard,
        border = BorderStroke(
            if (isPlaying) 1.5.dp else 1.dp,
            if (isPlaying) VioletPlaying else MutedBorder
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(enabled = isRootGranted, onClick = onPlayStop)
            .testTag("sound_item_${card.id}")
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(if (isPlaying) VioletPlaying else MutedSurface),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Filled.Stop else Icons.Filled.PlayArrow,
                        contentDescription = if (isPlaying) "Stop" else "Play",
                        tint = if (isPlaying) Color.White else if (isRootGranted) CyanVoice else MutedText
                    )
                }

                Spacer(modifier = Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = card.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = if (isPlaying) Color.White else MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val secText = if (card.durationMs > 0) String.format(" • %.1fs", card.durationMs / 1000f) else ""
                    Text(
                        text = if (isPlaying) "Playing in Voice Stream" else "${card.format}$secText",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (isPlaying) AmberHighlight else MutedText
                    )
                }

                IconButton(
                    onClick = onTogglePin,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("pin_sound_${card.id}")
                ) {
                    Icon(
                        imageVector = if (card.isPinned) Icons.Filled.PushPin else Icons.Outlined.PushPin,
                        contentDescription = "Pin to Floating Panel",
                        tint = if (card.isPinned) AmberHighlight else MutedText
                    )
                }

                Box {
                    IconButton(
                        onClick = { menuExpanded = true },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.MoreVert,
                            contentDescription = "More",
                            tint = MutedText
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("Rename") },
                            leadingIcon = { Icon(Icons.Filled.Edit, contentDescription = "Rename") },
                            onClick = {
                                menuExpanded = false
                                onRenameClick()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Delete", color = SoftRedStop) },
                            leadingIcon = {
                                Icon(Icons.Filled.Delete, contentDescription = "Delete", tint = SoftRedStop)
                            },
                            onClick = {
                                menuExpanded = false
                                onDeleteClick()
                            }
                        )
                    }
                }
            }

            if (isPlaying) {
                Spacer(modifier = Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { playbackProgress },
                    color = AmberHighlight,
                    trackColor = MutedBorder,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                )
            }
        }
    }
}

@Composable
private fun EmptyLibraryCard(onLoadAudioClick: () -> Unit) {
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
                text = "Load MP3, OGG, or WAV audio files from your device.",
                style = MaterialTheme.typography.bodyMedium,
                color = MutedText
            )
            OutlinedButton(
                onClick = onLoadAudioClick,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Icon(Icons.Filled.Add, contentDescription = null)
                Spacer(modifier = Modifier.width(6.dp))
                Text("Load Audio")
            }
        }
    }
}
