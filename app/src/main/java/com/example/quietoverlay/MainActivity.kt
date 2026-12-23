package com.example.quietoverlay

import android.app.Activity
import android.content.Intent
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
            text = "Quiet Overlay\n\n端末の最小音量を基準に、その下の音量をフローティングダイヤルで調整する試作です。\n\nAndroidの出力音声エフェクトを使用します。メーカーや端末の音声処理によっては利用できない場合があります。"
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
        val intent = Intent(this, CaptureService::class.java)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
        status.text = "コントロールを開始しました。利用可能な音声エフェクトは端末により異なります。"
    }
}
