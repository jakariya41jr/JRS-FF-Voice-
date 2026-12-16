package com.example.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.JrsVoiceApp
import com.example.auth.AuthMessages
import com.example.auth.LoginResult
import com.example.auth.StatusCheckResult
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
    val savedPassword: StateFlow<String> = prefs.savedPassword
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
    val isCheckingStatus: StateFlow<Boolean> = _isCheckingStatus.asStateFlow()

    private val _authErrorMessage = MutableStateFlow(prefs.lastAuthNotice.value)
    val authErrorMessage: StateFlow<String?> = _authErrorMessage.asStateFlow()

    private val _authIsSystemOff = MutableStateFlow(prefs.lastAuthSystemOff.value)
    val authIsSystemOff: StateFlow<Boolean> = _authIsSystemOff.asStateFlow()

    private val _authInfoMessage = MutableStateFlow<String?>(null)
    val authInfoMessage: StateFlow<String?> = _authInfoMessage.asStateFlow()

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
                verifyRemoteSessionStatus(silent = true)
            } else if (prefs.lastAuthSystemOff.value) {
                // Re-probe server cleanly on fresh launch so users are never stuck on a stale OFF lock
                refreshServerConnection(silent = true)
            }
        }
    }

    fun clearAuthError() {
        _authErrorMessage.value = null
        _authIsSystemOff.value = false
        _authInfoMessage.value = null
    }

    fun login(password: String) {
        val trimmed = password.trim()
        if (trimmed.isEmpty()) {
            _authIsSystemOff.value = false
            _authInfoMessage.value = null
            _authErrorMessage.value = AuthMessages.EMPTY_PASSWORD
            return
        }
        if (_isAuthLoading.value) return

        viewModelScope.launch {
            _isAuthLoading.value = true
            _authErrorMessage.value = null
            _authIsSystemOff.value = false
            _authInfoMessage.value = null
            try {
                val result = withTimeoutOrNull(15_000L) {
                    authApiClient.login(password = trimmed, userId = prefs.deviceUserId)
                } ?: LoginResult.NetworkError(AuthMessages.NETWORK_ERROR)

                when (result) {
                    is LoginResult.Success -> {
                        prefs.saveAuthenticatedSession(result.sessionToken, password = trimmed)
                        _authIsSystemOff.value = false
                        _authErrorMessage.value = null
                        _authInfoMessage.value = null
                        checkRootOnLaunch()
                    }
                    is LoginResult.SystemOff -> {
                        prefs.clearAuthenticatedSession(AuthMessages.APP_TURNED_OFF, isSystemOff = true)
                        _authIsSystemOff.value = true
                        _authErrorMessage.value = AuthMessages.APP_TURNED_OFF
                    }
                    is LoginResult.InvalidCredentials -> {
                        prefs.clearAuthenticatedSession(AuthMessages.WRONG_PASSWORD, isSystemOff = false)
                        _authIsSystemOff.value = false
                        _authErrorMessage.value = AuthMessages.WRONG_PASSWORD
                    }
                    is LoginResult.NetworkError -> {
                        _authIsSystemOff.value = false
                        _authErrorMessage.value = AuthMessages.NETWORK_ERROR
                    }
                }
            } finally {
                _isAuthLoading.value = false
            }
        }
    }

    fun refreshServerConnection(silent: Boolean = false) {
        if (_isAuthLoading.value || _isCheckingStatus.value) return
        viewModelScope.launch {
            _isCheckingStatus.value = true
            _authErrorMessage.value = null
            _authIsSystemOff.value = false
            _authInfoMessage.value = null
            try {
                val status = withTimeoutOrNull(14_000L) {
                    authApiClient.checkStatus(prefs.deviceUserId, prefs.sessionToken)
                } ?: StatusCheckResult.NetworkError(AuthMessages.NETWORK_ERROR)

                when (status) {
                    is StatusCheckResult.SystemOff -> {
                        prefs.clearAuthenticatedSession(AuthMessages.APP_TURNED_OFF, isSystemOff = true)
                        _authIsSystemOff.value = true
                        _authErrorMessage.value = AuthMessages.APP_TURNED_OFF
                    }
                    is StatusCheckResult.NetworkError -> {
                        if (!silent) {
                            _authErrorMessage.value = AuthMessages.NETWORK_ERROR
                        }
                    }
                    is StatusCheckResult.Active,
                    is StatusCheckResult.UnsupportedOrSkipped,
                    is StatusCheckResult.Revoked -> {
                        prefs.clearAuthenticatedSession(noticeMessage = null, isSystemOff = false)
                        _authIsSystemOff.value = false
                        _authErrorMessage.value = null
                        if (!silent) {
                            _authInfoMessage.value = "সার্ভার সংযোগ সচল আছে। এখন লগইন করতে পারেন।"
                        }
                    }
                }
            } finally {
                _isCheckingStatus.value = false
            }
        }
    }

    fun verifyRemoteSessionStatus(silent: Boolean = true) {
        if (!prefs.isAuthenticated.value || _isCheckingStatus.value) return
        viewModelScope.launch {
            _isCheckingStatus.value = true
            try {
                val currentSavedPassword = prefs.savedPassword.value.trim()
                if (currentSavedPassword.isNotEmpty()) {
                    val result = withTimeoutOrNull(15_000L) {
                        authApiClient.login(password = currentSavedPassword, userId = prefs.deviceUserId)
                    } ?: LoginResult.NetworkError(AuthMessages.NETWORK_ERROR)

                    when (result) {
                        is LoginResult.Success -> {
                            prefs.saveAuthenticatedSession(result.sessionToken, password = currentSavedPassword)
                            if (!silent) {
                                _uiMessages.tryEmit(AuthMessages.SESSION_ACTIVE)
                            }
                        }
                        is LoginResult.SystemOff -> {
                            soundEngine.shutdown()
                            prefs.clearAuthenticatedSession(AuthMessages.APP_TURNED_OFF, isSystemOff = true)
                            _authIsSystemOff.value = true
                            _authErrorMessage.value = AuthMessages.APP_TURNED_OFF
                        }
                        is LoginResult.InvalidCredentials -> {
                            soundEngine.shutdown()
                            prefs.clearAuthenticatedSession(AuthMessages.WRONG_PASSWORD, isSystemOff = false)
                            _authIsSystemOff.value = false
                            _authErrorMessage.value = AuthMessages.WRONG_PASSWORD
                        }
                        is LoginResult.NetworkError -> {
                            if (!silent) {
                                _uiMessages.tryEmit(AuthMessages.NETWORK_ERROR)
                            }
                        }
                    }
                } else {
                    val status = withTimeoutOrNull(14_000L) {
                        authApiClient.checkStatus(prefs.deviceUserId, prefs.sessionToken)
                    } ?: StatusCheckResult.NetworkError(AuthMessages.NETWORK_ERROR)

                    when (status) {
                        is StatusCheckResult.Active -> {
                            if (!silent) {
                                _uiMessages.tryEmit(AuthMessages.SESSION_ACTIVE)
                            }
                        }
                        is StatusCheckResult.SystemOff -> {
                            soundEngine.shutdown()
                            prefs.clearAuthenticatedSession(AuthMessages.APP_TURNED_OFF, isSystemOff = true)
                            _authIsSystemOff.value = true
                            _authErrorMessage.value = AuthMessages.APP_TURNED_OFF
                        }
                        is StatusCheckResult.Revoked -> {
                            soundEngine.shutdown()
                            prefs.clearAuthenticatedSession(AuthMessages.WRONG_PASSWORD, isSystemOff = false)
                            _authIsSystemOff.value = false
                            _authErrorMessage.value = AuthMessages.WRONG_PASSWORD
                        }
                        is StatusCheckResult.UnsupportedOrSkipped -> {
                            if (!silent) {
                                _uiMessages.tryEmit(AuthMessages.SESSION_ACTIVE)
                            }
                        }
                        is StatusCheckResult.NetworkError -> {
                            if (!silent) {
                                _uiMessages.tryEmit(AuthMessages.NETWORK_ERROR)
                            }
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
        prefs.clearAuthenticatedSession(noticeMessage = null, isSystemOff = false)
        _authIsSystemOff.value = false
        _authErrorMessage.value = null
        _authInfoMessage.value = null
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
