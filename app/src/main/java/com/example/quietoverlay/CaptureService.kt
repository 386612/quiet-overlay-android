package com.example.quietoverlay

import android.app.*
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.graphics.Point
import android.media.AudioManager
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.LoudnessEnhancer
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import kotlin.math.abs

/** Foreground owner of the global output effect, floating control, and volume-key sync. */
class CaptureService : Service() {
    companion object {
        private const val CHANNEL = "quiet_overlay_control"
        private const val NOTIFICATION_ID = 71
        private const val QUIET_STEPS = 6
        private const val ACTION_STOP = "com.example.quietoverlay.STOP"
        private const val ACTION_VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION"
        private const val EXTRA_STREAM_TYPE = "android.media.EXTRA_VOLUME_STREAM_TYPE"
        private const val EXTRA_STREAM_VALUE = "android.media.EXTRA_VOLUME_STREAM_VALUE"
        private const val EXTRA_PREV_STREAM_VALUE = "android.media.EXTRA_PREV_VOLUME_STREAM_VALUE"
        private const val EDGE_TOP = 1
        private const val EDGE_BOTTOM = 2
        private const val EDGE_LEFT = 3
        private const val EDGE_RIGHT = 4
        private const val PREFS = "quiet_overlay"
    }

    private var quietStep = 0
    private var receiverRegistered = false
    private var windowManager: WindowManager? = null
    private var floatingView: View? = null
    private var windowParams: WindowManager.LayoutParams? = null
    private var label: TextView? = null
    private var slider: SeekBar? = null
    private var dynamics: DynamicsProcessing? = null
    private var loudness: LoudnessEnhancer? = null
    private var effectStatus = "エフェクト初期化中"

    private var horizontalLayout = false
    private var minimized = false
    private var dockEdge = EDGE_TOP
    private var expandedX = 0
    private var expandedY = 0
    private var dragRawX = 0f
    private var dragRawY = 0f
    private var dragStartX = 0
    private var dragStartY = 0
    private var didDrag = false

