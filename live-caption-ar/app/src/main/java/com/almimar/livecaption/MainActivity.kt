package com.almimar.livecaption

import android.Manifest
import android.content.Intent
import android.media.projection.MediaProjectionManager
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
    private val projectionRequestCode = 42
    private var pendingStart = false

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
            text = "التقاط صوت التطبيقات يحتاج موافقتك من أندرويد. بعض التطبيقات والمحتويات المحمية تمنع الالتقاط."
            textSize = 16f
            setTextColor(0xFFD7E0E5.toInt())
            setPadding(0, 24, 0, 24)
        }
        val start = Button(this).apply { text = "تشغيل التقاط الصوت الداخلي" }
        val stop = Button(this).apply { text = "إيقاف الترجمة" }
        root.addView(title); root.addView(info); root.addView(start); root.addView(stop)
        setContentView(root)
        start.setOnClickListener { requestAndStart() }
        stop.setOnClickListener { stopService(Intent(this, CaptionService::class.java)) }
    }

    private fun requestAndStart() {
        pendingStart = true
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), requestCode)
            return
        }
        continueToProjectionConsent()
    }

    private fun continueToProjectionConsent() {
        if (!Settings.canDrawOverlays(this)) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            Toast.makeText(this, "فعّل الظهور فوق التطبيقات ثم اضغط تشغيل مرة أخرى", Toast.LENGTH_LONG).show()
            pendingStart = false
            return
        }
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(manager.createScreenCaptureIntent(), projectionRequestCode)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, results)
        if (requestCode != this.requestCode) return
        if (results.isEmpty() || results[0] != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            pendingStart = false
            Toast.makeText(this, "يجب السماح بإذن الصوت", Toast.LENGTH_LONG).show()
            return
        }
        if (pendingStart) continueToProjectionConsent()
    }

    @Deprecated("Uses the MediaProjection consent result required by Android")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != projectionRequestCode) return
        pendingStart = false
        if (resultCode != RESULT_OK || data == null) {
            Toast.makeText(this, "لم تتم الموافقة على التقاط الشاشة والصوت", Toast.LENGTH_LONG).show()
            return
        }
        val serviceIntent = Intent(this, CaptionService::class.java).apply {
            putExtra(CaptionService.EXTRA_PROJECTION_RESULT, resultCode)
            putExtra(CaptionService.EXTRA_PROJECTION_DATA, data)
        }
        ContextCompat.startForegroundService(this, serviceIntent)
    }
}
