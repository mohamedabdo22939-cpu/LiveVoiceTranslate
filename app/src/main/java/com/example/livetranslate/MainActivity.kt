package com.example.livetranslate

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var projectionManager: MediaProjectionManager

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val serviceIntent = Intent(this, TranslationService::class.java).apply {
                putExtra("RESULT_CODE", result.resultCode)
                putExtra("DATA", result.data)
            }
            ContextCompat.startForegroundService(this, serviceIntent)
            Toast.makeText(this, "تم تشغيل الترجمة الفورية! افتح البث المباشر الآن", Toast.LENGTH_LONG).show()
            moveTaskToBack(true)
        } else {
            Toast.makeText(this, "يجب الموافقة على التقاط صوت الشاشة للعمل", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(48, 48, 48, 48)
        }

        val titleText = TextView(this).apply {
            text = "مترجم الصوت الداخلي الفوري"
            textSize = 22f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 48)
        }

        val startButton = Button(this).apply {
            text = "تشغيل الترجمة العائمة"
            textSize = 18f
            setPadding(32, 24, 32, 24)
            setOnClickListener { checkPermissionsAndStart() }
        }

        val stopButton = Button(this).apply {
            text = "إيقاف الترجمة"
            textSize = 16f
            setPadding(32, 24, 32, 24)
            setOnClickListener {
                stopService(Intent(this@MainActivity, TranslationService::class.java))
                Toast.makeText(this@MainActivity, "تم إيقاف الترجمة", Toast.LENGTH_SHORT).show()
            }
        }

        layout.addView(titleText)
        layout.addView(startButton)
        layout.addView(stopButton)
        setContentView(layout)

        projectionManager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
    }

    private fun checkPermissionsAndStart() {
        // 1. طلب إذن الظهور فوق التطبيقات
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "يرجى تفعيل إذن الظهور فوق التطبيقات أولاً", Toast.LENGTH_LONG).show()
            val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            startActivity(intent)
            return
        }

        // 2. طلب إذن الميكروفون والإشعارات (مطلوب تقنياً لالتقاط الصوت الداخلي في أندرويد)
        val permissions = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        val missingPermissions = permissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (missingPermissions.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missingPermissions.toTypedArray(), 100)
            return
        }

        // 3. بدء التقاط صوت النظام الداخلي
        screenCaptureLauncher.launch(projectionManager.createScreenCaptureIntent())
    }
}
