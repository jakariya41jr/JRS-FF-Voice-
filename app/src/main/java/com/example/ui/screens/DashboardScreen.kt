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
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.example.R
import com.example.audio.AudioRouteState
import com.example.audio.InjectionMode
import com.example.audio.InjectionStatus
import com.example.data.db.SoundCardEntity
import com.example.data.db.SoundFolderEntity
import com.example.data.repository.FolderTabOrderHelper
import kotlinx.coroutines.delay
import com.example.system.ActivePrivilegeBackend
import com.example.system.RootAccessState
import com.example.system.ShizukuServiceStatus
import com.example.tts.TtsSpeakState
import com.example.tts.TtsVoiceProfile
import com.example.ui.components.AssignFoldersDialog
import com.example.ui.components.DeleteFolderDialog
import com.example.ui.components.FolderEditorDialog
import com.example.ui.theme.ClampedFontScale
import com.example.ui.components.InstantVoiceCard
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
import com.example.ui.theme.folderAccentColor
import kotlin.math.roundToInt

@Composable
fun DashboardScreen(
    rootState: RootAccessState,
    activeBackend: ActivePrivilegeBackend,
    shizukuStatus: ShizukuServiceStatus,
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
    importProgressLabel: String? = null,
    searchQuery: String,
    pinnedOnly: Boolean,
    folders: List<SoundFolderEntity>,
    selectedFolderId: Long?,
    cardToFolderIds: Map<Long, Set<Long>>,
    folderToCardCount: Map<Long, Int>,
    filterTabOrder: List<String>,
    cards: List<SoundCardEntity>,
    ttsSelectedProfile: TtsVoiceProfile = TtsVoiceProfile.GIRL_PORI_MONI,
    ttsSpeakState: TtsSpeakState = TtsSpeakState.Idle,
    ttsEngineBadge: String = "Set Gemini Key in Settings",
    ttsHasApiKey: Boolean = false,
    ttsAndroidFallbackEnabled: Boolean = true,
    onRetryRoot: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenShizukuSettings: () -> Unit,
    onOpenAiVoiceSettings: () -> Unit = onOpenSettings,
    onSelectTtsProfile: (TtsVoiceProfile) -> Unit = {},
    onSpeakInstantVoice: (String) -> Unit = {},
    onStopInstantVoice: () -> Unit = {},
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
    onResetFilters: () -> Unit,
    onSelectFolder: (Long?) -> Unit,
    onCreateFolder: (name: String, colorIndex: Int, assignToCardId: Long?) -> Unit,
    onRenameFolder: (folderId: Long, newName: String) -> Unit,
    onDeleteFolder: (folderId: Long) -> Unit,
    onSetCardInFolder: (cardId: Long, folderId: Long, included: Boolean) -> Unit,
    onFilterTabOrderChange: (List<String>) -> Unit,
    onPlayStopCard: (SoundCardEntity) -> Unit,
    onTogglePinCard: (SoundCardEntity) -> Unit,
    onPickCardThumbnail: (SoundCardEntity) -> Unit,
    onClearCardThumbnail: (SoundCardEntity) -> Unit,
    onRenameCard: (Long, String) -> Unit,
    onDeleteCard: (SoundCardEntity) -> Unit,
    modifier: Modifier = Modifier
) {
    val isRootGranted = activeBackend == ActivePrivilegeBackend.ROOT
    var renamingCard by remember { mutableStateOf<SoundCardEntity?>(null) }
    var renameInput by remember { mutableStateOf("") }
    var showAddAudioDialog by remember { mutableStateOf(false) }
    var dismissNonRootNotice by remember { mutableStateOf(false) }

    var showCreateFolderDialog by remember { mutableStateOf(false) }
    var pendingAssignCardIdForNewFolder by remember { mutableStateOf<Long?>(null) }
    var renamingFolder by remember { mutableStateOf<SoundFolderEntity?>(null) }
    var deletingFolder by remember { mutableStateOf<SoundFolderEntity?>(null) }
    var assigningFoldersCard by remember { mutableStateOf<SoundCardEntity?>(null) }

    val activeFolder = remember(folders, selectedFolderId) {
        folders.firstOrNull { it.id == selectedFolderId }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        TopBarSection(
            activeBackend = activeBackend,
            onRetryRoot = onRetryRoot,
            onOpenSettings = onOpenSettings
        )

        val screenHorizontalPadding = dimensionResource(id = R.dimen.screen_horizontal_padding)
        val screenVerticalPadding = dimensionResource(id = R.dimen.screen_vertical_padding)
        val sectionGap = dimensionResource(id = R.dimen.section_gap)
        val gridColumnGap = dimensionResource(id = R.dimen.grid_column_gap)
        val gridRowGap = dimensionResource(id = R.dimen.grid_row_gap)

        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(horizontal = screenHorizontalPadding, vertical = screenVerticalPadding),
            horizontalArrangement = Arrangement.spacedBy(gridColumnGap),
            verticalArrangement = Arrangement.spacedBy(gridRowGap)
        ) {
            item(key = "top_header_section", span = { GridItemSpan(maxLineSpan) }, contentType = "header") {
                Column(verticalArrangement = Arrangement.spacedBy(sectionGap)) {
                    AnimatedVisibility(
                        visible = activeBackend == ActivePrivilegeBackend.NONE && !dismissNonRootNotice,
                        enter = fadeIn(tween(180)) + expandVertically(tween(200)),
                        exit = fadeOut(tween(140)) + shrinkVertically(tween(180))
                    ) {
                        NonRootNoticeBanner(
                            isChecking = rootState == RootAccessState.CHECKING,
                            shizukuRunning = shizukuStatus.isRunning,
                            onOpenShizukuSettings = onOpenShizukuSettings,
                            onRetryRoot = onRetryRoot,
                            onDismiss = { dismissNonRootNotice = true }
                        )
                    }

                    AnimatedVisibility(
                        visible = !hasOverlayPermission,
                        enter = fadeIn(tween(180)) + expandVertically(tween(200)),
                        exit = fadeOut(tween(140)) + shrinkVertically(tween(180))
                    ) {
                        OverlayPermissionBanner(
                            onRequestOverlayPermission = onRequestOverlayPermission
                        )
                    }

                    ControlDeckCard(
                        isRootGranted = isRootGranted,
                        activeBackend = activeBackend,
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

                    InstantVoiceCard(
                        selectedProfile = ttsSelectedProfile,
                        speakState = ttsSpeakState,
                        engineBadge = ttsEngineBadge,
                        hasApiKey = ttsHasApiKey,
                        androidFallbackEnabled = ttsAndroidFallbackEnabled,
                        onSelectProfile = onSelectTtsProfile,
                        onSpeakOrInject = onSpeakInstantVoice,
                        onStop = onStopInstantVoice,
                        onOpenAiSettings = onOpenAiVoiceSettings
                    )

                    SoundLibraryHeader(
                        volume = volume,
                        normalizeVolume = normalizeVolume,
                        isImporting = isImporting,
                        importProgressLabel = importProgressLabel,
                        searchQuery = searchQuery,
                        pinnedOnly = pinnedOnly,
                        folders = folders,
                        selectedFolderId = selectedFolderId,
                        folderToCardCount = folderToCardCount,
                        filterTabOrder = filterTabOrder,
                        totalVisibleCount = cards.size,
                        onVolumeChange = onVolumeChange,
                        onAddAudioClick = { showAddAudioDialog = true },
                        onSearchChange = onSearchChange,
                        onResetFilters = onResetFilters,
                        onPinnedFilterChange = onPinnedFilterChange,
                        onSelectFolder = onSelectFolder,
                        onCreateFolderClick = {
                            pendingAssignCardIdForNewFolder = null
                            showCreateFolderDialog = true
                        },
                        onRenameFolderClick = { folder -> renamingFolder = folder },
                        onDeleteFolderClick = { folder -> deletingFolder = folder },
                        onFilterTabOrderChange = onFilterTabOrderChange
                    )
                }
            }

            if (cards.isEmpty()) {
                item(key = "empty_library_card", span = { GridItemSpan(maxLineSpan) }, contentType = "empty") {
                    val emptyMessage = when {
                        activeFolder != null ->
                            "\"${activeFolder.name}\" ফোল্ডারে কোনো ক্লিপ নেই। যেকোনো কার্ডের ৩-ডট মেনু থেকে Add to Folder ব্যবহার করুন।"
                        pinnedOnly ->
                            "কোনো পিন করা ক্লিপ পাওয়া যায়নি। কার্ডের পিন আইকনে ট্যাপ করে ওভারলের জন্য পিন করুন।"
                        searchQuery.isNotBlank() ->
                            "\"$searchQuery\" অনুযায়ী কোনো অডিও ক্লিপ মেলেনি।"
                        else ->
                            "Import single/multiple audio files or extract audio from video."
                    }
                    EmptyLibraryCard(
                        subtitle = emptyMessage,
                        onAddAudioClick = { showAddAudioDialog = true }
                    )
                }
            } else {
                items(
                    items = cards,
                    key = { it.id },
                    contentType = { "sound_card" }
                ) { card ->
                    SoundGridCard(
                        card = card,
                        folderCount = cardToFolderIds[card.id]?.size ?: 0,
                        isPlaying = card.id == playingCardId,
                        playbackProgress = if (card.id == playingCardId) playbackProgress else 0f,
                        isRootGranted = true,
                        onPlayStop = { onPlayStopCard(card) },
                        onTogglePin = { onTogglePinCard(card) },
                        onManageFoldersClick = { assigningFoldersCard = card },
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
            targetFolderName = activeFolder?.name,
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

    if (showCreateFolderDialog) {
        FolderEditorDialog(
            title = "New Folder",
            confirmLabel = "Create",
            initialName = "",
            initialColorIndex = folders.size % 6,
            showColorPicker = true,
            onDismiss = {
                showCreateFolderDialog = false
                pendingAssignCardIdForNewFolder = null
            },
            onConfirm = { name, colorIdx ->
                onCreateFolder(name, colorIdx, pendingAssignCardIdForNewFolder)
                showCreateFolderDialog = false
                pendingAssignCardIdForNewFolder = null
            }
        )
    }

    val folderToRename = renamingFolder
    if (folderToRename != null) {
        FolderEditorDialog(
            title = "Rename Folder",
            confirmLabel = "Save",
            initialName = folderToRename.name,
            initialColorIndex = folderToRename.colorIndex,
            showColorPicker = false,
            onDismiss = { renamingFolder = null },
            onConfirm = { newName, _ ->
                onRenameFolder(folderToRename.id, newName)
                renamingFolder = null
            }
        )
    }

    val folderToDelete = deletingFolder
    if (folderToDelete != null) {
        DeleteFolderDialog(
            folder = folderToDelete,
            onDismiss = { deletingFolder = null },
            onConfirmDelete = {
                onDeleteFolder(folderToDelete.id)
                deletingFolder = null
            }
        )
    }

    val cardForFolders = assigningFoldersCard
    if (cardForFolders != null) {
        val currentAssigned = cardToFolderIds[cardForFolders.id].orEmpty()
        AssignFoldersDialog(
            card = cardForFolders,
            folders = folders,
            assignedFolderIds = currentAssigned,
            onToggleFolder = { folderId, included ->
                onSetCardInFolder(cardForFolders.id, folderId, included)
            },
            onCreateNewFolderClick = {
                pendingAssignCardIdForNewFolder = cardForFolders.id
                showCreateFolderDialog = true
            },
            onDismiss = { assigningFoldersCard = null }
        )
    }
}

@Composable
private fun TopBarSection(
    activeBackend: ActivePrivilegeBackend,
    onRetryRoot: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val badgeInteraction = remember { MutableInteractionSource() }
    val settingsInteraction = remember { MutableInteractionSource() }

    val badgeTargetColor = when (activeBackend) {
        ActivePrivilegeBackend.ROOT -> EmeraldActive
        ActivePrivilegeBackend.SHIZUKU -> VioletPlaying
        ActivePrivilegeBackend.CHECKING -> AmberHighlight
        ActivePrivilegeBackend.NONE -> CyanVoice
    }
    val badgeColor by animateColorAsState(
        targetValue = badgeTargetColor,
        animationSpec = tween(200),
        label = "root_badge_color"
    )
    val badgeText = when (activeBackend) {
        ActivePrivilegeBackend.ROOT -> "ROOT OK"
        ActivePrivilegeBackend.SHIZUKU -> "SHIZUKU"
        ActivePrivilegeBackend.CHECKING -> "CHECKING"
        ActivePrivilegeBackend.NONE -> "FALLBACK"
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
                .padding(horizontal = dimensionResource(id = R.dimen.screen_horizontal_padding), vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.jrs_ff_logo),
                        contentDescription = "JRS FF Voice Logo",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                    )
                    Text(
                        text = "JRS FF Voice",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )

                    ClampedFontScale {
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
                                softWrap = false,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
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

@Composable
private fun NonRootNoticeBanner(
    isChecking: Boolean,
    shizukuRunning: Boolean,
    onOpenShizukuSettings: () -> Unit,
    onRetryRoot: () -> Unit,
    onDismiss: () -> Unit
) {
    val shizukuInteraction = remember { MutableInteractionSource() }
    val retryInteraction = remember { MutableInteractionSource() }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MutedSurface.copy(alpha = 0.92f),
        border = BorderStroke(1.dp, VioletPlaying.copy(alpha = 0.65f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("non_root_notice_banner")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Security,
                        contentDescription = "Non-Root Mode",
                        tint = CyanVoice
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (isChecking) "Root চেক করা হচ্ছে..." else "Non-Root Mode চালু আছে",
                        style = MaterialTheme.typography.titleMedium,
                        color = CyanVoice
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("dismiss_non_root_notice")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Dismiss Notice",
                        tint = MutedText,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            Text(
                text = if (shizukuRunning) {
                    "Root পাওয়া যায়নি, তবে Shizuku চালু আছে। Settings -> Shizuku থেকে পারমিশন দিন।"
                } else {
                    "Root পাওয়া যায়নি বা ডিনাই করা হয়েছে। সাউন্ডবোর্ড এখন Non-Root মোডে চলছে — Shizuku সেটআপ করতে Settings -> Shizuku খুলুন।"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onOpenShizukuSettings,
                    interactionSource = shizukuInteraction,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = VioletPlaying,
                        contentColor = Color.White
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .weight(1.2f)
                        .heightIn(min = 48.dp)
                        .pressScale(shizukuInteraction)
                        .testTag("open_shizuku_from_banner_button")
                ) {
                    Text("Settings → Shizuku", fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                OutlinedButton(
                    onClick = onRetryRoot,
                    interactionSource = retryInteraction,
                    border = BorderStroke(1.dp, CyanVoice.copy(alpha = 0.5f)),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .weight(0.8f)
                        .heightIn(min = 48.dp)
                        .pressScale(retryInteraction)
                        .testTag("retry_root_button")
                ) {
                    Icon(Icons.Filled.Refresh, contentDescription = "Retry Root", tint = CyanVoice, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Root", color = CyanVoice, maxLines = 1)
                }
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
    activeBackend: ActivePrivilegeBackend,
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
    val idleBorderAccent = when (activeBackend) {
        ActivePrivilegeBackend.ROOT -> EmeraldActive.copy(alpha = 0.78f)
        ActivePrivilegeBackend.SHIZUKU -> VioletPlaying.copy(alpha = 0.78f)
        ActivePrivilegeBackend.CHECKING -> AmberHighlight.copy(alpha = 0.78f)
        ActivePrivilegeBackend.NONE -> CyanVoice.copy(alpha = 0.72f)
    }
    val statusBorder by animateColorAsState(
        targetValue = if (routeState == AudioRouteState.IDLE_MIC_BLOCKED) idleBorderAccent else targetStatusColor,
        animationSpec = tween(200),
        label = "status_border"
    )

    val injBadgeColor by animateColorAsState(
        targetValue = when (injectionStatus.mode) {
            InjectionMode.ACTIVE_AUDIOPOLICY, InjectionMode.ACTIVE_ALSA_LOOPBACK -> EmeraldActive
            InjectionMode.STARTING, InjectionMode.SPEAKER_FALLBACK -> AmberHighlight
            InjectionMode.FAILED -> SoftRedStop
            InjectionMode.OFF -> MutedText
        },
        animationSpec = tween(180),
        label = "inj_badge_color"
    )
    val injBtnBg by animateColorAsState(
        targetValue = when (injectionStatus.mode) {
            InjectionMode.ACTIVE_AUDIOPOLICY, InjectionMode.ACTIVE_ALSA_LOOPBACK -> EmeraldActive
            InjectionMode.STARTING -> AmberHighlight
            InjectionMode.SPEAKER_FALLBACK -> AmberHighlight.copy(alpha = 0.20f)
            InjectionMode.FAILED -> SoftRedStop.copy(alpha = 0.22f)
            InjectionMode.OFF -> MutedCard
        },
        animationSpec = tween(180),
        label = "inj_btn_bg"
    )
    val injBtnContent by animateColorAsState(
        targetValue = when (injectionStatus.mode) {
            InjectionMode.ACTIVE_AUDIOPOLICY, InjectionMode.ACTIVE_ALSA_LOOPBACK, InjectionMode.STARTING -> Color(0xFF051A12)
            InjectionMode.SPEAKER_FALLBACK -> AmberHighlight
            InjectionMode.FAILED -> SoftRedStop
            InjectionMode.OFF -> MaterialTheme.colorScheme.onSurface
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
        targetValue = if (myVoiceEnabled) EmeraldActive else CyanVoice.copy(alpha = 0.65f),
        animationSpec = tween(180),
        label = "my_voice_border"
    )
    val overlayBtnBg by animateColorAsState(
        targetValue = if (isOverlayRunning) EmeraldActive else CyanVoice.copy(alpha = 0.14f),
        animationSpec = tween(180),
        label = "overlay_btn_bg"
    )
    val overlayBtnContent by animateColorAsState(
        targetValue = if (isOverlayRunning) Color(0xFF051A12) else CyanVoice,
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
            when (injectionStatus.mode) {
                InjectionMode.ACTIVE_AUDIOPOLICY, InjectionMode.ACTIVE_ALSA_LOOPBACK ->
                    "Live Mic ON — Mixing into Free Fire VC"
                InjectionMode.SPEAKER_FALLBACK ->
                    "My Voice ON (Fallback — Soundboard Active)"
                else ->
                    "My Voice ON (Enable Injection for VC)"
            }
        }
        AudioRouteState.IDLE_MIC_BLOCKED -> {
            when {
                injectionStatus.mode == InjectionMode.ACTIVE_AUDIOPOLICY ->
                    "Root AudioPolicy Ready — Live Mic Isolated"
                injectionStatus.mode == InjectionMode.SPEAKER_FALLBACK ->
                    "Fallback Active — Soundboard & Controls Ready"
                activeBackend == ActivePrivilegeBackend.SHIZUKU ->
                    "Shizuku Mode Active — Soundboard Ready"
                activeBackend == ActivePrivilegeBackend.NONE ->
                    "Non-Root Mode — Local Soundboard Ready"
                else ->
                    "Idle — Mic Normal / Soundboard Ready"
            }
        }
    }

    val compactStatusLabel = when (routeState) {
        AudioRouteState.PLAYING_SOUNDBOARD -> playingCardTitle ?: "Playing"
        AudioRouteState.MY_VOICE_ON -> "Mic Live"
        AudioRouteState.IDLE_MIC_BLOCKED -> "Idle"
    }
    val backendMiniLabel = when (activeBackend) {
        ActivePrivilegeBackend.ROOT -> "ROOT OK"
        ActivePrivilegeBackend.SHIZUKU -> "SHIZUKU"
        ActivePrivilegeBackend.CHECKING -> "CHECK"
        ActivePrivilegeBackend.NONE -> "FALLBACK"
    }
    val backendMiniColor = when (activeBackend) {
        ActivePrivilegeBackend.ROOT -> EmeraldActive
        ActivePrivilegeBackend.SHIZUKU -> VioletPlaying
        ActivePrivilegeBackend.CHECKING -> AmberHighlight
        ActivePrivilegeBackend.NONE -> CyanVoice
    }
    val injToggleBorder = when (injectionStatus.mode) {
        InjectionMode.ACTIVE_AUDIOPOLICY, InjectionMode.ACTIVE_ALSA_LOOPBACK -> EmeraldActive
        InjectionMode.STARTING, InjectionMode.SPEAKER_FALLBACK -> AmberHighlight
        InjectionMode.FAILED -> SoftRedStop
        InjectionMode.OFF -> AmberHighlight.copy(alpha = 0.72f)
    }
    val injToggleTitle = when (injectionStatus.mode) {
        InjectionMode.ACTIVE_AUDIOPOLICY, InjectionMode.ACTIVE_ALSA_LOOPBACK -> "Injection: ON"
        InjectionMode.STARTING -> "Starting..."
        InjectionMode.SPEAKER_FALLBACK -> "Fallback • Retry"
        InjectionMode.FAILED -> "Retry Injection"
        InjectionMode.OFF -> if (isRootGranted) "Injection: OFF" else "Start Injection"
    }
    val injToggleSub = when (injectionStatus.mode) {
        InjectionMode.ACTIVE_AUDIOPOLICY -> "AudioPolicy"
        InjectionMode.ACTIVE_ALSA_LOOPBACK -> "ALSA Loop"
        InjectionMode.STARTING -> "Binding route"
        InjectionMode.SPEAKER_FALLBACK -> "Speaker mode"
        InjectionMode.FAILED -> "Tap to reset"
        InjectionMode.OFF -> if (isRootGranted) "Tap to enable" else "Tap to probe"
    }

    val sectionGap = dimensionResource(id = R.dimen.section_gap)
    val cardMinHeight = dimensionResource(id = R.dimen.control_card_min_height)
    val cardPadH = dimensionResource(id = R.dimen.card_compact_padding_h)
    val cardPadV = dimensionResource(id = R.dimen.card_compact_padding_v)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(animationSpec = tween(160)),
        verticalArrangement = Arrangement.spacedBy(sectionGap)
    ) {
        // Cards 1 & 2: Idle/Mic Status + Injection Toggle side-by-side
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(sectionGap)
        ) {
            // Card 1: Idle / Mic Status
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = statusBg,
                border = BorderStroke(1.25.dp, statusBorder),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = cardMinHeight)
            ) {
                ClampedFontScale {
                    Column(
                        modifier = Modifier.padding(horizontal = cardPadH, vertical = cardPadV),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Icon(
                                imageVector = when (routeState) {
                                    AudioRouteState.PLAYING_SOUNDBOARD -> Icons.Filled.GraphicEq
                                    AudioRouteState.MY_VOICE_ON -> Icons.Filled.Mic
                                    AudioRouteState.IDLE_MIC_BLOCKED -> Icons.Filled.MicOff
                                },
                                contentDescription = statusText,
                                tint = statusColor,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = compactStatusLabel,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = statusColor,
                                softWrap = false,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Surface(
                                shape = RoundedCornerShape(5.dp),
                                color = backendMiniColor.copy(alpha = 0.16f),
                                border = BorderStroke(0.75.dp, backendMiniColor.copy(alpha = 0.7f))
                            ) {
                                Text(
                                    text = backendMiniLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = backendMiniColor,
                                    softWrap = false,
                                    maxLines = 1,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                )
                            }
                            Text(
                                text = injectionStatus.label,
                                style = MaterialTheme.typography.labelSmall,
                                color = injBadgeColor,
                                softWrap = false,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("injection_status_badge")
                            )
                        }

                        AnimatedVisibility(
                            visible = routeState == AudioRouteState.PLAYING_SOUNDBOARD,
                            enter = fadeIn(tween(150)) + expandVertically(tween(160)),
                            exit = fadeOut(tween(120)) + shrinkVertically(tween(140))
                        ) {
                            LinearProgressIndicator(
                                progress = { playbackProgress },
                                color = VioletPlaying,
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

            // Card 2: Injection Toggle
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = injBtnBg,
                border = BorderStroke(1.25.dp, injToggleBorder),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = cardMinHeight)
                    .pressScale(injectionInteraction)
                    .clip(RoundedCornerShape(14.dp))
                    .clickable(
                        interactionSource = injectionInteraction,
                        indication = androidx.compose.material3.ripple(),
                        enabled = injectionStatus.mode != InjectionMode.STARTING,
                        onClick = onToggleInjection
                    )
                    .testTag("injection_toggle_button")
            ) {
                ClampedFontScale {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = cardPadH, vertical = cardPadV),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.GraphicEq,
                            contentDescription = "Free Fire Voice Injection",
                            tint = injBtnContent,
                            modifier = Modifier.size(18.dp)
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(1.dp)
                        ) {
                            Text(
                                text = injToggleTitle,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = injBtnContent,
                                softWrap = false,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = injToggleSub,
                                style = MaterialTheme.typography.labelSmall,
                                color = injBtnContent.copy(alpha = 0.8f),
                                softWrap = false,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        if (!injectionStatus.diagnosticReason.isNullOrBlank()) {
            Text(
                text = injectionStatus.diagnosticReason,
                style = MaterialTheme.typography.bodySmall,
                color = if (injectionStatus.mode == InjectionMode.FAILED) SoftRedStop else MutedText,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
        }

        // Card 3: My Voice (Isolated)
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = myVoiceBg,
            border = BorderStroke(1.25.dp, myVoiceBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = cardPadH, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = if (myVoiceEnabled) Icons.Filled.Mic else Icons.Filled.MicOff,
                    contentDescription = null,
                    tint = if (myVoiceEnabled) CyanVoice else MutedText,
                    modifier = Modifier.size(18.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (myVoiceEnabled) "My Voice (Live Mix)" else "My Voice (Isolated)",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = if (myVoiceEnabled) CyanVoice else MaterialTheme.colorScheme.onSurface,
                        softWrap = false,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val isDeepActive = injectionStatus.mode == InjectionMode.ACTIVE_AUDIOPOLICY ||
                        injectionStatus.mode == InjectionMode.ACTIVE_ALSA_LOOPBACK
                    val subtitle = when {
                        myVoiceEnabled && isDeepActive -> "Mic mixed into Free Fire VC"
                        myVoiceEnabled -> "Fallback — soundboard active"
                        else -> "Only soundboard goes to VC"
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (myVoiceEnabled) EmeraldActive else MutedText,
                        softWrap = false,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Switch(
                    checked = myVoiceEnabled,
                    onCheckedChange = onMyVoiceChange,
                    enabled = true,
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

        // Card 4: Floating Controls
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MutedSurface,
            border = BorderStroke(1.dp, MutedBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            ClampedFontScale {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = cardPadH, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(sectionGap)
                ) {
                    Button(
                        onClick = onToggleOverlay,
                        interactionSource = overlayInteraction,
                        enabled = true,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = overlayBtnBg,
                            contentColor = overlayBtnContent,
                            disabledContainerColor = MutedCard.copy(alpha = 0.5f),
                            disabledContentColor = MutedText
                        ),
                        border = BorderStroke(
                            1.25.dp,
                            if (isOverlayRunning) EmeraldActive else CyanVoice.copy(alpha = 0.85f)
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .pressScale(overlayInteraction)
                            .testTag("floating_panel_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Layers,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = if (isOverlayRunning) "Stop Overlay" else "Start Floating",
                            softWrap = false,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Button(
                        onClick = onStopAll,
                        interactionSource = stopInteraction,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = SoftRedStop,
                            contentColor = Color.White
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .pressScale(stopInteraction)
                            .testTag("stop_all_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Stop,
                            contentDescription = "Stop All",
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "Stop All",
                            fontWeight = FontWeight.Bold,
                            softWrap = false,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

private const val KEY_ADD_FOLDER_CHIP = "builtin:add_folder"

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SoundLibraryHeader(
    volume: Float,
    normalizeVolume: Boolean,
    isImporting: Boolean,
    importProgressLabel: String? = null,
    searchQuery: String,
    pinnedOnly: Boolean,
    folders: List<SoundFolderEntity>,
    selectedFolderId: Long?,
    folderToCardCount: Map<Long, Int>,
    filterTabOrder: List<String>,
    totalVisibleCount: Int,
    onVolumeChange: (Float) -> Unit,
    onAddAudioClick: () -> Unit,
    onSearchChange: (String) -> Unit,
    onResetFilters: () -> Unit,
    onPinnedFilterChange: (Boolean) -> Unit,
    onSelectFolder: (Long?) -> Unit,
    onCreateFolderClick: () -> Unit,
    onRenameFolderClick: (SoundFolderEntity) -> Unit,
    onDeleteFolderClick: (SoundFolderEntity) -> Unit,
    onFilterTabOrderChange: (List<String>) -> Unit
) {
    val addAudioInteraction = remember { MutableInteractionSource() }
    val addFolderInteraction = remember { MutableInteractionSource() }
    val activeFolder = remember(folders, selectedFolderId) {
        folders.firstOrNull { it.id == selectedFolderId }
    }
    val foldersById = remember(folders) { folders.associateBy { it.id } }
    val resolvedOrder = remember(filterTabOrder, folders) {
        FolderTabOrderHelper.resolveOrderedKeys(filterTabOrder, folders)
    }

    var localOrder by remember { mutableStateOf(resolvedOrder) }
    var pendingCommittedOrder by remember { mutableStateOf<List<String>?>(null) }
    var draggedKey by remember { mutableStateOf<String?>(null) }
    var grabOffsetPx by remember { mutableFloatStateOf(0f) }
    var dragTouchX by remember { mutableFloatStateOf(0f) }

    val listState = rememberLazyListState()
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val edgeThresholdPx = remember(density) { with(density) { 44.dp.toPx() } }
    val edgeScrollStepPx = remember(density) { with(density) { 10.dp.toPx() } }

    val latestOrder by rememberUpdatedState(localOrder)
    val latestOnOrderChange by rememberUpdatedState(onFilterTabOrderChange)
    val latestResolvedOrder by rememberUpdatedState(resolvedOrder)
    val latestPinnedOnly by rememberUpdatedState(pinnedOnly)
    val latestSelectedFolderId by rememberUpdatedState(selectedFolderId)
    val latestOnResetFilters by rememberUpdatedState(onResetFilters)
    val latestOnPinnedFilterChange by rememberUpdatedState(onPinnedFilterChange)
    val latestOnSelectFolder by rememberUpdatedState(onSelectFolder)

    fun checkAndPerformSwap() {
        val activeKey = draggedKey ?: return
        val curOrder = latestOrder
        val curIdx = curOrder.indexOf(activeKey)
        if (curIdx < 0) return
        val visible = listState.layoutInfo.visibleItemsInfo
        val draggedInfo = visible.firstOrNull { it.key == activeKey } ?: return
        val draggedLeft = dragTouchX - grabOffsetPx
        val draggedCenter = draggedLeft + draggedInfo.size * 0.5f

        if (curIdx < curOrder.lastIndex) {
            val nextInfo = visible.firstOrNull { it.key == curOrder[curIdx + 1] }
            if (nextInfo != null && draggedCenter > nextInfo.offset + nextInfo.size * 0.55f) {
                val anchorIdx = listState.firstVisibleItemIndex
                val anchorOff = listState.firstVisibleItemScrollOffset
                localOrder = FolderTabOrderHelper.moveItem(curOrder, curIdx, curIdx + 1)
                listState.requestScrollToItem(anchorIdx, anchorOff)
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                return
            }
        }
        if (curIdx > 0) {
            val prevInfo = visible.firstOrNull { it.key == curOrder[curIdx - 1] }
            if (prevInfo != null && draggedCenter < prevInfo.offset + prevInfo.size * 0.45f) {
                val anchorIdx = listState.firstVisibleItemIndex
                val anchorOff = listState.firstVisibleItemScrollOffset
                localOrder = FolderTabOrderHelper.moveItem(curOrder, curIdx, curIdx - 1)
                listState.requestScrollToItem(anchorIdx, anchorOff)
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            }
        }
    }

    LaunchedEffect(resolvedOrder, draggedKey) {
        if (draggedKey != null) return@LaunchedEffect
        val pending = pendingCommittedOrder
        if (pending != null) {
            if (resolvedOrder == pending || resolvedOrder.toSet() != localOrder.toSet()) {
                pendingCommittedOrder = null
                localOrder = resolvedOrder
            }
        } else if (localOrder != resolvedOrder) {
            localOrder = resolvedOrder
        }
    }

    LaunchedEffect(draggedKey) {
        val activeKey = draggedKey ?: return@LaunchedEffect
        while (draggedKey == activeKey) {
            val info = listState.layoutInfo
            val delta = when {
                dragTouchX < info.viewportStartOffset + edgeThresholdPx -> -edgeScrollStepPx
                dragTouchX > info.viewportEndOffset - edgeThresholdPx -> edgeScrollStepPx
                else -> 0f
            }
            if (delta != 0f) {
                val scrolled = listState.scrollBy(delta)
                if (scrolled != 0f) {
                    checkAndPerformSwap()
                }
            }
            delay(16L)
        }
    }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MutedSurface,
        border = BorderStroke(1.dp, MutedBorder),
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(tween(160))
    ) {
        val libraryPad = dimensionResource(id = R.dimen.library_header_padding)
        val libraryGap = dimensionResource(id = R.dimen.library_header_gap)
        val volumeSliderHeight = dimensionResource(id = R.dimen.volume_slider_height)

        Column(
            modifier = Modifier.padding(libraryPad),
            verticalArrangement = Arrangement.spacedBy(libraryGap)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f, fill = true)
                ) {
                    Text(
                        text = "Sound Library ($totalVisibleCount)",
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    AnimatedVisibility(
                        visible = normalizeVolume,
                        enter = fadeIn(tween(150)),
                        exit = fadeOut(tween(120))
                    ) {
                        ClampedFontScale {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = EmeraldActive.copy(alpha = 0.14f),
                                border = BorderStroke(1.dp, EmeraldActive.copy(alpha = 0.55f))
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Equalizer,
                                        contentDescription = "Steady Volume",
                                        tint = EmeraldActive,
                                        modifier = Modifier.size(11.dp)
                                    )
                                    Spacer(modifier = Modifier.width(2.dp))
                                    Text(
                                        text = "Steady",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = EmeraldActive,
                                        softWrap = false,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }

                ClampedFontScale {
                    Button(
                        onClick = onAddAudioClick,
                        interactionSource = addAudioInteraction,
                        enabled = !isImporting,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = VioletPlaying,
                            contentColor = Color.White
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .wrapContentWidth()
                            .heightIn(min = 38.dp)
                            .pressScale(addAudioInteraction)
                            .testTag("add_audio_button")
                    ) {
                        if (isImporting) {
                            CircularProgressIndicator(
                                color = Color.White,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(15.dp)
                            )
                        } else {
                            Icon(
                                Icons.Filled.Add,
                                contentDescription = "Add Audio",
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = if (isImporting) {
                                importProgressLabel ?: "Importing"
                            } else {
                                "Add Audio"
                            },
                            softWrap = false,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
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
                    style = MaterialTheme.typography.labelMedium,
                    softWrap = false,
                    maxLines = 1,
                    modifier = Modifier.width(38.dp)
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
                        .height(volumeSliderHeight)
                        .testTag("volume_slider")
                )
            }

            OutlinedTextField(
                value = searchQuery,
                onValueChange = onSearchChange,
                placeholder = { Text("Search clips...", color = MutedText, maxLines = 1, overflow = TextOverflow.Ellipsis) },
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

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                LazyRow(
                    state = listState,
                    userScrollEnabled = draggedKey == null,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .pointerInput(Unit) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = { startOffset ->
                                    val hitItem = listState.layoutInfo.visibleItemsInfo.firstOrNull { info ->
                                        val key = info.key as? String
                                        key != null &&
                                            key != KEY_ADD_FOLDER_CHIP &&
                                            startOffset.x >= info.offset &&
                                            startOffset.x <= info.offset + info.size
                                    } ?: return@detectDragGesturesAfterLongPress
                                    val key = hitItem.key as String
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    draggedKey = key
                                    grabOffsetPx = startOffset.x - hitItem.offset
                                    dragTouchX = startOffset.x
                                },
                                onDrag = { change, _ ->
                                    if (draggedKey == null) return@detectDragGesturesAfterLongPress
                                    change.consume()
                                    dragTouchX = change.position.x
                                    checkAndPerformSwap()
                                },
                                onDragEnd = {
                                    val activeKey = draggedKey ?: return@detectDragGesturesAfterLongPress
                                    if (activeKey.isNotEmpty()) {
                                        val finalOrder = latestOrder
                                        val changed = finalOrder != latestResolvedOrder
                                        draggedKey = null
                                        grabOffsetPx = 0f
                                        if (changed) {
                                            pendingCommittedOrder = finalOrder
                                            latestOnOrderChange(finalOrder)
                                        }
                                    }
                                },
                                onDragCancel = {
                                    draggedKey = null
                                    grabOffsetPx = 0f
                                    localOrder = pendingCommittedOrder ?: latestResolvedOrder
                                }
                            )
                        }
                ) {
                    items(
                        items = localOrder,
                        key = { it },
                        contentType = { tabKey ->
                            when (tabKey) {
                                FolderTabOrderHelper.KEY_ALL_SOUNDS -> "tab_all"
                                FolderTabOrderHelper.KEY_PINNED -> "tab_pinned"
                                else -> "tab_folder"
                            }
                        }
                    ) { tabKey ->
                        val isDragging = draggedKey == tabKey
                        Box(
                            modifier = Modifier
                                .zIndex(if (isDragging) 10f else 0f)
                                .graphicsLayer {
                                    if (isDragging) {
                                        val info = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == tabKey }
                                        translationX = if (info != null) {
                                            (dragTouchX - grabOffsetPx) - info.offset
                                        } else {
                                            0f
                                        }
                                        scaleX = 1.05f
                                        scaleY = 1.05f
                                        alpha = 0.94f
                                        shadowElevation = 12f
                                    } else {
                                        translationX = 0f
                                        scaleX = 1f
                                        scaleY = 1f
                                        alpha = 1f
                                        shadowElevation = 0f
                                    }
                                }
                        ) {
                            when (tabKey) {
                                FolderTabOrderHelper.KEY_ALL_SOUNDS -> {
                                    val allSelected = !pinnedOnly && selectedFolderId == null
                                    val allTabInteraction = remember { MutableInteractionSource() }
                                    FilterChip(
                                        selected = allSelected,
                                        onClick = { if (draggedKey == null) latestOnResetFilters() },
                                        interactionSource = allTabInteraction,
                                        label = { Text("All Sounds") },
                                        border = if (isDragging) {
                                            FilterChipDefaults.filterChipBorder(
                                                enabled = true,
                                                selected = allSelected,
                                                borderColor = CyanVoice,
                                                borderWidth = 1.5.dp
                                            )
                                        } else {
                                            FilterChipDefaults.filterChipBorder(
                                                enabled = true,
                                                selected = allSelected
                                            )
                                        },
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = CyanVoice,
                                            selectedLabelColor = Color(0xFF061318)
                                        ),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .pressScale(allTabInteraction, pressedScale = 0.96f)
                                            .testTag("filter_all_sounds")
                                    )
                                }
                                FolderTabOrderHelper.KEY_PINNED -> {
                                    val pinnedTabInteraction = remember { MutableInteractionSource() }
                                    FilterChip(
                                        selected = pinnedOnly,
                                        onClick = {
                                            if (draggedKey == null) {
                                                latestOnPinnedFilterChange(!latestPinnedOnly)
                                            }
                                        },
                                        interactionSource = pinnedTabInteraction,
                                        label = { Text("Pinned to Overlay") },
                                        border = if (isDragging) {
                                            FilterChipDefaults.filterChipBorder(
                                                enabled = true,
                                                selected = pinnedOnly,
                                                borderColor = AmberHighlight,
                                                borderWidth = 1.5.dp
                                            )
                                        } else {
                                            FilterChipDefaults.filterChipBorder(
                                                enabled = true,
                                                selected = pinnedOnly
                                            )
                                        },
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = AmberHighlight,
                                            selectedLabelColor = Color(0xFF11151B)
                                        ),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .pressScale(pinnedTabInteraction, pressedScale = 0.96f)
                                            .testTag("filter_pinned_overlay")
                                    )
                                }
                                else -> {
                                    val fId = FolderTabOrderHelper.parseFolderId(tabKey)
                                    val folder = fId?.let { foldersById[it] }
                                    if (folder != null) {
                                        val isSelected = selectedFolderId == folder.id
                                        val accent = folderAccentColor(folder.colorIndex)
                                        val count = folderToCardCount[folder.id] ?: 0
                                        Surface(
                                            shape = RoundedCornerShape(10.dp),
                                            color = if (isSelected) accent else MutedCard,
                                            border = BorderStroke(
                                                width = if (isDragging) 1.5.dp else 1.dp,
                                                color = if (isSelected || isDragging) accent else accent.copy(alpha = 0.45f)
                                            ),
                                            modifier = Modifier
                                                .heightIn(min = 48.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                                .clickable {
                                                    if (draggedKey == null) {
                                                        val targetId = folder.id
                                                        if (latestSelectedFolderId == targetId) {
                                                            latestOnSelectFolder(null)
                                                        } else {
                                                            latestOnSelectFolder(targetId)
                                                        }
                                                    }
                                                }
                                                .testTag("filter_folder_${folder.id}")
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(8.dp)
                                                        .clip(CircleShape)
                                                        .background(if (isSelected) Color(0xFF0A1014) else accent)
                                                )
                                                Text(
                                                    text = "${folder.name} ($count)",
                                                    style = MaterialTheme.typography.labelLarge,
                                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                                    color = if (isSelected) Color(0xFF0A1014) else MaterialTheme.colorScheme.onSurface,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    item(key = KEY_ADD_FOLDER_CHIP, contentType = "add_folder") {
                        OutlinedButton(
                            onClick = onCreateFolderClick,
                            interactionSource = addFolderInteraction,
                            border = BorderStroke(1.dp, CyanVoice.copy(alpha = 0.55f)),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .pressScale(addFolderInteraction, pressedScale = 0.96f)
                                .testTag("add_folder_chip")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.CreateNewFolder,
                                contentDescription = "New Folder",
                                tint = CyanVoice,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = "+ Folder",
                                style = MaterialTheme.typography.labelLarge,
                                color = CyanVoice,
                                maxLines = 1
                            )
                        }
                    }
                }

                Text(
                    text = if (draggedKey != null) {
                        "ডানে-বামে সরিয়ে ছেড়ে দিন..."
                    } else {
                        "ট্যাব সাজাতে যেকোনো চিপ চেপে ধরে ডানে-বামে সরান"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (draggedKey != null) CyanVoice else MutedText.copy(alpha = 0.72f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 2.dp)
                )
            }

            AnimatedVisibility(
                visible = activeFolder != null,
                enter = fadeIn(tween(150)) + expandVertically(tween(160)),
                exit = fadeOut(tween(120)) + shrinkVertically(tween(140))
            ) {
                activeFolder?.let { folder ->
                    val accent = folderAccentColor(folder.colorIndex)
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = accent.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, accent.copy(alpha = 0.45f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Folder,
                                    contentDescription = null,
                                    tint = accent,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = folder.name,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(
                                    onClick = { onRenameFolderClick(folder) },
                                    modifier = Modifier.testTag("rename_active_folder_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Edit,
                                        contentDescription = "Rename Folder",
                                        tint = accent,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                IconButton(
                                    onClick = { onDeleteFolderClick(folder) },
                                    modifier = Modifier.testTag("delete_active_folder_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Delete,
                                        contentDescription = "Delete Folder",
                                        tint = SoftRedStop,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AddAudioDialog(
    targetFolderName: String?,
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
                if (!targetFolderName.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = CyanVoice.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, CyanVoice.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Folder,
                                contentDescription = null,
                                tint = CyanVoice,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Adding to: $targetFolderName & All Sounds",
                                style = MaterialTheme.typography.bodySmall,
                                color = CyanVoice,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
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
                                "Select one or more videos to extract audio & covers",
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
private fun EmptyLibraryCard(
    subtitle: String,
    onAddAudioClick: () -> Unit
) {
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
                text = subtitle,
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
