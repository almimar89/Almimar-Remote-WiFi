package com.almimar.livecaption

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.graphics.PixelFormat
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioPlaybackCaptureConfiguration
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.WindowManager
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min

class CaptionService : Service(), RecognitionListener {
    companion object {
        const val EXTRA_PROJECTION_RESULT = "projection_result"
        const val EXTRA_PROJECTION_DATA = "projection_data"
        private const val CAPTURE_SAMPLE_RATE = 16000
    }
    private var mediaProjection: MediaProjection? = null
    private var audioRecord: AudioRecord? = null
    private var captureThread: Thread? = null
    private val captureRunning = AtomicBoolean(false)
    @Volatile private var capturedBytes = 0L

    private var recognizer: SpeechRecognizer? = null
    private var overlay: TextView? = null
    private var overlayParams: WindowManager.LayoutParams? = null
    private var windowManager: WindowManager? = null
    private var restarting = false
    private var detectedLanguage: String? = null
    private val translators = ConcurrentHashMap<String, Translator>()
    private val languageIdentifier by lazy { LanguageIdentification.getClient() }

    override fun onCreate() {
        super.onCreate()
        createChannel()
        showOverlay()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val resultCode = intent?.getIntExtra(EXTRA_PROJECTION_RESULT, 0) ?: 0
        val resultData = if (Build.VERSION.SDK_INT >= 33)
            intent?.getParcelableExtra(EXTRA_PROJECTION_DATA, Intent::class.java)
        else @Suppress("DEPRECATION") intent?.getParcelableExtra(EXTRA_PROJECTION_DATA) as? Intent
        if (resultCode == 0 || resultData == null) {
            overlay?.text = "بيانات موافقة التقاط الصوت غير متوفرة"
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(7, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            else startForeground(7, notification())
            val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjection = manager.getMediaProjection(resultCode, resultData)
            startInternalAudioCapture()
        } catch (e: Exception) {
            overlay?.text = "تعذر بدء التقاط صوت التطبيقات: " + (e.message ?: "خطأ غير معروف")
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel("caption_live", "الترجمة المباشرة", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun notification(): Notification =
        NotificationCompat.Builder(this, "caption_live")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("المعمار: الترجمة تعمل")
            .setContentText("التقاط صوت التطبيقات بعد موافقة المستخدم")
            .setOngoing(true).build()

    private fun showOverlay() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val screenWidth = resources.displayMetrics.widthPixels
        val initialWidth = (screenWidth * 0.88f).toInt()
        val text = TextView(this).apply {
            text = "بانتظار الكلام…"
            textSize = 19f
            setTextColor(0xFFFFFFFF.toInt())
            setBackgroundColor(0xE6101820.toInt())
            setPadding(24, 18, 24, 18)
            textDirection = TextView.TEXT_DIRECTION_RTL
            gravity = Gravity.CENTER_VERTICAL or Gravity.RIGHT
            elevation = 12f
        }
        val type = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                   else WindowManager.LayoutParams.TYPE_PHONE
        val params = WindowManager.LayoutParams(
            initialWidth, WindowManager.LayoutParams.WRAP_CONTENT,
            type, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (screenWidth - initialWidth) / 2
            y = (resources.displayMetrics.density * 90).toInt()
        }
        overlayParams = params

        var lastX = 0f
        var lastY = 0f
        val scaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val p = overlayParams ?: return false
                val view = overlay ?: return false
                val minWidth = (resources.displayMetrics.density * 180).toInt()
                val maxWidth = (resources.displayMetrics.widthPixels * 0.98f).toInt()
                p.width = (p.width * detector.scaleFactor).toInt().coerceIn(minWidth, maxWidth)
                view.textSize = (view.textSize / resources.displayMetrics.scaledDensity * detector.scaleFactor).coerceIn(13f, 34f)
                windowManager?.updateViewLayout(view, p)
                return true
            }
        })
        text.setOnTouchListener { view, event ->
            scaleDetector.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lastX = event.rawX
                    lastY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!scaleDetector.isInProgress && event.pointerCount == 1) {
                        val p = overlayParams
                        if (p != null) {
                            p.x += (event.rawX - lastX).toInt()
                            p.y += (event.rawY - lastY).toInt()
                            windowManager?.updateViewLayout(view, p)
                        }
                        lastX = event.rawX
                        lastY = event.rawY
                    }
                    true
                }
                MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> true
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> true
                else -> true
            }
        }
        windowManager?.addView(text, params)
        overlay = text
    }


    @android.annotation.SuppressLint("MissingPermission")
    private fun startInternalAudioCapture() {
        val projection = mediaProjection ?: return
        if (Build.VERSION.SDK_INT < 29) {
            overlay?.text = "التقاط الصوت الداخلي يتطلب Android 10 أو أحدث"
            stopSelf()
            return
        }
        val config = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(android.media.AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(android.media.AudioAttributes.USAGE_GAME)
            .build()
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(CAPTURE_SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()
        val minBuffer = AudioRecord.getMinBufferSize(CAPTURE_SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuffer <= 0) {
            overlay?.text = "تعذر إعداد مخزن الصوت الداخلي"
            stopSelf()
            return
        }
        val bufferSize = max(minBuffer * 2, CAPTURE_SAMPLE_RATE)
        val recorder = AudioRecord.Builder()
            .setAudioFormat(format)
            .setBufferSizeInBytes(bufferSize)
            .setAudioPlaybackCaptureConfig(config)
            .build()
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            overlay?.text = "فشل تهيئة التقاط الصوت الداخلي"
            stopSelf()
            return
        }
        audioRecord = recorder
        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                stopInternalAudioCapture()
                stopSelf()
            }
        }, android.os.Handler(mainLooper))
        captureRunning.set(true)
        recorder.startRecording()
        overlay?.text = "تم تفعيل التقاط صوت التطبيقات… بانتظار تدفق الصوت"
        captureThread = Thread {
            val pcm = ShortArray(bufferSize / 2)
            while (captureRunning.get()) {
                val count = try { recorder.read(pcm, 0, pcm.size) } catch (_: Exception) { -1 }
                if (count > 0) {
                    capturedBytes += count * 2L
                    overlay?.post {
                        overlay?.text = "الصوت الداخلي يصل إلى التطبيق ✓\nحجم الصوت الملتقط: " + (capturedBytes / 1024) + " KB\nمحرك التعرف المحلي قيد الدمج"
                    }
                } else if (count < 0) {
                    overlay?.post { overlay?.text = "توقف تدفق الصوت الداخلي (رمز " + count + ")" }
                    break
                }
            }
        }.apply { name = "AlMimarInternalAudioCapture"; start() }
    }

    private fun stopInternalAudioCapture() {
        captureRunning.set(false)
        try { audioRecord?.stop() } catch (_: Exception) {}
        try { audioRecord?.release() } catch (_: Exception) {}
        audioRecord = null
        mediaProjection = null
    }

    private fun startRecognition() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            overlay?.text = "خدمة التعرف على الكلام غير متاحة على هذا الجهاز"
            return
        }
        recognizer?.destroy()
        recognizer = SpeechRecognizer.createSpeechRecognizer(this).also {
            it.setRecognitionListener(this)
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                if (Build.VERSION.SDK_INT >= 34) {
                    putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH, RecognizerIntent.LANGUAGE_SWITCH_BALANCED)
                }
            }
            it.startListening(intent)
        }
    }

    override fun onLanguageDetection(results: Bundle) {
        if (Build.VERSION.SDK_INT >= 34) {
            detectedLanguage = results.getString(SpeechRecognizer.DETECTED_LANGUAGE)
        }
    }

    override fun onPartialResults(results: Bundle?) = handle(results)
    override fun onResults(results: Bundle?) { handle(results); restart() }

    private fun handle(bundle: Bundle?) {
        val phrase = bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: return
        val knownTag = detectedLanguage
        if (!knownTag.isNullOrBlank()) {
            translateText(phrase, knownTag)
        } else {
            languageIdentifier.identifyLanguage(phrase)
                .addOnSuccessListener { languageCode ->
                    if (languageCode == "und") {
                        overlay?.post { overlay?.text = "تعذّر تحديد لغة الكلام بدقة" }
                    } else {
                        translateText(phrase, languageCode)
                    }
                }
                .addOnFailureListener {
                    overlay?.post { overlay?.text = "تعذّر تحديد اللغة: $phrase" }
                }
        }
    }

    private fun translateText(phrase: String, languageTag: String) {
        val normalizedTag = languageTag.substringBefore("-")
        val sourceLanguage = TranslateLanguage.fromLanguageTag(normalizedTag)
        if (sourceLanguage == null) {
            overlay?.post { overlay?.text = "هذه اللغة غير مدعومة في الترجمة حالياً: $phrase" }
            return
        }
        if (sourceLanguage == TranslateLanguage.ARABIC) {
            overlay?.post { overlay?.text = phrase }
            return
        }
        val translator = translators.getOrPut(sourceLanguage) {
            Translation.getClient(
                TranslatorOptions.Builder()
                    .setSourceLanguage(sourceLanguage)
                    .setTargetLanguage(TranslateLanguage.ARABIC)
                    .build()
            )
        }
        translator.downloadModelIfNeeded()
            .onSuccessTask { translator.translate(phrase) }
            .addOnSuccessListener { translated ->
                overlay?.post { overlay?.text = translated }
            }
            .addOnFailureListener {
                overlay?.post { overlay?.text = "تعذرت ترجمة النص ($normalizedTag): $phrase" }
            }
    }

    private fun restart() {
        if (restarting) return
        restarting = true
        overlay?.postDelayed({ restarting = false; if (recognizer != null) startRecognition() }, 350)
    }

    override fun onError(error: Int) { restart() }
    override fun onReadyForSpeech(params: Bundle?) {}
    override fun onBeginningOfSpeech() {}
    override fun onRmsChanged(rmsdB: Float) {}
    override fun onBufferReceived(buffer: ByteArray?) {}
    override fun onEndOfSpeech() {}
    override fun onEvent(eventType: Int, params: Bundle?) {}

    override fun onDestroy() {
        stopInternalAudioCapture()
        recognizer?.destroy()
        recognizer = null
        overlay?.let { windowManager?.removeView(it) }
        overlay = null
        overlayParams = null
        windowManager = null
        translators.values.forEach { it.close() }
        translators.clear()
        languageIdentifier.close()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
