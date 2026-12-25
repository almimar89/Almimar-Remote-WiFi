package com.almimar.livecaption

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {
    private val requestCode = 41
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 48, 28, 28)
            setBackgroundColor(0xFF101820.toInt())
        }
        val title = TextView(this).apply {
            text = "المعمار | ترجمة مباشرة"
            textSize = 25f
            setTextColor(0xFFFFFFFF.toInt())
        }
        val info = TextView(this).apply {
            text = "اكتشاف لغة الكلام تلقائياً وترجمتها إلى العربية في نافذة عائمة. يعتمد الدعم على محرك التعرّف ونماذج اللغات المتاحة."
            textSize = 16f
            setTextColor(0xFFD7E0E5.toInt())
            setPadding(0, 24, 0, 24)
        }
        val start = Button(this).apply { text = "تشغيل الترجمة العائمة" }
        val stop = Button(this).apply { text = "إيقاف الترجمة" }
        root.addView(title); root.addView(info); root.addView(start); root.addView(stop)
        setContentView(root)
        start.setOnClickListener { requestAndStart() }
        stop.setOnClickListener { stopService(Intent(this, CaptionService::class.java)) }
    }

    private fun requestAndStart() {
        ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), requestCode)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, results)
        if (requestCode != this.requestCode) return
        if (results.isEmpty() || results[0] != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "يجب السماح باستخدام الميكروفون", Toast.LENGTH_LONG).show()
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            Toast.makeText(this, "فعّل الظهور فوق التطبيقات ثم ارجع واضغط تشغيل", Toast.LENGTH_LONG).show()
            return
        }
        ContextCompat.startForegroundService(this, Intent(this, CaptionService::class.java))
    }
}
