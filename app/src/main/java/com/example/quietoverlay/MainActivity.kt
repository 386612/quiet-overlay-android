package com.example.quietoverlay

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {
    private val notificationRequest = 5201
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(28, 36, 28, 36)
            setBackgroundColor(0xFFF5F7FA.toInt())
        }
        root.addView(TextView(this).apply {
            text = "Quiet Overlay\n\n起動時にメディア音量を最小段へ合わせ、Androidの出力音声エフェクトでさらに小さくします。オーバーレイの6段階（最大−30 dB）で調整できます。\n\nパネルの見出しをドラッグして移動。上下左右の端へ寄せると小さなタブに収納され、タップで展開します。「横／縦」でレイアウトを切り替えられます。位置と向きは保存されます。\n\nエフェクト対応は端末に依存します。停止後もメディア音量は最小段のままです。"
            textSize = 17f
            setTextColor(0xFF182230.toInt())
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        status = TextView(this).apply { text = "開始するにはオーバーレイ表示を許可してください"; textSize = 14f; setPadding(0, 20, 0, 20) }
        root.addView(status)
        root.addView(Button(this).apply {
            text = "音量コントロールを開始"
            setOnClickListener { startControl() }
        })
        root.addView(Button(this).apply {
            text = "停止"
            setOnClickListener { stopService(Intent(this@MainActivity, CaptureService::class.java)); status.text = "停止しました" }
        })
        setContentView(root)
    }

    private fun startControl() {
        if (!Settings.canDrawOverlays(this)) {
            status.text = "次の画面で「他のアプリの上に重ねて表示」を許可してください"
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
        status.text = "常駐コントロールを開始しました。音声エフェクトの対応は端末により異なります。"
    }

    @Deprecated("Minimal notification permission callback")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == notificationRequest) launchService()
    }
}
