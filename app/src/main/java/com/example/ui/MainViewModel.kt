package com.example.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.JrsVoiceApp
import com.example.auth.KeyVerifyMessages
import com.example.auth.KeyVerifyResult
import com.example.backup.PackInspectResult
import com.example.backup.ParsedVoicePack
import com.example.data.db.SoundCardEntity
import com.example.system.RootAccessState
import com.example.system.RootAudioCapabilities
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as JrsVoiceApp).container
    private val prefs = container.prefs
    private val authApiClient = container.authApiClient
    private val repository = container.repository
    private val soundEngine = container.soundEngine
    private val rootChecker = container.rootChecker

    val isAuthenticated: StateFlow<Boolean> = prefs.isAuthenticated
    val savedAccessKey: StateFlow<String> = prefs.savedAccessKey
    val deviceUserId: String = prefs.deviceUserId
    val rootState: StateFlow<RootAccessState> = rootChecker.rootState
    val audioCapabilities: StateFlow<RootAudioCapabilities> = rootChecker.audioCapabilities
    val injectionStatus = soundEngine.injectionStatus
    val myVoiceEnabled = soundEngine.myVoiceEnabled
    val playingCardId = soundEngine.playingCardId
    val playingCardTitle = soundEngine.playingCardTitle
    val playbackProgress = soundEngine.playbackProgress
    val routeState = soundEngine.routeState
    val isOverlayRunning = soundEngine.isOverlayRunning
    val volume: StateFlow<Float> = prefs.volume
    val normalizeVolume: StateFlow<Boolean> = prefs.normalizeVolume
    val rootHalGuard: StateFlow<Boolean> = prefs.rootHalGuard

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _pinnedOnly = MutableStateFlow(false)
    val pinnedOnly: StateFlow<Boolean> = _pinnedOnly.asStateFlow()

    private val _isImporting = MutableStateFlow(false)
    val isImporting: StateFlow<Boolean> = _isImporting.asStateFlow()

    private val _isPackBusy = MutableStateFlow(false)
    val isPackBusy: StateFlow<Boolean> = _isPackBusy.asStateFlow()

    private val _pendingVoicePack = MutableStateFlow<ParsedVoicePack?>(null)
    val pendingVoicePack: StateFlow<ParsedVoicePack?> = _pendingVoicePack.asStateFlow()

    private val _isAuthLoading = MutableStateFlow(false)
    val isAuthLoading: StateFlow<Boolean> = _isAuthLoading.asStateFlow()

    private val _isCheckingStatus = MutableStateFlow(false)

    private val _authErrorMessage = MutableStateFlow(prefs.lastAuthNotice.value)
    val authErrorMessage: StateFlow<String?> = _authErrorMessage.asStateFlow()

    private val _uiMessages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val uiMessages: SharedFlow<String> = _uiMessages.asSharedFlow()

    val allCards: StateFlow<List<SoundCardEntity>> = repository.cards.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    val filteredCards: StateFlow<List<SoundCardEntity>> = combine(
        allCards,
        _searchQuery,
        _pinnedOnly
    ) { cards, query, onlyPinned ->
        val q = query.trim().lowercase()
        cards.filter { card ->
            val matchesPin = !onlyPinned || card.isPinned
            val matchesQuery = q.isEmpty() || card.title.lowercase().contains(q)
            matchesPin && matchesQuery
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    init {
        viewModelScope.launch {
            repository.ensureStarterClipsSeeded()
            checkRootOnLaunch()
            if (prefs.isAuthenticated.value) {
                verifyActiveKeySession(silent = true)
            }
        }
    }

    fun clearAuthError() {
        _authErrorMessage.value = null
    }

    fun verifyAccessKey(keyCode: String) {
        val trimmed = keyCode.trim()
        if (trimmed.isEmpty()) {
            _authErrorMessage.value = KeyVerifyMessages.EMPTY_KEY
            return
        }
        if (_isAuthLoading.value) return

        viewModelScope.launch {
            _isAuthLoading.value = true
            _authErrorMessage.value = null
            try {
                val result = withTimeoutOrNull(22_000L) {
                    authApiClient.verifyKey(keyCode = trimmed, deviceId = prefs.deviceUserId)
                } ?: KeyVerifyResult.NetworkError(KeyVerifyMessages.NETWORK_ERROR)

                when (result) {
                    is KeyVerifyResult.Success -> {
                        prefs.saveAuthenticatedSession(result.sessionToken, accessKey = trimmed)
                        _authErrorMessage.value = null
                        checkRootOnLaunch()
                    }
                    is KeyVerifyResult.Rejected -> {
                        if (prefs.savedAccessKey.value.trim() == trimmed) {
                            prefs.clearSavedAccessKey()
                        }
                        prefs.clearAuthenticatedSession(result.message)
                        _authErrorMessage.value = result.message
                    }
                    is KeyVerifyResult.NetworkError -> {
                        _authErrorMessage.value = result.message
                    }
                }
            } finally {
                _isAuthLoading.value = false
            }
        }
    }

    fun verifyActiveKeySession(silent: Boolean = true) {
        if (!prefs.isAuthenticated.value || _isCheckingStatus.value) return
        viewModelScope.launch {
            _isCheckingStatus.value = true
            try {
                val currentSavedKey = prefs.savedAccessKey.value.trim()
                if (currentSavedKey.isEmpty()) {
                    // Require verifying a valid Key if migrating from an older non-Key session
                    soundEngine.shutdown()
                    prefs.clearAuthenticatedSession(noticeMessage = null)
                    _authErrorMessage.value = null
                    return@launch
                }

                val result = withTimeoutOrNull(20_000L) {
                    authApiClient.verifyKey(keyCode = currentSavedKey, deviceId = prefs.deviceUserId)
                } ?: KeyVerifyResult.NetworkError(KeyVerifyMessages.NETWORK_ERROR)

                when (result) {
                    is KeyVerifyResult.Success -> {
                        prefs.saveAuthenticatedSession(result.sessionToken, accessKey = currentSavedKey)
                        if (!silent) {
                            _uiMessages.tryEmit(KeyVerifyMessages.SESSION_ACTIVE)
                        }
                    }
                    is KeyVerifyResult.Rejected -> {
                        soundEngine.shutdown()
                        prefs.clearSavedAccessKey()
                        prefs.clearAuthenticatedSession(result.message)
                        _authErrorMessage.value = result.message
                    }
                    is KeyVerifyResult.NetworkError -> {
                        if (!silent) {
                            _uiMessages.tryEmit(result.message)
                        }
                    }
                }
            } finally {
                _isCheckingStatus.value = false
            }
        }
    }

    fun logout() {
        soundEngine.shutdown()
        prefs.clearAuthenticatedSession(noticeMessage = null)
        _authErrorMessage.value = null
    }

    fun checkRootOnLaunch() {
        viewModelScope.launch {
            val state = rootChecker.checkRootAccess()
            if (state == RootAccessState.GRANTED) {
                soundEngine.enforceDefaultMicBlock()
            } else {
                soundEngine.shutdown()
            }
        }
    }

    fun reProbeAudioRoute() {
        viewModelScope.launch {
            val caps = rootChecker.probeAudioRoutingCapabilities()
            _uiMessages.tryEmit("Audio Route: ${caps.summaryLabel}")
        }
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun setPinnedOnly(pinnedOnly: Boolean) {
        _pinnedOnly.value = pinnedOnly
    }

    fun updateVolume(vol: Float) {
        soundEngine.updateVolume(vol)
    }

    fun setNormalizeVolume(enabled: Boolean) {
        soundEngine.setNormalizeVolume(enabled)
    }

    fun setRootHalGuard(enabled: Boolean) {
        if (!rootChecker.isRootGranted) {
            _uiMessages.tryEmit("Root access via su is required.")
            return
        }
        prefs.setRootHalGuard(enabled)
        viewModelScope.launch {
            if (enabled) {
                rootChecker.applyMicBlockState(blockMic = !myVoiceEnabled.value)
            } else {
                rootChecker.restoreHardwareMicCleanly()
            }
        }
    }

    fun setInjectionEnabled(enabled: Boolean) {
        if (!prefs.isAuthenticated.value) return
        if (enabled && !rootChecker.isRootGranted) {
            _uiMessages.tryEmit("Root access via su is required for Voice Chat Injection.")
            return
        }
        soundEngine.setInjectionEnabled(enabled)
    }

    fun toggleInjection() {
        if (!prefs.isAuthenticated.value) return
        if (!rootChecker.isRootGranted) {
            _uiMessages.tryEmit("Root access via su is required for Voice Chat Injection.")
            return
        }
        soundEngine.toggleInjection()
    }

    fun setMyVoiceEnabled(enabled: Boolean) {
        if (!prefs.isAuthenticated.value) return
        if (!rootChecker.isRootGranted) {
            _uiMessages.tryEmit("Root access via su is required to route live voice.")
            return
        }
        soundEngine.setMyVoiceEnabled(enabled)
    }

    fun playOrStopCard(card: SoundCardEntity) {
        if (!prefs.isAuthenticated.value) return
        if (!rootChecker.isRootGranted) {
            _uiMessages.tryEmit("Root access via su is required to inject soundboard audio.")
            return
        }
        val ok = soundEngine.playOrStopCard(card)
        if (!ok) {
            _uiMessages.tryEmit("Unable to play audio file.")
        }
    }

    fun stopAll() {
        soundEngine.stopAll()
    }

    fun shutdownIfOverlayClosed() {
        if (!soundEngine.isOverlayRunning.value) {
            soundEngine.shutdown()
        }
    }

    fun togglePinned(card: SoundCardEntity) {
        viewModelScope.launch {
            repository.togglePinned(card)
        }
    }

    fun renameCard(cardId: Long, newTitle: String) {
        viewModelScope.launch {
            repository.renameCard(cardId, newTitle)
        }
    }

    fun deleteCard(card: SoundCardEntity) {
        viewModelScope.launch {
            repository.deleteCard(card)
        }
    }

    fun importMultipleAudio(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            _isImporting.value = true
            try {
                val count = repository.importMultipleAudioUris(uris)
                _uiMessages.tryEmit(
                    if (count > 0) "Added $count audio clip(s) to library."
                    else "Failed to load selected audio file(s)."
                )
            } finally {
                _isImporting.value = false
            }
        }
    }

    fun importVideoAudio(uri: Uri) {
        viewModelScope.launch {
            _isImporting.value = true
            try {
                val ok = repository.importAudioFromVideoUri(uri)
                _uiMessages.tryEmit(
                    if (ok) "Extracted audio from video clip."
                    else "Could not extract audio from video."
                )
            } finally {
                _isImporting.value = false
            }
        }
    }

    fun updateCardThumbnail(card: SoundCardEntity, imageUri: Uri?) {
        viewModelScope.launch {
            val ok = repository.setCardThumbnail(card, imageUri)
            if (imageUri != null && !ok) {
                _uiMessages.tryEmit("Failed to set cover image.")
            }
        }
    }

    // Voice Pack Export & Merge Import
    fun exportVoicePack(targetUri: Uri) {
        viewModelScope.launch {
            _isPackBusy.value = true
            try {
                val exportedCount = repository.exportVoicePack(targetUri)
                when {
                    exportedCount > 0 -> _uiMessages.tryEmit("Exported $exportedCount voice(s) into pack.")
                    exportedCount == 0 -> _uiMessages.tryEmit("No soundboard clips available to export.")
                    else -> _uiMessages.tryEmit("Failed to export voice pack.")
                }
            } finally {
                _isPackBusy.value = false
            }
        }
    }

    fun inspectVoicePack(sourceUri: Uri) {
        repository.cleanupPendingPack(_pendingVoicePack.value)
        _pendingVoicePack.value = null
        viewModelScope.launch {
            _isPackBusy.value = true
            try {
                when (val result = repository.inspectVoicePack(sourceUri)) {
                    is PackInspectResult.Success -> {
                        if (result.pack.items.isEmpty()) {
                            repository.cleanupPendingPack(result.pack)
                            _uiMessages.tryEmit("Archive opened, but 0 voice entries matched.")
                        } else {
                            _pendingVoicePack.value = result.pack
                        }
                    }
                    is PackInspectResult.Error -> {
                        _uiMessages.tryEmit(result.reason)
                    }
                }
            } finally {
                _isPackBusy.value = false
            }
        }
    }

    fun confirmMergeVoicePack() {
        val pack = _pendingVoicePack.value ?: return
        _pendingVoicePack.value = null
        viewModelScope.launch {
            _isPackBusy.value = true
            try {
                val addedCount = repository.mergeVoicePack(pack)
                _uiMessages.tryEmit(
                    if (addedCount > 0) "Added $addedCount voice(s) to your library."
                    else "Could not extract valid audio clips from the selected pack."
                )
            } finally {
                _isPackBusy.value = false
            }
        }
    }

    fun dismissPendingVoicePack() {
        repository.cleanupPendingPack(_pendingVoicePack.value)
        _pendingVoicePack.value = null
    }
}
