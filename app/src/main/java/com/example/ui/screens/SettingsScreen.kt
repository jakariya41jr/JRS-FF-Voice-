package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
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
import com.example.BuildConfig
import com.example.audio.InjectionMode
import com.example.audio.InjectionStatus
import com.example.auth.AuthSession
import com.example.auth.SessionExpiryFormatter
import com.example.auth.SessionExpiryState
import com.example.backup.DuplicateImportMode
import com.example.backup.ParsedVoicePack
import com.example.security.NativeGateStatus
import com.example.system.ActivePrivilegeBackend
import com.example.system.PrivilegeModePreference
import com.example.system.RootAccessState
import com.example.system.RootAudioCapabilities
import com.example.system.ShizukuServiceStatus
import com.example.system.VoiceChatRouteMode
import com.example.tts.TtsKeyTestState
import com.example.tts.TtsVoiceProfile
import com.example.ui.components.AiVoiceSettingsCard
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

@Composable
fun SettingsScreen(
    activeSession: AuthSession? = null,
    resolveGateStatus: () -> NativeGateStatus = { NativeGateStatus.UNAUTHENTICATED },
    rootState: RootAccessState,
    activeBackend: ActivePrivilegeBackend,
    privilegeModePreference: PrivilegeModePreference,
    shizukuStatus: ShizukuServiceStatus,
    focusShizukuSection: Boolean,
    focusAiSection: Boolean = false,
    audioCapabilities: RootAudioCapabilities,
    injectionStatus: InjectionStatus,
    myVoiceEnabled: Boolean = false,
    hasOverlayPermission: Boolean,
    isOverlayRunning: Boolean,
    rootHalGuard: Boolean,
    normalizeVolume: Boolean,
    totalCardCount: Int,
    isPackBusy: Boolean,
    pendingVoicePack: ParsedVoicePack?,
    ttsHasApiKey: Boolean = false,
    ttsMaskedKey: String = "",
    ttsIsKeystoreDegraded: Boolean = false,
    ttsDetectedModel: String? = null,
    ttsDetectedEngineLabel: String = "",
    ttsKeyTestState: TtsKeyTestState = TtsKeyTestState.Idle,
    ttsSelectedProfile: TtsVoiceProfile = TtsVoiceProfile.GIRL_PORI_MONI,
    ttsAndroidFallbackEnabled: Boolean = true,
    onBack: () -> Unit,
    onCheckRoot: () -> Unit,
    onPrivilegeModeChange: (PrivilegeModePreference) -> Unit,
    onRequestShizukuPermission: () -> Unit,
    onRefreshShizukuStatus: () -> Unit,
    onReProbeAudioRoute: () -> Unit,
    onToggleInjection: () -> Unit,
    onMyVoiceChange: (Boolean) -> Unit = {},
    onRequestOverlayPermission: () -> Unit,
    onToggleOverlay: () -> Unit,
    onRootHalGuardChange: (Boolean) -> Unit,
    onNormalizeVolumeChange: (Boolean) -> Unit,
    onExportVoicePackClick: () -> Unit,
    onImportVoicePackClick: () -> Unit,
    onConfirmMergePack: (DuplicateImportMode) -> Unit,
    onDismissPendingPack: () -> Unit,
    onTestAndSaveGeminiKey: (String) -> Unit = {},
    onClearGeminiKey: () -> Unit = {},
    onSelectTtsProfile: (TtsVoiceProfile) -> Unit = {},
    onTtsAndroidFallbackChange: (Boolean) -> Unit = {},
    onLogout: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    BackHandler(onBack = onBack)

    val scrollState = rememberScrollState()
    var showShizukuGuide by remember(focusShizukuSection, shizukuStatus.isRunning) {
        mutableStateOf(focusShizukuSection || !shizukuStatus.isRunning || !shizukuStatus.isPermissionGranted)
    }
    LaunchedEffect(focusShizukuSection, focusAiSection) {
        onRefreshShizukuStatus()
        if (focusAiSection) {
            scrollState.animateScrollTo(0)
        } else if (focusShizukuSection) {
            scrollState.animateScrollTo(520)
        }
    }

    val isRootGranted = rootState == RootAccessState.GRANTED
    var nowTickMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(activeSession?.expiresAtMillis) {
        while (true) {
            nowTickMillis = System.currentTimeMillis()
            kotlinx.coroutines.delay(30_000L)
        }
    }
    val sessionExpiryDisplay = remember(activeSession, nowTickMillis) {
        SessionExpiryFormatter.format(
            session = activeSession,
            gateStatus = resolveGateStatus(),
            nowMillis = nowTickMillis
        )
    }
    val backInteraction = remember { MutableInteractionSource() }
    val checkRootInteraction = remember { MutableInteractionSource() }
    val overlayInteraction = remember { MutableInteractionSource() }
    val exportInteraction = remember { MutableInteractionSource() }
    val importInteraction = remember { MutableInteractionSource() }
    val logoutInteraction = remember { MutableInteractionSource() }

    val rootStatusTarget = when (rootState) {
        RootAccessState.GRANTED -> EmeraldActive
        RootAccessState.CHECKING -> AmberHighlight
        RootAccessState.DENIED -> SoftRedStop
    }
    val statusColor by animateColorAsState(
        targetValue = rootStatusTarget,
        animationSpec = tween(200),
        label = "settings_root_status_color"
    )
    val statusLabel = when (rootState) {
        RootAccessState.GRANTED -> "GRANTED"
        RootAccessState.CHECKING -> "CHECKING"
        RootAccessState.DENIED -> "DENIED"
    }

    val overlayBtnColor by animateColorAsState(
        targetValue = if (isOverlayRunning) EmeraldActive else CyanVoice,
        animationSpec = tween(180),
        label = "settings_overlay_btn_color"
    )

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        // Settings Top Bar
        Surface(
            color = MutedSurface,
            border = BorderStroke(1.dp, MutedBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onBack,
                    interactionSource = backInteraction,
                    modifier = Modifier
                        .size(48.dp)
                        .pressScale(backInteraction, pressedScale = 0.90f)
                        .testTag("settings_back_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back",
                        tint = MaterialTheme.colorScheme.onSurface
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Settings",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scrollState)
                .navigationBarsPadding()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // 0. JRS AI Voice Settings (ONLY location for BYOK Gemini API Key)
            AiVoiceSettingsCard(
                hasApiKey = ttsHasApiKey,
                maskedKey = ttsMaskedKey,
                isKeystoreDegraded = ttsIsKeystoreDegraded,
                detectedModel = ttsDetectedModel,
                detectedEngineLabel = ttsDetectedEngineLabel,
                keyTestState = ttsKeyTestState,
                selectedProfile = ttsSelectedProfile,
                androidFallbackEnabled = ttsAndroidFallbackEnabled,
                myVoiceEnabled = myVoiceEnabled,
                injectionStatus = injectionStatus,
                onTestAndSaveKey = onTestAndSaveGeminiKey,
                onClearKey = onClearGeminiKey,
                onSelectProfile = onSelectTtsProfile,
                onAndroidFallbackChange = onTtsAndroidFallbackChange,
                onMyVoiceChange = onMyVoiceChange
            )

            // 1. Shizuku & Execution Mode Section (Root + Non-Root Shizuku)
            ShizukuAndPrivilegeCard(
                activeBackend = activeBackend,
                privilegeModePreference = privilegeModePreference,
                shizukuStatus = shizukuStatus,
                highlighted = focusShizukuSection,
                showGuide = showShizukuGuide,
                onToggleGuide = { showShizukuGuide = !showShizukuGuide },
                onPrivilegeModeChange = onPrivilegeModeChange,
                onRequestShizukuPermission = onRequestShizukuPermission,
                onRefreshShizukuStatus = onRefreshShizukuStatus
            )

            // 2. Dedicated Root Permission Section
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MutedSurface,
                border = BorderStroke(1.dp, MutedBorder),
                modifier = Modifier
                    .fillMaxWidth()
                    .animateContentSize(tween(180))
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Filled.Security,
                                contentDescription = "Root Permission",
                                tint = statusColor
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Root Permission (su)", style = MaterialTheme.typography.titleMedium)
                        }

                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = statusColor.copy(alpha = 0.16f),
                            border = BorderStroke(1.dp, statusColor)
                        ) {
                            Text(
                                text = statusLabel,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = statusColor,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }

                    Text(
                        text = if (isRootGranted) {
                            "Superuser (su) access is active. Overlay panel and Free Fire audio routing are unlocked."
                        } else {
                            "Root (su) is inactive. Grant superuser permission for Kernel AudioPolicy Injection, or use Shizuku / Non-Root Mode above."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MutedText
                    )

                    Button(
                        onClick = onCheckRoot,
                        interactionSource = checkRootInteraction,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isRootGranted) MutedCard else SoftRedStop,
                            contentColor = if (isRootGranted) CyanVoice else Color.White
                        ),
                        border = BorderStroke(1.dp, if (isRootGranted) MutedBorder else SoftRedStop),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .pressScale(checkRootInteraction)
                            .testTag("settings_recheck_root_button")
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = "Re-check Root")
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Check / Request Root Access")
                    }

                    // Live Voice Chat Audio Routing Probe & AudioPolicy Diagnostics
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MutedCard,
                        border = BorderStroke(
                            1.dp,
                            when (audioCapabilities.routeMode) {
                                VoiceChatRouteMode.ROOT_AUDIOPOLICY, VoiceChatRouteMode.ALSA_LOOPBACK -> EmeraldActive.copy(alpha = 0.55f)
                                VoiceChatRouteMode.SPEAKER_FALLBACK -> AmberHighlight.copy(alpha = 0.6f)
                                VoiceChatRouteMode.BLOCKED_NO_ROOT -> MutedBorder
                            }
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "Voice Chat Route: ${audioCapabilities.summaryLabel}",
                                style = MaterialTheme.typography.titleSmall,
                                color = when (audioCapabilities.routeMode) {
                                    VoiceChatRouteMode.ROOT_AUDIOPOLICY, VoiceChatRouteMode.ALSA_LOOPBACK -> EmeraldActive
                                    VoiceChatRouteMode.SPEAKER_FALLBACK -> AmberHighlight
                                    VoiceChatRouteMode.BLOCKED_NO_ROOT -> SoftRedStop
                                }
                            )
                            Text(
                                text = "Status: ${injectionStatus.label}" +
                                    (injectionStatus.diagnosticReason?.let { "\nDetail: $it" } ?: ""),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (injectionStatus.mode == InjectionMode.FAILED) SoftRedStop else CyanVoice
                            )
                            Text(
                                text = audioCapabilities.diagnosticDetail,
                                style = MaterialTheme.typography.bodySmall,
                                color = MutedText
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    onClick = onReProbeAudioRoute,
                                    enabled = isRootGranted || activeBackend == ActivePrivilegeBackend.SHIZUKU,
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("reprobe_audio_route_button")
                                ) {
                                    Icon(Icons.Filled.Refresh, contentDescription = "Re-probe")
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Re-probe")
                                }
                                Button(
                                    onClick = onToggleInjection,
                                    enabled = isRootGranted && injectionStatus.mode != InjectionMode.STARTING,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (injectionStatus.isToggleOn) EmeraldActive else CyanVoice,
                                        contentColor = Color(0xFF061318)
                                    ),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("settings_toggle_injection_button")
                                ) {
                                    Text(
                                        text = if (injectionStatus.isToggleOn) "Stop Injection" else "Test Injection",
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MutedCard,
                        border = BorderStroke(1.dp, MutedBorder),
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
                                    text = "Root HAL Mic Guard",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = if (isRootGranted) MaterialTheme.colorScheme.onSurface else MutedText
                                )
                                Text(
                                    text = "Enforce su vendor mic-mute guard when My Voice is OFF",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MutedText
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Switch(
                                checked = rootHalGuard,
                                onCheckedChange = onRootHalGuardChange,
                                enabled = isRootGranted,
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = Color(0xFF061318),
                                    checkedTrackColor = CyanVoice
                                ),
                                modifier = Modifier.testTag("settings_root_hal_switch")
                            )
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MutedCard,
                        border = BorderStroke(1.dp, MutedBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Filled.Layers,
                                    contentDescription = "Floating Overlay",
                                    tint = if (isRootGranted) CyanVoice else MutedText
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "Floating Overlay Panel",
                                    style = MaterialTheme.typography.titleMedium
                                )
                            }
                            if (!hasOverlayPermission) {
                                OutlinedButton(
                                    onClick = onRequestOverlayPermission,
                                    interactionSource = overlayInteraction,
                                    enabled = true,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .pressScale(overlayInteraction)
                                ) {
                                    Text("Grant Overlay Permission")
                                }
                            } else {
                                Button(
                                    onClick = onToggleOverlay,
                                    interactionSource = overlayInteraction,
                                    enabled = true,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = overlayBtnColor,
                                        contentColor = Color(0xFF061318)
                                    ),
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .pressScale(overlayInteraction)
                                        .testTag("settings_overlay_toggle_button")
                                ) {
                                    Text(
                                        text = if (isOverlayRunning) "Stop Overlay" else "Start Floating Panel",
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 2. Voice Pack Import & Export Section (.jrsff only)
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MutedSurface,
                border = BorderStroke(1.dp, MutedBorder),
                modifier = Modifier
                    .fillMaxWidth()
                    .animateContentSize(tween(180))
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Filled.FolderZip,
                            contentDescription = "Voice Pack",
                            tint = VioletPlaying
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Voice Pack (.jrsff)", style = MaterialTheme.typography.titleMedium)
                    }

                    Text(
                        text = "Export all $totalCardCount soundboard clip(s) as a .jrsff pack, or import a .jrsff pack to merge new voices without deleting existing ones.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MutedText
                    )

                    AnimatedVisibility(
                        visible = isPackBusy,
                        enter = fadeIn(tween(150)) + expandVertically(tween(160)),
                        exit = fadeOut(tween(120)) + shrinkVertically(tween(140))
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = CyanVoice
                            )
                            Text("Processing voice pack...", style = MaterialTheme.typography.bodyMedium)
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = onExportVoicePackClick,
                            interactionSource = exportInteraction,
                            enabled = !isPackBusy && totalCardCount > 0,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = VioletPlaying,
                                contentColor = Color.White
                            ),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .pressScale(exportInteraction)
                                .testTag("export_voice_pack_button")
                        ) {
                            Icon(Icons.Filled.Upload, contentDescription = "Export Pack", modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Export Pack")
                        }

                        OutlinedButton(
                            onClick = onImportVoicePackClick,
                            interactionSource = importInteraction,
                            enabled = !isPackBusy,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .pressScale(importInteraction)
                                .testTag("import_voice_pack_button")
                        ) {
                            Icon(Icons.Filled.Download, contentDescription = "Import Pack", modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Import Pack")
                        }
                    }
                }
            }

            // 3. Steady Volume Normalization & Peak Limiter Section
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MutedSurface,
                border = BorderStroke(1.dp, MutedBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Equalizer,
                            contentDescription = "Steady Volume Limiter",
                            tint = EmeraldActive
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = "Steady Volume & Limiter",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = "Normalizes clip loudness and caps peaks to prevent sudden volume spikes",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MutedText
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Switch(
                        checked = normalizeVolume,
                        onCheckedChange = onNormalizeVolumeChange,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color(0xFF051A12),
                            checkedTrackColor = EmeraldActive
                        ),
                        modifier = Modifier.testTag("settings_normalize_switch")
                    )
                }
            }

            // 4. Session & Access Card (Active Key Expiry + Logout)
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MutedSurface,
                border = BorderStroke(1.dp, MutedBorder),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_session_card")
            ) {
                val expiryColor = when (sessionExpiryDisplay.state) {
                    SessionExpiryState.ACTIVE -> EmeraldActive
                    SessionExpiryState.EXPIRING_SOON -> AmberHighlight
                    SessionExpiryState.EXPIRED -> SoftRedStop
                    SessionExpiryState.FALLBACK -> CyanVoice
                }
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Filled.VerifiedUser,
                                contentDescription = "Session Status",
                                tint = expiryColor
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Session & Access", style = MaterialTheme.typography.titleMedium)
                        }
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = expiryColor.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, expiryColor.copy(alpha = 0.65f))
                        ) {
                            Text(
                                text = sessionExpiryDisplay.headline,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = expiryColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                                    .testTag("settings_session_expiry_badge")
                            )
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Schedule,
                            contentDescription = "Expiry",
                            tint = MutedText,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = sessionExpiryDisplay.detail ?: "Validated Access Key session active",
                            style = MaterialTheme.typography.bodySmall,
                            color = MutedText
                        )
                    }

                    OutlinedButton(
                        onClick = onLogout,
                        interactionSource = logoutInteraction,
                        border = BorderStroke(1.dp, SoftRedStop.copy(alpha = 0.7f)),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .pressScale(logoutInteraction)
                            .testTag("settings_logout_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Logout,
                            contentDescription = "Logout",
                            tint = SoftRedStop,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Logout",
                            fontWeight = FontWeight.Bold,
                            color = SoftRedStop
                        )
                    }
                }
            }

            // 5. App Version & Developer Credit Footer
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MutedCard.copy(alpha = 0.72f),
                border = BorderStroke(1.dp, MutedBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "JRS FF Voice v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = CyanVoice,
                        modifier = Modifier.testTag("settings_app_version_text")
                    )
                    Text(
                        text = "Developer: Md Jakariya Hasan (jakariya41jr)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MutedText
                    )
                    Text(
                        text = "Supported by: MOHAMMAD RISHAD",
                        style = MaterialTheme.typography.bodySmall,
                        color = MutedText
                    )
                    Text(
                        text = "Access Key Auth • Root Audio Routing • BYOK Gemini TTS • .jrsff Packs",
                        style = MaterialTheme.typography.labelSmall,
                        color = MutedText.copy(alpha = 0.8f)
                    )
                }
            }
        }
    }

    // Confirmation dialog showing Found / New / Already in library counts + duplicate mode selector
    if (pendingVoicePack != null) {
        val totalCount = pendingVoicePack.items.size
        val newCount = pendingVoicePack.newCount
        val dupCount = pendingVoicePack.duplicateCount
        val folderCount = pendingVoicePack.folders.size
        var selectedMode by remember(pendingVoicePack) {
            mutableStateOf(DuplicateImportMode.SKIP_DUPLICATES)
        }

        val confirmLabel = when {
            dupCount == 0 -> "Add $totalCount Voice(s)"
            selectedMode == DuplicateImportMode.SKIP_DUPLICATES ->
                if (newCount > 0) "Add $newCount New (Skip $dupCount)" else "Restore Folder Links"
            selectedMode == DuplicateImportMode.REPLACE_EXISTING ->
                "Import & Replace ($totalCount)"
            else -> "Keep Both ($totalCount)"
        }

        AlertDialog(
            onDismissRequest = onDismissPendingPack,
            containerColor = MutedSurface,
            title = { Text("Import Voice Pack") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MutedCard,
                        border = BorderStroke(1.dp, MutedBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "Found $totalCount voice(s)",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "New: $newCount, Already in library: $dupCount",
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (dupCount > 0) AmberHighlight else EmeraldActive,
                                modifier = Modifier.testTag("import_pack_counts_text")
                            )
                            if (folderCount > 0) {
                                Text(
                                    text = "Custom folders in pack: $folderCount",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = CyanVoice
                                )
                            }
                        }
                    }

                    if (dupCount > 0) {
                        Text(
                            text = "Duplicate Handling",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        DuplicateModeOptionRow(
                            title = "Skip duplicates (Default)",
                            subtitle = "Keeps existing clips & Pin, restores folder links",
                            selected = selectedMode == DuplicateImportMode.SKIP_DUPLICATES,
                            onClick = { selectedMode = DuplicateImportMode.SKIP_DUPLICATES },
                            testTag = "dup_mode_skip"
                        )
                        DuplicateModeOptionRow(
                            title = "Replace existing",
                            subtitle = "Updates audio/cover without losing Pin status",
                            selected = selectedMode == DuplicateImportMode.REPLACE_EXISTING,
                            onClick = { selectedMode = DuplicateImportMode.REPLACE_EXISTING },
                            testTag = "dup_mode_replace"
                        )
                        DuplicateModeOptionRow(
                            title = "Keep both",
                            subtitle = "Adds an extra copy alongside existing clip",
                            selected = selectedMode == DuplicateImportMode.KEEP_BOTH,
                            onClick = { selectedMode = DuplicateImportMode.KEEP_BOTH },
                            testTag = "dup_mode_keep_both"
                        )
                    } else {
                        Text(
                            text = "Existing sounds, Pin status, and custom folders will stay safe.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MutedText
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = { onConfirmMergePack(selectedMode) },
                    enabled = !isPackBusy,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = CyanVoice,
                        contentColor = Color(0xFF061318)
                    ),
                    modifier = Modifier.testTag("confirm_import_pack_button")
                ) {
                    Text(confirmLabel, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissPendingPack) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun DuplicateModeOptionRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
    testTag: String
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) CyanVoice.copy(alpha = 0.12f) else MutedCard,
        border = BorderStroke(1.dp, if (selected) CyanVoice else MutedBorder),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RadioButton(
                selected = selected,
                onClick = onClick,
                colors = RadioButtonDefaults.colors(
                    selectedColor = CyanVoice,
                    unselectedColor = MutedText
                )
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (selected) CyanVoice else MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MutedText
                )
            }
        }
    }
}

