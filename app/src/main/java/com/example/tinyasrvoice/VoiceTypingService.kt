package com.example.tinyasrvoice

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * System-wide voice input (`RecognitionService`): appears in
 * Settings -> System -> Voice input? and serves every app that uses the
 * standard `RecognizerIntent` / `SpeechRecognizer` APIs.
 *
 * The requested language comes from `RecognizerIntent.EXTRA_LANGUAGE`
 * ("bn-BD" | "en-*" | "de-*"); anything else falls back to English.
 * Partials stream through `Callback.partial`, the final transcript through
 * `Callback.results` + `finish`. All client callbacks are marshalled to
 * the main thread (VoiceSession callbacks arrive on its engine thread).
 *
 * The high-accuracy second pass is disabled here: system voice input must
 * answer promptly, and the full-context pass costs extra seconds on long
 * utterances. The standalone app and keyboard keep it available.
 */
class VoiceTypingService : RecognitionService() {

    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var session: VoiceSession? = null

    @Volatile
    private var clientCallback: Callback? = null

    @Volatile
    private var finished = false

    // RecognitionService.onBind(...) is final: the platform supplies the
    // standard RecognizerService binder. Do not override it.

    override fun onStartListening(intent: Intent, callback: Callback) {
        session?.let { old ->
            session = null
            old.cancel()
            old.release()
        }
        clientCallback = callback
        finished = false

        val lang = Lang.fromLocaleTag(intent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE))
            ?: Lang.EN

        val engine = VoiceSession(this, listenerFor(callback))
        engine.secondPass = false
        session = engine

        mainHandler.post {
            if (clientCallback === callback && !finished) {
                runCatching { callback.startListening(Bundle()) }
            }
        }
        engine.start(lang)
    }

    override fun onStopListening() {
        // Client asked to finish: deliver whatever was committed so far.
        session?.stop()
    }

    override fun onCancelListening() {
        finished = true
        val engine = session
        session = null
        clientCallback = null
        engine?.cancel()
        engine?.release()
    }

    override fun onDestroy() {
        session?.release()
        session = null
        clientCallback = null
        super.onDestroy()
    }

    private fun listenerFor(callback: Callback): VoiceSession.Callback {
        return object : VoiceSession.Callback {
            override fun onReady(lang: Lang) {
                mainHandler.post {
                    if (clientCallback === callback && !finished) {
                        runCatching { callback.readyForSpeech(Bundle()) }
                    }
                }
            }

            override fun onPartial(text: String) {
                if (text.isBlank()) return
                mainHandler.post {
                    if (clientCallback === callback && !finished) {
                        runCatching { callback.partial(partialBundle(text)) }
                    }
                }
            }

            override fun onFinal(text: String, lang: Lang) {
                mainHandler.post { deliverFinal(callback, text) }
            }

            override fun onError(message: String) {
                mainHandler.post { deliverError(callback, SpeechRecognizer.ERROR_CLIENT) }
            }

            override fun onStopped() {
                mainHandler.post { deliverError(callback, SpeechRecognizer.ERROR_CLIENT) }
            }
        }
    }

    private fun deliverFinal(callback: Callback, text: String) {
        if (clientCallback !== callback || finished) return
        finished = true
        if (text.isBlank()) {
            runCatching { callback.error(SpeechRecognizer.ERROR_NO_MATCH) }
        } else {
            runCatching {
                callback.results(resultsBundle(text))
                callback.finish()
            }
        }
        cleanup()
    }

    private fun deliverError(callback: Callback, errorCode: Int) {
        if (clientCallback !== callback || finished) return
        finished = true
        runCatching { callback.error(errorCode) }
        cleanup()
    }

    private fun cleanup() {
        val engine = session
        session = null
        clientCallback = null
        engine?.release()
    }

    private fun partialBundle(text: String): Bundle = Bundle().apply {
        putStringArrayList(RecognizerIntent.EXTRA_RESULTS, arrayListOf(text))
    }

    private fun resultsBundle(text: String): Bundle = Bundle().apply {
        putStringArrayList(RecognizerIntent.EXTRA_RESULTS, arrayListOf(text))
        putFloatArray(
            RecognizerIntent.EXTRA_CONFIDENCE_SCORES,
            floatArrayOf(0.85f)
        )
    }
}
