package com.almimar.livecaption

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import java.util.concurrent.ConcurrentHashMap

class CaptionService : Service(), RecognitionListener {
    private var recognizer: SpeechRecognizer? = null
    private var overlay: TextView? = null
    private var restarting = false
    private var detectedLanguage: String? = null
    private val translators = ConcurrentHashMap<String, Translator>()
    private val languageIdentifier by lazy { LanguageIdentification.getClient() }

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startForeground(7, notification())
        showOverlay()
        startRecognition()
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
            .setContentText("اكتشاف اللغة والترجمة إلى العربية عبر الميكروفون")
            .setOngoing(true).build()

    private fun showOverlay() {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val text = TextView(this).apply {
            text = "بانتظار الكلام…"
            textSize = 19f
            setTextColor(0xFFFFFFFF.toInt())
            setBackgroundColor(0xDD101820.toInt())
            setPadding(24, 18, 24, 18)
            textDirection = TextView.TEXT_DIRECTION_RTL
        }
        val type = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                   else WindowManager.LayoutParams.TYPE_PHONE
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT,
            type, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP; y = 90 }
        wm.addView(text, params)
        overlay = text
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
                // Android 14+ can detect and switch spoken languages when the recognition
                // provider supports it and the corresponding language models are available.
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
        recognizer?.destroy()
        recognizer = null
        overlay?.let { (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(it) }
        overlay = null
        translators.values.forEach { it.close() }
        translators.clear()
        languageIdentifier.close()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
