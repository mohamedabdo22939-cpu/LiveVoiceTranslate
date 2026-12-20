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
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.*
import android.widget.TextView
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.asRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile

class TranslationService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var overlayView: TextView
    private var mediaProjection: MediaProjection? = null
    private var isRecording = false
    private val serviceScope = CoroutineScope(Dispatchers.IO + Job())
    private var sourceLang = "auto"

    // ⚠️ ضع مفتاح Groq API الخاص بك هنا مكان النص العربي
    private val GROQ_API_KEY = "ضع_مفتاح_GROQ_هنا"

    private fun startForegroundCompat() {
        val channelId = "translate_channel"
        val channel = NotificationChannel(channelId, "Live Translation", NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        val notification = Notification.Builder(this, channelId)
            .setContentTitle("مترجم البث المباشر نشط")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(1, notification)
        }
    }

    private fun updateWavHeaderSizes(file: File, totalAudioBytes: Int) {
        val totalDataLen = totalAudioBytes + 36
        RandomAccessFile(file, "rw").use { raf ->
            raf.seek(4)
            raf.write(totalDataLen and 0xff)
            raf.write(totalDataLen shr 8 and 0xff)
            raf.write(totalDataLen shr 16 and 0xff)
            raf.write(totalDataLen shr 24 and 0xff)
            raf.seek(40)
            raf.write(totalAudioBytes and 0xff)
            raf.write(totalAudioBytes shr 8 and 0xff)
            raf.write(totalAudioBytes shr 16 and 0xff)
            raf.write(totalAudioBytes shr 24 and 0xff)
        }
    }

    private fun writeWavHeader(out: FileOutputStream, sampleRate: Int, channels: Int, bitDepth: Int) {
        val byteRate = sampleRate * channels * bitDepth / 8
        val header = ByteArray(44)
        header[0] = 'R'.code.toByte(); header[1] = 'I'.code.toByte(); header[2] = 'F'.code.toByte(); header[3] = 'F'.code.toByte()
        header[8] = 'W'.code.toByte(); header[9] = 'A'.code.toByte(); header[10] = 'V'.code.toByte(); header[11] = 'E'.code.toByte()
        header[12] = 'f'.code.toByte(); header[13] = 'm'.code.toByte(); header[14] = 't'.code.toByte(); header[15] = ' '.code.toByte()
        header[16] = 16; header[20] = 1; header[22] = channels.toByte()
        header[24] = (sampleRate and 0xff).toByte(); header[25] = (sampleRate shr 8 and 0xff).toByte()
        header[28] = (byteRate and 0xff).toByte(); header[29] = (byteRate shr 8 and 0xff).toByte()
        header[30] = (byteRate shr 16 and 0xff).toByte(); header[31] = (byteRate shr 24 and 0xff).toByte()
        header[32] = (channels * bitDepth / 8).toByte(); header[34] = bitDepth.toByte()
        header[36] = 'd'.code.toByte(); header[37] = 'a'.code.toByte(); header[38] = 't'.code.toByte(); header[39] = 'a'.code.toByte()
        out.write(header, 0, 44)
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            startForegroundCompat()
            setupFloatingWindow()

            sourceLang = intent?.getStringExtra("SOURCE_LANG") ?: "auto"
            val resultCode = intent?.getIntExtra("RESULT_CODE", Activity.RESULT_CANCELED) ?: return START_NOT_STICKY
            val data = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra("DATA", Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra("DATA")
            } ?: return START_NOT_STICKY

            val projectionManager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjection = projectionManager.getMediaProjection(resultCode, data)

            mediaProjection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    isRecording = false
                    stopSelf()
                }
            }, Handler(Looper.getMainLooper()))

            startInternalAudioCapture()
        } catch (e: Exception) {
            updateOverlayText("خطأ في التشغيل: ${e.localizedMessage}")
        }
        return START_STICKY
    }

    private fun setupFloatingWindow() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        overlayView = TextView(this).apply {
            text = "🎧 جاري الاستماع لصوت البث..."
            textSize = 16f
            setTextColor(Color.WHITE)
            setPadding(40, 24, 40, 24)
            gravity = Gravity.CENTER
            maxWidth = 850
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#D90F172A"))
                cornerRadius = 32f
                setStroke(2, Color.parseColor("#38BDF8"))
            }
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = 180
        }

        overlayView.setOnTouchListener(object : View.OnTouchListener {
            private var initialX = 0
            private var initialY = 0
            private var initialTouchX = 0f
            private var initialTouchY = 0f

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        initialX = params.x; initialY = params.y
                        initialTouchX = event.rawX; initialTouchY = event.rawY
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        params.x = initialX + (event.rawX - initialTouchX).toInt()
                        params.y = initialY + (event.rawY - initialTouchY).toInt()
                        windowManager.updateViewLayout(overlayView, params)
                        return true
                    }
                }
                return false
            }
        })

        windowManager.addView(overlayView, params)
    }

    private fun startInternalAudioCapture() {
        try {
            val config = AudioPlaybackCaptureConfiguration.Builder(mediaProjection!!)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .build()

            val audioFormat = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(16000)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .build()

            val bufferSize = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val audioRecord = AudioRecord.Builder()
                .setAudioFormat(audioFormat)
                .setBufferSizeInBytes(bufferSize)
                .setAudioPlaybackCaptureConfig(config)
                .build()

            audioRecord.startRecording()
            isRecording = true

            serviceScope.launch {
                val buffer = ByteArray(bufferSize)
                while (isRecording) {
                    val tempFile = File(cacheDir, "chunk.wav")
                    val outputStream = FileOutputStream(tempFile)
                    writeWavHeader(outputStream, 16000, 1, 16)
                    var totalAudioBytes = 0
                    val endTime = System.currentTimeMillis() + 3500
                    while (System.currentTimeMillis() < endTime && isRecording) {
                        val read = audioRecord.read(buffer, 0, buffer.size)
                        if (read > 0) {
                            outputStream.write(buffer, 0, read)
                            totalAudioBytes += read
                        }
                    }
                    outputStream.close()
                    updateWavHeaderSizes(tempFile, totalAudioBytes)
                    if (totalAudioBytes > 16000) {
                        processAudioChunk(tempFile)
                    }
                }
            }
        } catch (e: Exception) {
            updateOverlayText("تعذر التقاط الصوت: ${e.localizedMessage}")
        }
    }

    private fun processAudioChunk(audioFile: File) {
        val client = OkHttpClient()
        val transcribeUrl = "https://" + "api." + "groq.com" + "/openai/v1/audio/transcriptions"
        val bodyBuilder = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", "audio.wav", audioFile.asRequestBody("audio/wav".toMediaType()))
            .addFormDataPart("model", "whisper-large-v3-turbo")
            .addFormDataPart("response_format", "json")

        if (sourceLang != "auto") {
            bodyBuilder.addFormDataPart("language", sourceLang)
        }

        val request = Request.Builder()
            .url(transcribeUrl)
            .addHeader("Authorization", "Bearer $GROQ_API_KEY")
            .post(bodyBuilder.build())
            .build()

        try {
            val response = client.newCall(request).execute()
            val bodyString = response.body?.string() ?: ""
            if (!response.isSuccessful) {
                updateOverlayText("خطأ من المفتاح: ${response.code}")
                return
            }
            val transcribedText = JSONObject(bodyString).optString("text", "").trim()
            if (transcribedText.isNotEmpty()) {
                translateDirectlyWithGroq(client, transcribedText)
            }
        } catch (e: Exception) {
            updateOverlayText("تحقق من الإنترنت: ${e.localizedMessage}")
        }
    }

    private fun translateDirectlyWithGroq(client: OkHttpClient, textToTranslate: String) {
        val chatUrl = "https://" + "api." + "groq.com" + "/openai/v1/chat/completions"
        val messages = JSONArray().apply {
            put(JSONObject().put("role", "system").put("content", "Translate the following live stream speech into natural Arabic immediately. Output ONLY the Arabic translation without any extra words."))
            put(JSONObject().put("role", "user").put("content", textToTranslate))
        }
        val jsonBody = JSONObject().apply {
            put("model", "llama-3.1-8b-instant")
            put("messages", messages)
            put("temperature", 0.2)
        }

        val request = Request.Builder()
            .url(chatUrl)
            .addHeader("Authorization", "Bearer $GROQ_API_KEY")
            .addHeader("Content-Type", "application/json")
            .post(RequestBody.create("application/json".toMediaType(), jsonBody.toString()))
            .build()

        try {
            val response = client.newCall(request).execute()
            val resJson = JSONObject(response.body?.string() ?: "")
            val arabicText = resJson.getJSONArray("choices")
                .getJSONObject(0)
                .getJSONObject("message")
                .getString("content")
                .trim()
            updateOverlayText(arabicText)
        } catch (e: Exception) {
            updateOverlayText(textToTranslate)
        }
    }

    private fun updateOverlayText(newText: String) {
        CoroutineScope(Dispatchers.Main).launch {
            if (::overlayView.isInitialized) {
                overlayView.text = newText
            }
        }
    }

    override fun onDestroy() {
        isRecording = false
        if (::overlayView.isInitialized) {
            try { windowManager.removeView(overlayView) } catch (_: Exception) {}
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
