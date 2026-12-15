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
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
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
import com.example.overlay.FloatingOverlayService
import com.example.system.RootAccessState
import com.example.ui.MainViewModel
import com.example.ui.screens.DashboardScreen
import com.example.ui.theme.JrsFfVoiceTheme

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            JrsFfVoiceRoot(viewModel = viewModel)
        }
    }
}

@Composable
private fun JrsFfVoiceRoot(viewModel: MainViewModel) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val snackbarHostState = remember { SnackbarHostState() }

    val rootState by viewModel.rootState.collectAsStateWithLifecycle()
    val isOverlayRunning by viewModel.isOverlayRunning.collectAsStateWithLifecycle()
    val myVoiceEnabled by viewModel.myVoiceEnabled.collectAsStateWithLifecycle()
    val routeState by viewModel.routeState.collectAsStateWithLifecycle()
    val playingCardId by viewModel.playingCardId.collectAsStateWithLifecycle()
    val playingCardTitle by viewModel.playingCardTitle.collectAsStateWithLifecycle()
    val playbackProgress by viewModel.playbackProgress.collectAsStateWithLifecycle()
    val volume by viewModel.volume.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val pinnedOnly by viewModel.pinnedOnly.collectAsStateWithLifecycle()
    val cards by viewModel.filteredCards.collectAsStateWithLifecycle()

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
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(Unit) {
        viewModel.uiMessages.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    val audioPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            viewModel.importAudioUri(uri)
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
        if (rootState != RootAccessState.GRANTED) return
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

    fun openDeveloperWebsite() {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://Jakariya41jr.xyz"))
        runCatching { context.startActivity(intent) }
    }

    JrsFfVoiceTheme {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) }
        ) { innerPadding ->
            DashboardScreen(
                rootState = rootState,
                hasOverlayPermission = hasOverlayPermission,
                isOverlayRunning = isOverlayRunning,
                myVoiceEnabled = myVoiceEnabled,
                routeState = routeState,
                playingCardId = playingCardId,
                playingCardTitle = playingCardTitle,
                playbackProgress = playbackProgress,
                volume = volume,
                searchQuery = searchQuery,
                pinnedOnly = pinnedOnly,
                cards = cards,
                onRetryRoot = viewModel::checkRootOnLaunch,
                onOpenDeveloperLink = ::openDeveloperWebsite,
                onRequestOverlayPermission = ::requestOverlayPermission,
                onToggleOverlay = ::toggleFloatingPanel,
                onMyVoiceChange = viewModel::setMyVoiceEnabled,
                onStopAll = viewModel::stopAll,
                onVolumeChange = viewModel::updateVolume,
                onLoadAudioClick = {
                    audioPickerLauncher.launch(
                        arrayOf("audio/mpeg", "audio/ogg", "audio/wav", "audio/x-wav", "audio/*")
                    )
                },
                onSearchChange = viewModel::setSearchQuery,
                onPinnedFilterChange = viewModel::setPinnedOnly,
                onPlayStopCard = viewModel::playOrStopCard,
                onTogglePinCard = viewModel::togglePinned,
                onRenameCard = viewModel::renameCard,
                onDeleteCard = viewModel::deleteCard,
                modifier = Modifier.padding(innerPadding)
            )
        }
    }
}
