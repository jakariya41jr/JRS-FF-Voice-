package com.example.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.JrsVoiceApp
import com.example.audio.CallMonitorMode
import com.example.auth.AuthSession
import com.example.auth.DynamicLinkResolver
import com.example.auth.DynamicLinks
import com.example.auth.ForceUpdateInfo
import com.example.auth.KeyVerifyMessages
import com.example.auth.KeyVerifyResult
import com.example.backup.DuplicateImportMode
import com.example.backup.PackInspectResult
import com.example.backup.ParsedVoicePack
import com.example.data.db.SoundCardEntity
import com.example.data.db.SoundFolderEntity
import com.example.data.repository.LibraryFilterHelper
import com.example.security.NativeGateStatus
import com.example.system.ActivePrivilegeBackend
import com.example.system.DiagnosticDeviceSnapshot
import com.example.system.DiagnosticLogEntry
import com.example.system.DiagnosticLogger
import com.example.system.KeepAliveService
import com.example.system.PrivilegeModePreference
import com.example.system.RootAccessState
import com.example.system.RootAudioCapabilities
import com.example.system.ShizukuPermissionTriggerResult
import com.example.system.ShizukuServiceStatus
import com.example.tts.TtsKeyTestState
import com.example.tts.TtsSpeakState
import com.example.tts.TtsVoiceProfile
import java.util.concurrent.atomic.AtomicBoolean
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

