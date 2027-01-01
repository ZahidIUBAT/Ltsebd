package com.zahid.voice

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/**
 * One dictation session: microphone -> a single engine thread -> TinyASR.
 *
 * Architecture (mirrors the verified reference design):
 *  - `AudioRecord`: VOICE_RECOGNITION, 16 kHz mono PCM16, 100 ms reads.
 *  - ONE `HandlerThread` ("tinyasr-engine") owns every native handle:
 *    the model pack, the tinylid model, the live session and the optional
 *    full-context second pass. The C API is not thread-safe per object, so
 *    nothing native is ever touched from another thread. (`nativeLoad`
 *    pins this thread to the big CPU cores.)
 *  - Audio is pushed in slices of at most 320 ms (10 240 PCM16 bytes).
 *  - Exactly ONE language pack stays resident (~100-120 MiB RAM). Switching
 *    language frees the old pack and loads the new one.
 *  - Explicit language: load first, then record. Auto (tinylid): record
 *    first, detect on the first ~4 s, load that pack, then replay the
 *    buffered prefix so the first seconds are not lost.
 *
 * Callback threading: every callback fires on the engine thread. UI/service
 * implementations must marshal to the main thread themselves (MainActivity
 * and both services in this app already do).
 */
class VoiceSession(context: Context, private val callback: Callback) {

    interface Callback {
        /** Progress line for status UIs ("Downloading…", "Listening…"). */
        fun onStatus(message: String) {}

        /** Session created; microphone is live for [lang]. */
        fun onReady(lang: Lang)

        /** Live transcript so far (committed words + partial preview). */
        fun onPartial(text: String)

        /** Dictation finished; [text] is the final transcript (may be ""). */
        fun onFinal(text: String, lang: Lang)

        /** Auto mode only: tinylid picked [lang] for this session. */
        fun onAutoDetected(lang: Lang) {}

        /** End-of-turn head fired at a pause; p > 0.5 means "sentence ended". */
        fun onEndOfTurn(probability: Float) {}

        fun onError(message: String)

        /** Session ended without a result (cancelled, or stopped before ready). */
        fun onStopped() {}
    }

    /** Thorough full-context second pass (`tinyasr_file_*`) replacing the streaming text at the end. */
    @Volatile
    var secondPass: Boolean = true

    /** Beam width for full-context passes (0 = upstream default 4). Streaming text stays greedy upstream-side. */
    @Volatile
    var beam: Int = 4

    @Volatile
    var isRunning: Boolean = false
        private set

    private val appContext: Context = context.applicationContext
    private val models: ModelManager = ModelManager(appContext)

    private val engineThread = HandlerThread("tinyasr-engine").apply { start() }
    private val engine = Handler(engineThread.looper)

    @Volatile
    private var stopRequested = false

    @Volatile
    private var cancelled = false

    @Volatile
    private var released = false

    @Volatile
    private var recorderRef: AudioRecord? = null

    // ---- engine-thread-only state below ----
    private var modelsHandle: Long = 0L
    private var modelsLang: Lang? = null
    private var lidHandle: Long = 0L
    private var sessionHandle: Long = 0L
    private var sessionLang: Lang = Lang.EN

    private val committed = StringBuilder()
    private var partialText = ""

    private var audioBuffer = ByteArrayOutputStream()
    private var audioTruncated = false
    private var pushBuffer = ByteArrayOutputStream()
    private var pendingPrefix = ByteArrayOutputStream()
    private val readBuf = ByteArray(READ_BYTES)

    private class Aborted : Exception()

    companion object {
        private const val SAMPLE_RATE = 16_000
        private const val READ_BYTES = 3_200 // 100 ms of PCM16
        private const val PUSH_BYTES = 10_240 // 320 ms of PCM16 (max slice per native push)
        private const val DETECT_BYTES = 128_000 // ~4 s of PCM16 for tinylid auto-detect
        private const val MAX_DURATION_MS = 10 * 60 * 1000L
        private const val MAX_AUDIO_BYTES = 10 * 60 * SAMPLE_RATE * 2 // 10 min of PCM16

        private val NO_SPACE_BEFORE = setOf(',', '.', '!', '?', ';', ':', '%', ')', ']', '}', '।', '…')
    }

    /**
     * Start dictating. [requested] is the explicit language, or null for
     * Auto (tinylid detection restricted to bn/en/de). Non-blocking.
     */
    fun start(requested: Lang?) {
        if (released) return
        stopRequested = false
        cancelled = false
        engine.post {
            try {
                startInternal(requested)
            } catch (aborted: Aborted) {
                freeSession()
                if (cancelled) callback.onStopped()
                else callback.onFinal(currentText().trim(), sessionLang)
            } catch (t: Throwable) {
                freeSession()
                releaseRecorder(recorderRef)
                recorderRef = null
                if (cancelled || released) callback.onStopped()
                else callback.onError("Voice session failed: ${t.message ?: t.javaClass.simpleName}")
            } finally {
                isRunning = false
            }
        }
    }

