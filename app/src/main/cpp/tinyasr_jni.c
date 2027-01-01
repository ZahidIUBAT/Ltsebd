/*
 * tinyasr_jni.c - original JNI shim written against the upstream TinyASR
 * C API v10 (include/tinyasr.h, include/tinylid.h, Apache-2.0,
 * https://github.com/dkaraush/tinyasr). Nothing here is copied from
 * Telegram-Android (GPL-2.0) or from any other app's JNI layer.
 *
 * Conventions (see upstream headers):
 *  - ONE language per recognition session/file: exactly one code such as
 *    "bn", "en" or "de". Never a list, never NULL/"".
 *  - Audio is mono float32 in [-1, 1] at 16 kHz. Kotlin passes PCM16 LE
 *    byte arrays; conversion happens here (int16 / 32768.0f).
 *  - The C API is not thread-safe per object. All calls for a handle are
 *    made from a single dedicated engine thread (see VoiceSession.kt).
 *  - Returned JSON strings are owned by the callee object and valid until
 *    its next call, so they are copied into a jstring immediately.
 *  - Every upstream function tolerates a NULL object, so a failed load
 *    (handle 0) needs no special casing on the Kotlin side.
 */
#define _GNU_SOURCE
#include <jni.h>

#include <sched.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include <android/log.h>

#include "tinylid.h"
#include "tinyasr.h"

#define TAG "tinyasr_engine"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

/* JNI exports: ENGINE(x) expands to Java_com_example_tinyasrvoice_NativeEngine_x.
 * (A plain #define ENGINE "Java_..." prefix cannot be token-concatenated in C.) */
#define ENGINE(name) Java_com_example_tinyasrvoice_NativeEngine_##name

/* ---------------------------------------------------------------- helpers */

static jstring str_or_empty(JNIEnv *env, const char *s) {
    return (*env)->NewStringUTF(env, s != NULL ? s : "");
}

static jstring str_or_null(JNIEnv *env, const char *s) {
    if (s == NULL) return NULL;
    return (*env)->NewStringUTF(env, s);
}

static const char *get_cstr(JNIEnv *env, jstring js) {
    if (js == NULL) return NULL;
    return (*env)->GetStringUTFChars(env, js, NULL);
}

static void release_cstr(JNIEnv *env, jstring js, const char *s) {
    if (js != NULL && s != NULL) {
        (*env)->ReleaseStringUTFChars(env, js, s);
    }
}

/* Pin the calling thread to the big/fastest CPU cluster and return how many
 * such cores there are (0 = unknown, nothing pinned). Adapted from the
 * example in upstream tinyasr.h (Apache-2.0): /sys cpu_capacity values are
 * compared against the maximum; cores within 90% of it count as big. */
static int pin_to_big_cores(void) {
    int cap[CPU_SETSIZE];
    int n = 0;
    int max = 0;
    int big = 0;
    for (; n < CPU_SETSIZE; n++) {
        char path[64];
        snprintf(path, sizeof path, "/sys/devices/system/cpu/cpu%d/cpu_capacity", n);
        FILE *f = fopen(path, "r");
        if (f == NULL) break;
        if (fscanf(f, "%d", &cap[n]) != 1) cap[n] = 0;
        fclose(f);
        if (cap[n] > max) max = cap[n];
    }
    cpu_set_t set;
    CPU_ZERO(&set);
    for (int i = 0; i < n; i++) {
        if (max > 0 && cap[i] * 10 >= max * 9) {
            CPU_SET(i, &set);
            big++;
        }
    }
    if (big > 0) {
        sched_setaffinity(0, sizeof set, &set);
    }
    return big;
}

/* Convert a PCM16-LE byte array to a malloc'd float32 buffer in [-1, 1].
 * Returns 1 on success (buffer may be NULL when the input is empty). */
