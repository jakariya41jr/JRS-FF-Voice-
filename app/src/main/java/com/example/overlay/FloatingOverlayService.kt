package com.example.overlay

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.example.JrsVoiceApp
import com.example.MainActivity
import com.example.R
import com.example.audio.AudioRouteState
import com.example.data.db.SoundCardEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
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
    private var showPinnedTab = true

    private var statusLabel: TextView? = null
    private var myVoiceBtn: TextView? = null
    private var pinnedTabBtn: TextView? = null
    private var allTabBtn: TextView? = null
    private var soundGrid: GridLayout? = null

    private var latestCards: List<SoundCardEntity> = emptyList()
    private var latestPlayingId: Long? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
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
        if (!container.rootChecker.isRootGranted) {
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

        if (rootContainer == null) {
            attachOverlayWindow()
            observeOverlayState()
        }
        return START_STICKY
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    @SuppressLint("ClickableViewAccessibility")
    private fun attachOverlayWindow() {
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        val root = FrameLayout(this)

        // 1. Minimized Floating Bubble (Draggable edge icon)
        val bubble = TextView(this).apply {
            text = "JRS"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            paint.isFakeBoldText = true
            setTextColor(Color.parseColor("#9AA4B2"))
            layoutParams = FrameLayout.LayoutParams(dp(54), dp(54))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#1E242B"))
                setStroke(dp(2), Color.parseColor("#9AA4B2"))
            }
        }
        bubbleView = bubble

        // 2. Expanded Compact Panel
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(10), dp(10), dp(10), dp(10))
            layoutParams = FrameLayout.LayoutParams(dp(286), FrameLayout.LayoutParams.WRAP_CONTENT)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F21E242B"))
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), Color.parseColor("#333B46"))
            }
        }
        expandedPanel = panel

        // Header row: Drag handle, active sound/status label, Minimize button, Close button
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), 0, dp(2), dp(8))
        }

        val dragHandle = TextView(this).apply {
            text = "⋮⋮"
            setTextColor(Color.parseColor("#9AA4B2"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            paint.isFakeBoldText = true
            setPadding(dp(6), dp(4), dp(8), dp(4))
        }

        val statusTv = TextView(this).apply {
            text = "Mic Blocked"
            setTextColor(Color.parseColor("#9AA4B2"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            paint.isFakeBoldText = true
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        statusLabel = statusTv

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
            setOnClickListener {
                setExpandedMode(false)
            }
        }

        val closeSpacer = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(6), dp(1))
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
            setOnClickListener {
                (application as JrsVoiceApp).container.soundEngine.stopAll()
                stopSelf()
            }
        }

        headerRow.addView(dragHandle)
        headerRow.addView(statusTv)
        headerRow.addView(minimizeBtn)
        headerRow.addView(closeSpacer)
        headerRow.addView(closeBtn)

        // Voice & Stop row: Prominent "My Voice" toggle button + "Stop" button
        val voiceStopRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(8))
        }

        val voiceToggle = TextView(this).apply {
            text = "My Voice: OFF"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            paint.isFakeBoldText = true
            setTextColor(Color.parseColor("#9AA4B2"))
            setPadding(dp(10), dp(10), dp(10), dp(10))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.35f)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#262B33"))
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), Color.parseColor("#333B46"))
            }
            setOnClickListener {
                (application as JrsVoiceApp).container.soundEngine.toggleMyVoice()
            }
        }
        myVoiceBtn = voiceToggle

        val rowGap = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(8), dp(1))
        }

        val stopBtn = TextView(this).apply {
            text = "STOP"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            paint.isFakeBoldText = true
            setTextColor(Color.WHITE)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.85f)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#EF4444"))
                cornerRadius = dp(12).toFloat()
            }
            setOnClickListener {
                (application as JrsVoiceApp).container.soundEngine.stopAll()
            }
        }

        voiceStopRow.addView(voiceToggle)
        voiceStopRow.addView(rowGap)
        voiceStopRow.addView(stopBtn)

        // Tab Row: Pinned vs All Sounds
        val tabRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(8))
        }

        val pinnedTab = TextView(this).apply {
            text = "Pinned"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            paint.isFakeBoldText = true
            setPadding(dp(8), dp(7), dp(8), dp(7))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                showPinnedTab = true
                updateTabAppearance()
                renderSoundGrid()
            }
        }
        pinnedTabBtn = pinnedTab

        val tabSpacer = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(6), dp(1))
        }

        val allTab = TextView(this).apply {
            text = "All Sounds"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            paint.isFakeBoldText = true
            setPadding(dp(8), dp(7), dp(8), dp(7))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                showPinnedTab = false
                updateTabAppearance()
                renderSoundGrid()
            }
        }
        allTabBtn = allTab

        tabRow.addView(pinnedTab)
        tabRow.addView(tabSpacer)
        tabRow.addView(allTab)

        // Quick Sound Grid inside ScrollView
        val gridScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(176)
            )
            isVerticalScrollBarEnabled = false
        }
        val grid = GridLayout(this).apply {
            columnCount = 2
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        }
        soundGrid = grid
        gridScroll.addView(grid)

        panel.addView(headerRow)
        panel.addView(voiceStopRow)
        panel.addView(tabRow)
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
            x = dp(18)
            y = dp(180)
        }

        var startX = 0
        var startY = 0
        var downRawX = 0f
        var downRawY = 0f
        var moved = false

        bubble.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    downRawX = event.rawX
                    downRawY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downRawX).toInt()
                    val dy = (event.rawY - downRawY).toInt()
                    if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                        moved = true
                    }
                    params.x = startX + dx
                    params.y = startY + dy
                    windowManager.updateViewLayout(root, params)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        setExpandedMode(true)
                    }
                    true
                }
                else -> false
            }
        }

        headerRow.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    downRawX = event.rawX
                    downRawY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = startX + (event.rawX - downRawX).toInt()
                    params.y = startY + (event.rawY - downRawY).toInt()
                    windowManager.updateViewLayout(root, params)
                    true
                }
                else -> false
            }
        }

        rootContainer = root
        layoutParams = params
        updateTabAppearance()
        windowManager.addView(root, params)
    }

    private fun setExpandedMode(expanded: Boolean) {
        isExpanded = expanded
        bubbleView?.visibility = if (expanded) View.GONE else View.VISIBLE
        expandedPanel?.visibility = if (expanded) View.VISIBLE else View.GONE
        val root = rootContainer
        val params = layoutParams
        if (root != null && params != null) {
            windowManager.updateViewLayout(root, params)
        }
    }

    private fun observeOverlayState() {
        val container = (application as JrsVoiceApp).container
        val engine = container.soundEngine

        scope.launch {
            combine(
                container.repository.cards,
                engine.playingCardId,
                engine.playingCardTitle,
                engine.myVoiceEnabled,
                engine.routeState
            ) { cards, playingId, playingTitle, myVoice, routeState ->
                OverlaySnapshot(cards, playingId, playingTitle, myVoice, routeState)
            }.collect { snap ->
                latestCards = snap.cards
                latestPlayingId = snap.playingId

                updateBubbleAndHeader(snap.routeState, snap.playingTitle, snap.myVoice)
                renderSoundGrid()
            }
        }
    }

    private data class OverlaySnapshot(
        val cards: List<SoundCardEntity>,
        val playingId: Long?,
        val playingTitle: String?,
        val myVoice: Boolean,
        val routeState: AudioRouteState
    )

    private fun updateBubbleAndHeader(
        routeState: AudioRouteState,
        playingTitle: String?,
        myVoice: Boolean
    ) {
        val bubble = bubbleView
        val statusTv = statusLabel
        val voiceBtn = myVoiceBtn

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
                    text = "Playing: ${playingTitle ?: "Audio"}"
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
                    text = "My Voice ON"
                    setTextColor(Color.parseColor("#00E5FF"))
                }
            }
            AudioRouteState.IDLE_MIC_BLOCKED -> {
                bubble?.apply {
                    text = "JRS"
                    setTextColor(Color.parseColor("#9AA4B2"))
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.parseColor("#1E242B"))
                        setStroke(dp(2), Color.parseColor("#9AA4B2"))
                    }
                }
                statusTv?.apply {
                    text = "Mic Blocked"
                    setTextColor(Color.parseColor("#9AA4B2"))
                }
            }
        }

        voiceBtn?.apply {
            text = if (myVoice) "My Voice: ON" else "My Voice: OFF"
            setTextColor(
                if (myVoice) Color.parseColor("#061318") else Color.parseColor("#9AA4B2")
            )
            background = GradientDrawable().apply {
                setColor(
                    if (myVoice) Color.parseColor("#00E5FF") else Color.parseColor("#262B33")
                )
                cornerRadius = dp(12).toFloat()
                setStroke(
                    dp(1),
                    if (myVoice) Color.parseColor("#10B981") else Color.parseColor("#333B46")
                )
            }
        }
    }

    private fun updateTabAppearance() {
        pinnedTabBtn?.apply {
            setTextColor(if (showPinnedTab) Color.parseColor("#061318") else Color.parseColor("#9AA4B2"))
            background = GradientDrawable().apply {
                setColor(if (showPinnedTab) Color.parseColor("#00E5FF") else Color.parseColor("#262B33"))
                cornerRadius = dp(10).toFloat()
            }
        }
        allTabBtn?.apply {
            setTextColor(if (!showPinnedTab) Color.parseColor("#061318") else Color.parseColor("#9AA4B2"))
            background = GradientDrawable().apply {
                setColor(if (!showPinnedTab) Color.parseColor("#00E5FF") else Color.parseColor("#262B33"))
                cornerRadius = dp(10).toFloat()
            }
        }
    }

    private fun renderSoundGrid() {
        val grid = soundGrid ?: return
        grid.removeAllViews()

        val list = if (showPinnedTab) {
            latestCards.filter { it.isPinned }
        } else {
            latestCards
        }

        if (list.isEmpty()) {
            val emptyTv = TextView(this).apply {
                text = if (showPinnedTab) "No pinned sounds" else "No sounds loaded"
                setTextColor(Color.parseColor("#9AA4B2"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(18), dp(8), dp(18))
                layoutParams = GridLayout.LayoutParams().apply {
                    columnSpec = GridLayout.spec(0, 2, 1f)
                    width = GridLayout.LayoutParams.MATCH_PARENT
                }
            }
            grid.addView(emptyTv)
            return
        }

        val engine = (application as JrsVoiceApp).container.soundEngine
        list.forEachIndexed { index, card ->
            val isPlaying = card.id == latestPlayingId
            val col = index % 2
            val btn = TextView(this).apply {
                text = if (isPlaying) "▶ ${card.title}" else card.title
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                paint.isFakeBoldText = true
                setTextColor(if (isPlaying) Color.WHITE else Color.parseColor("#F8FAFC"))
                minimumHeight = dp(52)
                setPadding(dp(8), dp(8), dp(8), dp(8))

                val baseBg = GradientDrawable().apply {
                    setColor(
                        if (isPlaying) Color.parseColor("#8B5CF6")
                        else Color.parseColor("#262B33")
                    )
                    cornerRadius = dp(12).toFloat()
                    setStroke(
                        dp(1),
                        if (isPlaying) Color.parseColor("#F59E0B") else Color.parseColor("#333B46")
                    )
                }

                // Subtle thumbnail tint layer if cover image exists
                val thumbPath = card.thumbnailPath
                if (!thumbPath.isNullOrBlank() && File(thumbPath).exists()) {
                    val bmp = runCatching { BitmapFactory.decodeFile(thumbPath) }.getOrNull()
                    if (bmp != null) {
                        val imgDrawable = BitmapDrawable(resources, bmp).apply {
                            alpha = if (isPlaying) 75 else 55
                        }
                        background = LayerDrawable(arrayOf(baseBg, imgDrawable))
                    } else {
                        background = baseBg
                    }
                } else {
                    background = baseBg
                }

                layoutParams = GridLayout.LayoutParams().apply {
                    width = 0
                    columnSpec = GridLayout.spec(col, 1f)
                    setMargins(
                        if (col == 0) 0 else dp(4),
                        0,
                        if (col == 1) 0 else dp(4),
                        dp(8)
                    )
                }
                setOnClickListener {
                    engine.playOrStopCard(card)
                }
            }
            grid.addView(btn)
        }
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
        val container = (application as JrsVoiceApp).container
        container.soundEngine.setOverlayRunning(false)
        container.soundEngine.stopAll()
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