    /** Finish now: flush the session, optionally run the second pass, deliver [Callback.onFinal]. */
    fun stop() {
        stopRequested = true
        cancelled = false
        // Wakes a blocked AudioRecord.read() on the engine thread.
        recorderRef?.let { runCatching { it.stop() } }
    }

    /** Abort now: tear down without delivering a result ([Callback.onStopped]). */
    fun cancel() {
        cancelled = true
        stopRequested = true
        recorderRef?.let { runCatching { it.stop() } }
    }

    /**
     * Stop any capture and free the resident model pack + tinylid model
     * (~120 MB native heap), keeping the session object reusable: the next
     * [start] reloads from assets. Called when the UI is backgrounded.
     * Safe to call while running: the queued cleanup executes on the engine
     * thread after the capture loop has finished.
     */
    fun unloadModels() {
        if (released) return
        cancelled = true
        stopRequested = true
        recorderRef?.let { runCatching { it.stop() } }
        engine.post {
            freeSession()
            freeModels()
            freeLid()
        }
    }

    /** Free native handles and stop the engine thread. The session is unusable afterwards. */
    fun release() {
        if (released) return
        released = true
        cancelled = true
        stopRequested = true
        recorderRef?.let { runCatching { it.stop() } }
        engine.post {
            freeSession()
            releaseRecorder(recorderRef)
            recorderRef = null
            freeModels()
            freeLid()
            engineThread.quitSafely()
        }
    }

    // ------------------------------------------------------------ engine side

    private fun startInternal(requested: Lang?) {
        isRunning = true
        committed.setLength(0)
        partialText = ""
        audioBuffer.reset()
        audioTruncated = false
        pushBuffer.reset()
        pendingPrefix.reset()

        var recorder: AudioRecord? = null
        try {
            val lang: Lang
            if (requested != null) {
                lang = requested
                sessionLang = lang
                loadPack(lang)
                if (stopRequested) throw Aborted()
                newSession(lang)
                callback.onReady(lang)
                callback.onStatus("Listening (${lang.displayName})…")
                recorder = createRecorder()
            } else {
                // Auto: start capturing immediately so nothing is lost while
                // tinylid + the detected pack load.
                recorder = createRecorder()
                recorderRef = recorder
                recorder.startRecording()
                checkState(recorder)
                capturePrefix(recorder)
                if (stopRequested) throw Aborted()
                val prefix = pendingPrefix.toByteArray()
                pendingPrefix.reset()
                callback.onStatus("Detecting language…")
                lang = detectLanguage(prefix)
                sessionLang = lang
                callback.onAutoDetected(lang)
                if (stopRequested) throw Aborted()
                loadPack(lang)
                if (stopRequested) throw Aborted()
                newSession(lang)
                callback.onReady(lang)
                callback.onStatus("Listening (${lang.displayName})…")
                replayPrefix(prefix)
                // Recorder is already running; fall through to the live loop.
            }
            recorderRef = recorder
            captureLoop(recorder, alreadyStarted = requested == null)
        } catch (t: Throwable) {
            if (recorder != null) {
                releaseRecorder(recorder)
                recorderRef = null
            }
            throw t
        }
    }

    private fun capturePrefix(recorder: AudioRecord) {
        while (pendingPrefix.size() < DETECT_BYTES && !stopRequested) {
            val n = recorder.read(readBuf, 0, readBuf.size)
            if (n > 0) {
                val chunk = readBuf.copyOf(n)
                pendingPrefix.write(chunk)
                appendAudio(chunk)
            } else if (n < 0 && !stopRequested) {
                break
            }
        }
    }

    private fun captureLoop(recorder: AudioRecord, alreadyStarted: Boolean) {
        if (!alreadyStarted) {
            recorder.startRecording()
            checkState(recorder)
        }
        val startedAt = SystemClock.elapsedRealtime()
        while (!stopRequested) {
            val n = recorder.read(readBuf, 0, readBuf.size)
            if (n > 0) {
                appendAudioBytes(readBuf, n)
                pushBuffer.write(readBuf, 0, n)
                flushPush()
                if (SystemClock.elapsedRealtime() - startedAt > MAX_DURATION_MS) break
            } else if (n < 0 && !stopRequested) {
                break
            }
        }
        finishSession(recorder)
    }

