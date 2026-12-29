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
import androidx.compose.foundation.layout.height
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
import androidx.compose.material.icons.filled.BatteryChargingFull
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
import androidx.compose.material.icons.filled.Tune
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
import androidx.compose.runtime.saveable.rememberSaveable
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
import com.example.audio.CallMonitorMode
import com.example.audio.InjectionMode
import com.example.audio.InjectionStatus
import com.example.auth.AuthSession
import com.example.auth.SessionExpiryFormatter
import com.example.auth.SessionExpiryState
import com.example.backup.DuplicateImportMode
import com.example.backup.ParsedVoicePack
import com.example.security.NativeGateStatus
import com.example.system.ActivePrivilegeBackend
import com.example.system.DiagnosticDeviceSnapshot
import com.example.system.DiagnosticLogEntry
import com.example.system.PrivilegeModePreference
import com.example.system.RootAccessState
import com.example.system.RootAudioCapabilities
import com.example.system.ShizukuServiceStatus
import com.example.system.VoiceChatRouteMode
import com.example.tts.TtsKeyTestState
import com.example.tts.TtsVoiceProfile
import com.example.ui.components.AiVoiceSettingsCard
import com.example.ui.components.CollapsibleSettingsCard
import com.example.ui.components.DiagnosticLogsCard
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
    shizukuRebindState: String = "Idle",
    isRebindingShizuku: Boolean = false,
    isProbing: Boolean = false,
    focusShizukuSection: Boolean,
    focusAiSection: Boolean = false,
    audioCapabilities: RootAudioCapabilities,
    injectionStatus: InjectionStatus,
    myVoiceEnabled: Boolean = false,
    hasOverlayPermission: Boolean,
    isOverlayRunning: Boolean,
    keepAliveEnabled: Boolean = true,
    isKeepAliveRunning: Boolean = false,
    keepAliveHeartbeatCount: Long = 0L,
    lastHeartbeatText: String = "Never",
    deviceSnapshot: DiagnosticDeviceSnapshot = DiagnosticDeviceSnapshot(),
    diagnosticEntries: List<DiagnosticLogEntry> = emptyList(),
    rootHalGuard: Boolean,
    normalizeVolume: Boolean,
    callMonitorMode: CallMonitorMode = CallMonitorMode.MUTE,
    muteMonitorInCall: Boolean = true,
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
    onRetryShizukuBind: () -> Unit = {},
    onReProbeAudioRoute: () -> Unit,
    onToggleInjection: () -> Unit,
    onMyVoiceChange: (Boolean) -> Unit = {},
    onRequestOverlayPermission: () -> Unit,
    onToggleOverlay: () -> Unit,
    onKeepAliveChange: (Boolean) -> Unit = {},
    onRequestBatteryExemption: () -> Unit = {},
    onCopyDiagnosticLogs: () -> Unit = {},
    onSaveDiagnosticLogsTxt: () -> Unit = {},
    onShareDiagnosticLogsTxt: () -> Unit = {},
    onClearDiagnosticLogs: () -> Unit = {},
    onRootHalGuardChange: (Boolean) -> Unit,
    onNormalizeVolumeChange: (Boolean) -> Unit,
    onCallMonitorModeChange: (CallMonitorMode) -> Unit = {},
    onMuteMonitorInCallChange: (Boolean) -> Unit = {},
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
    var aiExpanded by rememberSaveable { mutableStateOf(focusAiSection) }
    var shizukuExpanded by rememberSaveable { mutableStateOf(focusShizukuSection) }
    var executionModeExpanded by rememberSaveable { mutableStateOf(false) }
    var rootExpanded by rememberSaveable { mutableStateOf(false) }
    var overlayExpanded by rememberSaveable { mutableStateOf(false) }
    var keepAliveExpanded by rememberSaveable { mutableStateOf(false) }
    var voicePackExpanded by rememberSaveable { mutableStateOf(false) }
    var volumeExpanded by rememberSaveable { mutableStateOf(false) }
    var sessionExpanded by rememberSaveable { mutableStateOf(false) }
    var diagExpanded by rememberSaveable { mutableStateOf(false) }

    var showShizukuGuide by remember(focusShizukuSection, shizukuStatus.isRunning) {
        mutableStateOf(focusShizukuSection || !shizukuStatus.isRunning || !shizukuStatus.isPermissionGranted)
    }
    LaunchedEffect(focusShizukuSection, focusAiSection) {
        onRefreshShizukuStatus()
        if (focusAiSection) {
            aiExpanded = true
            scrollState.animateScrollTo(0)
        } else if (focusShizukuSection) {
            shizukuExpanded = true
            scrollState.animateScrollTo(140)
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
            verticalArrangement = Arrangement.spacedBy(12.dp)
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
                expanded = aiExpanded,
                onToggleExpanded = { aiExpanded = !aiExpanded },
                onTestAndSaveKey = onTestAndSaveGeminiKey,
                onClearKey = onClearGeminiKey,
                onSelectProfile = onSelectTtsProfile,
                onAndroidFallbackChange = onTtsAndroidFallbackChange,
                onMyVoiceChange = onMyVoiceChange
            )

            // 1. Root & Shizuku Mode Section
            ShizukuAndPrivilegeCard(
                activeBackend = activeBackend,
                privilegeModePreference = privilegeModePreference,
                shizukuStatus = shizukuStatus,
                shizukuRebindState = shizukuRebindState,
                isRebindingShizuku = isRebindingShizuku,
                isProbing = isProbing,
                injectionStatus = injectionStatus,
                isAggressiveOemRom = deviceSnapshot.isAggressiveOemRom,
                highlighted = focusShizukuSection,
                expanded = shizukuExpanded,
                onToggleExpanded = { shizukuExpanded = !shizukuExpanded },
                showGuide = showShizukuGuide,
                onToggleGuide = { showShizukuGuide = !showShizukuGuide },
                onRequestShizukuPermission = onRequestShizukuPermission,
                onRefreshShizukuStatus = onRefreshShizukuStatus,
                onRetryShizukuBind = onRetryShizukuBind,
                onReProbeAudioRoute = onReProbeAudioRoute,
                onToggleInjection = onToggleInjection
            )

            // 2. Execution Mode Section
            val execBadge = when (privilegeModePreference) {
                PrivilegeModePreference.AUTO -> "AUTO"
                PrivilegeModePreference.ROOT -> "ROOT"
                PrivilegeModePreference.SHIZUKU -> "SHIZUKU"
            }
            val execBadgeColor = when (privilegeModePreference) {
                PrivilegeModePreference.AUTO -> CyanVoice
                PrivilegeModePreference.ROOT -> EmeraldActive
                PrivilegeModePreference.SHIZUKU -> VioletPlaying
            }
            val execSubtitle = when (privilegeModePreference) {
                PrivilegeModePreference.AUTO -> "Auto-Detect (Root first, Shizuku fallback)"
                PrivilegeModePreference.ROOT -> "Permanent Root (su) default"
                PrivilegeModePreference.SHIZUKU -> "Temp Root / Shizuku safe mode"
            }
            CollapsibleSettingsCard(
                title = "Execution Mode",
                subtitle = execSubtitle,
                icon = Icons.Filled.Tune,
                iconTint = CyanVoice,
                badgeText = execBadge,
                badgeColor = execBadgeColor,
                expanded = executionModeExpanded,
                onToggleExpanded = { executionModeExpanded = !executionModeExpanded },
                headerTestTag = "settings_header_execution_mode",
                badgeTestTag = "settings_badge_execution_mode"
            ) {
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
            }

            // 3. Dedicated Root Permission (su) Section
            CollapsibleSettingsCard(
                title = "Root Permission (su)",
                subtitle = "Route: ${audioCapabilities.summaryLabel}",
                icon = Icons.Filled.Security,
                iconTint = statusColor,
                badgeText = statusLabel,
                badgeColor = statusColor,
                expanded = rootExpanded,
                onToggleExpanded = { rootExpanded = !rootExpanded },
                headerTestTag = "settings_header_root_permission",
                badgeTestTag = "settings_badge_root_permission"
            ) {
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
                            text = "SELinux: ${audioCapabilities.selinuxMode} • Binder: ${if (audioCapabilities.binderReady) "OK" else "Check"} • AudioService: ${if (audioCapabilities.audioServiceReady) "OK" else "Check"}",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (audioCapabilities.binderReady && audioCapabilities.audioServiceReady) EmeraldActive else AmberHighlight
                        )
                        Text(
                            text = audioCapabilities.diagnosticDetail,
                            style = MaterialTheme.typography.bodySmall,
                            color = MutedText
                        )
                        val testBtnLabel = when {
                            injectionStatus.mode == InjectionMode.STARTING -> "Starting..."
                            injectionStatus.mode == InjectionMode.ACTIVE_AUDIOPOLICY ||
                                injectionStatus.mode == InjectionMode.ACTIVE_ALSA_LOOPBACK -> "Stop Injection"
                            injectionStatus.mode == InjectionMode.FAILED ||
                                injectionStatus.mode == InjectionMode.SPEAKER_FALLBACK -> "Retry Injection"
                            else -> "Test Injection"
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = onReProbeAudioRoute,
                                enabled = !isProbing,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("reprobe_audio_route_button")
                            ) {
                                if (isProbing) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = CyanVoice
                                    )
                                } else {
                                    Icon(Icons.Filled.Refresh, contentDescription = "Re-probe")
                                }
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = if (isProbing) "Probing..." else "Re-probe",
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Button(
                                onClick = onToggleInjection,
                                enabled = injectionStatus.mode != InjectionMode.STARTING,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = when {
                                        injectionStatus.mode == InjectionMode.ACTIVE_AUDIOPOLICY ||
                                            injectionStatus.mode == InjectionMode.ACTIVE_ALSA_LOOPBACK -> EmeraldActive
                                        injectionStatus.mode == InjectionMode.FAILED ||
                                            injectionStatus.mode == InjectionMode.SPEAKER_FALLBACK -> AmberHighlight
                                        else -> CyanVoice
                                    },
                                    contentColor = Color(0xFF061318)
                                ),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("settings_toggle_injection_button")
                            ) {
                                Text(
                                    text = testBtnLabel,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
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
            }

            // 4. Floating Overlay Panel Section
            val overlayBadgeText = when {
                !hasOverlayPermission -> "NO PERM"
                isOverlayRunning -> "RUNNING"
                else -> "STOPPED"
            }
            val overlayBadgeColor = when {
                !hasOverlayPermission -> AmberHighlight
                isOverlayRunning -> EmeraldActive
                else -> CyanVoice
            }
            val overlaySubtitle = when {
                !hasOverlayPermission -> "Overlay permission required"
                isOverlayRunning -> "Floating voice panel is active"
                else -> "Ready to launch over Free Fire"
            }
            CollapsibleSettingsCard(
                title = "Floating Overlay Panel",
                subtitle = overlaySubtitle,
                icon = Icons.Filled.Layers,
                iconTint = if (isOverlayRunning) EmeraldActive else CyanVoice,
                badgeText = overlayBadgeText,
                badgeColor = overlayBadgeColor,
                expanded = overlayExpanded,
                onToggleExpanded = { overlayExpanded = !overlayExpanded },
                headerTestTag = "settings_header_floating_overlay",
                badgeTestTag = "settings_badge_floating_overlay"
            ) {
                Text(
                    text = "Launch a compact floating bubble and voice bar over Free Fire for instant clip playback and AI TTS injection.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MutedText
                )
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

            // 4b. Background Keep-Alive & Battery Optimization (Anti-Kill)
            val keepAliveBadge = when {
                isKeepAliveRunning && deviceSnapshot.batteryUnrestricted -> "PROTECTED"
                isKeepAliveRunning -> "ACTIVE"
                else -> "STOPPED"
            }
            val keepAliveColor = when {
                isKeepAliveRunning && deviceSnapshot.batteryUnrestricted -> EmeraldActive
                isKeepAliveRunning -> CyanVoice
                else -> AmberHighlight
            }
            val keepAliveSubtitle = if (!deviceSnapshot.batteryUnrestricted && deviceSnapshot.isAggressiveOemRom) {
                "Battery: Optimized (OEM kill risk) • Ping #$keepAliveHeartbeatCount"
            } else {
                "Heartbeat #$keepAliveHeartbeatCount • Last: $lastHeartbeatText"
            }
            CollapsibleSettingsCard(
                title = "Background Keep-Alive",
                subtitle = keepAliveSubtitle,
                icon = Icons.Filled.BatteryChargingFull,
                iconTint = keepAliveColor,
                badgeText = keepAliveBadge,
                badgeColor = keepAliveColor,
                expanded = keepAliveExpanded,
                onToggleExpanded = { keepAliveExpanded = !keepAliveExpanded },
                headerTestTag = "settings_header_keepalive",
                badgeTestTag = "settings_badge_keepalive"
            ) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MutedCard,
                    border = BorderStroke(1.dp, MutedBorder),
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
                                text = "Keep-Alive Foreground Service",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Runs periodic 15s heartbeat pings & restores session/Shizuku after screen unlock.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MutedText
                            )
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        Switch(
                            checked = keepAliveEnabled,
                            onCheckedChange = onKeepAliveChange,
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color(0xFF051A12),
                                checkedTrackColor = EmeraldActive
                            ),
                            modifier = Modifier.testTag("settings_keepalive_switch")
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = keepAliveColor.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, keepAliveColor.copy(alpha = 0.5f)),
                        modifier = Modifier.weight(1f)
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text("Heartbeat", style = MaterialTheme.typography.labelSmall, color = MutedText)
                            Text(
                                text = if (isKeepAliveRunning) "Ping #$keepAliveHeartbeatCount" else "Stopped",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = keepAliveColor
                            )
                            Text(
                                text = "Last: $lastHeartbeatText",
                                style = MaterialTheme.typography.labelSmall,
                                color = MutedText
                            )
                        }
                    }
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = (if (deviceSnapshot.batteryUnrestricted) EmeraldActive else AmberHighlight).copy(alpha = 0.12f),
                        border = BorderStroke(
                            1.dp,
                            (if (deviceSnapshot.batteryUnrestricted) EmeraldActive else AmberHighlight).copy(alpha = 0.5f)
                        ),
                        modifier = Modifier.weight(1f)
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text("Battery Policy", style = MaterialTheme.typography.labelSmall, color = MutedText)
                            Text(
                                text = if (deviceSnapshot.batteryUnrestricted) "Unrestricted" else "Optimized",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = if (deviceSnapshot.batteryUnrestricted) EmeraldActive else AmberHighlight
                            )
                            Text(
                                text = if (deviceSnapshot.isAggressiveOemRom) "OEM ROM detected" else "Standard Android",
                                style = MaterialTheme.typography.labelSmall,
                                color = MutedText
                            )
                        }
                    }
                }

                if (!deviceSnapshot.batteryUnrestricted) {
                    if (deviceSnapshot.isAggressiveOemRom) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = AmberHighlight.copy(alpha = 0.12f),
                            border = BorderStroke(1.dp, AmberHighlight.copy(alpha = 0.55f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_oem_battery_hint_banner")
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = "Battery Optimization Exempt: NO (Optimized)",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = AmberHighlight
                                )
                                Text(
                                    text = "Xiaomi/POCO/MIUI: App Info → Battery saver → No restrictions + Autostart. iQOO/Vivo (Funtouch OS): Enable High background power usage so voice routing & su stay alive.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MutedText
                                )
                            }
                        }
                    }
                    Button(
                        onClick = onRequestBatteryExemption,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AmberHighlight,
                            contentColor = Color(0xFF1A1200)
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("settings_battery_exemption_button")
                    ) {
                        Text(
                            text = "Allow Unrestricted Battery (Anti-Kill)",
                            fontWeight = FontWeight.Bold
                        )
                    }
                } else if (deviceSnapshot.isAggressiveOemRom) {
                    Text(
                        text = "iQOO / Vivo (Funtouch OS) & similar ROMs: keep Autostart + High Background Power Usage enabled for JRS FF Voice & Shizuku.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MutedText
                    )
                }
            }

            // 5. Voice Pack Import & Export Section (.jrsff only)
            CollapsibleSettingsCard(
                title = "Voice Pack (.jrsff)",
                subtitle = "Backup or merge sound clips, folders & cover art",
                icon = Icons.Filled.FolderZip,
                iconTint = VioletPlaying,
                badgeText = "$totalCardCount clips",
                badgeColor = VioletPlaying,
                expanded = voicePackExpanded,
                onToggleExpanded = { voicePackExpanded = !voicePackExpanded },
                headerTestTag = "settings_header_voice_pack",
                badgeTestTag = "settings_badge_voice_pack"
            ) {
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

            // 6. Steady Volume Normalization & Peak Limiter Section
            CollapsibleSettingsCard(
                title = "Steady Volume & Limiter",
                subtitle = "Loudness normalization & peak clipping guard",
                icon = Icons.Filled.Equalizer,
                iconTint = EmeraldActive,
                badgeText = if (normalizeVolume) "ON" else "OFF",
                badgeColor = if (normalizeVolume) EmeraldActive else MutedText,
                expanded = volumeExpanded,
                onToggleExpanded = { volumeExpanded = !volumeExpanded },
                headerTestTag = "settings_header_volume_limiter",
                badgeTestTag = "settings_badge_volume_limiter"
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Normalizes clip loudness and caps peaks to prevent sudden volume spikes",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MutedText,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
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
                Spacer(modifier = Modifier.height(14.dp))
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "Call Speaker Monitor (Hear in Calls / Games)",
                        style = MaterialTheme.typography.titleSmall,
                        color = Color.White
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "Earphones/Bluetooth always play clearly. On phone speaker during live calls, Mute gives cleanest remote quality, Low lets you hear softly, or Full (1 tap on the floating Hear button).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MutedText
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val effectiveMode = if (!muteMonitorInCall && callMonitorMode == CallMonitorMode.MUTE) {
                            CallMonitorMode.FULL
                        } else {
                            callMonitorMode
                        }
                        listOf(
                            Triple(CallMonitorMode.MUTE, "Mute", "Best Call"),
                            Triple(CallMonitorMode.LOW, "Low 22%", "Soft Hear"),
                            Triple(CallMonitorMode.FULL, "Full", "100% Hear")
                        ).forEach { (option, title, sub) ->
                            val selected = effectiveMode == option
                            val accent = when (option) {
                                CallMonitorMode.MUTE -> EmeraldActive
                                CallMonitorMode.LOW -> AmberHighlight
                                CallMonitorMode.FULL -> CyanVoice
                            }
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (selected) accent.copy(alpha = 0.16f) else MutedSurface,
                                border = BorderStroke(
                                    width = if (selected) 1.5.dp else 1.dp,
                                    color = if (selected) accent else MutedBorder
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 52.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable {
                                        onCallMonitorModeChange(option)
                                        onMuteMonitorInCallChange(option == CallMonitorMode.MUTE)
                                    }
                                    .testTag("settings_call_monitor_${option.storageKey}")
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center
                                ) {
                                    Text(
                                        text = title,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Bold,
                                        color = if (selected) accent else Color.White,
                                        maxLines = 1
                                    )
                                    Text(
                                        text = sub,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (selected) accent.copy(alpha = 0.9f) else MutedText,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 7. Session & Access Card (Active Key Expiry + Logout)
            val expiryColor = when (sessionExpiryDisplay.state) {
                SessionExpiryState.ACTIVE -> EmeraldActive
                SessionExpiryState.EXPIRING_SOON -> AmberHighlight
                SessionExpiryState.EXPIRED -> SoftRedStop
                SessionExpiryState.FALLBACK -> CyanVoice
            }
            CollapsibleSettingsCard(
                title = "Session & Access",
                subtitle = sessionExpiryDisplay.detail ?: "Validated Access Key session active",
                icon = Icons.Filled.VerifiedUser,
                iconTint = expiryColor,
                badgeText = sessionExpiryDisplay.headline,
                badgeColor = expiryColor,
                expanded = sessionExpanded,
                onToggleExpanded = { sessionExpanded = !sessionExpanded },
                headerTestTag = "settings_header_session",
                badgeTestTag = "settings_session_expiry_badge",
                modifier = Modifier.testTag("settings_session_card")
            ) {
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
                        text = "Main Developer: Md Jakariya Hasan (jakariya41jr)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MutedText
                    )
                    Text(
                        text = "Supported by: Mohammad Rishad",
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

            // VERY BOTTOM: Real-Time Diagnostic Logs Section
            DiagnosticLogsCard(
                deviceSnapshot = deviceSnapshot,
                rootState = rootState,
                activeBackend = activeBackend,
                audioCapabilities = audioCapabilities,
                shizukuStatus = shizukuStatus,
                shizukuRebindState = shizukuRebindState,
                isKeepAliveRunning = isKeepAliveRunning,
                entries = diagnosticEntries,
                expanded = diagExpanded,
                onToggleExpanded = { diagExpanded = !diagExpanded },
                onCopyLogs = onCopyDiagnosticLogs,
                onSaveLogsTxt = onSaveDiagnosticLogsTxt,
                onShareLogsTxt = onShareDiagnosticLogsTxt,
                onClearLogs = onClearDiagnosticLogs
            )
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
    shizukuRebindState: String,
    isRebindingShizuku: Boolean,
    isProbing: Boolean,
    injectionStatus: InjectionStatus,
    isAggressiveOemRom: Boolean,
    highlighted: Boolean,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    showGuide: Boolean,
    onToggleGuide: () -> Unit,
    onRequestShizukuPermission: () -> Unit,
    onRefreshShizukuStatus: () -> Unit,
    onRetryShizukuBind: () -> Unit,
    onReProbeAudioRoute: () -> Unit,
    onToggleInjection: () -> Unit
) {
    val requestInteraction = remember { MutableInteractionSource() }
    val serviceColor = if (shizukuStatus.isRunning) EmeraldActive else AmberHighlight
    val permColor = when {
        !shizukuStatus.isRunning -> MutedText
        shizukuStatus.isPermissionGranted -> EmeraldActive
        shizukuStatus.isPermissionExplicitlyDenied -> SoftRedStop
        else -> AmberHighlight
    }

    val backendBadgeText = when (activeBackend) {
        ActivePrivilegeBackend.ROOT -> "ROOT"
        ActivePrivilegeBackend.SHIZUKU -> "SHIZUKU"
        ActivePrivilegeBackend.CHECKING -> "CHECKING"
        ActivePrivilegeBackend.NONE -> "NON-ROOT"
    }
    val backendBadgeColor = when (activeBackend) {
        ActivePrivilegeBackend.ROOT -> EmeraldActive
        ActivePrivilegeBackend.SHIZUKU -> VioletPlaying
        ActivePrivilegeBackend.CHECKING -> AmberHighlight
        ActivePrivilegeBackend.NONE -> MutedText
    }
    val activeModeLabel = when (activeBackend) {
        ActivePrivilegeBackend.ROOT ->
            if (privilegeModePreference == PrivilegeModePreference.SHIZUKU) {
                "Temp Root / Shizuku Ready"
            } else {
                "Permanent Root (su) Active"
            }
        ActivePrivilegeBackend.SHIZUKU -> "Shizuku Fallback Ready"
        ActivePrivilegeBackend.CHECKING -> "Checking backend..."
        ActivePrivilegeBackend.NONE ->
            if (privilegeModePreference == PrivilegeModePreference.SHIZUKU) {
                "Soundboard Fallback (Shizuku Off)"
            } else {
                "Non-Root Fallback"
            }
    }

    CollapsibleSettingsCard(
        title = "Root & Shizuku Mode",
        subtitle = "$activeModeLabel • $shizukuRebindState",
        icon = Icons.Filled.Build,
        iconTint = VioletPlaying,
        badgeText = backendBadgeText,
        badgeColor = backendBadgeColor,
        expanded = expanded,
        onToggleExpanded = onToggleExpanded,
        borderColor = if (highlighted) VioletPlaying else MutedBorder,
        headerTestTag = "settings_header_shizuku",
        badgeTestTag = "settings_badge_shizuku",
        modifier = Modifier.testTag("settings_shizuku_section")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Active: $activeModeLabel",
                    style = MaterialTheme.typography.labelLarge,
                    color = CyanVoice
                )
                Text(
                    text = "Binding: $shizukuRebindState",
                    style = MaterialTheme.typography.labelSmall,
                    color = when {
                        isRebindingShizuku -> AmberHighlight
                        shizukuRebindState.startsWith("Connected") -> EmeraldActive
                        else -> MutedText
                    },
                    modifier = Modifier.testTag("shizuku_rebind_state_text")
                )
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

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = onRequestShizukuPermission,
                interactionSource = requestInteraction,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (shizukuStatus.isPermissionGranted) EmeraldActive else VioletPlaying,
                    contentColor = if (shizukuStatus.isPermissionGranted) Color(0xFF051A12) else Color.White
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .pressScale(requestInteraction)
                    .testTag("request_shizuku_permission_button")
            ) {
                Text(
                    text = if (shizukuStatus.isPermissionGranted) "Granted" else "Grant Shizuku",
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            OutlinedButton(
                onClick = onRetryShizukuBind,
                enabled = !isRebindingShizuku,
                border = BorderStroke(1.dp, AmberHighlight.copy(alpha = 0.7f)),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("shizuku_tap_to_retry_button")
            ) {
                if (isRebindingShizuku) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = AmberHighlight
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Retrying...", color = AmberHighlight, maxLines = 1)
                } else {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = "Tap to Retry Shizuku",
                        tint = AmberHighlight,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Tap to Retry",
                        color = AmberHighlight,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // Re-probe & Test Injection controls for Shizuku mode
        val shizukuTestLabel = when {
            injectionStatus.mode == InjectionMode.STARTING -> "Starting..."
            injectionStatus.mode == InjectionMode.ACTIVE_AUDIOPOLICY ||
                injectionStatus.mode == InjectionMode.ACTIVE_ALSA_LOOPBACK -> "Stop Injection"
            injectionStatus.mode == InjectionMode.FAILED ||
                injectionStatus.mode == InjectionMode.SPEAKER_FALLBACK -> "Retry Injection"
            else -> "Test Injection"
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = onReProbeAudioRoute,
                enabled = !isProbing,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("shizuku_reprobe_button")
            ) {
                if (isProbing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = CyanVoice
                    )
                } else {
                    Icon(Icons.Filled.Refresh, contentDescription = "Re-probe Shizuku", modifier = Modifier.size(18.dp))
                }
                Spacer(modifier = Modifier.width(4.dp))
                Text(if (isProbing) "Probing..." else "Re-probe", maxLines = 1)
            }

            Button(
                onClick = onToggleInjection,
                enabled = injectionStatus.mode != InjectionMode.STARTING,
                colors = ButtonDefaults.buttonColors(
                    containerColor = when {
                        injectionStatus.mode == InjectionMode.ACTIVE_AUDIOPOLICY ||
                            injectionStatus.mode == InjectionMode.ACTIVE_ALSA_LOOPBACK -> EmeraldActive
                        injectionStatus.mode == InjectionMode.FAILED ||
                            injectionStatus.mode == InjectionMode.SPEAKER_FALLBACK -> AmberHighlight
                        else -> CyanVoice
                    },
                    contentColor = Color(0xFF061318)
                ),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("shizuku_test_injection_button")
            ) {
                Text(
                    text = shizukuTestLabel,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (isAggressiveOemRom) {
            Text(
                text = "iQOO / Funtouch OS Tip: Enable Background Autostart & Unrestricted Battery for Shizuku to prevent auto-disconnect.",
                style = MaterialTheme.typography.bodySmall,
                color = AmberHighlight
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
                                "• এরপর এখানে এসে 'Grant Shizuku' বা 'Tap to Retry' চাপুন।",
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