data class BatchImportState(
    val isImporting: Boolean = false,
    val kind: String = "",
    val current: Int = 0,
    val total: Int = 0
)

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
    private val ttsController = container.ttsController
    private val rootChecker = container.rootChecker
    private val privilegeManager = container.privilegeManager
    private val startupCheckStarted = AtomicBoolean(false)

    // Auth / License / Force Update state
    val isAuthenticated: StateFlow<Boolean> = sessionManager.isAuthorizedFlow
    val activeSessionVerified: StateFlow<Boolean> = sessionManager.activeSessionVerified
    val requireReauthOnNextOpen: StateFlow<Boolean> = sessionManager.requireReauthOnNextOpen
    val activeSession: StateFlow<AuthSession?> = sessionManager.session
    val forceUpdateInfo: StateFlow<ForceUpdateInfo?> = forceUpdateController.forceUpdateState

    private val _savedAccessKey = MutableStateFlow(secureKeyStore.getSavedKey())
    val savedAccessKey: StateFlow<String> = _savedAccessKey.asStateFlow()

    private val _dynamicLinks = MutableStateFlow(prefs.getCachedDynamicLinks())
    val dynamicLinks: StateFlow<DynamicLinks> = _dynamicLinks.asStateFlow()

    private val _isVerifyingKey = MutableStateFlow(false)
    val isVerifyingKey: StateFlow<Boolean> = _isVerifyingKey.asStateFlow()

    private val _loginError = MutableStateFlow<String?>(null)
    val loginError: StateFlow<String?> = _loginError.asStateFlow()

    val rootState: StateFlow<RootAccessState> = rootChecker.rootState
    val audioCapabilities: StateFlow<RootAudioCapabilities> = rootChecker.audioCapabilities
    private val _isProbingShizuku = MutableStateFlow(false)
    val isProbing: StateFlow<Boolean> = combine(
        rootChecker.isProbing,
        _isProbingShizuku
    ) { rootProbing, shizukuProbing ->
        rootProbing || shizukuProbing
    }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val activeBackend: StateFlow<ActivePrivilegeBackend> = privilegeManager.activeBackend
    val privilegeModePreference: StateFlow<PrivilegeModePreference> = privilegeManager.modePreference
    val shizukuStatus: StateFlow<ShizukuServiceStatus> = privilegeManager.shizukuStatus
    val shizukuRebindState: StateFlow<String> = privilegeManager.shizukuRebindState
    val isRebindingShizuku: StateFlow<Boolean> = privilegeManager.isRebindingShizuku
    val keepAliveEnabled: StateFlow<Boolean> = prefs.keepAliveEnabled
    val isKeepAliveRunning: StateFlow<Boolean> = KeepAliveService.isRunning
    val keepAliveHeartbeatCount: StateFlow<Long> = KeepAliveService.heartbeatCount
    val lastHeartbeatText: StateFlow<String> = KeepAliveService.lastHeartbeatText
    val diagnosticEntries: StateFlow<List<DiagnosticLogEntry>> = DiagnosticLogger.entries

    val injectionStatus = soundEngine.injectionStatus
    val myVoiceEnabled = soundEngine.myVoiceEnabled
    val playingCardId = soundEngine.playingCardId
    val playingCardTitle = soundEngine.playingCardTitle
    val playbackProgress = soundEngine.playbackProgress
    val routeState = soundEngine.routeState
    val isOverlayRunning = soundEngine.isOverlayRunning
    val volume: StateFlow<Float> = prefs.volume
    val normalizeVolume: StateFlow<Boolean> = prefs.normalizeVolume
    val callMonitorMode: StateFlow<CallMonitorMode> = prefs.callMonitorMode
    val muteMonitorInCall: StateFlow<Boolean> = prefs.muteMonitorInCall
    val rootHalGuard: StateFlow<Boolean> = prefs.rootHalGuard

    // BYOK Gemini AI Voice (TTS) state
    val ttsHasApiKey: StateFlow<Boolean> = ttsController.hasApiKey
    val ttsMaskedKey: StateFlow<String> = ttsController.maskedKey
    val ttsIsKeystoreDegraded: StateFlow<Boolean> = ttsController.isKeystoreDegraded
    val ttsSelectedProfile: StateFlow<TtsVoiceProfile> = ttsController.selectedProfile
    val ttsDetectedModel: StateFlow<String?> = ttsController.detectedModel
    val ttsDetectedEngineLabel: StateFlow<String> = ttsController.detectedEngineLabel
    val ttsLastVerifiedAtMs: StateFlow<Long> = ttsController.lastVerifiedAtMs
    val ttsKeyTestState: StateFlow<TtsKeyTestState> = ttsController.keyTestState
    val ttsSpeakState: StateFlow<TtsSpeakState> = ttsController.speakState
    val ttsLastUsedEngineBadge: StateFlow<String> = ttsController.lastUsedEngineBadge
    val ttsAndroidFallbackEnabled: StateFlow<Boolean> = ttsController.androidFallbackEnabled

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _pinnedOnly = MutableStateFlow(false)
    val pinnedOnly: StateFlow<Boolean> = _pinnedOnly.asStateFlow()

    private val _selectedFolderId = MutableStateFlow<Long?>(null)
    val selectedFolderId: StateFlow<Long?> = _selectedFolderId.asStateFlow()

    val filterTabOrder: StateFlow<List<String>> = prefs.filterTabOrder

    private val _isImporting = MutableStateFlow(false)
    val isImporting: StateFlow<Boolean> = _isImporting.asStateFlow()

    private val _importState = MutableStateFlow(BatchImportState())
    val importState: StateFlow<BatchImportState> = _importState.asStateFlow()

    private val _isPackBusy = MutableStateFlow(false)
    val isPackBusy: StateFlow<Boolean> = _isPackBusy.asStateFlow()

    private val _pendingVoicePack = MutableStateFlow<ParsedVoicePack?>(null)
    val pendingVoicePack: StateFlow<ParsedVoicePack?> = _pendingVoicePack.asStateFlow()

    private val _uiMessages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val uiMessages: SharedFlow<String> = _uiMessages.asSharedFlow()

    // Gate Room library data strictly behind active authorized session
    val allCards: StateFlow<List<SoundCardEntity>> = combine(
        isAuthenticated,
        repository.cards
    ) { authorized, cards ->
        if (authorized) cards else emptyList()
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = emptyList()
    )

    val folders: StateFlow<List<SoundFolderEntity>> = combine(
        isAuthenticated,
        repository.folders
    ) { authorized, list ->
        if (authorized) list else emptyList()
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = emptyList()
    )

    val cardToFolderIds: StateFlow<Map<Long, Set<Long>>> = combine(
        isAuthenticated,
        repository.folderCrossRefs,
        allCards
    ) { authorized, refs, _ ->
        if (authorized) LibraryFilterHelper.buildCardToFolderMap(refs) else emptyMap()
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = emptyMap()
    )

    val folderToCardCount: StateFlow<Map<Long, Int>> = combine(
        isAuthenticated,
        repository.folderCrossRefs,
        allCards
    ) { authorized, refs, cards ->
        if (!authorized || cards.isEmpty() || refs.isEmpty()) {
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
        viewModelScope.launch {
            sessionManager.sessionNotice.collect { notice ->
                if (!notice.isNullOrBlank()) {
                    _loginError.value = notice
                    sessionManager.clearNotice()
                }
            }
        }
        viewModelScope.launch {
            isAuthenticated.collect { authorized ->
                if (authorized) {
                    checkPrivilegesOnStartup()
                    if (prefs.keepAliveEnabled.value) {
                        KeepAliveService.start(getApplication())
                    }
                } else {
                    KeepAliveService.stop(getApplication())
                    ttsController.stopSpeaking()
                    soundEngine.shutdown()
                }
            }
        }
        checkVersionPolicyOnLaunch()
    }

    // ---------- Auth / License / Force Update actions ----------

    fun clearLoginError() {
        _loginError.value = null
    }

    fun resolveSessionGateStatus(): NativeGateStatus {
        return sessionManager.checkAccessGate()
    }

    fun checkVersionPolicyOnLaunch() {
        syncDynamicLinks()
    }

    fun syncDynamicLinks() {
        viewModelScope.launch {
            val cached = DynamicLinkResolver.mergeWithCache(
                cached = prefs.getCachedDynamicLinks(),
                fresh = _dynamicLinks.value
            )
            if (_dynamicLinks.value != cached) {
                _dynamicLinks.value = cached
            }
            val fresh = authApiClient.fetchDynamicLinks(deviceHash)
            if (fresh != null) {
                val merged = DynamicLinkResolver.mergeWithCache(cached = cached, fresh = fresh)
                prefs.saveCachedDynamicLinks(merged)
                _dynamicLinks.value = merged
            }
        }
    }

    fun verifyKey(rawKey: String) {
        if (forceUpdateController.isBlocked()) return
        val cleaned = rawKey.trim()
        if (cleaned.isEmpty()) {
            _loginError.value = KeyVerifyMessages.EMPTY_KEY
            return
        }
        if (_isVerifyingKey.value) return

        viewModelScope.launch {
            _isVerifyingKey.value = true
            _loginError.value = null
            try {
                when (val result = authApiClient.verifyAndStartSession(cleaned, deviceHash)) {
                    is KeyVerifyResult.Success -> {
                        secureKeyStore.saveKey(cleaned)
                        _savedAccessKey.value = cleaned
                        _loginError.value = null
                    }
                    is KeyVerifyResult.Rejected -> {
                        if (result.shouldClearSavedKey) {
                            secureKeyStore.clearSavedKey()
                            _savedAccessKey.value = ""
                        }
                        _loginError.value = result.message
                    }
                    is KeyVerifyResult.NetworkError -> {
                        _loginError.value = result.message
                    }
                }
            } finally {
                _isVerifyingKey.value = false
            }
        }
    }

    fun revalidateSessionIfActive() {
        if (!authGuard.hasValidAccess()) return
        viewModelScope.launch {
            when (val result = authApiClient.revalidateActiveSession()) {
                is KeyVerifyResult.Rejected -> {
                    if (result.shouldClearSavedKey) {
                        secureKeyStore.clearSavedKey()
                        _savedAccessKey.value = ""
                    }
                    KeepAliveService.stop(getApplication())
                    ttsController.stopSpeaking()
                    soundEngine.shutdown()
                    _loginError.value = result.message
                }
                else -> Unit
            }
        }
    }

    fun invalidateSessionForRecentsDismissal(source: String = "MainActivity") {
        KeepAliveService.stop(getApplication())
        container.invalidateSessionForRecentsDismissal(source)
    }

    fun enforceLoginGateOnFreshLaunch() {
        if (prefs.requireReauthOnNextOpen || sessionManager.checkAccessGate() != NativeGateStatus.GRANTED) {
            KeepAliveService.stop(getApplication())
            sessionManager.invalidateForTaskRemoved()
        }
    }

    fun logout() {
        KeepAliveService.stop(getApplication())
        ttsController.stopSpeaking()
        soundEngine.shutdown()
        secureKeyStore.clearSavedKey()
        _savedAccessKey.value = ""
        _loginError.value = null
        sessionManager.clearSession(null)
    }

    private fun requireAuthorizedOrLock(): Boolean {
        if (forceUpdateController.isBlocked()) return false
        return authGuard.requireValidAccessOrLock { msg ->
            _loginError.value = msg
            KeepAliveService.stop(getApplication())
            ttsController.stopSpeaking()
            soundEngine.shutdown()
        }
    }

    // ---------- BYOK Gemini AI Voice (TTS) actions ----------

    fun selectTtsVoiceProfile(profile: TtsVoiceProfile) {
        ttsController.selectVoiceProfile(profile)
    }

    fun saveAndTestGeminiKey(rawKey: String) {
        ttsController.saveAndTestApiKey(rawKey)
    }

    fun clearGeminiKey() {
        ttsController.clearApiKey()
        _uiMessages.tryEmit("Gemini API Key মুছে ফেলা হয়েছে।")
    }

    fun setTtsAndroidFallbackEnabled(enabled: Boolean) {
        ttsController.setAndroidFallbackEnabled(enabled)
    }

    fun speakInstantVoice(rawText: String) {
        if (!requireAuthorizedOrLock()) return
        ttsController.speakAndInject(rawText) { msg ->
            _uiMessages.tryEmit(msg)
        }
    }

    fun stopInstantVoice() {
        ttsController.stopSpeaking()
    }

    // ---------- Privilege & Root Audio actions ----------

    fun checkPrivilegesOnStartup() {
        if (!authGuard.hasValidAccess()) return
        if (!startupCheckStarted.compareAndSet(false, true)) return
        viewModelScope.launch {
            val resolved = privilegeManager.checkPrivilegesOnStartup()
            if (resolved == ActivePrivilegeBackend.ROOT) {
                soundEngine.enforceDefaultMicBlock()
            }
        }
    }

    fun checkRootOnLaunch() {
        if (!requireAuthorizedOrLock()) return
        viewModelScope.launch {
            val resolved = privilegeManager.retryRootAccess()
            if (resolved == ActivePrivilegeBackend.ROOT) {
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
        if (!requireAuthorizedOrLock()) return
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
        if (!requireAuthorizedOrLock()) return
        viewModelScope.launch {
            val useShizuku = activeBackend.value == ActivePrivilegeBackend.SHIZUKU ||
                privilegeModePreference.value == PrivilegeModePreference.SHIZUKU
            if (useShizuku) {
                _isProbingShizuku.value = true
                try {
                    val (_, msg) = privilegeManager.probeShizukuShell()
                    _uiMessages.tryEmit(msg)
                } finally {
                    _isProbingShizuku.value = false
                }
            } else {
                if (!rootChecker.isRootGranted) {
                    privilegeManager.retryRootAccess()
                }
                val caps = rootChecker.probeAudioRoutingCapabilities()
                val suInfo = caps.suBinaryPath ?: "unavailable"
                _uiMessages.tryEmit("Audio Route: ${caps.summaryLabel} (su: $suInfo, SELinux: ${caps.selinuxMode})")
            }
        }
    }

    fun retryShizukuBind() {
        if (!requireAuthorizedOrLock()) return
        viewModelScope.launch {
            val ok = privilegeManager.retryShizukuBindNow()
            val statusMsg = if (ok) {
                "Shizuku পুনরায় সংযুক্ত হয়েছে।"
            } else {
                "Shizuku: ${privilegeManager.shizukuRebindState.value}"
            }
            _uiMessages.tryEmit(statusMsg)
        }
    }

    fun setKeepAliveEnabled(enabled: Boolean) {
        prefs.setKeepAliveEnabled(enabled)
        if (enabled && authGuard.hasValidAccess() && !forceUpdateController.isBlocked()) {
            KeepAliveService.start(getApplication())
            DiagnosticLogger.ok("KEEPALIVE", "Keep-Alive protection enabled by user")
            _uiMessages.tryEmit("Background Keep-Alive চালু করা হয়েছে।")
        } else {
            KeepAliveService.stop(getApplication())
            DiagnosticLogger.info("KEEPALIVE", "Keep-Alive protection disabled by user")
            _uiMessages.tryEmit("Background Keep-Alive বন্ধ করা হয়েছে।")
        }
    }

    fun onAppResumedRecovery() {
        privilegeManager.onForegroundReturn()
        if (!authGuard.hasValidAccess() || forceUpdateController.isBlocked()) return
        viewModelScope.launch {
            if (prefs.keepAliveEnabled.value && !KeepAliveService.isRunning.value) {
                KeepAliveService.start(getApplication())
            }
            val pref = privilegeModePreference.value
            val needShizukuCheck = pref == PrivilegeModePreference.SHIZUKU ||
                (pref == PrivilegeModePreference.AUTO && !rootChecker.isRootGranted)
            if (needShizukuCheck && !privilegeManager.isShizukuUserServiceBound()) {
                privilegeManager.pingShizukuHeartbeat()
            }
            soundEngine.sendHeartbeatCheck()
            soundEngine.ensureActiveInjectionAttached("app_resume")
        }
    }

    fun buildDiagnosticReport(snapshot: DiagnosticDeviceSnapshot): String {
        return DiagnosticLogger.buildDiagnosticReport(
            snapshot = snapshot,
            rootState = rootState.value,
            activeBackend = activeBackend.value,
            privilegeMode = privilegeModePreference.value,
            audioCapabilities = audioCapabilities.value,
            shizukuStatus = shizukuStatus.value,
            shizukuRebindState = shizukuRebindState.value,
            injectionStatus = injectionStatus.value,
            isOverlayRunning = isOverlayRunning.value,
            isKeepAliveRunning = isKeepAliveRunning.value,
            keepAliveHeartbeatCount = keepAliveHeartbeatCount.value,
            lastHeartbeatText = lastHeartbeatText.value,
            entries = diagnosticEntries.value
        )
    }

    fun clearDiagnosticLogs() {
        DiagnosticLogger.clear()
        _uiMessages.tryEmit("Diagnostic logs cleared.")
    }

    fun emitUiMessage(message: String) {
        _uiMessages.tryEmit(message)
    }

    // ---------- Soundboard Library & Folder actions ----------

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun setPinnedOnly(pinnedOnly: Boolean) {
        if (pinnedOnly) {
            _selectedFolderId.value = null
        }
        _pinnedOnly.value = pinnedOnly
    }

    fun selectFolder(folderId: Long?) {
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
        _pinnedOnly.value = false
        _selectedFolderId.value = null
    }

    fun createFolder(name: String, colorIndex: Int, assignToCardId: Long? = null) {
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
        viewModelScope.launch {
            repository.renameFolder(folderId, newName)
        }
    }

    fun deleteFolder(folderId: Long) {
        if (_selectedFolderId.value == folderId) {
            _selectedFolderId.value = null
        }
        viewModelScope.launch {
            repository.deleteFolder(folderId)
        }
    }

    fun setCardInFolder(cardId: Long, folderId: Long, included: Boolean) {
        viewModelScope.launch {
            repository.setCardInFolder(cardId, folderId, included)
        }
    }

    fun saveFilterTabOrder(order: List<String>) {
        prefs.saveFilterTabOrder(order)
    }

    fun updateVolume(vol: Float) {
        soundEngine.updateVolume(vol)
    }

    fun setNormalizeVolume(enabled: Boolean) {
        soundEngine.setNormalizeVolume(enabled)
    }

    fun setCallMonitorMode(mode: CallMonitorMode) {
        soundEngine.setCallMonitorMode(mode)
    }

    fun setMuteMonitorInCall(enabled: Boolean) {
        soundEngine.setMuteMonitorInCall(enabled)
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
        if (enabled && !requireAuthorizedOrLock()) return
        val pref = privilegeModePreference.value
        if (enabled && !rootChecker.isRootGranted && pref == PrivilegeModePreference.ROOT) {
            _uiMessages.tryEmit(
                "Permanent Root (su) পাওয়া যায়নি। রুট রিট্রাই করুন অথবা Settings → Temp Root / Shizuku Mode চালু করুন।"
            )
        }
        soundEngine.setInjectionEnabled(enabled)
    }

    fun toggleInjection() {
        if (!requireAuthorizedOrLock()) return
        DiagnosticLogger.info(
            "AUDIO",
            "Test/Toggle Injection pressed (mode=${privilegeModePreference.value.name}, backend=${activeBackend.value.name}, current=${injectionStatus.value.mode.name})"
        )
        soundEngine.toggleInjection()
    }

    fun resetInjection() {
        if (!requireAuthorizedOrLock()) return
        soundEngine.resetInjection()
        _uiMessages.tryEmit("Injection রিসেট করা হয়েছে (Speaker / Soundboard Ready)।")
    }

    fun setMyVoiceEnabled(enabled: Boolean) {
        if (enabled && !requireAuthorizedOrLock()) return
        soundEngine.setMyVoiceEnabled(enabled)
        if (enabled && !rootChecker.isRootGranted) {
            _uiMessages.tryEmit(
                "Fallback মোড সক্রিয় — সাউন্ডবোর্ড চালু থাকবে। ডিপ VC মিক্সিংয়ের জন্য Root/AudioPolicy প্রয়োজন।"
            )
        }
    }

    fun playOrStopCard(card: SoundCardEntity) {
        if (!requireAuthorizedOrLock()) return
        val ok = soundEngine.playOrStopCard(card)
        if (!ok) {
            _uiMessages.tryEmit("Unable to play audio file.")
        }
    }

    fun stopAll() {
        ttsController.stopSpeaking()
        soundEngine.stopAll()
    }

    fun shutdownIfOverlayClosed() {
        if (!soundEngine.isOverlayRunning.value) {
            ttsController.stopSpeaking()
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
        val uniqueUris = uris.distinct()
        if (uniqueUris.isEmpty()) return
        if (_importState.value.isImporting) {
            _uiMessages.tryEmit("Import already in progress...")
            return
        }
        val targetFolderId = _selectedFolderId.value
        val targetFolderName = targetFolderId?.let { id ->
            folders.value.firstOrNull { it.id == id }?.name
        }
        viewModelScope.launch {
            _isImporting.value = true
            _importState.value = BatchImportState(
                isImporting = true,
                kind = "Audio",
                current = 1,
                total = uniqueUris.size
            )
            try {
                val result = repository.importMultipleAudioUris(
                    uris = uniqueUris,
                    targetFolderId = targetFolderId
                ) { current, total ->
                    _importState.value = BatchImportState(
                        isImporting = true,
                        kind = "Audio",
                        current = current,
                        total = total
                    )
                }
                val dest = if (!targetFolderName.isNullOrBlank()) {
                    " to $targetFolderName & All Sounds"
                } else {
                    " to library"
                }
                val msg = when {
                    result.addedCount > 0 && result.failedCount > 0 ->
                        "Added ${result.addedCount} audio clip(s)$dest (${result.failedCount} skipped)."
                    result.addedCount > 0 ->
                        "Added ${result.addedCount} audio clip(s)$dest."
                    else ->
                        "Failed to load selected audio file(s)."
                }
                _uiMessages.tryEmit(msg)
            } finally {
                _isImporting.value = false
                _importState.value = BatchImportState()
            }
        }
    }

    fun importMultipleVideoAudio(uris: List<Uri>) {
        val uniqueUris = uris.distinct()
        if (uniqueUris.isEmpty()) return
        if (_importState.value.isImporting) {
            _uiMessages.tryEmit("Import already in progress...")
            return
        }
        val targetFolderId = _selectedFolderId.value
        val targetFolderName = targetFolderId?.let { id ->
            folders.value.firstOrNull { it.id == id }?.name
        }
        viewModelScope.launch {
            _isImporting.value = true
            _importState.value = BatchImportState(
                isImporting = true,
                kind = "Video",
                current = 1,
                total = uniqueUris.size
            )
            try {
                val result = repository.importMultipleVideoUris(
                    uris = uniqueUris,
                    targetFolderId = targetFolderId
                ) { current, total ->
                    _importState.value = BatchImportState(
                        isImporting = true,
                        kind = "Video",
                        current = current,
                        total = total
                    )
                }
                val dest = if (!targetFolderName.isNullOrBlank()) {
                    " to $targetFolderName & All Sounds"
                } else {
                    ""
                }
                val msg = when {
                    result.addedCount > 0 && result.failedCount > 0 ->
                        "Extracted ${result.addedCount} video clip(s) with covers$dest (${result.failedCount} skipped)."
                    result.addedCount > 0 ->
                        "Extracted ${result.addedCount} video clip(s) with covers$dest."
                    else ->
                        "Could not extract audio from selected video(s)."
                }
                _uiMessages.tryEmit(msg)
            } finally {
                _isImporting.value = false
                _importState.value = BatchImportState()
            }
        }
    }

    fun importVideoAudio(uri: Uri) {
        importMultipleVideoAudio(listOf(uri))
    }

    fun updateCardThumbnail(card: SoundCardEntity, imageUri: Uri?) {
        viewModelScope.launch {
            val ok = repository.setCardThumbnail(card, imageUri)
            if (imageUri != null && !ok) {
                _uiMessages.tryEmit("Failed to set cover image.")
            }
        }
    }

    // ---------- Voice Pack (.jrsff only) ----------

    fun exportVoicePack(targetUri: Uri) {
        if (!requireAuthorizedOrLock()) return
        if (_isPackBusy.value) return
        viewModelScope.launch {
            _isPackBusy.value = true
            try {
                val exportedCount = repository.exportVoicePack(targetUri)
                when {
                    exportedCount > 0 -> _uiMessages.tryEmit("Exported $exportedCount voice(s) to .jrsff pack.")
                    exportedCount == 0 -> _uiMessages.tryEmit("No soundboard clips available to export.")
                    else -> _uiMessages.tryEmit("Failed to export .jrsff voice pack.")
                }
            } finally {
                _isPackBusy.value = false
            }
        }
    }

    fun inspectVoicePack(sourceUri: Uri) {
        if (!requireAuthorizedOrLock()) return
        if (_isPackBusy.value) return
        repository.cleanupPendingPack(_pendingVoicePack.value)
        _pendingVoicePack.value = null
        viewModelScope.launch {
            _isPackBusy.value = true
            try {
                when (val result = repository.inspectVoicePack(sourceUri)) {
                    is PackInspectResult.Success -> {
                        if (result.pack.items.isEmpty()) {
                            repository.cleanupPendingPack(result.pack)
                            _uiMessages.tryEmit("Pack opened, but 0 voice entries matched.")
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
        if (!requireAuthorizedOrLock()) return
        if (_isPackBusy.value) return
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
}