static int pcm_bytes_to_float(JNIEnv *env, jbyteArray bytes, float **out, size_t *out_n) {
    *out = NULL;
    *out_n = 0;
    if (bytes == NULL) return 1;
    jsize len = (*env)->GetArrayLength(env, bytes);
    if (len < 2) return 1;
    size_t n = (size_t)len / 2;
    float *pcm = (float *)malloc(n * sizeof(float));
    if (pcm == NULL) return 0;
    jbyte *raw = (*env)->GetByteArrayElements(env, bytes, NULL);
    if (raw == NULL) {
        free(pcm);
        return 0;
    }
    for (size_t i = 0; i < n; i++) {
        uint16_t lo = (uint16_t)(uint8_t)raw[2 * i];
        uint16_t hi = (uint16_t)(uint8_t)raw[2 * i + 1];
        int16_t v = (int16_t)(lo | (uint16_t)(hi << 8));
        pcm[i] = (float)v / 32768.0f;
    }
    (*env)->ReleaseByteArrayElements(env, bytes, raw, JNI_ABORT);
    *out = pcm;
    *out_n = n;
    return 1;
}

/* Read a whole file into a malloc'd buffer. Returns 1 on success. */
static int slurp_file(const char *path, uint8_t **out, size_t *out_len) {
    *out = NULL;
    *out_len = 0;
    FILE *f = fopen(path, "rb");
    if (f == NULL) return 0;
    if (fseek(f, 0, SEEK_END) != 0) {
        fclose(f);
        return 0;
    }
    long size = ftell(f);
    if (size < 0) {
        fclose(f);
        return 0;
    }
    rewind(f);
    uint8_t *buf = (uint8_t *)malloc(size > 0 ? (size_t)size : 1);
    if (buf == NULL) {
        fclose(f);
        return 0;
    }
    if (size > 0 && fread(buf, 1, (size_t)size, f) != (size_t)size) {
        free(buf);
        fclose(f);
        return 0;
    }
    fclose(f);
    *out = buf;
    *out_len = (size_t)size;
    return 1;
}

/* ------------------------------------------------------------ tinyasr API */

JNIEXPORT jint JNICALL ENGINE(nativeVersion)(JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    return (jint)tinyasr_version();
}

JNIEXPORT jlong JNICALL ENGINE(nativeLoad)(JNIEnv *env, jclass clazz, jstring asrPath,
                                           jstring vadPath, jstring paraPath) {
    (void)clazz;
    const char *asr = get_cstr(env, asrPath);
    const char *vad = get_cstr(env, vadPath);
    if (asr == NULL || vad == NULL) {
        LOGE("nativeLoad: missing asr/vad path");
        release_cstr(env, asrPath, asr);
        release_cstr(env, vadPath, vad);
        return 0;
    }

    /* Pin THIS thread to the big cores before handing the model its worker
     * threads: tinyasr_set_threads' extra threads inherit this affinity. */
    int big = pin_to_big_cores();

    char err[512];
    err[0] = '\0';
    /* tinyasr_load_file checks the .tzf magic itself and streams tensors
     * from disk; the .gz downloads must already be gunzipped (ModelManager). */
    tinyasr_models *m = tinyasr_load_file(asr, vad, err, sizeof err);
    release_cstr(env, asrPath, asr);
    release_cstr(env, vadPath, vad);
    if (m == NULL) {
        LOGE("tinyasr_load_file failed: %s", err);
        return 0;
    }
    /* Cap at 4: splits beyond the fastest cluster only add sync cost, and
     * some SoCs report many near-equal cores (e.g. Dimensity 7200 Ultra,
     * Snapdragon 7s Gen 2 in Redmi-class phones) where pin_to_big_cores
     * can return 6-8. Upstream guidance is the fastest cluster, <= 4. */
    uint32_t threads = big > 0 ? (uint32_t)big : 1;
    if (threads > 4) threads = 4;
    tinyasr_set_threads(m, threads);

    const char *para = get_cstr(env, paraPath);
    if (para != NULL && para[0] != '\0') {
        char perr[256];
        perr[0] = '\0';
        if (!tinyasr_set_para_file(m, para, perr, sizeof perr)) {
            LOGE("tinyasr_set_para_file ignored: %s", perr);
        }
    }
    release_cstr(env, paraPath, para);
    return (jlong)(intptr_t)m;
}

