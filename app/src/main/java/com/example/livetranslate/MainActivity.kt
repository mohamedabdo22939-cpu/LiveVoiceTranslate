package com.example.livetranslate

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var projectionManager: MediaProjectionManager
    private lateinit var statusBadge: TextView
    private lateinit var langButton: Button
    private var selectedIndex = 0

    private val languages = listOf(
        "كشف تلقائي لأي لغة (Auto)" to "auto",
        "الإنجليزية (English)" to "en",
        "الفرنسية (French)" to "fr",
        "الإسبانية (Spanish)" to "es",
        "التركية (Turkish)" to "tr",
        "الألمانية (German)" to "de",
        "الروسية (Russian)" to "ru"
    )

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val selectedLangCode = languages[selectedIndex].second
            val serviceIntent = Intent(this, TranslationService::class.java).apply {
                putExtra("RESULT_CODE", result.resultCode)
                putExtra("DATA", result.data)
                putExtra("SOURCE_LANG", selectedLangCode)
            }
            ContextCompat.startForegroundService(this, serviceIntent)
            statusBadge.text = "● الترجمة نشطة الآن"
            statusBadge.setTextColor(Color.parseColor("#4ADE80"))
            Toast.makeText(this, "تم التشغيل! افتح تطبيق اللايف الآن", Toast.LENGTH_LONG).show()
            moveTaskToBack(true)
        } else {
            Toast.makeText(this, "تم إلغاء إذن التقاط الصوت", Toast.LENGTH_SHORT).show()
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            projectionManager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager

            val rootLayout = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setBackgroundColor(Color.parseColor("#0F172A"))
                setPadding(56, 100, 56, 60)
            }

            statusBadge = TextView(this).apply {
                text = "● جاهز للتشغيل"
                textSize = 14f
                setTextColor(Color.parseColor("#38BDF8"))
                setPadding(36, 14, 36, 14)
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#1E293B"))
                    cornerRadius = 50f
                }
            }

            val titleText = TextView(this).apply {
                text = "مترجم البث المباشر"
                textSize = 28f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                setPadding(0, 48, 0, 12)
            }

            val subtitleText = TextView(this).apply {
                text = "ترجمة فورية للصوت الداخلي إلى العربية فوق جميع التطبيقات"
                textSize = 14f
                setTextColor(Color.parseColor("#94A3B8"))
                gravity = Gravity.CENTER
                setPadding(0, 0, 0, 64)
            }

            val cardLayout = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(48, 48, 48, 48)
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#1E293B"))
                    cornerRadius = 40f
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }

            val langLabel = TextView(this).apply {
                text = "لغة المتحدث في اللايف (اضغط للتغيير):"
                textSize = 15f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor("#E2E8F0"))
                setPadding(0, 0, 0, 20)
            }

            langButton = Button(this).apply {
                text = languages[selectedIndex].first
                textSize = 15f
                setTextColor(Color.WHITE)
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#0F172A"))
                    cornerRadius = 24f
                }
                setPadding(24, 28, 24, 28)
                setOnClickListener {
                    selectedIndex = (selectedIndex + 1) % languages.size
                    text = languages[selectedIndex].first
                }
            }

            val startButton = Button(this).apply {
                text = "▶  بدء الترجمة الفورية"
                textSize = 17f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.WHITE)
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#2563EB"))
                    cornerRadius = 30f
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = 48 }
                setPadding(0, 36, 0, 36)
                setOnClickListener { checkPermissionsAndStart() }
            }

            val stopButton = Button(this).apply {
                text = "■  إيقاف الترجمة"
                textSize = 15f
                setTextColor(Color.parseColor("#F87171"))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#334155"))
                    cornerRadius = 30f
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = 28 }
                setPadding(0, 30, 0, 30)
                setOnClickListener {
                    stopService(Intent(this@MainActivity, TranslationService::class.java))
                    statusBadge.text = "● متوقف"
                    statusBadge.setTextColor(Color.parseColor("#F87171"))
                    Toast.makeText(this@MainActivity, "تم إيقاف الترجمة", Toast.LENGTH_SHORT).show()
                }
            }

            cardLayout.addView(langLabel)
            cardLayout.addView(langButton)
            cardLayout.addView(startButton)
            cardLayout.addView(stopButton)

            rootLayout.addView(statusBadge)
            rootLayout.addView(titleText)
            rootLayout.addView(subtitleText)
            rootLayout.addView(cardLayout)

            setContentView(rootLayout)
        } catch (e: Exception) {
            val errorText = TextView(this).apply {
                text = "تفاصيل الخطأ:\n${e.stackTraceToString()}"
                textSize = 14f
                setTextColor(Color.RED)
                setPadding(32, 64, 32, 32)
            }
            setContentView(errorText)
        }
    }

    private fun checkPermissionsAndStart() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "فعّل إذن الظهور فوق التطبيقات ثم ارجع", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }

        val permissions = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        val missing = permissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (missing.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), 100)
            return
        }

        screenCaptureLauncher.launch(projectionManager.createScreenCaptureIntent())
    }
}
