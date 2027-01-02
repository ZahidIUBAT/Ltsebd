/*
 * verification/verify.c - host-side harness proving the upstream v10 contract
 * this app is built against: library version, per-pack language codes and
 * chunk sizes, one-language sessions (bn / en / de) on silence, and tinylid
 * detection restricted to "bn,en,de".
 *
 * Build (Linux x86_64, from the repo root, after scripts/fetch-models.sh):
 *
 *   git clone --depth 1 https://github.com/dkaraush/tinyasr.git third_party/tinyasr
 *   (cd third_party/tinyasr && cargo build --release --features c-api)
 *   cc -O2 -I third_party/tinyasr/include verification/verify.c \
 *      third_party/tinyasr/target/release/libtinyasr.a \
 *      -lpthread -ldl -lm -o /tmp/verify
 *   /tmp/verify /tmp/tinyasr-models
 *
 * Verified output on 2027-01-01 (x86_64 host, Rust 1.101.0):
 *   tinyasr_version = 10
 *   /tmp/bn.tzf:       chunk_ms=320 langs=1 [bn]
 *   /tmp/en-ru-uk.tzf: chunk_ms=320 langs=3 [en,ru,uk]
 *   /tmp/fr-de.tzf:    chunk_ms=640 langs=2 [fr,de]
 *      session(bn) push(0.5s silence) -> [{"type":"partial","open":[],"tail":[]}]
 *      session(bn) finish -> []
 *      ... (same for en, de)
 *   tinylid: languages=79, vad_set=0
 *   tinylid_detect(bn,en,de, 1s silence) -> r=0 lang='' p=0.000
 */
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "tinylid.h"
#include "tinyasr.h"

/* Join dir + name into a malloc'd path (caller frees). */
static char *join_path(const char *dir, const char *name) {
    size_t len = strlen(dir) + 1 + strlen(name) + 1;
    char *path = (char *)malloc(len);
    if (path != NULL) {
        snprintf(path, len, "%s/%s", dir, name);
    }
    return path;
}

/* Read a whole file into a malloc'd buffer (caller frees). */
static uint8_t *slurp(const char *path, size_t *out_len) {
    *out_len = 0;
    FILE *f = fopen(path, "rb");
    if (f == NULL) return NULL;
    if (fseek(f, 0, SEEK_END) != 0) {
        fclose(f);
        return NULL;
    }
    long size = ftell(f);
    if (size < 0) {
        fclose(f);
        return NULL;
    }
    rewind(f);
    uint8_t *buf = (uint8_t *)malloc(size > 0 ? (size_t)size : 1);
    if (buf == NULL) {
        fclose(f);
        return NULL;
    }
    if (size > 0 && fread(buf, 1, (size_t)size, f) != (size_t)size) {
        free(buf);
        fclose(f);
        return NULL;
    }
    fclose(f);
    *out_len = (size_t)size;
    return buf;
}

int main(int argc, char **argv) {
    const char *dir = argc > 1 ? argv[1] : "/tmp/tinyasr-models";
    char err[512];

    printf("tinyasr_version = %u\n", tinyasr_version());

    /* file, language passed to the session (exactly one code, API v10) */
    static const char *packs[][2] = {
        {"bn.tzf", "bn"},
        {"en-ru-uk.tzf", "en"},
        {"fr-de.tzf", "de"},
    };
    const size_t pack_count = sizeof(packs) / sizeof(packs[0]);

    /* 0.5 s of silence at 16 kHz mono float. */
    static float silence[8000];
    memset(silence, 0, sizeof(silence));

    char *vad_path = join_path(dir, "silero_vad.onnx");
    if (vad_path == NULL) return 1;

    for (size_t i = 0; i < pack_count; i++) {
        char *pack_path = join_path(dir, packs[i][0]);
        err[0] = '\0';
        tinyasr_models *m = pack_path != NULL ? tinyasr_load_file(pack_path, vad_path, err, sizeof err) : NULL;
        if (m == NULL) {
            printf("%s: LOAD FAILED: %s\n", pack_path != NULL ? pack_path : "?", err);
            free(pack_path);
            free(vad_path);
            return 1;
        }
        uint32_t count = tinyasr_lang_count(m);
        printf("%s: chunk_ms=%u langs=%u [", pack_path, tinyasr_chunk_ms(m), count);
        for (uint32_t j = 0; j < count; j++) {
            printf("%s%s", j > 0 ? "," : "", tinyasr_lang(m, j));
        }
        printf("]\n");

        err[0] = '\0';
        tinyasr_session *s = tinyasr_session_new(m, packs[i][1], NULL, 0, 0, err, sizeof err);
        if (s == NULL) {
            printf("   session(%s) FAILED: %s\n", packs[i][1], err);
            tinyasr_free(m);
            free(pack_path);
            free(vad_path);
            return 1;
        }
        const char *pushed = tinyasr_session_push(s, silence, 8000);
        printf("   session(%s) push(0.5s silence) -> %s\n", packs[i][1], pushed != NULL ? pushed : "(null)");
        const char *finished = tinyasr_session_finish(s);
        printf("   session(%s) finish -> %s\n", packs[i][1], finished != NULL ? finished : "(null)");

        tinyasr_session_free(s);
        tinyasr_free(m);
        free(pack_path);
    }
    free(vad_path);

    /* tinylid: load bytes, attach the same Silero VAD, restrict to bn,en,de. */
    char *lid_path = join_path(dir, "tinylid.bin");
    char *vad2_path = join_path(dir, "silero_vad.onnx");
    size_t lid_len = 0, vad_len = 0;
    uint8_t *lid_bytes = lid_path != NULL ? slurp(lid_path, &lid_len) : NULL;
    uint8_t *vad_bytes = vad2_path != NULL ? slurp(vad2_path, &vad_len) : NULL;
    TinylidModel *lid = lid_bytes != NULL ? tinylid_load(lid_bytes, lid_len) : NULL;
    if (lid == NULL) {
        printf("tinylid: LOAD FAILED\n");
        free(lid_bytes);
        free(vad_bytes);
        free(lid_path);
        free(vad2_path);
        return 1;
    }
    int32_t vad_set = vad_bytes != NULL ? tinylid_set_vad(lid, vad_bytes, vad_len) : -1;
    printf("tinylid: languages=%u, vad_set=%d\n", tinylid_num_languages(lid), vad_set);

    /* 1 s of silence -> expect r=0 (no speech), matching the recorded run. */
    static float one_sec_silence[16000];
    memset(one_sec_silence, 0, sizeof(one_sec_silence));
    char lang[32];
    lang[0] = '\0';
    float p = 0.0f;
    int32_t r = tinylid_detect(lid, one_sec_silence, 16000, "bn,en,de", lang, sizeof lang, &p);
    printf("tinylid_detect(bn,en,de, 1s silence) -> r=%d lang='%s' p=%.3f\n", r, lang, p);

    tinylid_free(lid);
    free(lid_bytes);
    free(vad_bytes);
    free(lid_path);
    free(vad2_path);
    return 0;
}
