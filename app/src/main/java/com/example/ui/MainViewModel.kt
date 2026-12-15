package com.example.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.JrsVoiceApp
import com.example.data.db.SoundCardEntity
import com.example.system.RootAccessState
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

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as JrsVoiceApp).container
    private val prefs = container.prefs
    private val repository = container.repository
    private val soundEngine = container.soundEngine
    private val rootChecker = container.rootChecker

    val rootState: StateFlow<RootAccessState> = rootChecker.rootState
    val myVoiceEnabled = soundEngine.myVoiceEnabled
    val playingCardId = soundEngine.playingCardId
    val playingCardTitle = soundEngine.playingCardTitle
    val playbackProgress = soundEngine.playbackProgress
    val routeState = soundEngine.routeState
    val isOverlayRunning = soundEngine.isOverlayRunning
    val volume: StateFlow<Float> = prefs.volume

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _pinnedOnly = MutableStateFlow(false)
    val pinnedOnly: StateFlow<Boolean> = _pinnedOnly.asStateFlow()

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
        }
    }

    fun checkRootOnLaunch() {
        viewModelScope.launch {
            val state = rootChecker.checkRootAccess()
            if (state == RootAccessState.GRANTED) {
                soundEngine.enforceDefaultMicBlock()
            } else {
                soundEngine.stopAll()
            }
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

    fun setMyVoiceEnabled(enabled: Boolean) {
        if (!rootChecker.isRootGranted) {
            _uiMessages.tryEmit("Root access via su is required to route live voice.")
            return
        }
        soundEngine.setMyVoiceEnabled(enabled)
    }

    fun playOrStopCard(card: SoundCardEntity) {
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

    fun importAudioUri(uri: Uri) {
        viewModelScope.launch {
            val ok = repository.importAudioUri(uri)
            _uiMessages.tryEmit(if (ok) "Audio clip added to library." else "Failed to load audio file.")
        }
    }
}
