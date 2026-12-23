package com.example.quietoverlay

import android.app.*
import android.content.Context
import android.content.Intent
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
import java.util.concurrent.atomic.AtomicInteger

/** Global-output AudioEffect proof of concept; device/OEM support varies. */
class CaptureService : Service() {
    companion object {
        private const val CHANNEL = "quiet_overlay_control"
        private const val NOTIFICATION_ID = 71
        private const val QUIET_STEPS = 6
    }

    private val quietStep = AtomicInteger(0)
    private var windowManager: WindowManager? = null
    private var floatingView: LinearLayout? = null
    private var dynamics: DynamicsProcessing? = null
    private var loudness: LoudnessEnhancer? = null
    private var effectStatus = "エフェクト初期化中"

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createNotificationChannel()
        val notification = Notification.Builder(this, CHANNEL)
            .setContentTitle("Quiet Overlay")
            .setContentText("メディア音量を最小段にして、出力を減衰中")
            .setSmallIcon(android.R.drawable.ic_lock_silent_mode)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 26) startForeground(NOTIFICATION_ID, notification)
        if (floatingView == null) {
            quietStep.set(getSharedPreferences("quiet_overlay", MODE_PRIVATE).getInt("quiet_step", 0).coerceIn(0, QUIET_STEPS))
            pinMediaFloor()
            initializeEffect()
            showOverlay()
        }
        return START_NOT_STICKY
    }

    /** Quiet Dial pattern: hardware media stream at its floor; AudioEffect supplies the quieter range. */
    private fun pinMediaFloor() {
        val audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val floor = maxOf(1, audio.getStreamMinVolume(AudioManager.STREAM_MUSIC))
        try { audio.setStreamVolume(AudioManager.STREAM_MUSIC, floor, 0) } catch (_: Exception) { }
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
            setEffectGain(quietStep.get())
            return
        } catch (_: RuntimeException) {
            dynamics?.release()
            dynamics = null
        }
        // Best-effort fallback. Negative gain support depends on the OEM implementation.
        try {
            loudness = LoudnessEnhancer(0).also { it.setTargetGain(0); it.enabled = true }
            effectStatus = "互換エフェクト利用中（端末依存）"
            setEffectGain(quietStep.get())
        } catch (_: RuntimeException) {
            loudness?.release()
            loudness = null
            effectStatus = "この端末では出力エフェクトを利用できません"
        }
    }

    private fun applyQuietStep(step: Int) {
        pinMediaFloor()
        val safeStep = step.coerceIn(0, QUIET_STEPS)
        getSharedPreferences("quiet_overlay", MODE_PRIVATE).edit().putInt("quiet_step", safeStep).apply()
        setEffectGain(safeStep)
    }

    private fun setEffectGain(step: Int) {
        val db = -5f * step.coerceIn(0, QUIET_STEPS) // 0, -5, ... -30 dB below the hardware floor
        try {
            dynamics?.setInputGainAllChannelsTo(db)
            loudness?.setTargetGain((db * 100).toInt()) // LoudnessEnhancer uses millibels
        } catch (_: RuntimeException) {
            effectStatus = "音声エフェクトの制御に失敗しました"
        }
    }

    private fun showOverlay() {
        if (!Settings.canDrawOverlays(this)) { stopSelf(); return }
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val label = TextView(this).apply { textSize = 14f; setTextColor(0xFFFFFFFF.toInt()); setPadding(14, 10, 14, 2) }
        val slider = SeekBar(this).apply {
            max = QUIET_STEPS
            progress = quietStep.get()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    quietStep.set(progress)
                    applyQuietStep(progress)
                    label.text = "${effectStatus} · ${-5 * progress} dB"
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        label.text = "${effectStatus} · ${-5 * quietStep.get()} dB"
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
        try { dynamics?.enabled = false; dynamics?.release() } catch (_: Exception) { }
        try { loudness?.enabled = false; loudness?.release() } catch (_: Exception) { }
        dynamics = null; loudness = null
        try { floatingView?.let { windowManager?.removeView(it) } } catch (_: Exception) { }
        floatingView = null
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE) else stopForeground(true)
        super.onDestroy()
    }
}
