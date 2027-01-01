package com.example.tinyasrvoice

/**
 * Kotlin side of the original JNI shim in `app/src/main/cpp/tinyasr_jni.c`.
 *
 * There are exactly 17 external functions, kept 1:1 in sync with the C
 * `ENGINE(...)` exports. Handles are opaque pointers returned as [Long]
 * (0 means "failed / NULL"); upstream functions tolerate NULL handles, so
 * callers never need to special-case a failed load.
 *
 * Threading: the native API is not thread-safe per object. Every call for a
 * given handle must happen on the single engine thread in [VoiceSession],
 * which also pins that thread to the big CPU cores inside `nativeLoad`.
 */
object NativeEngine {
    init {
        System.loadLibrary("tinyasr_engine")
    }

    /** Upstream library/API version (10 for C API v10). */
    @JvmStatic
    external fun nativeVersion(): Int

    /**
     * Load an unpacked .tzf pack + silero_vad.onnx from disk, pin the calling
     * thread to big cores, set worker-thread count, and attach the optional
     * paragraph model when [paraPath] is non-empty. Returns 0 on failure
     * (the reason is logged natively under tag `tinyasr_engine`).
     */
    @JvmStatic
    external fun nativeLoad(asrPath: String, vadPath: String, paraPath: String?): Long

    @JvmStatic
    external fun nativeFree(models: Long)

    @JvmStatic
    external fun nativeLangCount(models: Long): Int

    @JvmStatic
    external fun nativeLang(models: Long, index: Int): String?

    /**
     * Start a streaming session for exactly ONE language code
     * ("bn" | "en" | "de"). [beam] 0 means upstream default (4).
     */
    @JvmStatic
    external fun nativeSessionNew(models: Long, lang: String, beam: Int, lowCpu: Boolean): Long

    /**
     * Push PCM16-LE mono 16 kHz audio; returns a JSON array of events
     * (commit / replace / partial / eou), valid as a fresh String copy.
     */
    @JvmStatic
    external fun nativeSessionPush(session: Long, pcm: ByteArray): String?

    @JvmStatic
    external fun nativeSessionFinish(session: Long): String?

    @JvmStatic
    external fun nativeSessionFree(session: Long)

    /** Full-context (second-pass) transcription for one language. */
    @JvmStatic
    external fun nativeFileNew(models: Long, lang: String, beam: Int): Long

    @JvmStatic
    external fun nativeFilePush(file: Long, pcm: ByteArray)

    @JvmStatic
    external fun nativeFileFinish(file: Long)

    /** Next ready segment as a JSON array of {"text","start","end"}, or null when more audio is needed / drained. */
    @JvmStatic
    external fun nativeFileNext(file: Long): String?

    @JvmStatic
    external fun nativeFileFree(file: Long)

    /** Load tinylid.bin (+ Silero VAD bytes from [vadPath] when readable). Returns 0 on failure. */
    @JvmStatic
    external fun nativeLidLoad(modelPath: String, vadPath: String): Long

    /**
     * Detect the spoken language among comma-separated [candidates]
     * (e.g. "bn,en,de") in 16 kHz PCM16 audio. Returns the winning code,
     * or "" when no speech was detected.
     */
    @JvmStatic
    external fun nativeLidDetect(lid: Long, pcm: ByteArray, candidates: String): String

    @JvmStatic
    external fun nativeLidFree(lid: Long)
}
