package com.example.quietoverlay

import android.app.*
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.media.*
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class CaptureService : Service() {
    companion object {
        const val EXTRA_RESULT_CODE = "projection_code"
        const val EXTRA_RESULT_DATA = "projection_data"
        private const val CHANNEL = "quiet_overlay_capture"
        private const val NOTIFICATION_ID = 71
    }

    private val running = AtomicBoolean(false)
    private val gainPercent = AtomicInteger(25)
    private var projection: MediaProjection? = null
    private var windowManager: WindowManager? = null
    private var floatingView: LinearLayout? = null
    private var audioRecord: AudioRecord? = null
    private var audioTrack: AudioTrack? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) { stopSelf(); return START_NOT_STICKY }
        createNotificationChannel()
        val notification = Notification.Builder(this, CHANNEL)
            .setContentTitle("Quiet Overlay")
            .setContentText("対応するアプリの音声を減衰中")
            .setSmallIcon(android.R.drawable.ic_lock_silent_mode)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        else startForeground(NOTIFICATION_ID, notification)

        if (projection == null) {
            val code = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            val data = getProjectionIntent(intent)
            if (code != Activity.RESULT_OK || data == null) { stopSelf(); return START_NOT_STICKY }
            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection = manager.getMediaProjection(code, data)
            projection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { stopSelf() }
            }, null)
            showOverlay()
            startAudioPipeline()
        }
        return START_NOT_STICKY
    }

    private fun startAudioPipeline() {
        val p = projection ?: return
        val sampleRate = 48000
        val channelMask = android.media.AudioFormat.CHANNEL_IN_STEREO
        val outMask = android.media.AudioFormat.CHANNEL_OUT_STEREO
        val encoding = android.media.AudioFormat.ENCODING_PCM_16BIT
        val minBuffer = AudioRecord.getMinBufferSize(sampleRate, channelMask, encoding)
        if (minBuffer <= 0) { stopSelf(); return }
        val config = AudioPlaybackCaptureConfiguration.Builder(p)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .excludeUid(applicationInfo.uid)
            .build()
        val inputFormat = android.media.AudioFormat.Builder().setSampleRate(sampleRate).setChannelMask(channelMask).setEncoding(encoding).build()
        val outputFormat = android.media.AudioFormat.Builder().setSampleRate(sampleRate).setChannelMask(outMask).setEncoding(encoding).build()
        try {
            audioRecord = AudioRecord.Builder().setAudioFormat(inputFormat).setBufferSizeInBytes(minBuffer * 2).setAudioPlaybackCaptureConfig(config).build()
            val outBuffer = AudioTrack.getMinBufferSize(sampleRate, outMask, encoding).coerceAtLeast(minBuffer)
            audioTrack = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(outputFormat).setBufferSizeInBytes(outBuffer * 2).setTransferMode(AudioTrack.MODE_STREAM).build()
            audioRecord?.startRecording()
            audioTrack?.play()
            running.set(true)
            thread(name = "quiet-audio-loop") {
                val data = ShortArray((minBuffer / 2).coerceAtLeast(1024))
                while (running.get()) {
                    val n = try { audioRecord?.read(data, 0, data.size) ?: -1 } catch (_: Exception) { -1 }
                    if (n > 0) {
                        val gain = gainPercent.get() / 100f
                        for (i in 0 until n) data[i] = (data[i] * gain).toInt().toShort()
                        try { audioTrack?.write(data, 0, n) } catch (_: Exception) { }
                    } else if (n < 0) break
                }
                stopSelf()
            }
        } catch (_: Exception) { stopSelf() }
    }

    private fun showOverlay() {
        if (!Settings.canDrawOverlays(this)) { stopSelf(); return }
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val label = TextView(this).apply { text = "Quiet Overlay · 25%"; textSize = 14f; setTextColor(0xFFFFFFFF.toInt()); setPadding(14, 10, 14, 2) }
        val slider = SeekBar(this).apply {
            max = 100; progress = gainPercent.get()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    gainPercent.set(progress); label.text = "Quiet Overlay · ${progress}%"
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        val stop = TextView(this).apply {
            text = "停止"; textSize = 13f; setTextColor(0xFFFFFFFF.toInt()); setPadding(14, 8, 14, 10)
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
            val channel = NotificationChannel(CHANNEL, "Quiet Overlay audio", NotificationManager.IMPORTANCE_LOW)
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
        }
    }

    @Suppress("DEPRECATION")
    private fun getProjectionIntent(intent: Intent): Intent? =
        if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        else intent.getParcelableExtra(EXTRA_RESULT_DATA)

    override fun onDestroy() {
        running.set(false)
        try { audioRecord?.stop() } catch (_: Exception) { }
        try { audioTrack?.pause(); audioTrack?.flush(); audioTrack?.stop() } catch (_: Exception) { }
        audioRecord?.release(); audioTrack?.release()
        try { floatingView?.let { windowManager?.removeView(it) } } catch (_: Exception) { }
        try { projection?.stop() } catch (_: Exception) { }
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