    private fun finishSession(recorder: AudioRecord) {
        // Stop capturing first; buffered audio is already copied into our buffers.
        releaseRecorder(recorder)
        recorderRef = null

        if (sessionHandle != 0L && pushBuffer.size() > 0) {
            val rest = pushBuffer.toByteArray()
            pushBuffer.reset()
            handleEvents(NativeEngine.nativeSessionPush(sessionHandle, rest))
        }
        if (sessionHandle != 0L) {
            handleEvents(NativeEngine.nativeSessionFinish(sessionHandle))
        }

        var text = currentText().trim()
        if (secondPass && !cancelled && !audioTruncated && audioBuffer.size() > 0 && sessionHandle != 0L) {
            val improved = runCatching { runSecondPass(sessionLang) }.getOrNull()
            if (!improved.isNullOrBlank()) text = improved
        }
        freeSession()
        // Release captured-audio copies; only the packed model stays resident.
        audioBuffer = ByteArrayOutputStream()
        pushBuffer = ByteArrayOutputStream()
        pendingPrefix = ByteArrayOutputStream()
        isRunning = false
        if (cancelled) callback.onStopped()
        else callback.onFinal(text, sessionLang)
    }

    private fun replayPrefix(bytes: ByteArray) {
        var offset = 0
        while (offset < bytes.size) {
            val end = minOf(offset + PUSH_BYTES, bytes.size)
            handleEvents(NativeEngine.nativeSessionPush(sessionHandle, bytes.copyOfRange(offset, end)))
            offset = end
        }
    }

    private fun flushPush() {
        while (sessionHandle != 0L && pushBuffer.size() >= PUSH_BYTES) {
            val all = pushBuffer.toByteArray()
            pushBuffer.reset()
            if (all.size > PUSH_BYTES) pushBuffer.write(all, PUSH_BYTES, all.size - PUSH_BYTES)
            handleEvents(NativeEngine.nativeSessionPush(sessionHandle, all.copyOf(PUSH_BYTES)))
        }
    }

    private fun appendAudio(chunk: ByteArray) = appendAudioBytes(chunk, chunk.size)

    private fun appendAudioBytes(bytes: ByteArray, count: Int) {
        if (audioTruncated) return
        if (audioBuffer.size() + count > MAX_AUDIO_BYTES) {
            // Past the cap the buffered copy would be incomplete: drop it
            // entirely (streaming text is kept, the second pass is skipped).
            audioTruncated = true
            audioBuffer.reset()
            return
        }
        audioBuffer.write(bytes, 0, count)
    }

    // ------------------------------------------------------------ model loading

    private fun loadPack(lang: Lang) {
        if (modelsHandle != 0L && modelsLang == lang) return
        if (!models.files.isReady(lang)) {
            callback.onStatus("Preparing ${lang.displayName} model (first launch copies the bundled pack)…")
        } else {
            callback.onStatus("Loading ${lang.displayName} model…")
        }
        val pack = models.ensurePack(lang)
        val vad = models.ensureVad()
        val para = models.ensureParaOrNull()

        freeModels()
        val handle = NativeEngine.nativeLoad(pack.absolutePath, vad.absolutePath, para?.absolutePath)
        if (handle == 0L) {
            throw IllegalStateException(
                "Could not load the ${lang.displayName} speech model. " +
                    "The download may be incomplete — please retry."
            )
        }
        modelsHandle = handle
        modelsLang = lang

        val count = NativeEngine.nativeLangCount(handle)
        val langs = (0 until count).mapNotNull { NativeEngine.nativeLang(handle, it) }
        if (langs.isNotEmpty() && langs.none { it.equals(lang.code, ignoreCase = true) }) {
            freeModels()
            throw IllegalStateException(
                "Downloaded pack does not contain '${lang.code}' (contains: ${langs.joinToString(", ")})."
            )
        }
    }

    private fun newSession(lang: Lang) {
        freeSession()
        val handle = NativeEngine.nativeSessionNew(modelsHandle, lang.code, beam, false)
        if (handle == 0L) {
            throw IllegalStateException("Could not start ${lang.displayName} recognition.")
        }
        sessionHandle = handle
        sessionLang = lang
    }

    private fun detectLanguage(prefix: ByteArray): Lang {
        val lidFile = models.ensureLidOrNull()
        if (lidFile != null) {
            if (lidHandle == 0L) {
                lidHandle = NativeEngine.nativeLidLoad(
                    lidFile.absolutePath,
                    models.files.vad().absolutePath
                )
            }
            if (lidHandle != 0L) {
                val code = NativeEngine.nativeLidDetect(lidHandle, prefix, "bn,en,de")
                Lang.fromCode(code)?.let { return it }
            }
        }
        // No detector model, or no speech heard: fall back to English.
        return Lang.EN
    }

