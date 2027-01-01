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
 * Platform contract (android.speech.RecognitionService, API 35):
 *  - abstract methods are `onStartListening(Intent, Callback)`,
 *    `onStopListening(Callback)` and `onCancel(Callback)`;
 *    `onBind` is final and supplied by the platform.
 *  - the passed [Callback] is a live object whose methods
 *    (`readyForSpeech`, `beginningOfSpeech`, `partialResults`, `results`,
 *    `error`, `endOfSpeech`) may be called from any thread; each declares
 *    `RemoteException`, so calls are wrapped defensively.
 *
 * The requested language comes from `RecognizerIntent.EXTRA_LANGUAGE`
 * ("bn-BD" | "en-*" | "de-*"); anything else falls back to English.
 *
 * NOTE (upstream-recommended attribution): for mic access to be blamed on
 * the *calling* app, a recognizer should create an attribution context via
 * `callback.getCallingAttributionSource()` + `Context.createContext(...)`
 * and build its AudioRecord from it. This app instead relies on its own
 * RECORD_AUDIO grant (requested in MainActivity); see README limitations.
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

    override fun onStartListening(recognizerIntent: Intent, callback: Callback) {
        session?.let { old ->
            session = null
            old.cancel()
            old.release()
        }
        clientCallback = callback
        finished = false

        val lang = Lang.fromLocaleTag(recognizerIntent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE))
            ?: Lang.EN

        val engine = VoiceSession(this, listenerFor(callback))
        engine.secondPass = false
        session = engine
        engine.start(lang)
    }

    override fun onStopListening(callback: Callback) {
        // Client asked to finish: deliver whatever was committed so far.
        session?.stop()
    }

    override fun onCancel(callback: Callback) {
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
        // Engine-thread only (VoiceSession guarantees the calling thread).
        var speechBegun = false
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
                        runCatching {
                            if (!speechBegun) {
                                speechBegun = true
                                callback.beginningOfSpeech()
                            }
                            callback.partialResults(partialBundle(text))
                        }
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
        runCatching { callback.endOfSpeech() }
        if (text.isBlank()) {
            runCatching { callback.error(SpeechRecognizer.ERROR_NO_MATCH) }
        } else {
            runCatching { callback.results(resultsBundle(text)) }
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
