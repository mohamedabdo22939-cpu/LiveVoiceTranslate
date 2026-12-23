package com.example.livetranslate

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.TextView
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile

class TranslationService : Service() {

    private var GROQ_API_KEY = "YOUR_GROQ_API_KEY"
    private var sourceLang = "auto"
    private var isRecording = false
    private val serviceScope = CoroutineScope(Dispatchers.IO + Job())

    private lateinit var windowManager: WindowManager
    private lateinit var overlayView: TextView
    private var mediaProjection: MediaProjection? = null

    override fun onCreate() {
        super.onCreate()
        startForegroundServiceNotification()
        setupOverlayWindow()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        intent?.getStringExtra("API_KEY")?.let { if (it.isNotEmpty()) GROQ_API_KEY = it }
        sourceLang = intent?.getStringExtra("SOURCE_LANG") ?: "auto"
        val resultCode = intent?.getIntExtra("RESULT_CODE", Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        val data: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra("DATA", Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra("DATA")
        }

        if (resultCode == Activity.RESULT_OK && data != null) {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjection = mpm.getMediaProjection(resultCode, data)
        }

        if (!isRecording) {
            startSmartAudioCapture()
        }
        return START_STICKY
    }

    private fun startForegroundServiceNotification() {
        val channelId = "live_translate_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(channelId, "Live Translation", NotificationManager.IMPORTANCE_LOW)
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
        val notification: Notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("الترجمة الفورية تعمل")
            .setContentText("جاري التقاط الصوت وترجمته...")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .build()
        startForeground(1, notification)
    }

    private fun setupOverlayWindow() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        overlayView = TextView(this).apply {
            text = "⏳ في انتظار الصوت..."
            textSize = 16f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#CC000000"))
            setPadding(32, 20, 32, 20)
        }

        val layoutFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutFlag,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = 150
        }

        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f

        overlayView.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initialX + (event.rawX - initialTouchX).toInt()
                    params.y = initialY + (event.rawY - initialTouchY).toInt()
                    windowManager.updateViewLayout(overlayView, params)
                    true
                }
                else -> false
            }
        }

        windowManager.addView(overlayView, params)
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

    private fun writeWav(o: FileOutputStream, sr: Int, ch: Int, bd: Int) {
        val br = sr * ch * bd / 8
        val header = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(0)
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16)
        header.putShort(1.toShort())
        header.putShort(ch.toShort())
        header.putInt(sr)
        header.putInt(br)
        header.putShort((ch * bd / 8).toShort())
        header.putShort(bd.toShort())
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(0)
        o.write(header.array())
    }
