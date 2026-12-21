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
import com.example.system.RootAccessState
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
            // Mandatory fresh login on every app start/onCreate + immediate background Root (su) check
            stopService(Intent(this, FloatingOverlayService::class.java))
            viewModel.requireFreshLoginOnStart()
            viewModel.checkPrivilegesOnStartup()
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
    val runtimeConfig by viewModel.runtimeConfig.collectAsStateWithLifecycle()
    val isAuthLoading by viewModel.isAuthLoading.collectAsStateWithLifecycle()
    val authErrorMessage by viewModel.authErrorMessage.collectAsStateWithLifecycle()
    val savedAccessKey by viewModel.savedAccessKey.collectAsStateWithLifecycle()
    val dynamicLinks by viewModel.dynamicLinks.collectAsStateWithLifecycle()
    val forceUpdateState by viewModel.forceUpdateState.collectAsStateWithLifecycle()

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

    val hasAuthorizedSession = isAuthenticated && runtimeConfig?.validated == true && runtimeConfig?.banned == false
    var showSettings by remember { mutableStateOf(false) }
    var focusShizukuSection by remember { mutableStateOf(false) }
    var thumbnailTargetCard by remember { mutableStateOf<SoundCardEntity?>(null) }

    var hasOverlayPermission by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)
        )
    }

    DisposableEffect(lifecycleOwner, hasAuthorizedSession) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasOverlayPermission =
                    Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)
                viewModel.refreshShizukuStatus()
                if (hasAuthorizedSession && forceUpdateState == null) {
                    viewModel.verifyActiveKeySession(silent = true)
                } else if (forceUpdateState == null) {
                    viewModel.syncDynamicLinks()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(hasAuthorizedSession, forceUpdateState) {
        if (!hasAuthorizedSession || forceUpdateState != null) {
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
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            viewModel.importVideoAudio(uri)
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
        if (!hasAuthorizedSession) return
        viewModel.triggerCriticalSessionSync()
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
        val validUrl = DynamicLinkParser.sanitizeHttpsUrl(rawUrl) ?: return
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(validUrl))
        runCatching { context.startActivity(intent) }
    }

    JrsFfVoiceTheme {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) }
        ) { innerPadding ->
            AnimatedContent(
                targetState = when {
                    forceUpdateState != null -> "force_update"
                    !hasAuthorizedSession -> "login"
                    showSettings -> "settings"
                    else -> "dashboard"
                },
                transitionSpec = {
                    if (targetState == "settings") {
                        (slideInHorizontally(tween(220)) { it / 4 } + fadeIn(tween(200)))
                            .togetherWith(slideOutHorizontally(tween(180)) { -it / 6 } + fadeOut(tween(160)))
                    } else if (initialState == "settings" && targetState == "dashboard") {
                        (slideInHorizontally(tween(220)) { -it / 4 } + fadeIn(tween(200)))
                            .togetherWith(slideOutHorizontally(tween(180)) { it / 4 } + fadeOut(tween(160)))
                    } else {
                        fadeIn(tween(220)).togetherWith(fadeOut(tween(180)))
                    }
                },
                label = "screen_transition",
                modifier = Modifier.padding(innerPadding)
            ) { routeKey ->
                val requiredUpdate = forceUpdateState
                when {
                    requiredUpdate != null || routeKey == "force_update" -> {
                        if (requiredUpdate != null) {
                            ForceUpdateScreen(
                                info = requiredUpdate,
                                currentVersionName = BuildConfig.VERSION_NAME,
                                currentVersionCode = BuildConfig.VERSION_CODE,
                                onDownloadUpdate = ::openExternalHttpsUrl
                            )
                        }
                    }
                    !hasAuthorizedSession || routeKey == "login" -> {
                        LoginScreen(
                            savedAccessKey = savedAccessKey,
                            dynamicLinks = dynamicLinks,
                            isLoading = isAuthLoading,
                            errorMessage = authErrorMessage,
                            onSyncDynamicLinks = viewModel::syncDynamicLinks,
                            onVerifyKeySubmit = viewModel::verifyAccessKey,
                            onOpenExternalUrl = ::openExternalHttpsUrl,
                            onClearError = viewModel::clearAuthError
                        )
                    }
                    routeKey == "settings" -> {
                        SettingsScreen(
                            activeSession = activeSession,
                            resolveGateStatus = viewModel::currentNativeGateStatus,
                            rootState = rootState,
                            activeBackend = activeBackend,
                            privilegeModePreference = privilegeModePreference,
                            shizukuStatus = shizukuStatus,
                            focusShizukuSection = focusShizukuSection,
                            audioCapabilities = audioCapabilities,
                            injectionStatus = injectionStatus,
                            hasOverlayPermission = hasOverlayPermission,
                            isOverlayRunning = isOverlayRunning,
                            rootHalGuard = rootHalGuard,
                            normalizeVolume = normalizeVolume,
                            totalCardCount = allCards.size,
                            isPackBusy = isPackBusy,
                            pendingVoicePack = pendingVoicePack,
                            onBack = {
                                focusShizukuSection = false
                                showSettings = false
                            },
                            onCheckRoot = viewModel::checkRootOnLaunch,
                            onPrivilegeModeChange = viewModel::setPrivilegeMode,
                            onRequestShizukuPermission = viewModel::requestShizukuPermission,
                            onRefreshShizukuStatus = viewModel::refreshShizukuStatus,
                            onReProbeAudioRoute = viewModel::reProbeAudioRoute,
                            onToggleInjection = viewModel::toggleInjection,
                            onLogout = viewModel::logout,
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
                            onDismissPendingPack = viewModel::dismissPendingVoicePack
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
                            searchQuery = searchQuery,
                            pinnedOnly = pinnedOnly,
                            folders = folders,
                            selectedFolderId = selectedFolderId,
                            cardToFolderIds = cardToFolderIds,
                            folderToCardCount = folderToCardCount,
                            filterTabOrder = filterTabOrder,
                            cards = cards,
                            onRetryRoot = viewModel::checkRootOnLaunch,
                            onOpenSettings = {
                                focusShizukuSection = false
                                showSettings = true
                            },
                            onOpenShizukuSettings = {
                                focusShizukuSection = true
                                showSettings = true
                            },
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