    private val volumeChangeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != ACTION_VOLUME_CHANGED) return
            if (intent.getIntExtra(EXTRA_STREAM_TYPE, -1) != AudioManager.STREAM_MUSIC) return
            val from = intent.getIntExtra(EXTRA_PREV_STREAM_VALUE, -1)
            val to = intent.getIntExtra(EXTRA_STREAM_VALUE, -1)
            if (from < 0 || to < 0 || from == to) return
            val audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            if (audio.getStreamVolume(AudioManager.STREAM_MUSIC) != to) return
            handleExternalMediaVolumeChange(from, to)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        createNotificationChannel()
        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopAction = PendingIntent.getService(
            this, 1, Intent(this, CaptureService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = Notification.Builder(this, CHANNEL)
            .setContentTitle("Quiet Overlay")
            .setContentText("音量コントロールは動作中")
            .setSmallIcon(android.R.drawable.ic_lock_silent_mode)
            .setContentIntent(openApp)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "停止", stopAction)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        if (floatingView == null) {
            val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
            quietStep = prefs.getInt("quiet_step", 0).coerceIn(0, QUIET_STEPS)
            horizontalLayout = prefs.getBoolean("overlay_horizontal", false)
            minimized = prefs.getBoolean("overlay_minimized", false)
            dockEdge = prefs.getInt("overlay_dock_edge", EDGE_TOP)
            expandedX = dp(prefs.getInt("overlay_x_dp", 16))
            expandedY = dp(prefs.getInt("overlay_y_dp", 120))
            registerVolumeReceiver()
            pinMediaFloor()
            initializeEffect()
            showOverlay()
        }
        return START_NOT_STICKY
    }

    private fun registerVolumeReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter(ACTION_VOLUME_CHANGED)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(volumeChangeReceiver, filter, Context.RECEIVER_EXPORTED)
        else registerReceiver(volumeChangeReceiver, filter)
        receiverRegistered = true
    }

    private fun mediaFloor(): Int {
        val audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return maxOf(1, audio.getStreamMinVolume(AudioManager.STREAM_MUSIC))
    }

    private fun pinMediaFloor() {
        val audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        try { audio.setStreamVolume(AudioManager.STREAM_MUSIC, mediaFloor(), 0) } catch (_: Exception) { }
    }

    /** A single volume-up notch eases one quiet step; a deliberate larger jump wins. */
    private fun handleExternalMediaVolumeChange(from: Int, to: Int) {
        val floor = mediaFloor()
        if (to <= floor || to < from) {
            updateOverlayReadout()
            return
        }
        if (quietStep > 0 && to - from == 1) {
            quietStep = (quietStep - 1).coerceAtLeast(0)
            persistQuietStep()
            setEffectGain(quietStep)
            pinMediaFloor()
            updateOverlayReadout()
            return
        }
        if (quietStep > 0 && to - from > 1) {
            quietStep = 0
            persistQuietStep()
            setEffectGain(0)
            updateOverlayReadout()
        }
    }

    private fun persistQuietStep() {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putInt("quiet_step", quietStep).apply()
    }

    private fun initializeEffect() {
        try {
            val config = DynamicsProcessing.Config.Builder(
                DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                2, false, 0, false, 0, false, 0, false
            ).build()
            dynamics = DynamicsProcessing(0, 0, config).also { it.enabled = true }
            effectStatus = "出力エフェクト利用中"
            setEffectGain(quietStep)
            return
        } catch (_: RuntimeException) {
            dynamics?.release()
            dynamics = null
        }
        try {
            loudness = LoudnessEnhancer(0).also { it.setTargetGain(0); it.enabled = true }
            effectStatus = "互換エフェクト利用中（端末依存）"
            setEffectGain(quietStep)
        } catch (_: RuntimeException) {
            loudness?.release()
            loudness = null
            effectStatus = "この端末では出力エフェクトを利用できません"
        }
    }

    private fun applyQuietStep(step: Int) {
        quietStep = step.coerceIn(0, QUIET_STEPS)
        pinMediaFloor()
        persistQuietStep()
        setEffectGain(quietStep)
    }

    private fun setEffectGain(step: Int) {
        val db = -5f * step.coerceIn(0, QUIET_STEPS)
        try {
            dynamics?.setInputGainAllChannelsTo(db)
            loudness?.setTargetGain((db * 100).toInt())
        } catch (_: RuntimeException) {
            effectStatus = "音声エフェクトの制御に失敗しました"
        }
    }

    private fun updateOverlayReadout() {
        val update = Runnable {
            val expandArrow = when (dockEdge) {
                EDGE_TOP -> "▾"
                EDGE_BOTTOM -> "▴"
                EDGE_LEFT -> "›"
                else -> "‹"
            }
            label?.text = if (minimized && (dockEdge == EDGE_LEFT || dockEdge == EDGE_RIGHT)) "Q\n${-5 * quietStep}\n$expandArrow"
                          else if (minimized) "Quiet · ${-5 * quietStep} dB  $expandArrow"
                          else "$effectStatus · ${-5 * quietStep} dB"
            slider?.progress = quietStep
        }
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) update.run()
        else android.os.Handler(android.os.Looper.getMainLooper()).post(update)
    }

    private fun showOverlay() {
        if (!Settings.canDrawOverlays(this)) { stopSelf(); return }
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        renderOverlay()
    }

    private fun renderOverlay() {
        val wm = windowManager ?: return
        floatingView?.let { try { wm.removeView(it) } catch (_: Exception) { } }
        label = null
        slider = null
        val view = if (minimized) createDockTab() else createExpandedPanel()
        view.measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val params = windowParams ?: WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START }
        params.width = WindowManager.LayoutParams.WRAP_CONTENT
        params.height = WindowManager.LayoutParams.WRAP_CONTENT
        if (minimized) {
            val size = displaySize()
            val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
            when (dockEdge) {
                EDGE_LEFT, EDGE_RIGHT -> {
                    params.x = if (dockEdge == EDGE_LEFT) 0 else (size.x - view.measuredWidth).coerceAtLeast(0)
                    val savedY = prefs.getInt("overlay_dock_y_dp", -1)
                    params.y = if (savedY >= 0) dp(savedY).coerceIn(dp(24), (size.y - view.measuredHeight - dp(24)).coerceAtLeast(dp(24)))
                               else ((size.y - view.measuredHeight) / 2).coerceAtLeast(0)
                }
                else -> {
                    val savedX = prefs.getInt("overlay_dock_x_dp", -1)
                    params.x = if (savedX >= 0) dp(savedX).coerceIn(0, (size.x - view.measuredWidth).coerceAtLeast(0))
                               else ((size.x - view.measuredWidth) / 2).coerceAtLeast(0)
                    params.y = if (dockEdge == EDGE_TOP) dp(36) else (size.y - view.measuredHeight - dp(32)).coerceAtLeast(0)
                }
            }
        } else {
            params.x = expandedX
            params.y = expandedY
            clampPosition(params, view.measuredWidth, view.measuredHeight)
            expandedX = params.x
            expandedY = params.y
        }
        windowParams = params
        floatingView = view
        try {
            wm.addView(view, params)
            updateOverlayReadout()
        } catch (_: Exception) {
            floatingView = null
            stopSelf()
        }
    }

    private fun createExpandedPanel(): View {
        val root = LinearLayout(this).apply {
            orientation = if (horizontalLayout) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            setPadding(dp(8), dp(5), dp(8), dp(5))
            setBackgroundColor(0xE6293442.toInt())
        }
        val heading = TextView(this).apply {
            text = "$effectStatus · ${-5 * quietStep} dB"
            textSize = 13f
            setTextColor(0xFFFFFFFF.toInt())
            setPadding(dp(10), dp(9), dp(10), dp(9))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            contentDescription = "Quiet Overlayをドラッグして移動"
            setOnTouchListener { _, event -> handleExpandedDrag(event) }
        }
        label = heading
        val seek = SeekBar(this).apply {
            max = QUIET_STEPS
            progress = quietStep
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    applyQuietStep(progress)
                    updateOverlayReadout()
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        slider = seek
        val switch = actionText(if (horizontalLayout) "縦" else "横") { toggleLayout() }
        val minimize = actionText("収納") { minimizeToNearestEdge() }
        val close = actionText("閉じる") { stopSelf() }

        if (horizontalLayout) {
            root.addView(heading, LinearLayout.LayoutParams(dp(88), ViewGroupLayout.WRAP_CONTENT))
            root.addView(seek, LinearLayout.LayoutParams(dp(90), dp(44)).apply { gravity = Gravity.CENTER_VERTICAL })
            root.addView(switch, LinearLayout.LayoutParams(dp(32), dp(44)))
            root.addView(minimize, LinearLayout.LayoutParams(dp(36), dp(44)))
            root.addView(close, LinearLayout.LayoutParams(dp(40), dp(44)))
        } else {
            root.addView(heading, LinearLayout.LayoutParams(ViewGroupLayout.MATCH_PARENT, ViewGroupLayout.WRAP_CONTENT))
            root.addView(seek, LinearLayout.LayoutParams(ViewGroupLayout.MATCH_PARENT, dp(42)))
            val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
            actions.addView(switch, LinearLayout.LayoutParams(dp(52), dp(40)))
            actions.addView(minimize, LinearLayout.LayoutParams(dp(64), dp(40)))
            actions.addView(close, LinearLayout.LayoutParams(dp(68), dp(40)))
            root.addView(actions)
        }
        return root
    }

    private object ViewGroupLayout {
        const val MATCH_PARENT = -1
        const val WRAP_CONTENT = -2
    }

    private fun actionText(text: String, action: () -> Unit): TextView = TextView(this).apply {
        this.text = text
        textSize = 12f
        gravity = Gravity.CENTER
        setTextColor(0xFFFFFFFF.toInt())
        setOnClickListener { action() }
    }

    private fun createDockTab(): View = TextView(this).apply {
        val expandArrow = when (dockEdge) {
            EDGE_TOP -> "▾"
            EDGE_BOTTOM -> "▴"
            EDGE_LEFT -> "›"
            else -> "‹"
        }
        val sideDock = dockEdge == EDGE_LEFT || dockEdge == EDGE_RIGHT
        text = if (sideDock) "Q\n${-5 * quietStep}\n$expandArrow" else "Quiet · ${-5 * quietStep} dB  $expandArrow"
        textSize = 13f
        gravity = Gravity.CENTER
        setTextColor(0xFFFFFFFF.toInt())
        if (sideDock) {
            minWidth = dp(52); minHeight = dp(108)
            setPadding(dp(4), dp(10), dp(4), dp(10))
        } else setPadding(dp(16), dp(10), dp(16), dp(10))
        setBackgroundColor(0xF02B4057.toInt())
        contentDescription = if (sideDock) "タップして音量コントロールを展開。上下にドラッグして移動。"
                             else "タップして音量コントロールを展開。左右にドラッグして移動。"
        setOnTouchListener { _, event -> handleDockTabTouch(event) }
    }

    private fun handleExpandedDrag(event: MotionEvent): Boolean {
        val params = windowParams ?: return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragRawX = event.rawX
                dragRawY = event.rawY
                dragStartX = params.x
                dragStartY = params.y
                didDrag = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = (event.rawX - dragRawX).toInt()
                val dy = (event.rawY - dragRawY).toInt()
                if (abs(dx) > dp(4) || abs(dy) > dp(4)) didDrag = true
                params.x = dragStartX + dx
                params.y = dragStartY + dy
                val view = floatingView ?: return true
                clampPosition(params, view.width, view.height)
                try { windowManager?.updateViewLayout(view, params) } catch (_: Exception) { }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (didDrag) finishExpandedDrag()
                return true
            }
        }
        return true
    }

    private fun finishExpandedDrag() {
        val params = windowParams ?: return
        val size = displaySize()
        val viewWidth = floatingView?.width ?: dp(200)
        val viewHeight = floatingView?.height ?: dp(180)
        val threshold = dp(56)
        when {
            params.x <= threshold -> minimizeAt(EDGE_LEFT)
            params.x + viewWidth >= size.x - threshold -> minimizeAt(EDGE_RIGHT)
            params.y <= threshold -> minimizeAt(EDGE_TOP)
            params.y + viewHeight >= size.y - threshold -> minimizeAt(EDGE_BOTTOM)
            else -> {
                expandedX = params.x
                expandedY = params.y
                saveExpandedPosition()
            }
        }
    }

    private fun handleDockTabTouch(event: MotionEvent): Boolean {
        val params = windowParams ?: return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragRawX = event.rawX
                dragRawY = event.rawY
                dragStartX = params.x
                dragStartY = params.y
                didDrag = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = (event.rawX - dragRawX).toInt()
                val dy = (event.rawY - dragRawY).toInt()
                val sideDock = dockEdge == EDGE_LEFT || dockEdge == EDGE_RIGHT
                val axisMovement = if (sideDock) abs(dy) > dp(5) else abs(dx) > dp(5)
                if (axisMovement) didDrag = true
                if (didDrag) {
                    val size = displaySize()
                    val view = floatingView
                    if (sideDock) {
                        val height = view?.height ?: dp(108)
                        params.y = (dragStartY + dy).coerceIn(dp(24), (size.y - height - dp(24)).coerceAtLeast(dp(24)))
                    } else {
                        val width = view?.width ?: dp(140)
                        params.x = (dragStartX + dx).coerceIn(0, (size.x - width).coerceAtLeast(0))
                    }
                    try { if (view != null) windowManager?.updateViewLayout(view, params) } catch (_: Exception) { }
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (!didDrag) expandFromDock()
                else saveDockPosition()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                if (didDrag) saveDockPosition()
                return true
            }
        }
        return true
    }

    private fun minimizeToNearestEdge() {
        val params = windowParams ?: return
        val size = displaySize()
        val view = floatingView
        val width = view?.width ?: dp(200)
        val height = view?.height ?: dp(180)
        val nearest = listOf(
            EDGE_LEFT to params.x,
            EDGE_RIGHT to (size.x - params.x - width),
            EDGE_TOP to params.y,
            EDGE_BOTTOM to (size.y - params.y - height)
        ).minByOrNull { it.second }?.first ?: EDGE_TOP
        minimizeAt(nearest)
    }

    private fun minimizeAt(edge: Int) {
        val params = windowParams ?: return
        dockEdge = edge
        val size = displaySize()
        expandedX = when (edge) {
            EDGE_LEFT -> dp(72)
            EDGE_RIGHT -> (size.x - dp(340)).coerceAtLeast(dp(24))
            else -> params.x
        }
        expandedY = when (edge) {
            EDGE_TOP -> dp(72)
            EDGE_BOTTOM -> (size.y - dp(260)).coerceAtLeast(dp(32))
            else -> params.y
        }
        minimized = true
        saveExpandedPosition()
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putBoolean("overlay_minimized", true)
            .putInt("overlay_dock_edge", dockEdge)
            .apply {
                val density = resources.displayMetrics.density
                if (edge == EDGE_LEFT || edge == EDGE_RIGHT) {
                    putInt("overlay_dock_y_dp", (params.y / density).toInt())
                } else {
                    putInt("overlay_dock_x_dp", -1)
                }
            }
            .apply()
        renderOverlay()
    }

    private fun expandFromDock() {
        minimized = false
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("overlay_minimized", false).apply()
        renderOverlay()
    }

    private fun toggleLayout() {
        horizontalLayout = !horizontalLayout
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("overlay_horizontal", horizontalLayout).apply()
        renderOverlay()
    }

    private fun saveExpandedPosition() {
        val density = resources.displayMetrics.density
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putInt("overlay_x_dp", (expandedX / density).toInt())
            .putInt("overlay_y_dp", (expandedY / density).toInt())
            .apply()
    }

    private fun saveDockPosition() {
        val density = resources.displayMetrics.density
        val params = windowParams
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putInt("overlay_dock_x_dp", ((params?.x ?: 0) / density).toInt())
            .putInt("overlay_dock_y_dp", ((params?.y ?: 0) / density).toInt())
            .putInt("overlay_dock_edge", dockEdge)
            .putBoolean("overlay_minimized", true)
            .apply()
    }

    private fun clampPosition(params: WindowManager.LayoutParams, width: Int, height: Int) {
        val size = displaySize()
        params.x = params.x.coerceIn(0, (size.x - width.coerceAtLeast(dp(80))).coerceAtLeast(0))
        params.y = params.y.coerceIn(dp(24), (size.y - height.coerceAtLeast(dp(80)) - dp(24)).coerceAtLeast(dp(24)))
    }

    @Suppress("DEPRECATION")
    private fun displaySize(): Point {
        val point = Point()
        windowManager?.defaultDisplay?.getRealSize(point)
        if (point.x <= 0 || point.y <= 0) {
            point.x = resources.displayMetrics.widthPixels
            point.y = resources.displayMetrics.heightPixels
        }
        return point
    }

    private fun overlayType(): Int = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(CHANNEL, "Quiet Overlay", NotificationManager.IMPORTANCE_LOW)
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        if (receiverRegistered) {
            try { unregisterReceiver(volumeChangeReceiver) } catch (_: Exception) { }
            receiverRegistered = false
        }
        try { dynamics?.enabled = false; dynamics?.release() } catch (_: Exception) { }
        try { loudness?.enabled = false; loudness?.release() } catch (_: Exception) { }
        dynamics = null; loudness = null
        try { floatingView?.let { windowManager?.removeView(it) } } catch (_: Exception) { }
        floatingView = null; label = null; slider = null
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE) else stopForeground(true)
        super.onDestroy()
    }

}
