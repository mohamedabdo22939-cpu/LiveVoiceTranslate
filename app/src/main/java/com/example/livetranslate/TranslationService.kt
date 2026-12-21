package com.example.livetranslate

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.media.*
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.view.*
import android.widget.TextView
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.asRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.*

class TranslationService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var overlayView: TextView
    private var mediaProjection: MediaProjection? = null
    private var isRecording = false
    private val serviceScope = CoroutineScope(Dispatchers.IO + Job())
    private var sourceLang = "auto"

    // ⚠️ ضع مفتاح Groq API الخاص بك هنا
    private val GROQ_API_KEY = "ضع_مفتاح_GROQ_هنا"

    private fun startForegroundCompat() {
        val channelId = "translate_channel_v2"
        val channel = NotificationChannel(channelId, "Live Translation", NotificationManager.IMPORTANCE_HIGH)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        val notification = Notification.Builder(this, channelId)
            .setContentTitle("مترجم البث المباشر يعمل")
            .setContentText("النافذة العائمة نشطة فوق التطبيقات")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(1, notification)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundCompat()
        setupFloatingWindow()

        sourceLang = intent?.getStringExtra("SOURCE_LANG") ?: "auto"
        val resultCode = intent?.getIntExtra("RESULT_CODE", Activity.RESULT_CANCELED) ?: return START_STICKY
        val data = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra("DATA", Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra("DATA")
        }

        if (data != null) {
            val pm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjection = pm.getMediaProjection(resultCode, data)
            mediaProjection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    // إذا أوقف النظام التقاط الشاشة، ننتقل تلقائياً للميكروفون دون إغلاق الترجمة
                    mediaProjection = null
                }
            }, Handler(Looper.getMainLooper()))
        }

        startSmartAudioCapture()
        return START_STICKY
    }
    private fun setupFloatingWindow() {
        if (::overlayView.isInitialized) return
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        overlayView = TextView(this).apply {
            text = "🎧 المترجم جاهز.. افتح اللايف الآن"
            textSize = 17f
            setTextColor(Color.WHITE)
            setPadding(44, 26, 44, 26)
            gravity = Gravity.CENTER
            maxWidth = 900
            elevation = 20f
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E60F172A"))
                cornerRadius = 36f
                setStroke(3, Color.parseColor("#38BDF8"))
            }
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = 160
        }

        overlayView.setOnTouchListener(object : View.OnTouchListener {
            var ix = 0; var iy = 0; var tx = 0f; var ty = 0f
            override fun onTouch(v: View, e: MotionEvent): Boolean {
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> { ix = params.x; iy = params.y; tx = e.rawX; ty = e.rawY; return true }
                    MotionEvent.ACTION_MOVE -> {
                        params.x = ix + (e.rawX - tx).toInt()
                        params.y = iy + (e.rawY - ty).toInt()
                        windowManager.updateViewLayout(overlayView, params)
                        return true
                    }
                }
                return false
            }
        })

        try {
            windowManager.addView(overlayView, params)
        } catch (e: Exception) {
            // تنبيه في حالة عدم تفعيل إذن الظهور فوق التطبيقات
        }
    }

    private fun startSmartAudioCapture() {
        isRecording = true
        serviceScope.launch {
            val sampleRate = 16000
            val bufSize = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)

            while (isRecording) {
                val recorder = createBestAudioRecord(sampleRate, bufSize)
                if (recorder == null) {
                    updateText("⚠️ تعذر الوصول للصوت، تأكد من الأذونات")
                    delay(3000)
                    continue
                }

                try {
                    recorder.startRecording()
                    val buf = ByteArray(bufSize)
                    val file = File(cacheDir, "chunk.wav")
                    val out = FileOutputStream(file)
                    writeWav(out, sampleRate, 1, 16)

                    var total = 0
                    var maxAmplitude = 0
                    val end = System.currentTimeMillis() + 3500

                    while (System.currentTimeMillis() < end && isRecording) {
                        val r = recorder.read(buf, 0, buf.size)
                        if (r > 0) {
                            out.write(buf, 0, r)
                            total += r
                            for (i in 0 until r step 2) {
                                val sample = ((buf[i + 1].toInt() shl 8) or (buf[i].toInt() and 0xff)).toShort()
                                if (kotlin.math.abs(sample.toInt()) > maxAmplitude) {
                                    maxAmplitude = kotlin.math.abs(sample.toInt())
                                }
                            }
                        }
                    }
                    out.close()
                    recorder.stop()
                    recorder.release()

                    // إذا كان تيك توك يحجب الصوت الداخلي (maxAmplitude == 0)، نتحول للميكروفون فوراً
                    if (maxAmplitude < 50 && mediaProjection != null) {
                        mediaProjection = null
                        updateText("🔄 تم التحويل لالتقاط صوت السماعة تلقائياً...")
                        continue
                    }

                    fixWav(file, total)
                    if (total > 16000 && maxAmplitude >= 50) {
                        sendAudio(file)
                    }
                } catch (e: Exception) {
                    try { recorder.release() } catch (_: Exception) {}
                    mediaProjection = null
                    delay(1000)
                }
            }
        }
    }

    private fun createBestAudioRecord(sampleRate: Int, bufSize: Int): AudioRecord? {
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()

        // المحاولة الأولى: التقاط الصوت الداخلي للنظام
        if (mediaProjection != null) {
            try {
                val config = AudioPlaybackCaptureConfiguration.Builder(mediaProjection!!)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .build()
                val ar = AudioRecord.Builder()
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(bufSize)
                    .setAudioPlaybackCaptureConfig(config)
                    .build()
                if (ar.state == AudioRecord.STATE_INITIALIZED) return ar
            } catch (_: Exception) {
                mediaProjection = null
            }
        }

        // المحاولة الثانية (البديلة عند حظر تيك توك للصوت الداخلي): التقاط صوت السماعة عبر الميكروفون
        return try {
            val ar = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufSize)
            if (ar.state == AudioRecord.STATE_INITIALIZED) ar else null
        } catch (_: Exception) {
            null
        }
    }

    private fun sendAudio(file: File) {
        val client = OkHttpClient()
        val u1 = "https://" + "api." + "groq.com" + "/openai/v1/audio/transcriptions"
        val b = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("file", "a.wav", file.asRequestBody("audio/wav".toMediaType()))
            .addFormDataPart("model", "whisper-large-v3-turbo")
            .addFormDataPart("response_format", "json")
        if (sourceLang != "auto") b.addFormDataPart("language", sourceLang)

        val req = Request.Builder().url(u1).addHeader("Authorization", "Bearer $GROQ_API_KEY").post(b.build()).build()
        try {
            val res = client.newCall(req).execute()
            val body = res.body?.string() ?: ""
            if (!res.isSuccessful) {
                updateText("⚠️ خطأ API (${res.code}): تأكد من مفتاح Groq")
                return
            }
            val txt = JSONObject(body).optString("text", "").trim()
            if (txt.isNotEmpty()) translate(client, txt)
        } catch (e: Exception) {
            updateText("⚠️ تحقق من اتصال الإنترنت")
        }
    }

    private fun translate(client: OkHttpClient, txt: String) {
        val u2 = "https://" + "api." + "groq.com" + "/openai/v1/chat/completions"
        val msgs = JSONArray().apply {
            put(JSONObject().put("role", "system").put("content", "Translate live stream speech into natural Arabic immediately. Output ONLY Arabic translation."))
            put(JSONObject().put("role", "user").put("content", txt))
        }
        val jb = JSONObject().put("model", "llama-3.1-8b-instant").put("messages", msgs).put("temperature", 0.2)
        val req = Request.Builder().url(u2)
            .addHeader("Authorization", "Bearer $GROQ_API_KEY")
            .post(RequestBody.create("application/json".toMediaType(), jb.toString())).build()
        try {
            val res = client.newCall(req).execute()
            val ar = JSONObject(res.body?.string() ?: "").getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content").trim()
            updateText(ar)
        } catch (_: Exception) {
            updateText(txt)
        }
    }

    private fun updateText(t: String) {
        CoroutineScope(Dispatchers.Main).launch {
            if (::overlayView.isInitialized) overlayView.text = t
        }
    }

    private fun writeWav(o: FileOutputStream, sr: Int, ch: Int, bd: Int) {
        val br = sr * ch * bd / 8; val h = ByteArray(44)
        h[0]='R'.code.toByte(); h[1]='I'.code.toByte(); h[2]='F'.code.toByte(); h[3]='F'.code.toByte()
        h[8]='W'.code.toByte(); h[9]='A'.code.toByte(); h[10]='V'.code.toByte(); h[11]='E'.code.toByte()
        h[12]='f'.code.toByte(); h[13]='m'.code.toByte(); h[14]='t'.code.toByte(); h[15]=' '.code.toByte()
        h[16]=16; h[20]=1; h[22]=ch.toByte()
        h[24]=(sr and 0xff).toByte(); h[25]=(sr shr 8 and 0xff).toByte()
        h[28]=(br and 0xff).toByte(); h[29]=(br shr 8 and 0xff).toByte()
        h[30]=(br shr 16 and 0xff).toByte(); h[31]=(br shr 24 and 0xff).toByte()
        h[32]=(ch*bd/8).toByte(); h[34]=bd.toByte()
        h[36]='d'.code.toByte(); h[37]='a'.code.toByte(); h[38]='t'.code.toByte(); h[39]='a'.code.toByte()
        o.write(h, 0, 44)
    }

    private fun fixWav(f: File, total: Int) {
        val d = total + 36
        RandomAccessFile(f, "rw").use { r ->
            r.seek(4); r.write(d and 0xff); r.write(d shr 8 and 0xff); r.write(d shr 16 and 0xff); r.write(d shr 24 and 0xff)
            r.seek(40); r.write(total and 0xff); r.write(total shr 8 and 0xff); r.write(total shr 16 and 0xff); r.write(total shr 24 and 0xff)
        }
    }

    override fun onDestroy() {
        isRecording = false