@Composable
private fun ShizukuAndPrivilegeCard(
    activeBackend: ActivePrivilegeBackend,
    privilegeModePreference: PrivilegeModePreference,
    shizukuStatus: ShizukuServiceStatus,
    highlighted: Boolean,
    showGuide: Boolean,
    onToggleGuide: () -> Unit,
    onPrivilegeModeChange: (PrivilegeModePreference) -> Unit,
    onRequestShizukuPermission: () -> Unit,
    onRefreshShizukuStatus: () -> Unit
) {
    val requestInteraction = remember { MutableInteractionSource() }
    val serviceColor = if (shizukuStatus.isRunning) EmeraldActive else AmberHighlight
    val permColor = when {
        !shizukuStatus.isRunning -> MutedText
        shizukuStatus.isPermissionGranted -> EmeraldActive
        shizukuStatus.isPermissionExplicitlyDenied -> SoftRedStop
        else -> AmberHighlight
    }

    val activeModeLabel = when (activeBackend) {
        ActivePrivilegeBackend.ROOT ->
            if (privilegeModePreference == PrivilegeModePreference.SHIZUKU) {
                "Active: Temp Root / Shizuku Ready"
            } else {
                "Active Backend: Permanent Root (su)"
            }
        ActivePrivilegeBackend.SHIZUKU -> "Active Backend: Shizuku (Fallback Ready)"
        ActivePrivilegeBackend.CHECKING -> "Active Backend: Checking..."
        ActivePrivilegeBackend.NONE ->
            if (privilegeModePreference == PrivilegeModePreference.SHIZUKU) {
                "Active: Soundboard Fallback (Shizuku Off)"
            } else {
                "Active Backend: Non-Root Fallback"
            }
    }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MutedSurface,
        border = BorderStroke(
            1.dp,
            if (highlighted) VioletPlaying else MutedBorder
        ),
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(tween(180))
            .testTag("settings_shizuku_section")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Build,
                        contentDescription = "Shizuku",
                        tint = VioletPlaying
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text("Root & Shizuku Mode", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = activeModeLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = CyanVoice
                        )
                    }
                }
                IconButton(
                    onClick = onRefreshShizukuStatus,
                    modifier = Modifier.testTag("refresh_shizuku_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = "Refresh Shizuku Status",
                        tint = CyanVoice
                    )
                }
            }

            // Live Shizuku Service & Permission Status Badges
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = serviceColor.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, serviceColor.copy(alpha = 0.65f)),
                    modifier = Modifier.weight(1f)
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Text("Service", style = MaterialTheme.typography.labelSmall, color = MutedText)
                        Text(
                            text = shizukuStatus.serviceStatusLabel,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = serviceColor,
                            modifier = Modifier.testTag("shizuku_service_status_text")
                        )
                    }
                }
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = permColor.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, permColor.copy(alpha = 0.65f)),
                    modifier = Modifier.weight(1f)
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Text("Permission", style = MaterialTheme.typography.labelSmall, color = MutedText)
                        Text(
                            text = shizukuStatus.permissionStatusLabel,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = permColor,
                            modifier = Modifier.testTag("shizuku_permission_status_text")
                        )
                    }
                }
            }

            Button(
                onClick = onRequestShizukuPermission,
                interactionSource = requestInteraction,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (shizukuStatus.isPermissionGranted) EmeraldActive else VioletPlaying,
                    contentColor = if (shizukuStatus.isPermissionGranted) Color(0xFF051A12) else Color.White
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .pressScale(requestInteraction)
                    .testTag("request_shizuku_permission_button")
            ) {
                Text(
                    text = if (shizukuStatus.isPermissionGranted) {
                        "Shizuku Permission Granted"
                    } else {
                        "Request Shizuku Permission"
                    },
                    fontWeight = FontWeight.Bold
                )
            }

            // Dedicated quick toggle: Temp Root / Shizuku Mode
            val tempShizukuEnabled = privilegeModePreference == PrivilegeModePreference.SHIZUKU
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = if (tempShizukuEnabled) VioletPlaying.copy(alpha = 0.14f) else MutedCard,
                border = BorderStroke(1.dp, if (tempShizukuEnabled) VioletPlaying else MutedBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Temp Root / Shizuku Mode",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = if (tempShizukuEnabled) VioletPlaying else MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "No /system mount or permissive SELinux assumed. Direct Free Fire VC injection needs Root (uid=0); non-root Shizuku (uid=2000) runs safely in Soundboard Fallback.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MutedText
                        )
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Switch(
                        checked = tempShizukuEnabled,
                        onCheckedChange = { enabled ->
                            onPrivilegeModeChange(
                                if (enabled) PrivilegeModePreference.SHIZUKU else PrivilegeModePreference.AUTO
                            )
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = VioletPlaying,
                            uncheckedThumbColor = MutedText,
                            uncheckedTrackColor = MutedSurface,
                            uncheckedBorderColor = MutedBorder
                        ),
                        modifier = Modifier.testTag("temp_root_shizuku_switch")
                    )
                }
            }

            // Mode Selector: Auto-Detect / Permanent Root / Temp Root & Shizuku
            Text(
                text = "Execution Mode",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface
            )

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PrivilegeModeOptionRow(
                    title = "Auto-Detect (আগে Permanent Root, না পেলে Shizuku)",
                    subtitle = "রুট থাকলে Permanent Root ডিফল্ট, নইলে নিরাপদ Shizuku/Fallback ব্যবহার করবে",
                    selected = privilegeModePreference == PrivilegeModePreference.AUTO,
                    onClick = { onPrivilegeModeChange(PrivilegeModePreference.AUTO) },
                    testTag = "mode_option_auto"
                )
                PrivilegeModeOptionRow(
                    title = "Permanent Root (Default)",
                    subtitle = "Magisk / KernelSU / APatch এর স্থায়ী Superuser (su) ইনজেকশন ফ্লো",
                    selected = privilegeModePreference == PrivilegeModePreference.ROOT,
                    onClick = { onPrivilegeModeChange(PrivilegeModePreference.ROOT) },
                    testTag = "mode_option_root"
                )
                PrivilegeModeOptionRow(
                    title = "Temp Root / Shizuku Mode",
                    subtitle = "Temp Root বা Shizuku ইউজারদের জন্য সেফ ফলব্যাকসহ মোড (/system মাউন্ট ছাড়া)",
                    selected = privilegeModePreference == PrivilegeModePreference.SHIZUKU,
                    onClick = { onPrivilegeModeChange(PrivilegeModePreference.SHIZUKU) },
                    testTag = "mode_option_shizuku"
                )
            }

            // Non-Root Shizuku Wireless Debugging / ADB Guide
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MutedCard,
                border = BorderStroke(1.dp, MutedBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(onClick = onToggleGuide),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Shizuku চালু করার সহজ গাইড (Non-Root)",
                            style = MaterialTheme.typography.labelLarge,
                            color = CyanVoice,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = if (showGuide) "লুকান" else "দেখুন",
                            style = MaterialTheme.typography.labelMedium,
                            color = VioletPlaying
                        )
                    }

                    AnimatedVisibility(visible = showGuide) {
                        Column(
                            modifier = Modifier.padding(top = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "১. Wireless Debugging (Android 11+, PC ছাড়া):",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "• Shizuku অ্যাপ ইনস্টল করে খুলুন।\n" +
                                    "• ফোনের Developer Options থেকে Wireless Debugging চালু করুন।\n" +
                                    "• Shizuku-তে 'Start via Wireless debugging' এ গিয়ে Pair করে Start চাপুন।\n" +
                                    "• এরপর এখানে এসে 'Request Shizuku Permission' দিন।",
                                style = MaterialTheme.typography.bodySmall,
                                color = MutedText
                            )
                            Text(
                                text = "২. ADB (PC থেকে):",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "adb shell sh /sdcard/Android/data/moe.shizuku.privileged.api/start.sh",
                                style = MaterialTheme.typography.bodySmall,
                                color = CyanVoice
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PrivilegeModeOptionRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
    testTag: String
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) CyanVoice.copy(alpha = 0.12f) else MutedCard,
        border = BorderStroke(1.dp, if (selected) CyanVoice else MutedBorder),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = if (selected) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked,
                contentDescription = title,
                tint = if (selected) CyanVoice else MutedText,
                modifier = Modifier.size(20.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (selected) CyanVoice else MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MutedText
                )
            }
        }
    }
}