JNIEXPORT void JNICALL ENGINE(nativeFree)(JNIEnv *env, jclass clazz, jlong models) {
    (void)env;
    (void)clazz;
    tinyasr_free((tinyasr_models *)(uintptr_t)models);
}

JNIEXPORT jint JNICALL ENGINE(nativeLangCount)(JNIEnv *env, jclass clazz, jlong models) {
    (void)env;
    (void)clazz;
    return (jint)tinyasr_lang_count((const tinyasr_models *)(uintptr_t)models);
}

JNIEXPORT jstring JNICALL ENGINE(nativeLang)(JNIEnv *env, jclass clazz, jlong models, jint index) {
    (void)clazz;
    const tinyasr_models *m = (const tinyasr_models *)(uintptr_t)models;
    return str_or_null(env, tinyasr_lang(m, (uint32_t)index));
}

JNIEXPORT jlong JNICALL ENGINE(nativeSessionNew)(JNIEnv *env, jclass clazz, jlong models,
                                                 jstring lang, jint beam, jboolean lowCpu) {
    (void)clazz;
    const char *code = get_cstr(env, lang);
    char err[512];
    err[0] = '\0';
    tinyasr_session *s = tinyasr_session_new((const tinyasr_models *)(uintptr_t)models,
                                             code != NULL ? code : "",
                                             NULL, (uint32_t)beam, lowCpu ? 1 : 0,
                                             err, sizeof err);
    if (s == NULL) {
        LOGE("tinyasr_session_new(lang=%s) failed: %s", code != NULL ? code : "(null)", err);
    }
    release_cstr(env, lang, code);
    return (jlong)(intptr_t)s;
}

JNIEXPORT jstring JNICALL ENGINE(nativeSessionPush)(JNIEnv *env, jclass clazz, jlong session,
                                                    jbyteArray pcm) {
    (void)clazz;
    float *samples = NULL;
    size_t n = 0;
    if (!pcm_bytes_to_float(env, pcm, &samples, &n)) {
        LOGE("nativeSessionPush: out of memory converting PCM");
        return str_or_empty(env, NULL);
    }
    tinyasr_session *s = (tinyasr_session *)(uintptr_t)session;
    const char *json = tinyasr_session_push(s, samples, n);
    jstring result = str_or_empty(env, json);
    free(samples);
    return result;
}

JNIEXPORT jstring JNICALL ENGINE(nativeSessionFinish)(JNIEnv *env, jclass clazz, jlong session) {
    (void)clazz;
    tinyasr_session *s = (tinyasr_session *)(uintptr_t)session;
    return str_or_empty(env, tinyasr_session_finish(s));
}

JNIEXPORT void JNICALL ENGINE(nativeSessionFree)(JNIEnv *env, jclass clazz, jlong session) {
    (void)env;
    (void)clazz;
    tinyasr_session_free((tinyasr_session *)(uintptr_t)session);
}

JNIEXPORT jlong JNICALL ENGINE(nativeFileNew)(JNIEnv *env, jclass clazz, jlong models,
                                              jstring lang, jint beam) {
    (void)clazz;
    const char *code = get_cstr(env, lang);
    char err[512];
    err[0] = '\0';
    tinyasr_file *f = tinyasr_file_new((const tinyasr_models *)(uintptr_t)models,
                                       code != NULL ? code : "", (uint32_t)beam,
                                       err, sizeof err);
    if (f == NULL) {
        LOGE("tinyasr_file_new(lang=%s) failed: %s", code != NULL ? code : "(null)", err);
    }
    release_cstr(env, lang, code);
    return (jlong)(intptr_t)f;
}

JNIEXPORT void JNICALL ENGINE(nativeFilePush)(JNIEnv *env, jclass clazz, jlong file,
                                              jbyteArray pcm) {
    (void)clazz;
    float *samples = NULL;
    size_t n = 0;
    if (!pcm_bytes_to_float(env, pcm, &samples, &n)) {
        LOGE("nativeFilePush: out of memory converting PCM");
        return;
    }
    tinyasr_file_push((tinyasr_file *)(uintptr_t)file, samples, n);
    free(samples);
}

