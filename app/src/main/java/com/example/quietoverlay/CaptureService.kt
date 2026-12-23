package com.example.quietoverlay

import android.app.*
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.media.AudioManager
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.LoudnessEnhancer
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView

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
    }

    private var quietStep = 0
    private var receiverRegistered = false
    private var windowManager: WindowManager? = null
    private var floatingView: LinearLayout? = null
    private var label: TextView? = null
    private var slider: SeekBar? = null
    private var dynamics: DynamicsProcessing? = null
    private var loudness: LoudnessEnhancer? = null
    private var effectStatus = "エフェクト初期化中"

    private val volumeChangeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != ACTION_VOLUME_CHANGED) return
            if (intent.getIntExtra(EXTRA_STREAM_TYPE, -1) != AudioManager.STREAM_MUSIC) return
            val from = intent.getIntExtra(EXTRA_PREV_STREAM_VALUE, -1)
            val to = intent.getIntExtra(EXTRA_STREAM_VALUE, -1)
            if (from < 0 || to < 0 || from == to) return
            val audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            if (audio.getStreamVolume(AudioManager.STREAM_MUSIC) != to) return // stale/self-generated event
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
            quietStep = getSharedPreferences("quiet_overlay", MODE_PRIVATE).getInt("quiet_step", 0).coerceIn(0, QUIET_STEPS)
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

    /** Quiet Dial pattern: hardware media stream at its floor; AudioEffect supplies quieter steps. */
    private fun mediaFloor(): Int {
        val audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return maxOf(1, audio.getStreamMinVolume(AudioManager.STREAM_MUSIC))
    }

    private fun pinMediaFloor() {
        val audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        try { audio.setStreamVolume(AudioManager.STREAM_MUSIC, mediaFloor(), 0) } catch (_: Exception) { }
    }

    /** One volume-up notch eases one quiet step. Larger upward changes are treated as an explicit
     * system-slider choice and are allowed through, with attenuation cleared to avoid a surprise. */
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
            // A deliberate jump in the system panel wins over the quiet-zone hold.
            quietStep = 0
            persistQuietStep()
            setEffectGain(0)
            updateOverlayReadout()
        }
    }

    private fun persistQuietStep() {
        getSharedPreferences("quiet_overlay", MODE_PRIVATE).edit().putInt("quiet_step", quietStep).apply()
    }

    private fun initializeEffect() {
        // Android's global output-mix session is 0. Some OEM audio stacks reject this effect.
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
        // Best-effort fallback. Negative gain support depends on the OEM implementation.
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
            label?.text = "$effectStatus · ${-5 * quietStep} dB"
            slider?.progress = quietStep
        }
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) update.run()
        else android.os.Handler(android.os.Looper.getMainLooper()).post(update)
    }

    private fun showOverlay() {
        if (!Settings.canDrawOverlays(this)) { stopSelf(); return }
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        label = TextView(this).apply { textSize = 14f; setTextColor(0xFFFFFFFF.toInt()); setPadding(14, 10, 14, 2) }
        slider = SeekBar(this).apply {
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
        updateOverlayReadout()
        val stop = TextView(this).apply {
            text = "閉じる"; textSize = 13f; setTextColor(0xFFFFFFFF.toInt()); setPadding(14, 8, 14, 10)
            setOnClickListener { stopSelf() }
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(8, 4, 8, 4); setBackgroundColor(0xE6293442.toInt())
            addView(label); addView(slider); addView(stop)
        }
        val type = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE
        val params = WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.END; x = 12; y = 140 }
        try { windowManager?.addView(box, params); floatingView = box } catch (_: Exception) { stopSelf() }
    }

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
