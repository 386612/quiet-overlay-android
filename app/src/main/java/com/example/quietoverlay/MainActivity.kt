package com.example.quietoverlay

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class MainActivity : Activity() {
    private val notificationRequest = 5201
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(9, 13, 24)
        window.navigationBarColor = Color.rgb(9, 13, 24)
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.rgb(9, 13, 24))
            clipToPadding = false
            isFillViewport = true
        }
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(26), dp(22), dp(30))
        }
        scroll.addView(page, ViewGroup.LayoutParams(-1, -2))

        page.addView(text("音量を、ちょうどよく。", 11f, 0xFF45D5E7.toInt(), true).apply {
            letterSpacing = .14f
        })
        page.addView(text("Quiet Overlay", 31f, 0xFFF6F4FC.toInt(), true).apply {
            setPadding(0, dp(8), 0, dp(2))
        })
        page.addView(text("端末の最低音量より、もっと静かに。", 16f, 0xFFB7B5C9.toInt(), false))
        page.addView(text("他のアプリの上で使える、小さな音量ダイヤル。", 14f, 0xFF85849A.toInt(), false).apply {
            setPadding(0, dp(8), 0, dp(20))
        })

        val previewCard = card().apply { setPadding(dp(18), dp(18), dp(18), dp(16)) }
        previewCard.addView(text("ひとつのダイヤルで、すべての音量を", 11f, 0xFFECEAF5.toInt(), true).apply {
            letterSpacing = .08f
        })
        previewCard.addView(text("オレンジ線が端末の最低音量。その下に6段階の静音域。", 13f, 0xFF9F9DB2.toInt(), false).apply {
            setPadding(0, dp(6), 0, dp(2))
        })
        val previewFrame = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
        }
        val preview = QuietDialView(this, {}, {}, {}, {}, {}).apply {
            isEnabled = false
            update(3, 1, 1, 15, false)
            scaleX = .70f
            scaleY = .70f
        }
        previewFrame.addView(preview, FrameLayout.LayoutParams(dp(112), dp(448), Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        previewCard.addView(previewFrame, LinearLayout.LayoutParams(-1, dp(326)).apply {
            topMargin = dp(10)
        })
        previewCard.addView(text("バーをタップして音量を設定", 12f, 0xFF85849A.toInt(), false).apply {
            gravity = Gravity.CENTER
        })
        page.addView(previewCard, LinearLayout.LayoutParams(-1, -2))

        val steps = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(2), dp(16), dp(2), dp(16))
        }
        listOf("0 dB", "−5", "−10", "−15", "−20", "−25", "−30 dB").forEachIndexed { index, label ->
            val chip = TextView(this).apply {
                text = label
                textSize = if (index == 0 || index == 6) 10f else 9f
                gravity = Gravity.CENTER
                setTextColor(if (index == 0) 0xFFFFA11A.toInt() else if (index == 6) 0xFF38D2E6.toInt() else 0xFFAAA8BB.toInt())
                setPadding(dp(4), dp(6), dp(4), dp(6))
                background = rounded(if (index == 0) 0x1AFFA11A else if (index == 6) 0x1A38D2E6 else 0x181C1C2E, 12, 0)
            }
            steps.addView(chip, LinearLayout.LayoutParams(0, dp(30), 1f).apply {
                if (index > 0) marginStart = dp(3)
            })
        }
        page.addView(steps)

        val statusCard = card().apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(15), dp(13), dp(15), dp(13))
        }
        val statusDot = TextView(this).apply {
            text = "●"
            textSize = 11f
            setTextColor(0xFFFFA11A.toInt())
            setPadding(0, 0, dp(10), 0)
        }
        status = text("開始するにはオーバーレイ表示を許可してください", 13f, 0xFFCBC9D8.toInt(), false)
        statusCard.addView(statusDot)
        statusCard.addView(status, LinearLayout.LayoutParams(0, -2, 1f))
        page.addView(statusCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })

        val start = Button(this).apply {
            text = "音量コントロールを開始"
            textSize = 15f
            isAllCaps = false
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setTextColor(0xFF07131B.toInt())
            background = rounded(0xFF39D2E5, 18, 0)
            minHeight = dp(54)
            setOnClickListener { startControl() }
        }
        page.addView(start, LinearLayout.LayoutParams(-1, dp(54)).apply { bottomMargin = dp(10) })

        val stop = Button(this).apply {
            text = "コントロールを停止"
            textSize = 14f
            isAllCaps = false
            setTextColor(0xFFCBC9D8.toInt())
            background = rounded(0xFF171727, 18, 0xFF39364F)
            minHeight = dp(48)
            setOnClickListener {
                stopService(Intent(this@MainActivity, CaptureService::class.java))
                status.text = "コントロールを停止しました"
            }
        }
        page.addView(stop, LinearLayout.LayoutParams(-1, dp(50)))

        page.addView(text("Android 9以降  ·  root不要  ·  録音なし", 12f, 0xFF77768B.toInt(), false).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(18), 0, 0)
        })
        setContentView(scroll)
    }

    private fun startControl() {
        if (!Settings.canDrawOverlays(this)) {
            status.text = "「他のアプリの上に表示」を許可してください"
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), notificationRequest)
            return
        }
        launchService()
    }

    private fun launchService() {
        val intent = Intent(this, CaptureService::class.java)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
        status.text = "動作中 · ダイヤルの縁をドラッグして移動できます"
    }

    @Deprecated("Minimal notification permission callback")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == notificationRequest) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) launchService()
            else status.text = "常駐動作には通知の許可が必要です"
        }
    }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(0xFF141422, 24, 0xFF343149)
    }

    private fun text(value: String, size: Float, color: Int, bold: Boolean): TextView = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
        typeface = android.graphics.Typeface.create(
            if (bold) "sans-serif-medium" else "sans-serif",
            if (bold) android.graphics.Typeface.NORMAL else android.graphics.Typeface.NORMAL
        )
        includeFontPadding = false
    }

    private fun rounded(fill: Long, radiusDp: Int, stroke: Long): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(radiusDp).toFloat()
        setColor(fill.toInt())
        if (stroke != 0L) setStroke(dp(1), stroke.toInt())
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + .5f).toInt()
}
