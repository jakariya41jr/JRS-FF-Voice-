package com.example

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.auth.DynamicLinkParser
import com.example.data.db.SoundCardEntity
import com.example.overlay.FloatingOverlayService
import com.example.ui.MainViewModel
import com.example.ui.screens.DashboardScreen
import com.example.ui.screens.ForceUpdateScreen
import com.example.ui.screens.LoginScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.JrsFfVoiceTheme

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            viewModel.checkVersionPolicyOnLaunch()
        }
        enableEdgeToEdge()
        setContent {
            JrsFfVoiceRoot(viewModel = viewModel)
        }
    }

    override fun onDestroy() {
        if (isFinishing) {
            viewModel.shutdownIfOverlayClosed()
        }
        super.onDestroy()
    }
}

@Composable
private fun JrsFfVoiceRoot(viewModel: MainViewModel) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val snackbarHostState = remember { SnackbarHostState() }

    val isAuthenticated by viewModel.isAuthenticated.collectAsStateWithLifecycle()
    val activeSession by viewModel.activeSession.collectAsStateWithLifecycle()
    val forceUpdateInfo by viewModel.forceUpdateInfo.collectAsStateWithLifecycle()
    val savedAccessKey by viewModel.savedAccessKey.collectAsStateWithLifecycle()
    val dynamicLinks by viewModel.dynamicLinks.collectAsStateWithLifecycle()
    val isVerifyingKey by viewModel.isVerifyingKey.collectAsStateWithLifecycle()
    val loginError by viewModel.loginError.collectAsStateWithLifecycle()

    val rootState by viewModel.rootState.collectAsStateWithLifecycle()
    val audioCapabilities by viewModel.audioCapabilities.collectAsStateWithLifecycle()
    val activeBackend by viewModel.activeBackend.collectAsStateWithLifecycle()
    val privilegeModePreference by viewModel.privilegeModePreference.collectAsStateWithLifecycle()
    val shizukuStatus by viewModel.shizukuStatus.collectAsStateWithLifecycle()
    val injectionStatus by viewModel.injectionStatus.collectAsStateWithLifecycle()
    val isOverlayRunning by viewModel.isOverlayRunning.collectAsStateWithLifecycle()
    val myVoiceEnabled by viewModel.myVoiceEnabled.collectAsStateWithLifecycle()
    val routeState by viewModel.routeState.collectAsStateWithLifecycle()
    val playingCardId by viewModel.playingCardId.collectAsStateWithLifecycle()
    val playingCardTitle by viewModel.playingCardTitle.collectAsStateWithLifecycle()
    val playbackProgress by viewModel.playbackProgress.collectAsStateWithLifecycle()
    val volume by viewModel.volume.collectAsStateWithLifecycle()
    val normalizeVolume by viewModel.normalizeVolume.collectAsStateWithLifecycle()
    val rootHalGuard by viewModel.rootHalGuard.collectAsStateWithLifecycle()
    val isImporting by viewModel.isImporting.collectAsStateWithLifecycle()
    val importState by viewModel.importState.collectAsStateWithLifecycle()
    val isPackBusy by viewModel.isPackBusy.collectAsStateWithLifecycle()
    val pendingVoicePack by viewModel.pendingVoicePack.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val pinnedOnly by viewModel.pinnedOnly.collectAsStateWithLifecycle()
    val selectedFolderId by viewModel.selectedFolderId.collectAsStateWithLifecycle()
    val folders by viewModel.folders.collectAsStateWithLifecycle()
    val cardToFolderIds by viewModel.cardToFolderIds.collectAsStateWithLifecycle()
    val folderToCardCount by viewModel.folderToCardCount.collectAsStateWithLifecycle()
    val filterTabOrder by viewModel.filterTabOrder.collectAsStateWithLifecycle()
    val allCards by viewModel.allCards.collectAsStateWithLifecycle()
    val cards by viewModel.filteredCards.collectAsStateWithLifecycle()

    // BYOK Gemini TTS state
    val ttsHasApiKey by viewModel.ttsHasApiKey.collectAsStateWithLifecycle()
    val ttsMaskedKey by viewModel.ttsMaskedKey.collectAsStateWithLifecycle()
    val ttsIsKeystoreDegraded by viewModel.ttsIsKeystoreDegraded.collectAsStateWithLifecycle()
    val ttsSelectedProfile by viewModel.ttsSelectedProfile.collectAsStateWithLifecycle()
    val ttsDetectedModel by viewModel.ttsDetectedModel.collectAsStateWithLifecycle()
    val ttsDetectedEngineLabel by viewModel.ttsDetectedEngineLabel.collectAsStateWithLifecycle()
    val ttsKeyTestState by viewModel.ttsKeyTestState.collectAsStateWithLifecycle()
    val ttsSpeakState by viewModel.ttsSpeakState.collectAsStateWithLifecycle()
    val ttsLastUsedEngineBadge by viewModel.ttsLastUsedEngineBadge.collectAsStateWithLifecycle()
    val ttsAndroidFallbackEnabled by viewModel.ttsAndroidFallbackEnabled.collectAsStateWithLifecycle()

    var showSettings by remember { mutableStateOf(false) }
    var focusShizukuSection by remember { mutableStateOf(false) }
    var focusAiSection by remember { mutableStateOf(false) }
    var thumbnailTargetCard by remember { mutableStateOf<SoundCardEntity?>(null) }

    var hasOverlayPermission by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)
        )
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasOverlayPermission =
                    Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)
                viewModel.refreshShizukuStatus()
                viewModel.checkVersionPolicyOnLaunch()
                viewModel.revalidateSessionIfActive()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(isAuthenticated, forceUpdateInfo) {
        if (!isAuthenticated || forceUpdateInfo != null) {
            showSettings = false
            context.stopService(Intent(context, FloatingOverlayService::class.java))
        }
    }

    LaunchedEffect(Unit) {
        viewModel.uiMessages.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    val multiAudioPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            viewModel.importMultipleAudio(uris)
        }
    }

    val videoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            viewModel.importMultipleVideoAudio(uris)
        }
    }

    val thumbnailPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        val card = thumbnailTargetCard
        thumbnailTargetCard = null
        if (card != null && uri != null) {
            viewModel.updateCardThumbnail(card, uri)
        }
    }

    val exportPackLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri: Uri? ->
        if (uri != null) {
            viewModel.exportVoicePack(uri)
        }
    }

    val importPackLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            viewModel.inspectVoicePack(uri)
        }
    }

    val overlayPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        hasOverlayPermission =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)
    }

    var pendingStartOverlay by remember { mutableStateOf(false) }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        if (pendingStartOverlay) {
            pendingStartOverlay = false
            val serviceIntent = Intent(context, FloatingOverlayService::class.java)
            ContextCompat.startForegroundService(context, serviceIntent)
        }
    }

    fun requestOverlayPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${context.packageName}")
            )
            overlayPermissionLauncher.launch(intent)
        }
    }

    fun toggleFloatingPanel() {
        val serviceIntent = Intent(context, FloatingOverlayService::class.java)
        if (isOverlayRunning) {
            context.stopService(serviceIntent)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(context)) {
            requestOverlayPermission()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            pendingStartOverlay = true
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        ContextCompat.startForegroundService(context, serviceIntent)
    }

    fun openExternalHttpsUrl(rawUrl: String) {
        val safeUrl = DynamicLinkParser.sanitizeHttpsUrl(rawUrl) ?: return
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(safeUrl)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }

    JrsFfVoiceTheme {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) }
        ) { innerPadding ->
            val currentForceUpdate = forceUpdateInfo
            val targetRoute = when {
                currentForceUpdate != null -> "force_update"
                !isAuthenticated -> "login"
                showSettings -> "settings"
                else -> "dashboard"
            }

            AnimatedContent(
                targetState = targetRoute,
                transitionSpec = {
                    if (targetState == "settings") {
                        (slideInHorizontally(tween(220)) { it / 4 } + fadeIn(tween(200)))
                            .togetherWith(slideOutHorizontally(tween(180)) { -it / 6 } + fadeOut(tween(160)))
                    } else if (initialState == "settings" && targetState == "dashboard") {
                        (slideInHorizontally(tween(220)) { -it / 4 } + fadeIn(tween(200)))
                            .togetherWith(slideOutHorizontally(tween(180)) { it / 4 } + fadeOut(tween(160)))
                    } else {
                        fadeIn(tween(200)).togetherWith(fadeOut(tween(160)))
                    }
                },
                label = "screen_transition",
                modifier = Modifier.padding(innerPadding)
            ) { routeKey ->
                when (routeKey) {
                    "force_update" -> {
                        if (currentForceUpdate != null) {
                            ForceUpdateScreen(
                                info = currentForceUpdate,
                                currentVersionName = BuildConfig.VERSION_NAME,
                                currentVersionCode = BuildConfig.VERSION_CODE,
                                onDownloadUpdate = ::openExternalHttpsUrl
                            )
                        }
                    }
                    "login" -> {
                        LoginScreen(
                            savedAccessKey = savedAccessKey,
                            dynamicLinks = dynamicLinks,
                            isLoading = isVerifyingKey,
                            errorMessage = loginError,
                            onSyncDynamicLinks = viewModel::syncDynamicLinks,
                            onVerifyKeySubmit = viewModel::verifyKey,
                            onOpenExternalUrl = ::openExternalHttpsUrl,
                            onClearError = viewModel::clearLoginError
                        )
                    }
                    "settings" -> {
                        SettingsScreen(
                            activeSession = activeSession,
                            resolveGateStatus = viewModel::resolveSessionGateStatus,
                            rootState = rootState,
                            activeBackend = activeBackend,
                            privilegeModePreference = privilegeModePreference,
                            shizukuStatus = shizukuStatus,
                            focusShizukuSection = focusShizukuSection,
                            focusAiSection = focusAiSection,
                            audioCapabilities = audioCapabilities,
                            injectionStatus = injectionStatus,
                            myVoiceEnabled = myVoiceEnabled,
                            hasOverlayPermission = hasOverlayPermission,
                            isOverlayRunning = isOverlayRunning,
                            rootHalGuard = rootHalGuard,
                            normalizeVolume = normalizeVolume,
                            totalCardCount = allCards.size,
                            isPackBusy = isPackBusy,
                            pendingVoicePack = pendingVoicePack,
                            ttsHasApiKey = ttsHasApiKey,
                            ttsMaskedKey = ttsMaskedKey,
                            ttsIsKeystoreDegraded = ttsIsKeystoreDegraded,
                            ttsDetectedModel = ttsDetectedModel,
                            ttsDetectedEngineLabel = ttsDetectedEngineLabel,
                            ttsKeyTestState = ttsKeyTestState,
                            ttsSelectedProfile = ttsSelectedProfile,
                            ttsAndroidFallbackEnabled = ttsAndroidFallbackEnabled,
                            onBack = {
                                focusShizukuSection = false
                                focusAiSection = false
                                showSettings = false
                            },
                            onCheckRoot = viewModel::checkRootOnLaunch,
                            onPrivilegeModeChange = viewModel::setPrivilegeMode,
                            onRequestShizukuPermission = viewModel::requestShizukuPermission,
                            onRefreshShizukuStatus = viewModel::refreshShizukuStatus,
                            onReProbeAudioRoute = viewModel::reProbeAudioRoute,
                            onToggleInjection = viewModel::toggleInjection,
                            onMyVoiceChange = viewModel::setMyVoiceEnabled,
                            onRequestOverlayPermission = ::requestOverlayPermission,
                            onToggleOverlay = ::toggleFloatingPanel,
                            onRootHalGuardChange = viewModel::setRootHalGuard,
                            onNormalizeVolumeChange = viewModel::setNormalizeVolume,
                            onExportVoicePackClick = {
                                exportPackLauncher.launch("jrs_ff_voice_pack.jrsff")
                            },
                            onImportVoicePackClick = {
                                importPackLauncher.launch(arrayOf("*/*"))
                            },
                            onConfirmMergePack = viewModel::confirmMergeVoicePack,
                            onDismissPendingPack = viewModel::dismissPendingVoicePack,
                            onTestAndSaveGeminiKey = viewModel::saveAndTestGeminiKey,
                            onClearGeminiKey = viewModel::clearGeminiKey,
                            onSelectTtsProfile = viewModel::selectTtsVoiceProfile,
                            onTtsAndroidFallbackChange = viewModel::setTtsAndroidFallbackEnabled,
                            onLogout = {
                                context.stopService(Intent(context, FloatingOverlayService::class.java))
                                showSettings = false
                                viewModel.logout()
                            }
                        )
                    }
                    else -> {
                        DashboardScreen(
                            rootState = rootState,
                            activeBackend = activeBackend,
                            shizukuStatus = shizukuStatus,
                            injectionStatus = injectionStatus,
                            hasOverlayPermission = hasOverlayPermission,
                            isOverlayRunning = isOverlayRunning,
                            myVoiceEnabled = myVoiceEnabled,
                            routeState = routeState,
                            playingCardId = playingCardId,
                            playingCardTitle = playingCardTitle,
                            playbackProgress = playbackProgress,
                            volume = volume,
                            normalizeVolume = normalizeVolume,
                            isImporting = isImporting,
                            importProgressLabel = if (importState.isImporting && importState.total > 0) {
                                "${importState.current}/${importState.total}"
                            } else {
                                null
                            },
                            searchQuery = searchQuery,
                            pinnedOnly = pinnedOnly,
                            folders = folders,
                            selectedFolderId = selectedFolderId,
                            cardToFolderIds = cardToFolderIds,
                            folderToCardCount = folderToCardCount,
                            filterTabOrder = filterTabOrder,
                            cards = cards,
                            ttsSelectedProfile = ttsSelectedProfile,
                            ttsSpeakState = ttsSpeakState,
                            ttsEngineBadge = ttsLastUsedEngineBadge,
                            ttsHasApiKey = ttsHasApiKey,
                            ttsAndroidFallbackEnabled = ttsAndroidFallbackEnabled,
                            onRetryRoot = viewModel::checkRootOnLaunch,
                            onOpenSettings = {
                                focusShizukuSection = false
                                focusAiSection = false
                                showSettings = true
                            },
                            onOpenShizukuSettings = {
                                focusShizukuSection = true
                                focusAiSection = false
                                showSettings = true
                            },
                            onOpenAiVoiceSettings = {
                                focusShizukuSection = false
                                focusAiSection = true
                                showSettings = true
                            },
                            onSelectTtsProfile = viewModel::selectTtsVoiceProfile,
                            onSpeakInstantVoice = viewModel::speakInstantVoice,
                            onStopInstantVoice = viewModel::stopInstantVoice,
                            onRequestOverlayPermission = ::requestOverlayPermission,
                            onToggleOverlay = ::toggleFloatingPanel,
                            onToggleInjection = viewModel::toggleInjection,
                            onMyVoiceChange = viewModel::setMyVoiceEnabled,
                            onStopAll = viewModel::stopAll,
                            onVolumeChange = viewModel::updateVolume,
                            onImportAudioFilesClick = {
                                multiAudioPickerLauncher.launch(
                                    arrayOf("audio/mpeg", "audio/ogg", "audio/wav", "audio/x-wav", "audio/*")
                                )
                            },
                            onExtractVideoAudioClick = {
                                videoPickerLauncher.launch(arrayOf("video/*"))
                            },
                            onSearchChange = viewModel::setSearchQuery,
                            onPinnedFilterChange = viewModel::setPinnedOnly,
                            onResetFilters = viewModel::resetLibraryFilters,
                            onSelectFolder = viewModel::selectFolder,
                            onCreateFolder = viewModel::createFolder,
                            onRenameFolder = viewModel::renameFolder,
                            onDeleteFolder = viewModel::deleteFolder,
                            onSetCardInFolder = viewModel::setCardInFolder,
                            onFilterTabOrderChange = viewModel::saveFilterTabOrder,
                            onPlayStopCard = viewModel::playOrStopCard,
                            onTogglePinCard = viewModel::togglePinned,
                            onPickCardThumbnail = { card ->
                                thumbnailTargetCard = card
                                thumbnailPickerLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            },
                            onClearCardThumbnail = { card ->
                                viewModel.updateCardThumbnail(card, null)
                            },
                            onRenameCard = viewModel::renameCard,
                            onDeleteCard = viewModel::deleteCard
                        )
                    }
                }
            }
        }
    }
}
