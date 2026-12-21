package com.example.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.JrsVoiceApp
import com.example.auth.AuthSession
import com.example.auth.DynamicLinks
import com.example.auth.ForceUpdateInfo
import com.example.auth.KeyVerifyMessages
import com.example.auth.KeyVerifyResult
import com.example.auth.RemoteRuntimeConfig
import com.example.backup.DuplicateImportMode
import com.example.backup.PackInspectResult
import com.example.backup.ParsedVoicePack
import com.example.data.db.SoundCardEntity
import com.example.data.db.SoundFolderEntity
import com.example.data.repository.LibraryFilterHelper
import com.example.security.NativeGateStatus
import com.example.system.ActivePrivilegeBackend
import com.example.system.PrivilegeModePreference
import com.example.system.RootAccessState
import com.example.system.RootAudioCapabilities
import com.example.system.ShizukuPermissionTriggerResult
import com.example.system.ShizukuServiceStatus
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as JrsVoiceApp).container
    private val prefs = container.prefs
    private val secureKeyStore = container.secureKeyStore
    private val deviceHash = container.deviceHash
    private val sessionManager = container.sessionManager
    private val authGuard = container.authGuard
    private val authApiClient = container.authApiClient
    private val forceUpdateController = container.forceUpdateController
    private val repository = container.repository
    private val soundEngine = container.soundEngine
    private val rootChecker = container.rootChecker
    private val privilegeManager = container.privilegeManager
    private val startupCheckStarted = AtomicBoolean(false)

    val isAuthenticated: StateFlow<Boolean> = sessionManager.isAuthorizedFlow
    val activeSession: StateFlow<AuthSession?> = sessionManager.session
    val runtimeConfig: StateFlow<RemoteRuntimeConfig?> = sessionManager.runtimeConfig
    val forceUpdateState: StateFlow<ForceUpdateInfo?> = forceUpdateController.forceUpdateState
    val rootState: StateFlow<RootAccessState> = rootChecker.rootState
    val audioCapabilities: StateFlow<RootAudioCapabilities> = rootChecker.audioCapabilities
    val activeBackend: StateFlow<ActivePrivilegeBackend> = privilegeManager.activeBackend
    val privilegeModePreference: StateFlow<PrivilegeModePreference> = privilegeManager.modePreference
    val shizukuStatus: StateFlow<ShizukuServiceStatus> = privilegeManager.shizukuStatus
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

    private val _selectedFolderId = MutableStateFlow<Long?>(null)
    val selectedFolderId: StateFlow<Long?> = _selectedFolderId.asStateFlow()

    val filterTabOrder: StateFlow<List<String>> = prefs.filterTabOrder

    private val _isImporting = MutableStateFlow(false)
    val isImporting: StateFlow<Boolean> = _isImporting.asStateFlow()

    private val _isPackBusy = MutableStateFlow(false)
    val isPackBusy: StateFlow<Boolean> = _isPackBusy.asStateFlow()

    private val _pendingVoicePack = MutableStateFlow<ParsedVoicePack?>(null)
    val pendingVoicePack: StateFlow<ParsedVoicePack?> = _pendingVoicePack.asStateFlow()

    private val _isAuthLoading = MutableStateFlow(false)
    val isAuthLoading: StateFlow<Boolean> = _isAuthLoading.asStateFlow()

    private val _isCheckingStatus = MutableStateFlow(false)

    @Volatile
    private var lastServerSyncMillis: Long = 0L

    private val _authErrorMessage = MutableStateFlow<String?>(null)
    val authErrorMessage: StateFlow<String?> = _authErrorMessage.asStateFlow()

    private val _savedAccessKey = MutableStateFlow(secureKeyStore.getSavedKey())
    val savedAccessKey: StateFlow<String> = _savedAccessKey.asStateFlow()

    private val _dynamicLinks = MutableStateFlow(prefs.getCachedDynamicLinks())
    val dynamicLinks: StateFlow<DynamicLinks> = _dynamicLinks.asStateFlow()

    private val _isSyncingLinks = MutableStateFlow(false)

    private val _uiMessages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val uiMessages: SharedFlow<String> = _uiMessages.asSharedFlow()

    // Protected data: emits empty list unless a valid in-memory auth token & backend config exist.
    // Eagerly retains the latest snapshot across recompositions/navigation so the library never flickers to 0.
    val allCards: StateFlow<List<SoundCardEntity>> = combine(
        repository.cards,
        isAuthenticated
    ) { cards, authed ->
        if (authed) cards else emptyList()
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = emptyList()
    )

    val folders: StateFlow<List<SoundFolderEntity>> = combine(
        repository.folders,
        isAuthenticated
    ) { list, authed ->
        if (authed) list else emptyList()
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = emptyList()
    )

    val cardToFolderIds: StateFlow<Map<Long, Set<Long>>> = combine(
        repository.folderCrossRefs,
        isAuthenticated
    ) { refs, authed ->
        if (authed) LibraryFilterHelper.buildCardToFolderMap(refs) else emptyMap()
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = emptyMap()
    )

    val folderToCardCount: StateFlow<Map<Long, Int>> = combine(
        repository.folderCrossRefs,
        allCards
    ) { refs, cards ->
        if (cards.isEmpty() || refs.isEmpty()) {
            emptyMap()
        } else {
            LibraryFilterHelper.buildFolderCounts(
                refs = refs,
                validCardIds = cards.mapTo(HashSet(cards.size)) { it.id }
            )
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = emptyMap()
    )

    val filteredCards: StateFlow<List<SoundCardEntity>> = combine(
        allCards,
        _searchQuery,
        _pinnedOnly,
        _selectedFolderId,
        cardToFolderIds
    ) { cards, query, onlyPinned, folderId, mapping ->
        LibraryFilterHelper.filterCards(
            cards = cards,
            searchQuery = query,
            pinnedOnly = onlyPinned,
            selectedFolderId = folderId,
            cardToFolderIds = mapping
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = emptyList()
    )

    init {
        syncDynamicLinks()
        checkPrivilegesOnStartup()
        viewModelScope.launch {
            forceUpdateController.forceUpdateState.collect { info ->
                if (info != null) {
                    lastServerSyncMillis = 0L
                    soundEngine.shutdown()
                    sessionManager.clearSession(info.message)
                    _authErrorMessage.value = info.message
                }
            }
        }
        viewModelScope.launch {
            sessionManager.sessionNotice.collect { notice ->
                if (!notice.isNullOrBlank()) {
                    soundEngine.shutdown()
                    if (notice == KeyVerifyMessages.EXPIRED_KEY ||
                        notice == KeyVerifyMessages.DEVICE_LOCKED_MISMATCH ||
                        notice == KeyVerifyMessages.DEVICE_BANNED
                    ) {
                        clearSavedKeyOnRejection()
                    }
                    _authErrorMessage.value = notice
                }
            }
        }
        viewModelScope.launch {
            while (isActive) {
                delay(SESSION_WATCHDOG_INTERVAL_MS)
                val hasActiveSession = sessionManager.session.value != null
                if (hasActiveSession) {
                    val stillValid = authGuard.requireValidAccessOrLock { lockedNotice ->
                        soundEngine.shutdown()
                        clearSavedKeyOnRejection()
                        _authErrorMessage.value = lockedNotice
                    }
                    if (!stillValid) {
                        soundEngine.shutdown()
                        lastServerSyncMillis = 0L
                    } else if (System.currentTimeMillis() - lastServerSyncMillis >= SERVER_REVALIDATE_INTERVAL_MS) {
                        verifyActiveKeySession(silent = true)
                    }
                }
            }
        }
    }

    fun syncDynamicLinks() {
        if (_isSyncingLinks.value) return
        viewModelScope.launch {
            _isSyncingLinks.value = true
            try {
                val freshLinks = withTimeoutOrNull(14_000L) {
                    authApiClient.fetchDynamicLinks(deviceHash)
                }
                if (freshLinks != null) {
                    prefs.saveCachedDynamicLinks(freshLinks)
                    _dynamicLinks.value = freshLinks
                }
            } finally {
                _isSyncingLinks.value = false
            }
        }
    }

    private fun clearSavedKeyOnRejection() {
        secureKeyStore.clearSavedKey()
        _savedAccessKey.value = ""
    }

    fun requireFreshLoginOnStart() {
        lastServerSyncMillis = 0L
        soundEngine.shutdown()
        sessionManager.clearSession(null)
        _pendingVoicePack.value?.let { repository.cleanupPendingPack(it) }
        _pendingVoicePack.value = null
        _searchQuery.value = ""
        _pinnedOnly.value = false
        _selectedFolderId.value = null
        _authErrorMessage.value = null
    }

    fun clearAuthError() {
        _authErrorMessage.value = null
        sessionManager.clearNotice()
    }

    fun verifyAccessKey(keyCode: String) {
        if (forceUpdateController.isBlocked()) {
            _authErrorMessage.value = forceUpdateController.forceUpdateState.value?.message
                ?: ForceUpdateInfo.DEFAULT_FORCE_UPDATE_MESSAGE
            return
        }
        val trimmed = keyCode.trim()
        if (trimmed.isEmpty()) {
            _authErrorMessage.value = KeyVerifyMessages.EMPTY_KEY
            return
        }
        if (_isAuthLoading.value) return

        viewModelScope.launch {
            _isAuthLoading.value = true
            _authErrorMessage.value = null
            sessionManager.clearNotice()
            try {
                val result = withTimeoutOrNull(22_000L) {
                    authApiClient.verifyAndStartSession(keyCode = trimmed, deviceHash = deviceHash)
                } ?: KeyVerifyResult.NetworkError(KeyVerifyMessages.NETWORK_ERROR)

                when (result) {
                    is KeyVerifyResult.Success -> {
                        lastServerSyncMillis = System.currentTimeMillis()
                        secureKeyStore.saveKey(trimmed)
                        _savedAccessKey.value = trimmed
                        _authErrorMessage.value = null
                        repository.ensureStarterClipsSeeded()
                        if (activeBackend.value == ActivePrivilegeBackend.ROOT) {
                            soundEngine.enforceDefaultMicBlock()
                        }
                    }
                    is KeyVerifyResult.Rejected -> {
                        soundEngine.shutdown()
                        sessionManager.clearSession(result.message)
                        if (result.shouldClearSavedKey) {
                            clearSavedKeyOnRejection()
                        }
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

    fun currentNativeGateStatus(nowMillis: Long = System.currentTimeMillis()): NativeGateStatus {
        return sessionManager.checkAccessGate(nowMillis)
    }

    fun triggerCriticalSessionSync() {
        if (!authGuard.hasValidAccess()) {
            soundEngine.shutdown()
            return
        }
        if (System.currentTimeMillis() - lastServerSyncMillis >= CRITICAL_ACTION_SYNC_COOLDOWN_MS) {
            verifyActiveKeySession(silent = true)
        }
    }

    fun verifyActiveKeySession(silent: Boolean = true) {
        if (!requireProtectedAccess() || _isCheckingStatus.value) {
            return
        }
        viewModelScope.launch {
            _isCheckingStatus.value = true
            try {
                val result = withTimeoutOrNull(20_000L) {
                    authApiClient.revalidateActiveSession()
                } ?: KeyVerifyResult.NetworkError(KeyVerifyMessages.NETWORK_ERROR)

                when (result) {
                    is KeyVerifyResult.Success -> {
                        lastServerSyncMillis = System.currentTimeMillis()
                        if (!silent) {
                            _uiMessages.tryEmit(KeyVerifyMessages.SESSION_ACTIVE)
                        }
                    }
                    is KeyVerifyResult.Rejected -> {
                        lastServerSyncMillis = 0L
                        soundEngine.shutdown()
                        sessionManager.clearSession(result.message)
                        if (result.shouldClearSavedKey) {
                            clearSavedKeyOnRejection()
                        }
                        _authErrorMessage.value = result.message
                    }
                    is KeyVerifyResult.NetworkError -> {
                        // Keep the already-validated session alive across brief offline/network drops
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
        requireFreshLoginOnStart()
    }

    fun checkPrivilegesOnStartup() {
        if (!startupCheckStarted.compareAndSet(false, true)) return
        viewModelScope.launch {
            val resolved = privilegeManager.checkPrivilegesOnStartup()
            if (resolved == ActivePrivilegeBackend.ROOT && authGuard.hasValidAccess()) {
                soundEngine.enforceDefaultMicBlock()
            }
        }
    }

    fun checkRootOnLaunch() {
        viewModelScope.launch {
            val resolved = privilegeManager.retryRootAccess()
            if (resolved == ActivePrivilegeBackend.ROOT && authGuard.hasValidAccess()) {
                soundEngine.enforceDefaultMicBlock()
            } else if (resolved == ActivePrivilegeBackend.NONE) {
                soundEngine.stopInjectionSafelyForPrivilegeLoss()
            }
        }
    }

    fun setPrivilegeMode(mode: PrivilegeModePreference) {
        privilegeManager.setModePreference(mode)
    }

    fun refreshShizukuStatus() {
        privilegeManager.refreshShizukuStatusPassively()
    }

    fun requestShizukuPermission() {
        when (val result = privilegeManager.requestShizukuPermission()) {
            ShizukuPermissionTriggerResult.AlreadyGranted ->
                _uiMessages.tryEmit("Shizuku পারমিশন ইতিমধ্যে অনুমোদিত আছে।")
            ShizukuPermissionTriggerResult.PromptShown -> Unit
            ShizukuPermissionTriggerResult.ServiceNotRunning ->
                _uiMessages.tryEmit("Shizuku সার্ভিস চালু নেই। অনুগ্রহ করে প্রথমে Shizuku অ্যাপ থেকে সার্ভিস চালু করুন।")
            is ShizukuPermissionTriggerResult.Failed ->
                _uiMessages.tryEmit(result.reason)
        }
    }

    fun reProbeAudioRoute() {
        if (!requireProtectedAccess()) return
        viewModelScope.launch {
            if (activeBackend.value == ActivePrivilegeBackend.SHIZUKU) {
                val (code, uidOut) = privilegeManager.executeCommand("id -u")
                val label = if (code == 0) "Shizuku Shell Active (uid=${uidOut.trim()})" else "Shizuku Unavailable"
                _uiMessages.tryEmit(label)
            } else {
                val caps = rootChecker.probeAudioRoutingCapabilities()
                _uiMessages.tryEmit("Audio Route: ${caps.summaryLabel}")
            }
        }
    }

    fun setSearchQuery(query: String) {
        if (!requireProtectedAccess()) return
        _searchQuery.value = query
    }

    fun setPinnedOnly(pinnedOnly: Boolean) {
        if (!requireProtectedAccess()) return
        if (pinnedOnly) {
            _selectedFolderId.value = null
        }
        _pinnedOnly.value = pinnedOnly
    }

    fun selectFolder(folderId: Long?) {
        if (!requireProtectedAccess()) return
        if (folderId == null) {
            _selectedFolderId.value = null
        } else if (_selectedFolderId.value == folderId) {
            _selectedFolderId.value = null
        } else {
            _pinnedOnly.value = false
            _selectedFolderId.value = folderId
        }
    }

    fun resetLibraryFilters() {
        if (!requireProtectedAccess()) return
        _pinnedOnly.value = false
        _selectedFolderId.value = null
    }

    fun createFolder(name: String, colorIndex: Int, assignToCardId: Long? = null) {
        if (!requireProtectedAccess()) return
        val clean = name.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch {
            val newId = repository.createFolder(clean, colorIndex)
            if (newId > 0L && assignToCardId != null) {
                repository.setCardInFolder(assignToCardId, newId, included = true)
            }
        }
    }

    fun renameFolder(folderId: Long, newName: String) {
        if (!requireProtectedAccess()) return
        viewModelScope.launch {
            repository.renameFolder(folderId, newName)
        }
    }

    fun deleteFolder(folderId: Long) {
        if (!requireProtectedAccess()) return
        if (_selectedFolderId.value == folderId) {
            _selectedFolderId.value = null
        }
        viewModelScope.launch {
            repository.deleteFolder(folderId)
        }
    }

    fun setCardInFolder(cardId: Long, folderId: Long, included: Boolean) {
        if (!requireProtectedAccess()) return
        viewModelScope.launch {
            repository.setCardInFolder(cardId, folderId, included)
        }
    }

    fun saveFilterTabOrder(order: List<String>) {
        if (!requireProtectedAccess()) return
        prefs.saveFilterTabOrder(order)
    }

    fun updateVolume(vol: Float) {
        if (!requireProtectedAccess()) return
        soundEngine.updateVolume(vol)
    }

    fun setNormalizeVolume(enabled: Boolean) {
        if (!requireProtectedAccess()) return
        soundEngine.setNormalizeVolume(enabled)
    }

    fun setRootHalGuard(enabled: Boolean) {
        if (!requireProtectedAccess()) return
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
        if (!requireProtectedAccess()) return
        if (enabled) {
            triggerCriticalSessionSync()
        }
        val pref = privilegeModePreference.value
        if (enabled && !rootChecker.isRootGranted && pref == PrivilegeModePreference.ROOT) {
            _uiMessages.tryEmit(
                "Permanent Root (su) পাওয়া যায়নি। রুট রিট্রাই করুন অথবা Settings → Temp Root / Shizuku Mode চালু করুন।"
            )
        }
        soundEngine.setInjectionEnabled(enabled)
    }

    fun toggleInjection() {
        if (!requireProtectedAccess()) return
        triggerCriticalSessionSync()
        soundEngine.toggleInjection()
    }

    fun resetInjection() {
        if (!requireProtectedAccess()) return
        soundEngine.resetInjection()
        _uiMessages.tryEmit("Injection রিসেট করা হয়েছে (Speaker / Soundboard Ready)।")
    }

    fun setMyVoiceEnabled(enabled: Boolean) {
        if (!requireProtectedAccess()) return
        soundEngine.setMyVoiceEnabled(enabled)
        if (enabled && !rootChecker.isRootGranted) {
            _uiMessages.tryEmit(
                "Fallback মোড সক্রিয় — সাউন্ডবোর্ড চালু থাকবে। ডিপ VC মিক্সিংয়ের জন্য Root/AudioPolicy প্রয়োজন।"
            )
        }
    }

    fun playOrStopCard(card: SoundCardEntity) {
        if (!requireProtectedAccess()) return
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
        if (!requireProtectedAccess()) return
        viewModelScope.launch {
            repository.togglePinned(card)
        }
    }

    fun renameCard(cardId: Long, newTitle: String) {
        if (!requireProtectedAccess()) return
        viewModelScope.launch {
            repository.renameCard(cardId, newTitle)
        }
    }

    fun deleteCard(card: SoundCardEntity) {
        if (!requireProtectedAccess()) return
        viewModelScope.launch {
            repository.deleteCard(card)
        }
    }

    fun importMultipleAudio(uris: List<Uri>) {
        if (!requireProtectedAccess() || uris.isEmpty()) return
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
        if (!requireProtectedAccess()) return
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
        if (!requireProtectedAccess()) return
        viewModelScope.launch {
            val ok = repository.setCardThumbnail(card, imageUri)
            if (imageUri != null && !ok) {
                _uiMessages.tryEmit("Failed to set cover image.")
            }
        }
    }

    fun exportVoicePack(targetUri: Uri) {
        if (!requireProtectedAccess() || _isPackBusy.value) return
        triggerCriticalSessionSync()
        viewModelScope.launch {
            _isPackBusy.value = true
            try {
                val exportedCount = repository.exportVoicePack(targetUri)
                when {
                    exportedCount > 0 -> _uiMessages.tryEmit("Exported $exportedCount voice(s) with folder mapping.")
                    exportedCount == 0 -> _uiMessages.tryEmit("No soundboard clips available to export.")
                    else -> _uiMessages.tryEmit("Failed to export voice pack.")
                }
            } finally {
                _isPackBusy.value = false
            }
        }
    }

    fun inspectVoicePack(sourceUri: Uri) {
        if (!requireProtectedAccess() || _isPackBusy.value) return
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

    fun confirmMergeVoicePack(
        duplicateMode: DuplicateImportMode = DuplicateImportMode.SKIP_DUPLICATES
    ) {
        if (!requireProtectedAccess() || _isPackBusy.value) return
        triggerCriticalSessionSync()
        val pack = _pendingVoicePack.value ?: return
        _pendingVoicePack.value = null
        viewModelScope.launch {
            _isPackBusy.value = true
            try {
                val summary = repository.mergeVoicePack(pack, duplicateMode)
                _uiMessages.tryEmit(summary.toUserMessage())
            } finally {
                _isPackBusy.value = false
            }
        }
    }

    fun dismissPendingVoicePack() {
        repository.cleanupPendingPack(_pendingVoicePack.value)
        _pendingVoicePack.value = null
    }

    private fun requireProtectedAccess(): Boolean {
        if (forceUpdateController.isBlocked()) {
            soundEngine.shutdown()
            sessionManager.clearSession(
                forceUpdateController.forceUpdateState.value?.message
                    ?: ForceUpdateInfo.DEFAULT_FORCE_UPDATE_MESSAGE
            )
            lastServerSyncMillis = 0L
            return false
        }
        val allowed = authGuard.requireValidAccessOrLock { expiredNotice ->
            soundEngine.shutdown()
            _authErrorMessage.value = expiredNotice
        }
        if (!allowed) {
            soundEngine.shutdown()
            lastServerSyncMillis = 0L
        }
        return allowed
    }

    companion object {
        private const val SESSION_WATCHDOG_INTERVAL_MS = 30_000L
        private const val SERVER_REVALIDATE_INTERVAL_MS = 60_000L
        private const val CRITICAL_ACTION_SYNC_COOLDOWN_MS = 15_000L
    }
}