    private fun runSecondPass(lang: Lang): String? {
        val file = NativeEngine.nativeFileNew(modelsHandle, lang.code, beam)
        if (file == 0L) return null
        try {
            val bytes = audioBuffer.toByteArray()
            var offset = 0
            while (offset < bytes.size) {
                val end = minOf(offset + 16_000, bytes.size) // 0.5 s slices
                NativeEngine.nativeFilePush(file, bytes.copyOfRange(offset, end))
                offset = end
            }
            NativeEngine.nativeFileFinish(file)
            val segments = mutableListOf<String>()
            var guard = 0
            while (guard++ < 100_000) {
                val json = NativeEngine.nativeFileNext(file) ?: break
                val array = JSONArray(json)
                for (i in 0 until array.length()) {
                    val segment = array.optJSONObject(i) ?: continue
                    segment.optString("text").trim().takeIf { it.isNotEmpty() }?.let { segments.add(it) }
                }
            }
            if (segments.isEmpty()) return null
            val builder = StringBuilder()
            appendWords(builder, segments)
            return builder.toString().trim().takeIf { it.isNotEmpty() }
        } finally {
            NativeEngine.nativeFileFree(file)
        }
    }

    // ------------------------------------------------------------ events -> text

    private fun handleEvents(json: String?) {
        if (json.isNullOrBlank() || json == "[]") return
        val array = try {
            JSONArray(json)
        } catch (t: Throwable) {
            return
        }
        var changed = false
        for (i in 0 until array.length()) {
            val event: JSONObject = array.optJSONObject(i) ?: continue
            when (event.optString("type")) {
                "commit" -> {
                    val words = wordTexts(event.optJSONArray("words"))
                    if (words.isNotEmpty()) {
                        appendWords(committed, words)
                        partialText = ""
                        changed = true
                    }
                }
                "replace" -> {
                    committed.setLength(0)
                    appendWords(committed, wordTexts(event.optJSONArray("words")))
                    partialText = ""
                    changed = true
                }
                "partial" -> {
                    val words = wordTexts(event.optJSONArray("open")) +
                        wordTexts(event.optJSONArray("tail"))
                    partialText = joinWordList(words)
                    changed = true
                }
                "eou" -> callback.onEndOfTurn(event.optDouble("p", 0.0).toFloat())
            }
        }
        if (changed) callback.onPartial(currentText())
    }

    private fun wordTexts(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        val out = mutableListOf<String>()
        for (i in 0 until array.length()) {
            val item: Any = array.opt(i) ?: continue
            val text = when (item) {
                is JSONObject -> item.optString("text")
                is String -> item
                else -> ""
            }
            // Keep pure line-break words ("\n" / "\n\n" from tinypar); drop other blanks.
            if (text.isNotBlank() || text.contains('\n')) out.add(text)
        }
        return out
    }

    private fun appendWords(builder: StringBuilder, words: List<String>) {
        for (word in words) {
            val trimmed = word.trim()
            if (trimmed.isEmpty()) {
                if (word.contains('\n')) builder.append(word)
                continue
            }
            when {
                builder.isEmpty() || builder.last() == '\n' -> builder.append(trimmed)
                trimmed.first() in NO_SPACE_BEFORE -> builder.append(trimmed)
                else -> builder.append(' ').append(trimmed)
            }
        }
    }

    private fun joinWordList(words: List<String>): String {
        val builder = StringBuilder()
        appendWords(builder, words)
        return builder.toString().trim()
    }

    private fun currentText(): String {
        val done = committed.toString().trim()
        val pending = partialText.trim()
        return when {
            done.isEmpty() -> pending
            pending.isEmpty() -> done
            else -> "$done $pending"
        }
    }

    // ------------------------------------------------------------ recorder / handles

    private fun createRecorder(): AudioRecord {
        val minBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val size = maxOf(minBuffer, READ_BYTES * 4)
        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            size
        )
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { recorder.release() }
            throw IllegalStateException("Microphone could not be opened.")
        }
        return recorder
    }

    private fun checkState(recorder: AudioRecord) {
        if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            throw IllegalStateException("Microphone recording did not start.")
        }
    }

    private fun releaseRecorder(recorder: AudioRecord?) {
        if (recorder == null) return
        runCatching { recorder.stop() }
        runCatching { recorder.release() }
    }

    private fun freeSession() {
        if (sessionHandle != 0L) {
            NativeEngine.nativeSessionFree(sessionHandle)
            sessionHandle = 0L
        }
    }

    private fun freeModels() {
        if (modelsHandle != 0L) {
            NativeEngine.nativeFree(modelsHandle)
            modelsHandle = 0L
            modelsLang = null
        }
    }

    private fun freeLid() {
        if (lidHandle != 0L) {
            NativeEngine.nativeLidFree(lidHandle)
            lidHandle = 0L
        }
    }
}