JNIEXPORT void JNICALL ENGINE(nativeFileFinish)(JNIEnv *env, jclass clazz, jlong file) {
    (void)env;
    (void)clazz;
    tinyasr_file_finish((tinyasr_file *)(uintptr_t)file);
}

JNIEXPORT jstring JNICALL ENGINE(nativeFileNext)(JNIEnv *env, jclass clazz, jlong file) {
    (void)clazz;
    tinyasr_file *f = (tinyasr_file *)(uintptr_t)file;
    /* NULL means "more audio needed" / drained: surface as a Kotlin null. */
    return str_or_null(env, tinyasr_file_next(f));
}

JNIEXPORT void JNICALL ENGINE(nativeFileFree)(JNIEnv *env, jclass clazz, jlong file) {
    (void)env;
    (void)clazz;
    tinyasr_file_free((tinyasr_file *)(uintptr_t)file);
}

/* ------------------------------------------------------------- tinylid API */

JNIEXPORT jlong JNICALL ENGINE(nativeLidLoad)(JNIEnv *env, jclass clazz, jstring modelPath,
                                              jstring vadPath) {
    (void)clazz;
    const char *model = get_cstr(env, modelPath);
    const char *vad = get_cstr(env, vadPath);
    if (model == NULL) {
        LOGE("nativeLidLoad: missing model path");
        release_cstr(env, modelPath, model);
        release_cstr(env, vadPath, vad);
        return 0;
    }

    uint8_t *model_bytes = NULL;
    size_t model_len = 0;
    if (!slurp_file(model, &model_bytes, &model_len)) {
        LOGE("nativeLidLoad: cannot read %s", model);
        release_cstr(env, modelPath, model);
        release_cstr(env, vadPath, vad);
        return 0;
    }
    TinylidModel *lid = tinylid_load(model_bytes, model_len);
    free(model_bytes);
    if (lid == NULL) {
        LOGE("tinylid_load failed for %s", model);
        release_cstr(env, modelPath, model);
        release_cstr(env, vadPath, vad);
        return 0;
    }

    /* VAD lets tinylid_detect hear only the speech stretches. Optional but
     * strongly recommended by upstream; failure is not fatal. */
    if (vad != NULL && vad[0] != '\0') {
        uint8_t *vad_bytes = NULL;
        size_t vad_len = 0;
        if (slurp_file(vad, &vad_bytes, &vad_len)) {
            if (tinylid_set_vad(lid, vad_bytes, vad_len) != 0) {
                LOGE("tinylid_set_vad rejected %s (continuing without VAD)", vad);
            }
            free(vad_bytes);
        }
    }
    release_cstr(env, modelPath, model);
    release_cstr(env, vadPath, vad);
    return (jlong)(intptr_t)lid;
}

JNIEXPORT jstring JNICALL ENGINE(nativeLidDetect)(JNIEnv *env, jclass clazz, jlong lid,
                                                  jbyteArray pcm, jstring candidates) {
    (void)clazz;
    float *samples = NULL;
    size_t n = 0;
    if (!pcm_bytes_to_float(env, pcm, &samples, &n)) {
        return str_or_empty(env, NULL);
    }
    const char *cand = get_cstr(env, candidates);
    char lang[32];
    lang[0] = '\0';
    float p = 0.0f;
    /* 1 = a candidate language was picked; 0 = no speech. */
    int32_t r = tinylid_detect((const TinylidModel *)(uintptr_t)lid, samples, n,
                               cand != NULL ? cand : "", lang, sizeof lang, &p);
    release_cstr(env, candidates, cand);
    free(samples);
    if (r != 1) {
        return str_or_empty(env, NULL);
    }
    return str_or_empty(env, lang);
}

JNIEXPORT void JNICALL ENGINE(nativeLidFree)(JNIEnv *env, jclass clazz, jlong lid) {
    (void)env;
    (void)clazz;
    tinylid_free((TinylidModel *)(uintptr_t)lid);
}
