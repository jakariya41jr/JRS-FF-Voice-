package com.example.overlay

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.util.LruCache
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.example.JrsVoiceApp
import com.example.MainActivity
import com.example.R
import com.example.audio.AudioBackendType
import com.example.audio.AudioRouteState
import com.example.audio.CallMonitorMode
import com.example.audio.InjectionMode
import com.example.audio.InjectionStatus
import com.example.data.db.SoundCardEntity
import com.example.data.db.SoundCardFolderCrossRef
import com.example.data.db.SoundFolderEntity
import com.example.data.repository.FolderTabOrderHelper
import com.example.data.repository.LibraryFilterHelper
import com.example.data.repository.OverlayTabHelper
import com.example.system.DiagnosticLogger
import com.example.tts.TtsSpeakState
import com.example.tts.TtsVoiceProfile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs

class FloatingOverlayService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var windowManager: WindowManager

    private var rootContainer: FrameLayout? = null
    private var bubbleView: TextView? = null
    private var expandedPanel: LinearLayout? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    private var isExpanded = false
    private var activeTabKey: String = FolderTabOrderHelper.KEY_PINNED

    private var headerRowView: LinearLayout? = null
    private var statusColumnView: LinearLayout? = null
    private var statusLabel: TextView? = null
    private var engineBadgeLabel: TextView? = null
    private var minimizeBtnView: TextView? = null
    private var closeBtnView: TextView? = null
    private var injectionBtn: TextView? = null
    private var myVoiceBtn: TextView? = null
    private var monitorBtnView: TextView? = null
    private var stopBtnView: TextView? = null
    private var voiceStopRowView: LinearLayout? = null
    private var voiceStopGapView: View? = null
    private var voiceStopGap2View: View? = null
    private var mergedControlRowView: LinearLayout? = null
    private var miniTtsWrapperView: LinearLayout? = null
    private var miniTtsToggleHeader: TextView? = null
    private var miniTtsBodyView: LinearLayout? = null
    private var ttsInputEt: EditText? = null
    private var ttsGirlPill: TextView? = null
    private var ttsGirl2Pill: TextView? = null
    private var ttsBoyPill: TextView? = null
    private var ttsPlayBtn: TextView? = null
    private var ttsStatusMini: TextView? = null
    private var isMiniTtsExpanded: Boolean = true
    private var isMiniTtsUserOverridden: Boolean = false
    private var lastOverlayProfileKey: String? = null
    private var displayManager: DisplayManager? = null
    private var lastDisplayRotation: Int = -1
    private var lastScreenBounds: Pair<Int, Int>? = null
    private var savedBubblePosition: Pair<Int, Int>? = null
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId != Display.DEFAULT_DISPLAY || rootContainer == null) return
            val rotation = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: return
            val bounds = readCurrentScreenBounds()
            if (rotation != lastDisplayRotation || bounds != lastScreenBounds) {
                lastDisplayRotation = rotation
                lastScreenBounds = bounds
                applyResponsiveOverlayLayout(forceUpdateWindow = true)
            }
        }
    }
    private var tabScroll: HorizontalScrollView? = null
    private var tabContainer: LinearLayout? = null
    private val tabViewMap = LinkedHashMap<String, View>()
    private var gridScrollView: ScrollView? = null
    private var soundGrid: GridLayout? = null
    private var latestArtHeightPx: Int = 0
    private var currentDims: OverlayWindowDimensions? = null

    private var latestCards: List<SoundCardEntity> = emptyList()
    private var latestFolders: List<SoundFolderEntity> = emptyList()
    private var latestCardToFolderIds: Map<Long, Set<Long>> = emptyMap()
    private var latestFolderCounts: Map<Long, Int> = emptyMap()
    private var latestOrderedTabKeys: List<String> = listOf(
        FolderTabOrderHelper.KEY_PINNED,
        FolderTabOrderHelper.KEY_ALL_SOUNDS
    )
    private var latestPlayingId: Long? = null
    private var lastTabSignature: String = ""
    private var lastRenderedKey: String = ""
    private var lastMyVoiceState: Boolean? = null
    private var lastCallMonitorMode: CallMonitorMode? = null
    private var lastInjectionMode: InjectionMode? = null
    private var lastEngineBadgeTag: String? = null

    // Lightweight LRU bitmap cache so scrolling/toggling never re-decodes thumbnails on main thread
    private val thumbCache = object : LruCache<String, Bitmap>(24) {}

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        displayManager = getSystemService(DisplayManager::class.java)?.also { dm ->
            lastDisplayRotation = dm.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: -1
            lastScreenBounds = readCurrentScreenBounds()
            dm.registerDisplayListener(displayListener, Handler(Looper.getMainLooper()))
        }
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_OVERLAY -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_STOP_ALL_AUDIO -> {
                (application as JrsVoiceApp).container.soundEngine.stopAll()
                return START_STICKY
            }
        }

        val container = (application as JrsVoiceApp).container

        if (container.forceUpdateController.isBlocked() || !container.authGuard.requireValidAccessOrLock()) {
            container.ttsController.stopSpeaking()
            container.soundEngine.shutdown()
            stopSelf()
            return START_NOT_STICKY
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }

        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        container.soundEngine.setOverlayRunning(true)
        // Only re-attach if the user had already turned Injection ON; never auto-start when OFF.
        container.soundEngine.ensureActiveInjectionAttached("overlay_start")

        if (rootContainer == null) {
            attachOverlayWindow()
            observeOverlayState()
        } else {
            applyResponsiveOverlayLayout(forceUpdateWindow = true)
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Strictly stop overlay, Keep-Alive, and Root AudioPolicy/app_process on Recents dismissal.
        DiagnosticLogger.info("OVERLAY", "Task removed from Recents — stopping overlay & invalidating session")
        val container = (application as? JrsVoiceApp)?.container
        container?.invalidateSessionForRecentsDismissal("FloatingOverlayService.onTaskRemoved")
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        lastDisplayRotation = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: lastDisplayRotation
        lastScreenBounds = readCurrentScreenBounds()
        applyResponsiveOverlayLayout(forceUpdateWindow = true, config = newConfig)
        // Re-clamp once more after WindowManager finishes updating display metrics on rotation.
        rootContainer?.post {
            lastDisplayRotation = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: lastDisplayRotation
            lastScreenBounds = readCurrentScreenBounds()
            applyResponsiveOverlayLayout(forceUpdateWindow = true)
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun readCurrentScreenBounds(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            val w = bounds.width().coerceAtLeast(1)
            val h = bounds.height().coerceAtLeast(1)
            w to h
        } else {
            val dm = resources.displayMetrics
            dm.widthPixels.coerceAtLeast(1) to dm.heightPixels.coerceAtLeast(1)
        }
    }

    private fun computeCurrentOverlayDims(config: Configuration = resources.configuration): OverlayWindowDimensions {
        val dm = resources.displayMetrics
        val (screenWidthPx, screenHeightPx) = readCurrentScreenBounds()
        val isLand = config.orientation == Configuration.ORIENTATION_LANDSCAPE || screenWidthPx > screenHeightPx
        val configMatchesOrientation = config.screenWidthDp > 0 && config.screenHeightDp > 0 &&
            (isLand == (config.screenWidthDp >= config.screenHeightDp))
        val widthDp = if (configMatchesOrientation) config.screenWidthDp else (screenWidthPx / dm.density).toInt()
        val heightDp = if (configMatchesOrientation) config.screenHeightDp else (screenHeightPx / dm.density).toInt()
        return OverlaySizingPolicy.calculateOverlayLayout(
            screenWidthPx = screenWidthPx,
            screenHeightPx = screenHeightPx,
            screenWidthDp = widthDp,
            screenHeightDp = heightDp,
            density = dm.density,
            isLandscape = isLand
        )
    }

    private fun applyResponsiveOverlayLayout(
        forceUpdateWindow: Boolean,
        config: Configuration = resources.configuration
    ) {
        val dims = computeCurrentOverlayDims(config)
        currentDims = dims
        latestArtHeightPx = dims.artHeightPx
        val panelPad = dp(dims.panelPaddingDp)
        val sectionGap = resources.getDimensionPixelSize(R.dimen.overlay_section_gap)
        val bubbleSize = resources.getDimensionPixelSize(R.dimen.overlay_bubble_size)

        val profileKey = "${dims.isUltraCompactLandscape}:${dims.isCompactPortrait}"
        if (lastOverlayProfileKey != profileKey) {
            isMiniTtsUserOverridden = false
            isMiniTtsExpanded = !dims.collapseMiniTtsByDefault
            lastOverlayProfileKey = profileKey
        }

        bubbleView?.let { b ->
            val lp = (b.layoutParams as? FrameLayout.LayoutParams) ?: FrameLayout.LayoutParams(bubbleSize, bubbleSize)
            lp.width = bubbleSize
            lp.height = bubbleSize
            b.layoutParams = lp
        }

        expandedPanel?.let { p ->
            p.setPadding(panelPad, panelPad, panelPad, panelPad)
            p.clipChildren = true
            p.clipToPadding = true
            p.clipToOutline = true
            p.outlineProvider = ViewOutlineProvider.BACKGROUND
            val lp = (p.layoutParams as? FrameLayout.LayoutParams)
                ?: FrameLayout.LayoutParams(dims.panelWidthPx, dims.panelHeightPx)
            lp.width = dims.panelWidthPx
            lp.height = dims.panelHeightPx
            p.layoutParams = lp
        }

        applyControlLayoutForDims(dims, sectionGap)

        gridScrollView?.let { gs ->
            gs.clipChildren = true
            gs.clipToPadding = true
            gs.clipToOutline = true
            gs.outlineProvider = ViewOutlineProvider.BACKGROUND
            val lp = (gs.layoutParams as? LinearLayout.LayoutParams)
                ?: LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            lp.width = LinearLayout.LayoutParams.MATCH_PARENT
            lp.height = 0
            lp.weight = 1f
            gs.minimumHeight = dims.minGridHeightPx
            gs.layoutParams = lp
        }

        soundGrid?.let { g ->
            g.columnCount = OverlaySizingPolicy.GRID_COLUMNS
            g.clipChildren = true
            g.clipToPadding = true
        }

        tabScroll?.let { ts ->
            val lp = ts.layoutParams as? LinearLayout.LayoutParams
            if (lp != null) {
                lp.bottomMargin = if (dims.useSingleCompactControlRow) dp(2) else sectionGap
                ts.layoutParams = lp
            }
        }

        val root = rootContainer
        val params = layoutParams
        if (params != null) {
            val (screenW, screenH) = readCurrentScreenBounds()
            val activeW = if (isExpanded) dims.panelWidthPx else bubbleSize
            val activeH = if (isExpanded) dims.panelHeightPx else bubbleSize
            params.width = if (isExpanded) dims.panelWidthPx else WindowManager.LayoutParams.WRAP_CONTENT
            params.height = if (isExpanded) dims.panelHeightPx else WindowManager.LayoutParams.WRAP_CONTENT
            val (clampedX, clampedY) = OverlaySizingPolicy.clampWindowPosition(
                x = params.x,
                y = params.y,
                viewWidth = activeW,
                viewHeight = activeH,
                screenWidthPx = screenW,
                screenHeightPx = screenH,
                edgeMarginPx = dims.edgeMarginPx
            )
            params.x = clampedX
            params.y = clampedY
            if (forceUpdateWindow && root != null && root.isAttachedToWindow) {
                runCatching { windowManager.updateViewLayout(root, params) }
            }
        }

        // Re-render tabs & grid cards so compact heights stay synced to portrait/landscape/low-DPI changes.
        if (tabContainer != null) {
            renderTabStrip(forceUpdate = true)
        }
        if (soundGrid != null) {
            lastRenderedKey = ""
            renderSoundGrid(animateSwap = false)
        }
    }

    private fun reparentIfNeeded(
        view: View,
        targetParent: ViewGroup,
        params: ViewGroup.LayoutParams,
        index: Int = -1
    ) {
        val currentParent = view.parent as? ViewGroup
        if (currentParent === targetParent) {
            view.layoutParams = params
            return
        }
        currentParent?.removeView(view)
        if (index in 0..targetParent.childCount) {
            targetParent.addView(view, index, params)
        } else {
            targetParent.addView(view, params)
        }
    }

    private fun applyControlLayoutForDims(dims: OverlayWindowDimensions, sectionGap: Int) {
        val panel = expandedPanel ?: return
        val injBtn = injectionBtn ?: return
        val voiceBtn = myVoiceBtn ?: return
        val hearBtn = monitorBtnView ?: return
        val stopBtn = stopBtnView ?: return
        val voiceRow = voiceStopRowView ?: return
        val voiceGap = voiceStopGapView ?: return
        val voiceGap2 = voiceStopGap2View ?: return
        val mergedRow = mergedControlRowView ?: return
        val statusCol = statusColumnView ?: return
        val statusTv = statusLabel ?: return
        val badgeTv = engineBadgeLabel ?: return
        val headerRow = headerRowView ?: return
        val minBtn = minimizeBtnView ?: return
        val closeBtn = closeBtnView ?: return

        val compact = dims.useSingleCompactControlRow
        val ctrlPadV = if (compact) dp(3) else resources.getDimensionPixelSize(R.dimen.overlay_control_padding_v)
        val ctrlTextSp = if (compact) 9.0f else if (dims.isCompactHeight) 10.5f else 11.5f
        val rowGapPx = if (compact) dp(2) else sectionGap

        headerRow.setPadding(dp(2), 0, dp(2), if (compact) dp(2) else sectionGap)
        minBtn.minimumWidth = dp(if (compact) 28 else 36)
        minBtn.minimumHeight = dp(if (compact) 26 else 36)
        minBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (compact) 12f else 14f)
        closeBtn.minimumWidth = dp(if (compact) 28 else 36)
        closeBtn.minimumHeight = dp(if (compact) 26 else 36)
        closeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (compact) 11.5f else 13f)

        if (compact) {
            statusCol.orientation = LinearLayout.HORIZONTAL
            statusCol.gravity = Gravity.CENTER_VERTICAL
            statusTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            statusTv.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(4)
            }
            badgeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 7.5f)
            badgeTv.setPadding(dp(4), dp(1), dp(4), dp(1))
            badgeTv.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = 0
                marginStart = dp(2)
                marginEnd = dp(4)
            }

            voiceRow.visibility = View.GONE
            mergedRow.visibility = View.VISIBLE
            mergedRow.setPadding(0, 0, 0, rowGapPx)

            injBtn.setPadding(dp(3), ctrlPadV, dp(3), ctrlPadV)
            injBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, ctrlTextSp)
            injBtn.maxLines = 1
            injBtn.ellipsize = TextUtils.TruncateAt.END
            voiceBtn.setPadding(dp(3), ctrlPadV, dp(3), ctrlPadV)
            voiceBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, ctrlTextSp)
            voiceBtn.maxLines = 1
            voiceBtn.ellipsize = TextUtils.TruncateAt.END
            hearBtn.setPadding(dp(3), ctrlPadV, dp(3), ctrlPadV)
            hearBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, ctrlTextSp)
            hearBtn.maxLines = 1
            hearBtn.ellipsize = TextUtils.TruncateAt.END
            stopBtn.setPadding(dp(3), ctrlPadV, dp(3), ctrlPadV)
            stopBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, ctrlTextSp)
            stopBtn.maxLines = 1

            reparentIfNeeded(
                injBtn,
                mergedRow,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.05f).apply {
                    marginEnd = dp(3)
                }
            )
            reparentIfNeeded(
                voiceBtn,
                mergedRow,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.95f).apply {
                    marginEnd = dp(3)
                }
            )
            reparentIfNeeded(
                hearBtn,
                mergedRow,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.92f).apply {
                    marginEnd = dp(3)
                }
            )
            reparentIfNeeded(
                stopBtn,
                mergedRow,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.62f)
            )
        } else {
            statusCol.orientation = LinearLayout.VERTICAL
            statusCol.gravity = Gravity.NO_GRAVITY
            statusTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (dims.isCompactHeight) 10.5f else 11.5f)
            statusTv.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            badgeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f)
            badgeTv.setPadding(dp(5), dp(1), dp(5), dp(1))
            badgeTv.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(2)
                marginStart = 0
                marginEnd = 0
            }

            mergedRow.visibility = View.GONE
            voiceRow.visibility = View.VISIBLE
            voiceRow.setPadding(0, 0, 0, sectionGap)

            injBtn.setPadding(dp(8), ctrlPadV, dp(8), ctrlPadV)
            injBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, ctrlTextSp)
            voiceBtn.setPadding(dp(5), ctrlPadV, dp(5), ctrlPadV)
            voiceBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, ctrlTextSp)
            voiceBtn.maxLines = 1
            voiceBtn.ellipsize = TextUtils.TruncateAt.END
            hearBtn.setPadding(dp(5), ctrlPadV, dp(5), ctrlPadV)
            hearBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, ctrlTextSp)
            hearBtn.maxLines = 1
            hearBtn.ellipsize = TextUtils.TruncateAt.END
            stopBtn.setPadding(dp(5), ctrlPadV, dp(5), ctrlPadV)
            stopBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, ctrlTextSp)
            stopBtn.maxLines = 1

            reparentIfNeeded(
                injBtn,
                panel,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = sectionGap
                },
                index = 1
            )
            reparentIfNeeded(
                voiceBtn,
                voiceRow,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.15f)
            )
            reparentIfNeeded(
                voiceGap,
                voiceRow,
                LinearLayout.LayoutParams(dp(4), dp(1))
            )
            reparentIfNeeded(
                hearBtn,
                voiceRow,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.95f)
            )
            reparentIfNeeded(
                voiceGap2,
                voiceRow,
                LinearLayout.LayoutParams(dp(4), dp(1))
            )
            reparentIfNeeded(
                stopBtn,
                voiceRow,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.70f)
            )
        }

        applyMiniTtsCollapseState(dims)
    }

    private fun applyMiniTtsCollapseState(dims: OverlayWindowDimensions) {
        val wrapper = miniTtsWrapperView ?: return
        val toggleHeader = miniTtsToggleHeader ?: return
        val body = miniTtsBodyView ?: return
        val compact = dims.useSingleCompactControlRow
        if (!isMiniTtsUserOverridden) {
            isMiniTtsExpanded = !dims.collapseMiniTtsByDefault
        }
        val expanded = if (compact) isMiniTtsExpanded else true
        toggleHeader.visibility = if (compact) View.VISIBLE else View.GONE
        toggleHeader.minimumHeight = dp(if (compact) 19 else 22)
        toggleHeader.setPadding(dp(2), dp(if (compact) 1 else 2), dp(2), dp(if (compact) 1 else 2))
        toggleHeader.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (compact) 9.5f else 10f)
        body.visibility = if (expanded) View.VISIBLE else View.GONE
        wrapper.setPadding(
            dp(if (compact) 5 else 8),
            dp(if (compact) 1 else 7),
            dp(if (compact) 5 else 8),
            dp(if (compact) 1 else 7)
        )
        (wrapper.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
            lp.bottomMargin = if (compact) dp(2) else dp(6)
            wrapper.layoutParams = lp
        }
        val container = (application as JrsVoiceApp).container
        refreshMiniTtsToggleLabel(
            profile = container.ttsController.selectedProfile.value,
            speakState = container.ttsController.speakState.value,
            engineBadge = container.ttsController.lastUsedEngineBadge.value
        )
    }

    private fun refreshMiniTtsToggleLabel(
        profile: TtsVoiceProfile,
        speakState: TtsSpeakState,
        engineBadge: String
    ) {
        val toggle = miniTtsToggleHeader ?: return
        val arrow = if (isMiniTtsExpanded) "▾" else "▸"
        val statusSnippet = when (speakState) {
            is TtsSpeakState.Synthesizing -> "Generating..."
            is TtsSpeakState.Playing -> "Playing • ${speakState.boundVoiceName}"
            is TtsSpeakState.Error -> "Error"
            is TtsSpeakState.Idle -> "${profile.shortLabel} • ${profile.geminiVoiceName}"
        }
        toggle.text = "$arrow Instant Voice • $statusSnippet"
        toggle.setTextColor(
            when (speakState) {
                is TtsSpeakState.Error -> Color.parseColor("#FB7185")
                is TtsSpeakState.Playing -> Color.parseColor("#34D399")
                is TtsSpeakState.Synthesizing -> Color.parseColor("#C084FC")
                is TtsSpeakState.Idle -> if (engineBadge.contains("Gemini", ignoreCase = true)) {
                    Color.parseColor("#00E5FF")
                } else {
                    Color.parseColor("#CBD5E1")
                }
            }
        )
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachPressScale(view: View, pressedScale: Float = 0.94f) {
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate().cancel()
                    v.animate().scaleX(pressedScale).scaleY(pressedScale).setDuration(75L).start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().cancel()
                    v.animate().scaleX(1f).scaleY(1f).setDuration(110L)
                        .setInterpolator(DecelerateInterpolator())
                        .start()
                }
            }
            false
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachOverlayWindow() {
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        val root = FrameLayout(this)

        val dims = computeCurrentOverlayDims()
        currentDims = dims
        latestArtHeightPx = dims.artHeightPx
        val panelPad = dp(dims.panelPaddingDp)
        val sectionGap = resources.getDimensionPixelSize(R.dimen.overlay_section_gap)
        val controlPadV = resources.getDimensionPixelSize(R.dimen.overlay_control_padding_v)
        val bubbleSize = resources.getDimensionPixelSize(R.dimen.overlay_bubble_size)

        // 1. Minimized Floating Bubble (Draggable edge icon)
        val bubble = TextView(this).apply {
            text = "JRS"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            paint.isFakeBoldText = true
            setTextColor(Color.parseColor("#9AA4B2"))
            layoutParams = FrameLayout.LayoutParams(bubbleSize, bubbleSize)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#1E242B"))
                setStroke(dp(2), Color.parseColor("#9AA4B2"))
            }
        }
        bubbleView = bubble

        // 2. Expanded Responsive Panel with strict border clipping & weight(1f) 3-column Sound Grid
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            alpha = 0f
            scaleX = 0.88f
            scaleY = 0.88f
            clipChildren = true
            clipToPadding = true
            clipToOutline = true
            outlineProvider = ViewOutlineProvider.BACKGROUND
            setPadding(panelPad, panelPad, panelPad, panelPad)
            layoutParams = FrameLayout.LayoutParams(dims.panelWidthPx, dims.panelHeightPx)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F51E242B"))
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), Color.parseColor("#333B46"))
            }
        }
        expandedPanel = panel

        // Header row: Drag handle, active sound/status + live engine badge, Minimize button, Close button
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), 0, dp(2), sectionGap)
        }
        headerRowView = headerRow

        val dragHandle = TextView(this).apply {
            text = "⋮⋮"
            setTextColor(Color.parseColor("#9AA4B2"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            paint.isFakeBoldText = true
            setPadding(dp(4), dp(2), dp(6), dp(2))
        }

        val statusColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(4)
            }
        }
        statusColumnView = statusColumn

        val statusTv = TextView(this).apply {
            text = "Mic Blocked"
            setTextColor(Color.parseColor("#9AA4B2"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (dims.isCompactHeight) 10.5f else 11.5f)
            paint.isFakeBoldText = true
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        statusLabel = statusTv

        val initialEngineBadge = OverlaySizingPolicy.resolveEngineBadge(
            activeBackendType = (application as JrsVoiceApp).container.soundEngine.activeEngineType.value,
            injectionMode = (application as JrsVoiceApp).container.soundEngine.injectionStatus.value.mode
        )
        val engineBadgeTv = TextView(this).apply {
            text = initialEngineBadge.tag
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f)
            paint.isFakeBoldText = true
            setTextColor(Color.parseColor(initialEngineBadge.colorHex))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(5), dp(1), dp(5), dp(1))
            background = GradientDrawable().apply {
                setColor(Color.parseColor(initialEngineBadge.bgColorHex))
                cornerRadius = dp(5).toFloat()
                setStroke(dp(1), Color.parseColor(initialEngineBadge.colorHex))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(2)
            }
        }
        engineBadgeLabel = engineBadgeTv
        lastEngineBadgeTag = initialEngineBadge.tag

        statusColumn.addView(statusTv)
        statusColumn.addView(engineBadgeTv)

        val minimizeBtn = TextView(this).apply {
            text = "—"
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#F8FAFC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            minimumWidth = dp(36)
            minimumHeight = dp(36)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#262B33"))
                cornerRadius = dp(10).toFloat()
            }
            attachPressScale(this, 0.90f)
            setOnClickListener {
                setExpandedMode(false)
            }
        }
        minimizeBtnView = minimizeBtn

        val closeSpacer = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(5), dp(1))
        }

        val closeBtn = TextView(this).apply {
            text = "✕"
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            minimumWidth = dp(36)
            minimumHeight = dp(36)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#EF4444"))
                cornerRadius = dp(10).toFloat()
            }
            attachPressScale(this, 0.90f)
            setOnClickListener {
                (application as JrsVoiceApp).container.soundEngine.shutdown()
                stopSelf()
            }
        }
        closeBtnView = closeBtn

        headerRow.addView(dragHandle)
        headerRow.addView(statusColumn)
        headerRow.addView(minimizeBtn)
        headerRow.addView(closeSpacer)
        headerRow.addView(closeBtn)

        // Injection Toggle Row: Dedicated "Injection: OFF / ON" button
        val injectionToggle = TextView(this).apply {
            text = "Injection: OFF"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (dims.isCompactHeight) 11f else 12f)
            paint.isFakeBoldText = true
            setTextColor(Color.parseColor("#9AA4B2"))
            setPadding(dp(8), controlPadV, dp(8), controlPadV)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = sectionGap
            }
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#262B33"))
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), Color.parseColor("#333B46"))
            }
            attachPressScale(this, 0.95f)
            setOnClickListener {
                val c = (application as JrsVoiceApp).container
                c.soundEngine.toggleInjection()
            }
            setOnLongClickListener {
                val c = (application as JrsVoiceApp).container
                c.soundEngine.resetInjection()
                true
            }
        }
        injectionBtn = injectionToggle

        // Voice & Stop row (Portrait): Prominent "My Voice" toggle button + "Stop" button
        val voiceStopRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, sectionGap)
        }
        voiceStopRowView = voiceStopRow

        val mergedControlRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(0, 0, 0, dp(3))
        }
        mergedControlRowView = mergedControlRow

        val voiceToggle = TextView(this).apply {
            text = "My Voice: OFF"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (dims.isCompactHeight) 10.5f else 11.5f)
            paint.isFakeBoldText = true
            setTextColor(Color.parseColor("#9AA4B2"))
            setPadding(dp(5), controlPadV, dp(5), controlPadV)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.15f)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#262B33"))
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), Color.parseColor("#333B46"))
            }
            attachPressScale(this, 0.95f)
            setOnClickListener {
                val c = (application as JrsVoiceApp).container
                c.soundEngine.toggleMyVoice()
            }
        }
        myVoiceBtn = voiceToggle

        val rowGap = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(4), dp(1))
        }
        voiceStopGapView = rowGap

        val monitorToggle = TextView(this).apply {
            text = "Hear: OFF"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (dims.isCompactHeight) 10.5f else 11.5f)
            paint.isFakeBoldText = true
            setTextColor(Color.parseColor("#9AA4B2"))
            setPadding(dp(5), controlPadV, dp(5), controlPadV)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.95f)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#262B33"))
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), Color.parseColor("#333B46"))
            }
            attachPressScale(this, 0.95f)
            setOnClickListener {
                val c = (application as JrsVoiceApp).container
                c.soundEngine.cycleCallMonitorMode()
            }
        }
        monitorBtnView = monitorToggle

        val rowGap2 = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(4), dp(1))
        }
        voiceStopGap2View = rowGap2

        val stopBtn = TextView(this).apply {
            text = "STOP"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (dims.isCompactHeight) 10.5f else 11.5f)
            paint.isFakeBoldText = true
            setTextColor(Color.WHITE)
            setPadding(dp(5), controlPadV, dp(5), controlPadV)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.70f)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#EF4444"))
                cornerRadius = dp(12).toFloat()
            }
            attachPressScale(this, 0.94f)
            setOnClickListener {
                (application as JrsVoiceApp).container.soundEngine.stopAll()
            }
        }
        stopBtnView = stopBtn

        voiceStopRow.addView(voiceToggle)
        voiceStopRow.addView(rowGap)
        voiceStopRow.addView(monitorToggle)
        voiceStopRow.addView(rowGap2)
        voiceStopRow.addView(stopBtn)

        // Horizontally scrollable Tab Bar: Pinned, All Sounds, and live Room v4 Custom Folders
        val horizontalTabs = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = sectionGap
            }
        }
        val tabsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        }
        horizontalTabs.addView(tabsRow)
        tabScroll = horizontalTabs
        tabContainer = tabsRow

        // 3-Column Quick Sound Grid fills remaining flexible height (weight = 1f) with strict container clipping
        val gridScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            minimumHeight = dims.minGridHeightPx
            clipChildren = true
            clipToPadding = true
            clipToOutline = true
            outlineProvider = ViewOutlineProvider.BACKGROUND
            isVerticalScrollBarEnabled = false
            isFillViewport = false
        }
        gridScrollView = gridScroll
        val grid = GridLayout(this).apply {
            columnCount = OverlaySizingPolicy.GRID_COLUMNS
            clipChildren = true
            clipToPadding = true
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        }
        soundGrid = grid
        gridScroll.addView(grid)

        panel.addView(headerRow)
        panel.addView(injectionToggle)
        panel.addView(voiceStopRow)
        panel.addView(mergedControlRow)
        panel.addView(buildMiniTtsSection())
        panel.addView(horizontalTabs)
        panel.addView(gridScroll)

        root.addView(bubble)
        root.addView(panel)

        val windowType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            val (screenW, screenH) = readCurrentScreenBounds()
            val initialY = (screenH * 0.22f).toInt()
            val (clampedX, clampedY) = OverlaySizingPolicy.clampWindowPosition(
                x = dims.edgeMarginPx,
                y = initialY,
                viewWidth = bubbleSize,
                viewHeight = bubbleSize,
                screenWidthPx = screenW,
                screenHeightPx = screenH,
                edgeMarginPx = dims.edgeMarginPx
            )
            x = clampedX
            y = clampedY
        }

        var startX = 0
        var startY = 0
        var downRawX = 0f
        var downRawY = 0f
        var moved = false

        bubble.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    downRawX = event.rawX
                    downRawY = event.rawY
                    moved = false
                    v.animate().cancel()
                    v.animate().scaleX(0.91f).scaleY(0.91f).setDuration(80L).start()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downRawX).toInt()
                    val dy = (event.rawY - downRawY).toInt()
                    if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                        moved = true
                    }
                    val activeDims = currentDims ?: computeCurrentOverlayDims()
                    val (screenW, screenH) = readCurrentScreenBounds()
                    val (nx, ny) = OverlaySizingPolicy.clampWindowPosition(
                        x = startX + dx,
                        y = startY + dy,
                        viewWidth = bubble.width.coerceAtLeast(bubbleSize),
                        viewHeight = bubble.height.coerceAtLeast(bubbleSize),
                        screenWidthPx = screenW,
                        screenHeightPx = screenH,
                        edgeMarginPx = activeDims.edgeMarginPx
                    )
                    params.x = nx
                    params.y = ny
                    windowManager.updateViewLayout(root, params)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    v.animate().cancel()
                    v.animate().scaleX(1f).scaleY(1f).setDuration(110L).start()
                    if (!moved) {
                        setExpandedMode(true)
                    } else {
                        val activeDims = currentDims ?: computeCurrentOverlayDims()
                        val bubbleW = bubble.width.coerceAtLeast(bubbleSize)
                        val bubbleH = bubble.height.coerceAtLeast(bubbleSize)
                        val (screenW, screenH) = readCurrentScreenBounds()
                        val (clampedX, clampedY) = OverlaySizingPolicy.clampWindowPosition(
                            x = params.x,
                            y = params.y,
                            viewWidth = bubbleW,
                            viewHeight = bubbleH,
                            screenWidthPx = screenW,
                            screenHeightPx = screenH,
                            edgeMarginPx = activeDims.edgeMarginPx
                        )
                        params.x = clampedX
                        params.y = clampedY
                        savedBubblePosition = clampedX to clampedY
                        if (root.isAttachedToWindow) {
                            runCatching { windowManager.updateViewLayout(root, params) }
                        }
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.animate().cancel()
                    v.animate().scaleX(1f).scaleY(1f).setDuration(110L).start()
                    true
                }
                else -> false
            }
        }

        headerRow.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    downRawX = event.rawX
                    downRawY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val activeDims = currentDims ?: computeCurrentOverlayDims()
                    val (screenW, screenH) = readCurrentScreenBounds()
                    val (nx, ny) = OverlaySizingPolicy.clampWindowPosition(
                        x = startX + (event.rawX - downRawX).toInt(),
                        y = startY + (event.rawY - downRawY).toInt(),
                        viewWidth = activeDims.panelWidthPx,
                        viewHeight = activeDims.panelHeightPx,
                        screenWidthPx = screenW,
                        screenHeightPx = screenH,
                        edgeMarginPx = activeDims.edgeMarginPx
                    )
                    params.x = nx
                    params.y = ny
                    windowManager.updateViewLayout(root, params)
                    true
                }
                else -> false
            }
        }

        rootContainer = root
        layoutParams = params
        renderTabStrip(forceUpdate = true)
        windowManager.addView(root, params)
        applyResponsiveOverlayLayout(forceUpdateWindow = false)
    }

    private fun setExpandedMode(expanded: Boolean) {
        if (isExpanded == expanded) return
        isExpanded = expanded
        val bubble = bubbleView ?: return
        val panel = expandedPanel ?: return
        val root = rootContainer
        val params = layoutParams

        if (expanded) {
            if (params != null) {
                savedBubblePosition = params.x to params.y
            }
            bubble.animate().cancel()
            panel.animate().cancel()
            bubble.visibility = View.GONE
            panel.visibility = View.VISIBLE
            panel.alpha = 0f
            panel.scaleX = 0.88f
            panel.scaleY = 0.88f
            applyResponsiveOverlayLayout(forceUpdateWindow = root != null && params != null)
            panel.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(170L)
                .setInterpolator(OvershootInterpolator(1.06f))
                .setListener(null)
                .start()
        } else {
            restoreOverlayNonFocusable()
            panel.animate().cancel()
            bubble.animate().cancel()
            panel.animate()
                .alpha(0f)
                .scaleX(0.88f)
                .scaleY(0.88f)
                .setDuration(130L)
                .setInterpolator(DecelerateInterpolator())
                .setListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        if (!isExpanded) {
                            panel.visibility = View.GONE
                            bubble.visibility = View.VISIBLE
                            bubble.alpha = 0f
                            bubble.scaleX = 0.82f
                            bubble.scaleY = 0.82f
                            val restore = savedBubblePosition
                            if (params != null && restore != null) {
                                params.x = restore.first
                                params.y = restore.second
                            }
                            applyResponsiveOverlayLayout(forceUpdateWindow = root != null && params != null)
                            bubble.animate()
                                .alpha(1f)
                                .scaleX(1f)
                                .scaleY(1f)
                                .setDuration(160L)
                                .setInterpolator(OvershootInterpolator(1.1f))
                                .setListener(null)
                                .start()
                        }
                    }
                })
                .start()
        }
    }

    private fun observeOverlayState() {
        val container = (application as JrsVoiceApp).container
        val engine = container.soundEngine

        scope.launch {
            combine(
                container.sessionManager.isAuthorizedFlow,
                container.forceUpdateController.forceUpdateState
            ) { authorized, forceUpdate ->
                !authorized || forceUpdate != null
            }.collect { shouldLock ->
                if (shouldLock) {
                    container.ttsController.stopSpeaking()
                    container.soundEngine.shutdown()
                    stopSelf()
                }
            }
        }

        scope.launch {
            combine(
                container.ttsController.selectedProfile,
                container.ttsController.speakState,
                container.ttsController.lastUsedEngineBadge
            ) { profile, speakState, badge ->
                Triple(profile, speakState, badge)
            }.collect { (profile, speakState, badge) ->
                updateMiniTtsUi(profile, speakState, badge)
            }
        }

        val libraryFlow = combine(
            container.repository.cards,
            container.repository.folders,
            container.repository.folderCrossRefs,
            container.prefs.filterTabOrder
        ) { cards, folders, refs, tabOrder ->
            OverlayLibraryData(
                cards = cards,
                folders = folders,
                crossRefs = refs,
                tabOrder = tabOrder
            )
        }

        val engineFlow = combine(
            engine.playingCardId,
            engine.playingCardTitle,
            engine.myVoiceEnabled,
            engine.routeState,
            engine.injectionStatus,
            engine.activeEngineType,
            engine.callMonitorMode
        ) { values: Array<Any?> ->
            OverlayEngineData(
                playingId = values[0] as Long?,
                playingTitle = values[1] as String?,
                myVoice = values[2] as Boolean,
                routeState = values[3] as AudioRouteState,
                injectionStatus = values[4] as InjectionStatus,
                activeEngineType = values[5] as AudioBackendType,
                callMonitorMode = values[6] as CallMonitorMode
            )
        }

        scope.launch {
            combine(libraryFlow, engineFlow) { lib, eng ->
                OverlaySnapshot(lib = lib, eng = eng)
            }.collect { snap ->
                val validCardIds = snap.lib.cards.mapTo(HashSet(snap.lib.cards.size)) { it.id }
                latestCards = snap.lib.cards
                latestFolders = snap.lib.folders
                latestCardToFolderIds = LibraryFilterHelper.buildCardToFolderMap(snap.lib.crossRefs)
                latestFolderCounts = LibraryFilterHelper.buildFolderCounts(snap.lib.crossRefs, validCardIds)
                latestOrderedTabKeys = FolderTabOrderHelper.resolveOrderedKeys(
                    storedOrder = snap.lib.tabOrder,
                    folders = snap.lib.folders
                )
                activeTabKey = OverlayTabHelper.resolveActiveTabKey(activeTabKey, latestOrderedTabKeys)
                latestPlayingId = snap.eng.playingId

                updateBubbleAndHeader(
                    snap.eng.routeState,
                    snap.eng.playingTitle,
                    snap.eng.myVoice,
                    snap.eng.injectionStatus,
                    snap.eng.activeEngineType,
                    snap.eng.callMonitorMode
                )
                renderTabStrip(forceUpdate = false)
                renderSoundGrid(animateSwap = false)
            }
        }
    }

    private data class OverlayLibraryData(
        val cards: List<SoundCardEntity>,
        val folders: List<SoundFolderEntity>,
        val crossRefs: List<SoundCardFolderCrossRef>,
        val tabOrder: List<String>
    )

    private data class OverlayEngineData(
        val playingId: Long?,
        val playingTitle: String?,
        val myVoice: Boolean,
        val routeState: AudioRouteState,
        val injectionStatus: InjectionStatus,
        val activeEngineType: AudioBackendType,
        val callMonitorMode: CallMonitorMode
    )

    private data class OverlaySnapshot(
        val lib: OverlayLibraryData,
        val eng: OverlayEngineData
    )

    private fun updateBubbleAndHeader(
        routeState: AudioRouteState,
        playingTitle: String?,
        myVoice: Boolean,
        injectionStatus: InjectionStatus,
        activeEngineType: AudioBackendType,
        callMonitorMode: CallMonitorMode
    ) {
        val bubble = bubbleView
        val statusTv = statusLabel
        val badgeTv = engineBadgeLabel
        val injBtn = injectionBtn
        val voiceBtn = myVoiceBtn
        val hearBtn = monitorBtnView

        val engineBadge = OverlaySizingPolicy.resolveEngineBadge(
            activeBackendType = activeEngineType,
            injectionMode = injectionStatus.mode
        )
        if (badgeTv != null && lastEngineBadgeTag != engineBadge.tag) {
            lastEngineBadgeTag = engineBadge.tag
            badgeTv.text = engineBadge.tag
            badgeTv.setTextColor(Color.parseColor(engineBadge.colorHex))
            badgeTv.background = GradientDrawable().apply {
                setColor(Color.parseColor(engineBadge.bgColorHex))
                cornerRadius = dp(5).toFloat()
                setStroke(dp(1), Color.parseColor(engineBadge.colorHex))
            }
        }

        when (routeState) {
            AudioRouteState.PLAYING_SOUNDBOARD -> {
                bubble?.apply {
                    text = "▶"
                    setTextColor(Color.WHITE)
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.parseColor("#8B5CF6"))
                        setStroke(dp(2), Color.parseColor("#F59E0B"))
                    }
                }
                statusTv?.apply {
                    val micTag = if (myVoice) "+Mic" else "MicOff"
                    val prefix = when (injectionStatus.mode) {
                        InjectionMode.ACTIVE_AUDIOPOLICY -> "Inj ON($micTag)"
                        InjectionMode.ACTIVE_ALSA_LOOPBACK -> "ALSA($micTag)"
                        InjectionMode.STARTING -> "Starting"
                        InjectionMode.SPEAKER_FALLBACK -> "Fallback"
                        InjectionMode.FAILED -> "Inj Failed"
                        InjectionMode.OFF -> "Speaker"
                    }
                    text = "$prefix: ${playingTitle ?: "Audio"}"
                    setTextColor(Color.parseColor("#F59E0B"))
                }
            }
            AudioRouteState.MY_VOICE_ON -> {
                bubble?.apply {
                    text = "MIC"
                    setTextColor(Color.parseColor("#061318"))
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.parseColor("#00E5FF"))
                        setStroke(dp(2), Color.parseColor("#10B981"))
                    }
                }
                statusTv?.apply {
                    text = when (injectionStatus.mode) {
                        InjectionMode.ACTIVE_AUDIOPOLICY -> "AudioPolicy • My Voice ON"
                        InjectionMode.SPEAKER_FALLBACK -> "My Voice ON (Fallback)"
                        else -> "My Voice ON (${injectionStatus.label})"
                    }
                    setTextColor(Color.parseColor("#00E5FF"))
                }
            }
            AudioRouteState.IDLE_MIC_BLOCKED -> {
                val bubbleText = when (injectionStatus.mode) {
                    InjectionMode.ACTIVE_AUDIOPOLICY, InjectionMode.ACTIVE_ALSA_LOOPBACK -> "INJ"
                    InjectionMode.SPEAKER_FALLBACK -> "FBK"
                    InjectionMode.FAILED -> "ERR"
                    else -> "JRS"
                }
                val bubbleTint = when (injectionStatus.mode) {
                    InjectionMode.ACTIVE_AUDIOPOLICY, InjectionMode.ACTIVE_ALSA_LOOPBACK -> Color.parseColor("#10B981")
                    InjectionMode.SPEAKER_FALLBACK, InjectionMode.STARTING -> Color.parseColor("#F59E0B")
                    InjectionMode.FAILED -> Color.parseColor("#EF4444")
                    InjectionMode.OFF -> Color.parseColor("#9AA4B2")
                }
                bubble?.apply {
                    text = bubbleText
                    setTextColor(bubbleTint)
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.parseColor("#1E242B"))
                        setStroke(dp(2), bubbleTint)
                    }
                }
                statusTv?.apply {
                    text = injectionStatus.label
                    setTextColor(bubbleTint)
                }
            }
        }

        if (injBtn != null) {
            val prevInj = lastInjectionMode
            lastInjectionMode = injectionStatus.mode
            injBtn.text = when (injectionStatus.mode) {
                InjectionMode.ACTIVE_AUDIOPOLICY, InjectionMode.ACTIVE_ALSA_LOOPBACK -> "Injection: ON"
                InjectionMode.STARTING -> "Injection: Starting..."
                InjectionMode.SPEAKER_FALLBACK -> "Fallback • Tap Retry"
                InjectionMode.FAILED -> "FAILED • Tap Retry"
                InjectionMode.OFF -> "Injection: OFF"
            }

            fun bgFor(mode: InjectionMode): Int = when (mode) {
                InjectionMode.ACTIVE_AUDIOPOLICY, InjectionMode.ACTIVE_ALSA_LOOPBACK -> Color.parseColor("#10B981")
                InjectionMode.STARTING -> Color.parseColor("#F59E0B")
                InjectionMode.SPEAKER_FALLBACK -> Color.parseColor("#3B2F13")
                InjectionMode.FAILED -> Color.parseColor("#3D1F24")
                InjectionMode.OFF -> Color.parseColor("#262B33")
            }

            fun strokeFor(mode: InjectionMode): Int = when (mode) {
                InjectionMode.ACTIVE_AUDIOPOLICY, InjectionMode.ACTIVE_ALSA_LOOPBACK -> Color.parseColor("#34D399")
                InjectionMode.STARTING, InjectionMode.SPEAKER_FALLBACK -> Color.parseColor("#F59E0B")
                InjectionMode.FAILED -> Color.parseColor("#EF4444")
                InjectionMode.OFF -> Color.parseColor("#333B46")
            }

            fun textFor(mode: InjectionMode): Int = when (mode) {
                InjectionMode.ACTIVE_AUDIOPOLICY, InjectionMode.ACTIVE_ALSA_LOOPBACK, InjectionMode.STARTING ->
                    Color.parseColor("#051A12")
                InjectionMode.SPEAKER_FALLBACK -> Color.parseColor("#FBBF24")
                InjectionMode.FAILED -> Color.parseColor("#EF4444")
                InjectionMode.OFF -> Color.parseColor("#9AA4B2")
            }

            if (prevInj != null && prevInj != injectionStatus.mode) {
                animateButtonColors(
                    injBtn,
                    bgFor(prevInj),
                    bgFor(injectionStatus.mode),
                    strokeFor(prevInj),
                    strokeFor(injectionStatus.mode),
                    textFor(prevInj),
                    textFor(injectionStatus.mode),
                    dp(12).toFloat()
                )
            } else {
                injBtn.setTextColor(textFor(injectionStatus.mode))
                injBtn.background = GradientDrawable().apply {
                    setColor(bgFor(injectionStatus.mode))
                    cornerRadius = dp(12).toFloat()
                    setStroke(dp(1), strokeFor(injectionStatus.mode))
                }
            }
        }

        if (voiceBtn != null) {
            val prev = lastMyVoiceState
            lastMyVoiceState = myVoice
            voiceBtn.text = if (myVoice) "My Voice: ON" else "My Voice: OFF"

            val targetBg = if (myVoice) Color.parseColor("#00E5FF") else Color.parseColor("#262B33")
            val targetStroke = if (myVoice) Color.parseColor("#10B981") else Color.parseColor("#333B46")
            val targetText = if (myVoice) Color.parseColor("#061318") else Color.parseColor("#9AA4B2")

            if (prev != null && prev != myVoice) {
                val fromBg = if (prev) Color.parseColor("#00E5FF") else Color.parseColor("#262B33")
                val fromStroke = if (prev) Color.parseColor("#10B981") else Color.parseColor("#333B46")
                val fromText = if (prev) Color.parseColor("#061318") else Color.parseColor("#9AA4B2")
                animateButtonColors(voiceBtn, fromBg, targetBg, fromStroke, targetStroke, fromText, targetText, dp(12).toFloat())
            } else {
                voiceBtn.setTextColor(targetText)
                voiceBtn.background = GradientDrawable().apply {
                    setColor(targetBg)
                    cornerRadius = dp(12).toFloat()
                    setStroke(dp(1), targetStroke)
                }
            }
        }

        if (hearBtn != null) {
            val prevMode = lastCallMonitorMode
            lastCallMonitorMode = callMonitorMode
            hearBtn.text = callMonitorMode.overlayShortLabel

            fun hearBg(mode: CallMonitorMode): Int = when (mode) {
                CallMonitorMode.MUTE -> Color.parseColor("#262B33")
                CallMonitorMode.LOW -> Color.parseColor("#3B2F13")
                CallMonitorMode.FULL -> Color.parseColor("#10B981")
            }

            fun hearStroke(mode: CallMonitorMode): Int = when (mode) {
                CallMonitorMode.MUTE -> Color.parseColor("#333B46")
                CallMonitorMode.LOW -> Color.parseColor("#F59E0B")
                CallMonitorMode.FULL -> Color.parseColor("#34D399")
            }

            fun hearText(mode: CallMonitorMode): Int = when (mode) {
                CallMonitorMode.MUTE -> Color.parseColor("#9AA4B2")
                CallMonitorMode.LOW -> Color.parseColor("#FBBF24")
                CallMonitorMode.FULL -> Color.parseColor("#051A12")
            }

            if (prevMode != null && prevMode != callMonitorMode) {
                animateButtonColors(
                    hearBtn,
                    hearBg(prevMode),
                    hearBg(callMonitorMode),
                    hearStroke(prevMode),
                    hearStroke(callMonitorMode),
                    hearText(prevMode),
                    hearText(callMonitorMode),
                    dp(12).toFloat()
                )
            } else {
                hearBtn.setTextColor(hearText(callMonitorMode))
                hearBtn.background = GradientDrawable().apply {
                    setColor(hearBg(callMonitorMode))
                    cornerRadius = dp(12).toFloat()
                    setStroke(dp(1), hearStroke(callMonitorMode))
                }
            }
        }
    }

    private fun animateButtonColors(
        view: TextView,
        fromBg: Int,
        toBg: Int,
        fromStroke: Int,
        toStroke: Int,
        fromText: Int,
        toText: Int,
        radiusPx: Float
    ) {
        val evaluator = ArgbEvaluator()
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 160L
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                val bg = evaluator.evaluate(f, fromBg, toBg) as Int
                val stroke = evaluator.evaluate(f, fromStroke, toStroke) as Int
                val txt = evaluator.evaluate(f, fromText, toText) as Int
                view.setTextColor(txt)
                view.background = GradientDrawable().apply {
                    setColor(bg)
                    cornerRadius = radiusPx
                    setStroke(dp(1), stroke)
                }
            }
            start()
        }
    }

    private fun renderTabStrip(forceUpdate: Boolean) {
        val row = tabContainer ?: return
        val foldersById = latestFolders.associateBy { it.id }

        val tabSignature = buildString {
            append(activeTabKey).append('|')
            latestOrderedTabKeys.forEach { key ->
                append(key)
                val fId = FolderTabOrderHelper.parseFolderId(key)
                if (fId != null) {
                    val folder = foldersById[fId]
                    append(':').append(folder?.name.orEmpty())
                    append(':').append(folder?.colorIndex ?: 0)
                    append(':').append(latestFolderCounts[fId] ?: 0)
                }
                append(';')
            }
        }
        if (!forceUpdate && tabSignature == lastTabSignature) return
        lastTabSignature = tabSignature

        row.removeAllViews()
        tabViewMap.clear()

        val lastIdx = latestOrderedTabKeys.lastIndex
        latestOrderedTabKeys.forEachIndexed { index, key ->
            val isSelected = key == activeTabKey
            val tabView: View = when (key) {
                FolderTabOrderHelper.KEY_PINNED -> createBuiltinTabChip(
                    label = "Pinned",
                    activeColor = Color.parseColor("#FBBF24"),
                    isSelected = isSelected
                ) {
                    selectOverlayTab(key)
                }
                FolderTabOrderHelper.KEY_ALL_SOUNDS -> createBuiltinTabChip(
                    label = "All Sounds",
                    activeColor = Color.parseColor("#00E5FF"),
                    isSelected = isSelected
                ) {
                    selectOverlayTab(key)
                }
                else -> {
                    val fId = FolderTabOrderHelper.parseFolderId(key)
                    val folder = fId?.let { foldersById[it] } ?: return@forEachIndexed
                    val accentColor = Color.parseColor(OverlayTabHelper.accentHexFor(folder.colorIndex))
                    val count = latestFolderCounts[folder.id] ?: 0
                    createFolderTabChip(
                        label = "${folder.name} ($count)",
                        accentColor = accentColor,
                        isSelected = isSelected
                    ) {
                        selectOverlayTab(key)
                    }
                }
            }

            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                if (index < lastIdx) {
                    marginEnd = dp(6)
                }
            }
            tabView.layoutParams = lp
            tabViewMap[key] = tabView
            row.addView(tabView)
        }
    }

    private fun selectOverlayTab(targetKey: String) {
        if (activeTabKey == targetKey) return
        activeTabKey = targetKey
        renderTabStrip(forceUpdate = true)
        renderSoundGrid(animateSwap = true)
        ensureActiveTabVisible(targetKey)
    }

    private fun ensureActiveTabVisible(key: String) {
        val scroll = tabScroll ?: return
        val tab = tabViewMap[key] ?: return
        scroll.post {
            val targetLeft = (tab.left - dp(12)).coerceAtLeast(0)
            val targetRight = tab.right + dp(12)
            val viewLeft = scroll.scrollX
            val viewRight = viewLeft + scroll.width
            if (targetLeft < viewLeft) {
                scroll.smoothScrollTo(targetLeft, 0)
            } else if (targetRight > viewRight && scroll.width > 0) {
                scroll.smoothScrollTo(targetRight - scroll.width, 0)
            }
        }
    }

    private fun createBuiltinTabChip(
        label: String,
        activeColor: Int,
        isSelected: Boolean,
        onClick: () -> Unit
    ): View {
        val inactiveBg = Color.parseColor("#262B33")
        val inactiveBorder = Color.parseColor("#333B46")
        val activeText = Color.parseColor("#061318")
        val inactiveText = Color.parseColor("#CBD5E1")

        val compact = currentDims?.useSingleCompactControlRow == true
        return TextView(this).apply {
            text = label
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (compact) 9.5f else 11f)
            paint.isFakeBoldText = isSelected
            setTextColor(if (isSelected) activeText else inactiveText)
            setPadding(dp(if (compact) 7 else 11), dp(if (compact) 2 else 7), dp(if (compact) 7 else 11), dp(if (compact) 2 else 7))
            minimumHeight = dp(if (compact) 22 else 32)
            background = GradientDrawable().apply {
                setColor(if (isSelected) activeColor else inactiveBg)
                cornerRadius = dp(if (compact) 7 else 10).toFloat()
                setStroke(dp(1), if (isSelected) activeColor else inactiveBorder)
            }
            attachPressScale(this, 0.95f)
            setOnClickListener { onClick() }
        }
    }

    private fun createFolderTabChip(
        label: String,
        accentColor: Int,
        isSelected: Boolean,
        onClick: () -> Unit
    ): View {
        val compact = currentDims?.useSingleCompactControlRow == true
        val inactiveBg = Color.parseColor("#262B33")
        val activeText = Color.parseColor("#0A1014")
        val inactiveText = Color.parseColor("#F8FAFC")
        val strokeColor = if (isSelected) {
            accentColor
        } else {
            Color.argb(120, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor))
        }

        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(if (compact) 22 else 32)
            setPadding(dp(if (compact) 7 else 10), dp(if (compact) 2 else 7), dp(if (compact) 7 else 11), dp(if (compact) 2 else 7))
            background = GradientDrawable().apply {
                setColor(if (isSelected) accentColor else inactiveBg)
                cornerRadius = dp(if (compact) 7 else 10).toFloat()
                setStroke(dp(1), strokeColor)
            }

            val dot = View(context).apply {
                layoutParams = LinearLayout.LayoutParams(dp(6), dp(6)).apply {
                    marginEnd = dp(4)
                }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(if (isSelected) activeText else accentColor)
                }
            }

            val textView = TextView(context).apply {
                text = label
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (compact) 9.5f else 11f)
                paint.isFakeBoldText = isSelected
                setTextColor(if (isSelected) activeText else inactiveText)
            }

            addView(dot)
            addView(textView)
            attachPressScale(this, 0.95f)
            setOnClickListener { onClick() }
        }
    }

    private fun renderSoundGrid(animateSwap: Boolean) {
        val grid = soundGrid ?: return
        val list = OverlayTabHelper.filterForTab(
            cards = latestCards,
            activeTabKey = activeTabKey,
            cardToFolderIds = latestCardToFolderIds
        )

        val activeDims = currentDims ?: computeCurrentOverlayDims()
        val panelPadPx = dp(activeDims.panelPaddingDp)
        val colGapPx = dp(activeDims.columnGapDp)
        val rowGapPx = dp(activeDims.rowGapDp)
        val innerWidthPx = (activeDims.panelWidthPx - panelPadPx * 2).coerceAtLeast(1)
        val cardWidthPx = OverlaySizingPolicy.resolveClippedCardWidth(
            innerWidthPx = innerWidthPx,
            columnGapPx = colGapPx,
            columns = OverlaySizingPolicy.GRID_COLUMNS
        )
        grid.columnCount = OverlaySizingPolicy.GRID_COLUMNS
        grid.clipChildren = true
        grid.clipToPadding = true

        val renderKey = buildString {
            append(activeTabKey).append('|').append(latestPlayingId)
                .append('|').append(activeDims.panelWidthPx).append('x').append(activeDims.artHeightPx)
                .append(':').append(cardWidthPx).append('|')
            list.forEach { card ->
                append(card.id).append(':').append(card.title).append(':')
                    .append(card.isPinned).append(':').append(card.thumbnailPath.orEmpty()).append(';')
            }
        }
        if (!animateSwap && renderKey == lastRenderedKey) return
        lastRenderedKey = renderKey

        grid.removeAllViews()

        if (list.isEmpty()) {
            val activeFolderName = FolderTabOrderHelper.parseFolderId(activeTabKey)
                ?.let { fId -> latestFolders.firstOrNull { it.id == fId }?.name }
            val emptyMessage = when {
                activeTabKey == FolderTabOrderHelper.KEY_PINNED -> "No pinned sounds"
                activeFolderName != null -> "No clips in \"$activeFolderName\""
                else -> "No sounds loaded"
            }
            val emptyTv = TextView(this).apply {
                text = emptyMessage
                setTextColor(Color.parseColor("#9AA4B2"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(22), dp(8), dp(22))
                layoutParams = GridLayout.LayoutParams().apply {
                    columnSpec = GridLayout.spec(0, OverlaySizingPolicy.GRID_COLUMNS)
                    width = innerWidthPx
                }
            }
            grid.addView(emptyTv)
            return
        }

        val container = (application as JrsVoiceApp).container
        val engine = container.soundEngine
        val compactCards = activeDims.useSingleCompactControlRow
        val resolvedArtH = activeDims.artHeightPx.coerceAtLeast(
            resources.getDimensionPixelSize(R.dimen.overlay_art_height).coerceAtMost(dp(28))
        )
        val titleHeightPx = dp(activeDims.cardTitleHeightDp)

        list.forEachIndexed { index, card ->
            val isPlaying = card.id == latestPlayingId
            val col = index % OverlaySizingPolicy.GRID_COLUMNS

            val cardContainer = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                clipChildren = true
                clipToPadding = true
                clipToOutline = true
                outlineProvider = ViewOutlineProvider.BACKGROUND
                background = GradientDrawable().apply {
                    setColor(
                        if (isPlaying) Color.parseColor("#8B5CF6")
                        else Color.parseColor("#262B33")
                    )
                    cornerRadius = dp(if (compactCards) 10 else 12).toFloat()
                    setStroke(
                        dp(if (isPlaying) 2 else 1),
                        if (isPlaying) Color.parseColor("#F59E0B") else Color.parseColor("#333B46")
                    )
                }
                layoutParams = GridLayout.LayoutParams().apply {
                    width = cardWidthPx
                    columnSpec = GridLayout.spec(col)
                    setMargins(
                        if (col == 0) 0 else colGapPx,
                        0,
                        0,
                        rowGapPx
                    )
                }
                attachPressScale(this, 0.94f)
                setOnClickListener {
                    engine.playOrStopCard(card)
                }
            }

            // Top artwork + Play indicator + Corner Pin button (responsive clipped height)
            val artBox = FrameLayout(this).apply {
                clipChildren = true
                clipToPadding = true
                clipToOutline = true
                outlineProvider = ViewOutlineProvider.BACKGROUND
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    resolvedArtH
                )
            }

            val placeholderGlyph = TextView(this).apply {
                text = "♪"
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                setTextColor(Color.parseColor("#3300E5FF"))
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            }
            artBox.addView(placeholderGlyph)

            val thumbView = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            }
            artBox.addView(thumbView)

            val thumbPath = card.thumbnailPath
            thumbView.tag = thumbPath
            if (!thumbPath.isNullOrBlank()) {
                val cached = thumbCache.get(thumbPath)
                if (cached != null) {
                    placeholderGlyph.visibility = View.GONE
                    thumbView.setImageBitmap(cached)
                } else {
                    thumbView.setImageDrawable(null)
                    placeholderGlyph.visibility = View.VISIBLE
                    scope.launch(Dispatchers.IO) {
                        val f = File(thumbPath)
                        if (!f.exists() || f.length() == 0L) {
                            thumbCache.remove(thumbPath)
                            return@launch
                        }
                        val bmp = decodeSmallThumb(thumbPath, 180)
                        if (bmp != null) {
                            thumbCache.put(thumbPath, bmp)
                            withContext(Dispatchers.Main) {
                                if (thumbView.tag == thumbPath) {
                                    placeholderGlyph.visibility = View.GONE
                                    thumbView.setImageBitmap(bmp)
                                }
                            }
                        }
                    }
                }
            } else {
                thumbView.setImageDrawable(null)
                placeholderGlyph.visibility = View.VISIBLE
            }

            val scrim = View(this).apply {
                setBackgroundColor(
                    if (isPlaying) Color.parseColor("#7A8B5CF6")
                    else Color.parseColor("#5911151B")
                )
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            }
            artBox.addView(scrim)

            val playIconSize = dp(if (compactCards) 20 else 24)
            val playIcon = TextView(this).apply {
                text = if (isPlaying) "■" else "▶"
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (compactCards) 10f else 12f)
                setTextColor(
                    if (isPlaying) Color.WHITE else Color.parseColor("#00E5FF")
                )
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor("#8811151B"))
                }
                layoutParams = FrameLayout.LayoutParams(playIconSize, playIconSize).apply {
                    gravity = Gravity.CENTER
                }
            }
            artBox.addView(playIcon)

            val pinBtnSize = dp(if (compactCards) 19 else 24)
            val pinMargin = dp(if (compactCards) 2 else 3)
            val pinBtn = TextView(this).apply {
                text = if (card.isPinned) "★" else "☆"
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (compactCards) 10.5f else 12f)
                setTextColor(
                    if (card.isPinned) Color.parseColor("#F59E0B")
                    else Color.parseColor("#9AA4B2")
                )
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor("#9911151B"))
                }
                layoutParams = FrameLayout.LayoutParams(pinBtnSize, pinBtnSize).apply {
                    gravity = Gravity.TOP or Gravity.END
                    setMargins(0, pinMargin, pinMargin, 0)
                }
                attachPressScale(this, 0.85f)
                setOnClickListener {
                    scope.launch {
                        container.repository.togglePinned(card)
                    }
                }
            }
            artBox.addView(pinBtn)

            // Bottom 2-line clipped title strip
            val titleTv = TextView(this).apply {
                text = card.title
                maxWidth = cardWidthPx
                includeFontPadding = !compactCards
                maxLines = 2
                minLines = if (compactCards) 1 else 2
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (compactCards) 8.5f else 10f)
                paint.isFakeBoldText = true
                setTextColor(if (isPlaying) Color.WHITE else Color.parseColor("#F8FAFC"))
                setPadding(dp(2), dp(if (compactCards) 1 else 3), dp(2), dp(if (compactCards) 2 else 4))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    titleHeightPx
                )
            }

            cardContainer.addView(artBox)
            cardContainer.addView(titleTv)
            grid.addView(cardContainer)
        }

        if (animateSwap) {
            grid.alpha = 0.5f
            grid.animate()
                .alpha(1f)
                .setDuration(140L)
                .setInterpolator(DecelerateInterpolator())
                .start()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildMiniTtsSection(): View {
        val container = (application as JrsVoiceApp).container
        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(6)
            }
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#CC141A23"))
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), Color.parseColor("#4D00E5FF"))
            }
        }
        miniTtsWrapperView = wrapper

        // Compact collapsible header shown only on landscape / screenHeightDp <= 420
        val toggleHeader = TextView(this).apply {
            text = "▸ Instant Voice"
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            paint.isFakeBoldText = true
            setTextColor(Color.parseColor("#00E5FF"))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(2), dp(2), dp(2), dp(2))
            minimumHeight = dp(22)
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            attachPressScale(this, 0.96f)
            setOnClickListener {
                isMiniTtsUserOverridden = true
                isMiniTtsExpanded = !isMiniTtsExpanded
                val activeDims = currentDims ?: computeCurrentOverlayDims()
                applyMiniTtsCollapseState(activeDims)
            }
        }
        miniTtsToggleHeader = toggleHeader

        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        miniTtsBodyView = body

        // Top mini rows: 3 locked voice profile pills (পরি মনি / তিশা / হিরো আলম) + compact engine/voice badge
        val pillsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(4)
            }
        }

        val clampedPillSp = (10.5f * com.example.ui.theme.clampCompactFontScale(resources.configuration.fontScale))
        val clampedStatusSp = (9.5f * com.example.ui.theme.clampCompactFontScale(resources.configuration.fontScale))

        val girlPill = TextView(this).apply {
            text = TtsVoiceProfile.GIRL_PORI_MONI.shortLabel
            setTextSize(TypedValue.COMPLEX_UNIT_PX, clampedPillSp * resources.displayMetrics.density)
            paint.isFakeBoldText = true
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(5), dp(5), dp(5), dp(5))
            minimumHeight = dp(28)
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            ).apply {
                marginEnd = dp(4)
            }
            contentDescription = TtsVoiceProfile.GIRL_PORI_MONI.displayName
            attachPressScale(this, 0.93f)
            setOnClickListener {
                container.ttsController.selectVoiceProfile(TtsVoiceProfile.GIRL_PORI_MONI)
            }
        }
        ttsGirlPill = girlPill

        val girl2Pill = TextView(this).apply {
            text = TtsVoiceProfile.GIRL_TISHA_SOFT.shortLabel
            setTextSize(TypedValue.COMPLEX_UNIT_PX, clampedPillSp * resources.displayMetrics.density)
            paint.isFakeBoldText = true
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(5), dp(5), dp(5), dp(5))
            minimumHeight = dp(28)
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            ).apply {
                marginEnd = dp(4)
            }
            contentDescription = TtsVoiceProfile.GIRL_TISHA_SOFT.displayName
            attachPressScale(this, 0.93f)
            setOnClickListener {
                container.ttsController.selectVoiceProfile(TtsVoiceProfile.GIRL_TISHA_SOFT)
            }
        }
        ttsGirl2Pill = girl2Pill

        val boyPill = TextView(this).apply {
            text = TtsVoiceProfile.BOY_HERO_ALOM.shortLabel
            setTextSize(TypedValue.COMPLEX_UNIT_PX, clampedPillSp * resources.displayMetrics.density)
            paint.isFakeBoldText = true
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(5), dp(5), dp(5), dp(5))
            minimumHeight = dp(28)
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            )
            contentDescription = TtsVoiceProfile.BOY_HERO_ALOM.displayName
            attachPressScale(this, 0.93f)
            setOnClickListener {
                container.ttsController.selectVoiceProfile(TtsVoiceProfile.BOY_HERO_ALOM)
            }
        }
        ttsBoyPill = boyPill

        val statusMini = TextView(this).apply {
            text = "${container.ttsController.lastUsedEngineBadge.value} • ${container.ttsController.selectedProfile.value.geminiVoiceName}"
            setTextSize(TypedValue.COMPLEX_UNIT_PX, clampedStatusSp * resources.displayMetrics.density)
            setTextColor(Color.parseColor("#94A3B8"))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(5)
            }
        }
        ttsStatusMini = statusMini

        pillsRow.addView(girlPill)
        pillsRow.addView(girl2Pill)
        pillsRow.addView(boyPill)

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            addView(pillsRow)
            addView(statusMini)
        }

        // Input row: verbatim EditText + Play/Inject button (NO API key field on overlay)
        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val inputEt = EditText(this).apply {
            hint = "Type exact voice text..."
            setHintTextColor(Color.parseColor("#64748B"))
            setTextColor(Color.parseColor("#F8FAFC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            isSingleLine = true
            maxLines = 1
            imeOptions = EditorInfo.IME_ACTION_SEND
            filters = arrayOf(android.text.InputFilter.LengthFilter(500))
            setPadding(dp(9), dp(6), dp(9), dp(6))
            minimumHeight = dp(34)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(6)
            }
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#10151C"))
                cornerRadius = dp(9).toFloat()
                setStroke(dp(1), Color.parseColor("#334155"))
            }
            setOnTouchListener { v, event ->
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    enableOverlayFocusableForInput(v as EditText)
                }
                false
            }
            setOnFocusChangeListener { v, hasFocus ->
                if (hasFocus) {
                    enableOverlayFocusableForInput(v as EditText)
                }
            }
            setOnEditorActionListener { v, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
                    val txt = v.text?.toString().orEmpty()
                    restoreOverlayNonFocusable()
                    if (txt.isNotBlank()) {
                        if (container.authGuard.requireValidAccessOrLock() && !container.forceUpdateController.isBlocked()) {
                            container.ttsController.speakAndInject(txt)
                        } else {
                            stopSelf()
                        }
                    }
                    true
                } else {
                    false
                }
            }
        }
        ttsInputEt = inputEt

        val playBtn = TextView(this).apply {
            text = "▶"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            paint.isFakeBoldText = true
            setTextColor(Color.parseColor("#0B0E12"))
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(34))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#00E5FF"))
                cornerRadius = dp(9).toFloat()
            }
            attachPressScale(this, 0.90f)
            contentDescription = "Speak and inject voice text"
            setOnClickListener {
                val state = container.ttsController.speakState.value
                restoreOverlayNonFocusable()
                if (state is TtsSpeakState.Playing || state is TtsSpeakState.Synthesizing) {
                    container.ttsController.stopSpeaking()
                } else {
                    if (container.authGuard.requireValidAccessOrLock() && !container.forceUpdateController.isBlocked()) {
                        val txt = inputEt.text?.toString().orEmpty()
                        container.ttsController.speakAndInject(txt)
                    } else {
                        stopSelf()
                    }
                }
            }
        }
        ttsPlayBtn = playBtn

        inputRow.addView(inputEt)
        inputRow.addView(playBtn)

        body.addView(topRow)
        body.addView(inputRow)
        wrapper.addView(toggleHeader)
        wrapper.addView(body)

        updateMiniTtsUi(
            profile = container.ttsController.selectedProfile.value,
            speakState = container.ttsController.speakState.value,
            engineBadge = container.ttsController.lastUsedEngineBadge.value
        )
        return wrapper
    }

    private fun enableOverlayFocusableForInput(editText: EditText) {
        val root = rootContainer ?: return
        val params = layoutParams ?: return
        runCatching {
            val hadFlag = (params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) != 0
            if (hadFlag) {
                params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
                params.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
                windowManager.updateViewLayout(root, params)
            }
            editText.requestFocus()
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(editText, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun restoreOverlayNonFocusable() {
        val inputEt = ttsInputEt
        runCatching {
            if (inputEt != null) {
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.hideSoftInputFromWindow(inputEt.windowToken, 0)
                inputEt.clearFocus()
            }
        }
        val root = rootContainer ?: return
        val params = layoutParams ?: return
        runCatching {
            val hasFlag = (params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) != 0
            if (!hasFlag) {
                params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                windowManager.updateViewLayout(root, params)
            }
        }
    }

    private fun updateMiniTtsUi(
        profile: TtsVoiceProfile,
        speakState: TtsSpeakState,
        engineBadge: String
    ) {
        val girlActive = profile == TtsVoiceProfile.GIRL_PORI_MONI
        val girl2Active = profile == TtsVoiceProfile.GIRL_TISHA_SOFT
        val boyActive = profile == TtsVoiceProfile.BOY_HERO_ALOM

        ttsGirlPill?.apply {
            setTextColor(if (girlActive) Color.parseColor("#0B0E12") else Color.parseColor("#CBD5E1"))
            background = GradientDrawable().apply {
                setColor(if (girlActive) Color.parseColor("#FF4D9D") else Color.parseColor("#1E2530"))
                cornerRadius = dp(8).toFloat()
                setStroke(
                    dp(1),
                    if (girlActive) Color.parseColor("#FF4D9D") else Color.parseColor("#334155")
                )
            }
        }

        ttsGirl2Pill?.apply {
            setTextColor(if (girl2Active) Color.WHITE else Color.parseColor("#CBD5E1"))
            background = GradientDrawable().apply {
                setColor(if (girl2Active) Color.parseColor("#8B5CF6") else Color.parseColor("#1E2530"))
                cornerRadius = dp(8).toFloat()
                setStroke(
                    dp(1),
                    if (girl2Active) Color.parseColor("#8B5CF6") else Color.parseColor("#334155")
                )
            }
        }

        ttsBoyPill?.apply {
            setTextColor(if (boyActive) Color.parseColor("#0B0E12") else Color.parseColor("#CBD5E1"))
            background = GradientDrawable().apply {
                setColor(if (boyActive) Color.parseColor("#00E5FF") else Color.parseColor("#1E2530"))
                cornerRadius = dp(8).toFloat()
                setStroke(
                    dp(1),
                    if (boyActive) Color.parseColor("#00E5FF") else Color.parseColor("#334155")
                )
            }
        }

        val isBusy = speakState is TtsSpeakState.Synthesizing || speakState is TtsSpeakState.Playing
        ttsPlayBtn?.apply {
            text = when (speakState) {
                is TtsSpeakState.Synthesizing -> "…"
                is TtsSpeakState.Playing -> "■"
                else -> "▶"
            }
            setTextColor(if (isBusy || girl2Active) Color.WHITE else Color.parseColor("#0B0E12"))
            background = GradientDrawable().apply {
                setColor(
                    when (speakState) {
                        is TtsSpeakState.Playing -> Color.parseColor("#EF4444")
                        is TtsSpeakState.Synthesizing -> Color.parseColor("#8B5CF6")
                        else -> when {
                            girlActive -> Color.parseColor("#FF4D9D")
                            girl2Active -> Color.parseColor("#8B5CF6")
                            else -> Color.parseColor("#00E5FF")
                        }
                    }
                )
                cornerRadius = dp(9).toFloat()
            }
        }

        ttsStatusMini?.apply {
            text = when (speakState) {
                is TtsSpeakState.Synthesizing -> "Generating • ${speakState.boundVoiceName}"
                is TtsSpeakState.Playing -> "Playing • ${speakState.boundVoiceName}"
                is TtsSpeakState.Error -> speakState.message.take(36)
                is TtsSpeakState.Idle -> "$engineBadge • ${profile.geminiVoiceName}"
            }
            setTextColor(
                when (speakState) {
                    is TtsSpeakState.Error -> Color.parseColor("#FB7185")
                    is TtsSpeakState.Playing -> Color.parseColor("#34D399")
                    is TtsSpeakState.Synthesizing -> Color.parseColor("#C084FC")
                    is TtsSpeakState.Idle -> Color.parseColor("#94A3B8")
                }
            )
        }
        refreshMiniTtsToggleLabel(profile = profile, speakState = speakState, engineBadge = engineBadge)
    }

    private fun decodeSmallThumb(path: String, maxDim: Int): Bitmap? {
        return runCatching {
            val f = File(path)
            if (!f.exists()) return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (bounds.outWidth / sample > maxDim * 2 || bounds.outHeight / sample > maxDim * 2) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            BitmapFactory.decodeFile(path, opts)
        }.getOrNull()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.overlay_notification_channel),
                NotificationManager.IMPORTANCE_LOW
            )
            mgr.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopAllIntent = Intent(this, FloatingOverlayService::class.java).apply {
            action = ACTION_STOP_ALL_AUDIO
        }
        val stopAllPending = PendingIntent.getService(
            this,
            1,
            stopAllIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val closeOverlayIntent = Intent(this, FloatingOverlayService::class.java).apply {
            action = ACTION_STOP_OVERLAY
        }
        val closeOverlayPending = PendingIntent.getService(
            this,
            2,
            closeOverlayIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(R.string.overlay_notification_title))
            .setContentText(getString(R.string.overlay_notification_text))
            .setContentIntent(openPending)
            .setOngoing(true)
            .addAction(0, getString(R.string.action_stop_all), stopAllPending)
            .addAction(0, "Close", closeOverlayPending)
            .build()
    }

    override fun onDestroy() {
        displayManager?.unregisterDisplayListener(displayListener)
        displayManager = null
        restoreOverlayNonFocusable()
        val container = (application as JrsVoiceApp).container
        container.soundEngine.setOverlayRunning(false)
        container.soundEngine.shutdown()
        thumbCache.evictAll()
        rootContainer?.let { view ->
            try {
                windowManager.removeView(view)
            } catch (_: Throwable) {
            }
        }
        rootContainer = null
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "jrs_ff_overlay_channel"
        private const val NOTIFICATION_ID = 7701
        const val ACTION_STOP_OVERLAY = "com.jrs.ffvoice.ACTION_STOP_OVERLAY"
        const val ACTION_STOP_ALL_AUDIO = "com.jrs.ffvoice.ACTION_STOP_ALL_AUDIO"
    }
}
