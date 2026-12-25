package com.example.gofree.speech

import android.content.Context
import android.speech.tts.TextToSpeech
import android.util.Log
import java.util.Locale
import java.util.UUID

class TtsHelper(context: Context) {
    private val appContext = context.applicationContext

    @Volatile
    private var ready = false

    @Volatile
    private var initFailed = false

    private var pendingText: String? = null
    private var tts: TextToSpeech? = null

    init {
        tts = TextToSpeech(appContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val engine = tts
                if (engine != null) {
                    val candidates = listOf(
                        Locale.TAIWAN,
                        Locale.forLanguageTag("zh-TW"),
                        Locale.TRADITIONAL_CHINESE,
                        Locale.SIMPLIFIED_CHINESE,
                        Locale.getDefault()
                    )
                    val chosen = candidates.firstOrNull { locale ->
                        val res = engine.isLanguageAvailable(locale)
                        res == TextToSpeech.LANG_AVAILABLE ||
                                res == TextToSpeech.LANG_COUNTRY_AVAILABLE ||
                                res == TextToSpeech.LANG_COUNTRY_VAR_AVAILABLE
                    }
                    if (chosen != null) {
                        engine.language = chosen
                    } else {
                        Log.w("TtsHelper", "No matching TTS locale available; using engine default")
                    }
                }
                initFailed = false
                ready = true

                val queued = pendingText
                pendingText = null
                if (!queued.isNullOrBlank()) {
                    speakNow(queued)
                }
            } else {
                Log.e("TtsHelper", "TTS init failed: status=$status")
                initFailed = true
                ready = false
                pendingText = null
            }
        }
    }

    fun speak(text: String): Boolean {
        if (text.isBlank()) return false
        if (initFailed) return false

        if (!ready) {
            // 起動直後に押された場合、初期化完了後に1回だけ再生する
            pendingText = text
            return true
        }
        return speakNow(text)
    }

    private fun speakNow(text: String): Boolean {
        val engine = tts ?: return false
        val utteranceId = "gofree_${UUID.randomUUID()}"
        val result = engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        if (result == TextToSpeech.ERROR) {
            Log.e("TtsHelper", "tts.speak returned ERROR for: $text")
            return false
        }
        return true
    }

    fun shutdown() {
        pendingText = null
        ready = false
        tts?.stop()
        tts?.shutdown()
        tts = null
    }
}