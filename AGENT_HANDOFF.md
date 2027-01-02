# AGENT HANDOFF / IMPORT PACK — TinyASR voice-typing Android app (bn / en / de)

> Import this file into any agent as full project context. It is self-contained: it contains the
> original request, all verified research, exact model URLs + SHA-256 hashes, the upstream C API v10
> contract, Android architecture and parameters, licensing constraints, pitfalls discovered during
> implementation, the complete workspace file map, exact build commands, and host-verification output.
> Date of research/verification: **2027-01-01** (Asia/Dhaka). User location: Gazipur, Dhaka Division, BD.

---

## 0. Original user request

> "can you make an android app for voice typing only bn en and german language, by using telegrams tinyasr? deep down and tell me if possible and how?"

Follow-up: "Gimme everything to import for other agents in MD file" → this document.

Interpretation: deep technical feasibility analysis + concrete implementation path for an Android
voice-typing app restricted to **Bengali (`bn`), English (`en`), German (`de`)**, powered by
Telegram's TinyASR. Delivered both a deep-dive report (`README.md`) and a build-ready Android
starter project (`android/`, `scripts/`, `verification/`).

**Status right now:** research complete, models downloaded + SHA-256 verified, upstream Rust engine
built on Linux host, exact language codes/session behaviour verified via C harness, Android JNI shim
compiled with `gcc -Wall -Wextra` (clean, all 17 symbols exported matching Kotlin `external` funs),
all Kotlin/Gradle/Manifest/CMake files written. **No `.apk` was built** because the sandbox has no
Android SDK/NDK/JDK Gradle wrapper. Next agent should build/test on a machine with Android SDK 35 +
NDK 27 and an arm64 device.

---

## 1. Verdict & headline numbers

**Fully possible, 100% offline, on-device, no cloud/API key/per-minute cost, Apache-2.0.**

- TinyASR = zero-dependency Rust `staticlib` (edition 2024, ~60M params) with C API + 38 INT4
  Zipformer/Zapformer packs covering 75 languages. Weights stay INT4 in RAM.
- For bn/en/de: **~104 MB compressed download / ~114 MB unpacked**, **~100–120 MiB RAM for ONE
  loaded pack**, ~39–48× realtime on a Samsung Galaxy Z Fold7, CPU only (ARM NEON/dotprod/i8mm).
- **Bengali is the killer feature:** FLEURS WER 14.4 / CER 4.6, Common Voice 17 WER 9.9 / CER 2.6.
  Google MLKit has no Bengali; Apple Bengali FLEURS WER is 71.4%. TinyASR beats Whisper Small/Large
  v3 on Bengali and most South Asian languages.
- English 7.8 WER, German 7.7 WER on FLEURS; Apple Speech is slightly better (7.4 / 6.8), Whisper
  Small/Large better on clean Western-European audio, at 15–90× the download size.
- **Hard constraint:** C API v10 allows **exactly ONE language per recognition session**. No
  multi-language decoding, no mid-sentence code-switching in one pass.

---

## 2. Sources (all verified, with citations)

1. [1](https://huggingface.co/TelegramMessenger/TinyASR) — official model card: packs, FLEURS/CV17
   benchmark table, sizes, Apache-2.0, `train/finetune.sh`, points to Telegram-Android as reference.
2. [2](https://github.com/dkaraush/tinyasr) — Rust source, `include/tinyasr.h` (v10),
   `include/tinylid.h`, `Cargo.toml` (`license = "Apache-2.0"`, `crate-type = ["rlib","staticlib"]`,
   `features = { std, c-api }`, zero dependencies).
3. [5](https://www.unite.ai/telegram-relicenses-tinyasr-and-its-models-under-apache-2-0/) — licence
   switch GPL-3.0-or-later → Apache-2.0 on 29 Dec 2026 (models too).
4. [7](https://thenewstack.io/telegram-tinyasr-apache-license/) — crates.io `0.1.0` still GPL-3.0;
   build from git `main` for Apache-2.0.
5. [2](https://github.com/harsh-m-patil/sonic/issues/80) — detailed analysis of Telegram-Android's
   JNI integration (`TMessagesProj/jni/tinyasr` pinned at `e20edf8`, `tinyasr_jni.c`,
   `tinylid_jni.c`, `org.telegram.ui.Dictation`, AudioRecord settings, one engine thread,
   big-core pinning, older pre-v10 multi-language API).
6. [1](https://github.com/ampl0/tinyasr) — independent open-source offline Android app built on
   TinyASR: no INTERNET permission, live captions, file transcription, `RecognitionService`,
   `app/src/main/cpp/tinyasr_jni.c`, crash-recovery via inflight marker.
7. [5](https://computingforgeeks.com/telegram-tinyasr-linux/) — `.tzf.gz` must be gunzipped before
   `tinyasr_load_file`; example C harness; independent WER/speed numbers.
8. [10](https://aimlapi.com/blog/tinyasr) and [8](https://www.orcarouter.ai/blog/tinyasr-telegram-on-device-speech-model) —
   independent tests: digit/zero-count errors, weaker on meetings/noise, small footprint.

Direct API/resource URLs:
- `https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/<file>`
- `https://raw.githubusercontent.com/dkaraush/tinyasr/main/include/tinyasr.h`
- `https://raw.githubusercontent.com/dkaraush/tinyasr/main/include/tinylid.h`
- `https://dkaraush.github.io/tinyasr/benchmark.html`, `https://dkaraush.github.io/tinyasr/web/`

---

## 3. Exact model catalog (downloaded + SHA-256 verified 2027-01-01)

Base URL: `https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/`

| File | Compressed bytes (MiB) | Unpacked | SHA-256 | Role |
|---|---:|---:|---|---|
| `bn.tzf.gz` | 35,834,382 (34.17) | 39 MB | `acf676cdf33b97072f83224a5af7af105f1a4d86d7e448b6a4afc5d387cba791` | Bengali `bn`, TZF7 |
| `en-ru-uk.tzf.gz` | 33,400,935 (31.85) | 37 MB | `5215d4e6c90b9c119f1267862d83833ba5b6ea9c28c5df4ebefe4265e26f2f53` | English `en` (benchmark pack), TZF3 |
| `fr-de.tzf.gz` | 32,274,593 (30.78) | 36 MB | `bad824503ae2250abab9004e36e863746e540209e01200a2294314e185a6b226` | German `de`, TZF5 |
| `silero_vad.onnx.gz` | 1,936,861 (1.85) | 2.2 MB | `4f4fd094f7d05a852d037c5c190c91fd2c0b87047f4f788da63ad7322e7fbc13` | **required** VAD + EOU |
| `tinylid.bin.gz` | 3,877,996 (3.70) | 4.3 MB | `40237963d6012b31ac8a62a3efe887f0a1a1a07ed6dd99bf0b3e48b739029876` | optional LID (79 classes) |
| `tinypar.tpar.gz` | 714,826 (0.68) | 791 KB | `cc84c450dd4e4fd84932e09f1e4154cced22ce2026a2e949d26ceeca072a4d50` | optional paragraphing |

Totals: 3 packs + VAD = **103.85 MB download / ~114 MB unpacked**; with LID + para =
**108.42 MB download / ~119 MB unpacked**.

Pack-selection notes:
- Use dedicated `bn.tzf.gz` (TZF7, 34.17 MiB), NOT the older `gu-bn-pa-si-or-as.tzf.gz`
  (38,290,793 B / 36.5 MiB) — newer pack has the published 14.4% WER.
- English appears in 4 packs: `en-ru-uk` (31.85 MiB, published 7.8% FLEURS English WER),
  `en-es-it-pt` (30.71), `en-fa` (28.72), `en-km` (28.73). `en-ru-uk` is the benchmarked choice;
  `en-fa`/`en-km` save ~3 MiB if size matters more than benchmark certainty.
- `tinyasr_load_file()` checks TZF magic and **does not decompress** — always gunzip first.

---

## 4. Upstream C API v10 contract (verbatim essentials from `tinyasr.h`, `tinylid.h`)

`#define TINYASR_VERSION 10`. Lines from header: *"ONE LANGUAGE PER RECOGNITION. tinyasr_session_new
and tinyasr_file_new take exactly one language code; none (NULL, "") or a list ("en,ru") is an error,
whatever the model. tinyasr never guesses the language."*

```c
uint32_t tinyasr_version(void); // 10

// Load from uncompressed .tzf and silero_vad.onnx (v5/v6); copies model bytes.
// _file variant streams tensors from disk so raw file buffer is not held in RAM.
tinyasr_models *tinyasr_load(const uint8_t *asr, size_t asr_len, const uint8_t *vad, size_t vad_len,
                             char *err, size_t err_len);
tinyasr_models *tinyasr_load_file(const char *asr_path, const char *vad_path, char *err, size_t err_len);
int tinyasr_set_para_file(tinyasr_models *m, const char *para_path, char *err, size_t err_len);
void tinyasr_free(tinyasr_models *m);
uint32_t tinyasr_chunk_ms(const tinyasr_models *m);      // observed 320 / 320 / 640 ms
uint32_t tinyasr_lang_count(const tinyasr_models *m);
const char *tinyasr_lang(const tinyasr_models *m, uint32_t i);

// Threads: call RIGHT AFTER load, BEFORE any session/file. Pin calling thread to big cores
// (sched_setaffinity via /sys/devices/system/cpu/cpuN/cpu_capacity), <= 4 threads.
void tinyasr_set_threads(tinyasr_models *m, uint32_t threads);
typedef void (*tinyasr_task)(void *ctx, size_t i);
typedef void (*tinyasr_parallel_for)(void *user, size_t n, tinyasr_task task, void *ctx);
void tinyasr_set_parallel_for(tinyasr_models *m, tinyasr_parallel_for pf, void *user, uint32_t threads);

// Streaming recognition; audio = mono float 16 kHz [-1,1]; lang = ONE code; beam 0 -> default 4.
typedef tinyasr_session tinyasr_session;
tinyasr_session *tinyasr_session_new(const tinyasr_models *m, const char *lang, double (*clock)(void),
                                     uint32_t beam, int low_cpu, char *err, size_t err_len);
const char *tinyasr_session_push(tinyasr_session *s, const float *pcm, size_t n); // JSON events
const char *tinyasr_session_finish(tinyasr_session *s);                          // JSON events
const char *tinyasr_session_lang(const tinyasr_session *s);
void tinyasr_session_set_context(tinyasr_session *s, const char *title, const char *description,
                                 const char *caption, float score); // BPE vocabulary biasing
void tinyasr_session_free(tinyasr_session *s);

// Full-context second pass (higher accuracy, sliding window ~2-3 MiB audio RAM)
typedef tinyasr_file tinyasr_file;
tinyasr_file *tinyasr_file_new(const tinyasr_models *m, const char *lang, uint32_t beam,
                               char *err, size_t err_len);
void tinyasr_file_push(tinyasr_file *f, const float *pcm, size_t n);
void tinyasr_file_finish(tinyasr_file *f);
const char *tinyasr_file_next(tinyasr_file *f); // JSON array {"text","start","end"}, NULL when drained
void tinyasr_file_free(tinyasr_file *f);

// tinylid.h
typedef struct TinylidModel TinylidModel;
TinylidModel *tinylid_load(const uint8_t *model, size_t len);
void tinylid_free(TinylidModel *m);
uint32_t tinylid_num_languages(const TinylidModel *m);   // observed 79
const char *tinylid_language(const TinylidModel *m, uint32_t i);
int32_t tinylid_set_vad(TinylidModel *m, const uint8_t *vad, size_t len); // silero_vad.onnx bytes
int64_t tinylid_speech(const TinylidModel *m, const float *audio, size_t n, float *out);
int32_t tinylid_detect(const TinylidModel *m, const float *audio, size_t n,
                       const char *candidates, char *lang_out, size_t lang_len, float *p_out);
int32_t tinylid_restrict(const TinylidModel *m, const float *probs, const char *langs, float *out);
void tinylid_set_threads(TinylidModel *m, uint32_t threads);
```

**JSON event schema** (`session_push` / `session_finish` return UTF-8 JSON arrays, valid until next call):
```json
{"type":"commit","words":[{"text":"Hello,","start":0.52,"end":0.9}]}
{"type":"replace","words":[...]}
{"type":"partial","open":[...],"tail":[...]}
{"type":"eou","at":3.1,"p":0.93}
```
- `commit` → append `words[].text` to committed transcript.
- `replace` → reset committed and use these words (tinypar full-context paragraphs).
- `partial` → replace live preview with `open + tail` word texts.
- `eou` → end-of-turn; `p > 0.5` = sentence ended.

**Thread-safety:** returned strings owned by object; per-object C API is NOT thread-safe; model handles
can serve multiple sessions if each call is on one thread. Every function tolerates NULL object.

---

## 5. Verified runtime facts (host harness `verification/verify.c`)

Built `cargo build --release --features c-api` from `dkaraush/tinyasr` main with Rust 1.101.0
(libtinyasr.a = 29 MB), compiled C harness against real unpacked models. Exact output:

```
tinyasr_version = 10
/tmp/bn.tzf:       chunk_ms=320 langs=1 [bn]
/tmp/en-ru-uk.tzf: chunk_ms=320 langs=3 [en,ru,uk]
/tmp/fr-de.tzf:    chunk_ms=640 langs=2 [fr,de]
   session(bn) push(0.5s silence) -> [{"type":"partial","open":[],"tail":[]}]
   session(bn) finish -> []
   session(en) push(0.5s silence) -> [{"type":"partial","open":[],"tail":[]}]
   session(en) finish -> []
   session(de) push(0.5s silence) -> [{"type":"partial","open":[],"tail":[]}]
   session(de) finish -> []
tinylid: languages=79, vad_set=0
tinylid_detect(bn,en,de, 1s silence) -> r=0 lang='' p=0.000
```

Also: `gcc -Wall -Wextra -fsyntax-only` and `gcc -c` on `android/app/src/main/cpp/tinyasr_jni.c`
(with JDK `jni.h` + stub `android/log.h`) → clean, all 17 `Java_com_example_tinyasrvoice_NativeEngine_*`
symbols exported and matched 1:1 with Kotlin `external fun` declarations.

---

## 6. Android architecture & exact parameters

```
mic ──► AudioRecord(VOICE_RECOGNITION, 16000 Hz, CHANNEL_IN_MONO, ENCODING_PCM_16BIT,
                   buffer >= max(getMinBufferSize, 3200*4), 100 ms / 3200-byte reads)
          │  PCM16 LE → float32 [-1,1] in JNI (int16 / 32768.0f)
          ▼
ONE engine HandlerThread ("tinyasr-engine") — all native calls for model handle happen here
   ├── ModelManager: HttpURLConnection download → SHA-256 verify → GZIPInputStream unpack
   │                 → atomic .part/.tmp rename into filesDir/tinyasr/
   ├── JNI nativeLoad(): sched_setaffinity to big cores → tinyasr_load_file()
   │                     → tinyasr_set_threads(m, bigCores ≤ 4) → tinyasr_set_para_file()
   ├── optional tinylid_detect(pcm, "bn,en,de") on first 64000 bytes (~4 s) → replay prefix
   ├── tinyasr_session_new(m, "bn"|"en"|"de", NULL, beam=4, low_cpu=false)
   ├── tinyasr_session_push(≤5120 bytes = 320 ms per call) → JSON events → live preview
   ├── tinyasr_session_finish()
   └── optional 2nd pass: tinyasr_file_new(m, lang, 4), 16000-byte (0.5 s) slices,
                          drain tinyasr_file_next(), replace transcript
          │
          ▼
Main thread / RecognitionService / InputMethodService
```

Telegram-Android reference settings [2](https://github.com/harsh-m-patil/sonic/issues/80):
`VOICE_RECOGNITION`, 16 kHz mono PCM16, `CHUNK = 3200` (100 ms), `MAX_PUSH = 320 ms`, 10-minute
cap, refcounted model handles, beam 4 on high-end / 2 on low-end, pin calling thread to big cores
(`cpu_capacity` within 90% of max if ≥2 such cores, else 60%; max 4 threads), separate threads for
tinylid on the "beside" cores during dictation.

**Language strategy decision:**
- API v10 = one language per session → keep **ONE `tinyasr_models` resident** (~120 MiB), free and
  reload on switch (3 resident ≈ 360 MiB is too much for budget phones).
- Implemented both: explicit chips (`বাংলা / English / Deutsch`) + optional "Auto" using `tinylid`
  restricted to `"bn,en,de"` on first ~4 s, then load that pack and replay buffered audio from t=0
  (otherwise first seconds are lost).
- Code-switching limitation: `tinyasr_session_set_context()` helps; true seamless bn+en mixing would
  require fine-tuning a custom pack with `train/finetune.sh` and float32 checkpoints.

**Delivery modes implemented:**
1. `MainActivity` — standalone UI, language chips, mic button, editable transcript, Copy/Share/Clear,
   prefetches all 3 packs on first launch on background thread so no audio is dropped while downloading.
2. `VoiceTypingService : RecognitionService` — system-wide voice input (Settings → System → Voice
   input); maps `RecognizerIntent.EXTRA_LANGUAGE` (`bn-BD`, `en-*`, `de-*`) → `Lang`; emits
   `EXTRA_PARTIAL_RESULTS` and `EXTRA_RESULTS`; declared with
   `android:permission="android.permission.RECORD_AUDIO"` + `@array/recognizer` meta-data.
3. `VoiceKeyboardService : InputMethodService` — minimal voice-only keyboard with language buttons +
   mic; commits final text via `currentInputConnection.commitText(text, 1)`; checks `RECORD_AUDIO`
   and opens MainActivity to grant if missing; declared with `android.permission.BIND_INPUT_METHOD`
   + `@xml/method`.

**Permissions:** `RECORD_AUDIO` (recognition) + `INTERNET` (model download only; can be removed if
packs are bundled via assets / Play Asset Delivery). Audio and transcripts never leave the phone.

---

## 7. Licensing & legal constraints

- Since **29 Dec 2026**: `dkaraush/tinyasr` code, 38 INT4 packs and 40 float32 checkpoints are
  **Apache-2.0** → closed-source/commercial apps allowed [5](https://www.unite.ai/telegram-relicenses-tinyasr-and-its-models-under-apache-2-0/).
- Many Dec 17–28 articles still say GPL-3.0 — trust current `LICENSE` in git `main`.
- `crates.io` `tinyasr 0.1.0` is still GPL-3.0 → **build from git `main`** [7](https://thenewstack.io/telegram-tinyasr-apache-license/).
- Silero VAD = MIT; training corpus = YODAS v3 (CC BY 3.0) → include attribution in app.
- **Do NOT copy Telegram-Android's Java/JNI code** (Telegram-Android is GPL-2.0 and its pinned
  submodule API is pre-v10). The JNI shim in this project is original against `tinyasr.h` v10.
- `ampl0/tinyasr` reference app's bundled engine is GPL-3.0 — learn architecture, don't copy code.

---

## 8. Pitfalls & honest limitations (learned the hard way)

1. **Rust ≥1.86 required**: system Rust 1.85.1 fails compiling upstream `main` with `E0658`
   (safe `#[target_feature]`). Use `rustup toolchain install stable`.
2. **`.gz` is not accepted** by `tinyasr_load_file` — gunzip `.tzf.gz` and `silero_vad.onnx.gz`.
3. **v10 one-language-per-session** — older tutorials/examples pass a language list or `NULL` and
   will fail. Follow `include/tinyasr.h` v10, not Telegram-Android's older `session_new`.
4. **Native crash cannot be caught in Java** — verify SHA-256, unpack atomically, lazy-load models
   (never in `Application.onCreate`), keep one pack resident, log `tinyasr_load_file` errors.
5. **JNI macro pitfall**: `#define ENGINE "Java_..."` cannot be concatenated as a token prefix in
   C; must use `#define ENGINE(name) Java_com_example_tinyasrvoice_NativeEngine_##name` and
   `ENGINE(nativeVersion)(...)`. Also `0f` is invalid in C (use `0.0f`). Both were caught by
   `gcc -Wall -Wextra`.
6. **Not thread-safe per object** — route all native calls through one engine thread; convert PCM16
   to float32 in JNI; push ≤ 320 ms per call.
7. **Performance**: pin calling thread to big cores before `tinyasr_set_threads`; ~1.5× with 2
   threads on Snapdragon 8 Elite; short bursts otherwise get parked on little cores (~4× slower).
8. **Accuracy caveats**: number/zero-count errors and weak multi-speaker meeting performance in
   independent tests; editable transcript rather than auto-send; English/German slightly behind
   Apple Speech; no diarization, no translation, no mid-sentence code-switching.
9. **First-use download size**: ~104 MB; if bundling, Play base AAB cap is 150 MB → prefer
   download-on-demand or Play Asset Delivery.

---

## 9. Workspace file map (`/home/user/tinyasr-voice-typing/`, 182 KB total)

```
README.md                                        Deep-dive report + build guide (presented to user)
AGENT_HANDOFF.md                                 THIS FILE — self-contained import pack
android/
  settings.gradle.kts                            pluginManagement google()/mavenCentral()
  build.gradle.kts                               AGP 8.7.3, Kotlin 2.0.21
  gradle.properties
  app/build.gradle.kts                           namespace com.example.tinyasrvoice, minSdk 26,
                                                 compile/targetSdk 35, abiFilters arm64-v8a,
                                                 externalNativeBuild CMake 3.22.1
  app/src/main/AndroidManifest.xml               RECORD_AUDIO, INTERNET, MainActivity,
                                                 VoiceTypingService, VoiceKeyboardService
  app/src/main/res/values/strings.xml            app_name, @array/recognizer, Theme.TinyAsrVoice
  app/src/main/res/xml/method.xml                IME declaration
  app/src/main/cpp/CMakeLists.txt                imported libtinyasr.a + tinyasr_engine.so
  app/src/main/cpp/include/tinyasr.h             verbatim upstream Apache-2.0 header (v10)
  app/src/main/cpp/include/tinylid.h             verbatim upstream Apache-2.0 header
  app/src/main/cpp/include/TINYASR_LICENSE       upstream Apache-2.0 licence text
  app/src/main/cpp/tinyasr_jni.c                 253 lines, 17 JNI funcs, big-core pinning,
                                                 PCM16→f32, tinylid, file second pass
  app/src/main/java/com/example/tinyasrvoice/
    Models.kt          Lang enum (BN/EN/DE), ModelCatalog URLs+SHA-256, LangFiles
    NativeEngine.kt    System.loadLibrary("tinyasr_engine"), 17 @JvmStatic external funcs
    ModelManager.kt    download / SHA-256 / GZIPInputStream / atomic rename / readVad / readLid
    VoiceSession.kt    AudioRecord capture + engine HandlerThread + event parser +
                       tinylid auto-detect + replay + full-context 2nd pass
    VoiceTypingService.kt    RecognitionService
    VoiceKeyboardService.kt  InputMethodService + VoiceKeyboardState
    MainActivity.kt    programmatic UI, permission launcher, chip selector, prefetch, copy/share
scripts/
  build-engine.sh      rustup + NDK cross-compile aarch64-linux-android → libtinyasr.a
  fetch-models.sh      download + sha256sum -c + gunzip all 6 model files
verification/verify.c  host-side C harness proving v10 API, language codes, sessions, tinylid
```

No `gradlew` / Gradle wrapper jar is committed (generate with `gradle wrapper --gradle-version 8.9`
or open `android/` in Android Studio).

---

## 10. Exact build & test commands (for successor agent)

```bash
# Host-side verification of engine + models (optional, Linux x86_64)
cd /home/user/tinyasr-voice-typing
git clone --depth 1 https://github.com/dkaraush/tinyasr.git tinyasr-src
(cd tinyasr-src && cargo build --release --features c-api)
./scripts/fetch-models.sh --to /tmp/tinyasr-models
# point verify.c at the unpacked /tmp/tinyasr-models/*.tzf, *.onnx, *.bin
cc -O2 -I tinyasr-src/include verification/verify.c tinyasr-src/target/release/libtinyasr.a \
   -lpthread -ldl -lm -o /tmp/verify && /tmp/verify

# Android APK build
export ANDROID_HOME=/path/to/android-sdk   # SDK 34/35 + NDK 27 + CMake 3.22.1 + JDK 17+
cd /home/user/tinyasr-voice-typing/android
../scripts/build-engine.sh                 # writes app/src/main/cpp/lib/arm64-v8a/libtinyasr.a
gradle wrapper --gradle-version 8.9        # once, or use Android Studio
./gradlew assembleDebug
# -> app/build/outputs/apk/debug/app-debug.apk
```

`scripts/build-engine.sh` sets:
```bash
CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$NDK/toolchains/llvm/prebuilt/$HOST/bin/aarch64-linux-android24-clang"
AR="$NDK/toolchains/llvm/prebuilt/$HOST/bin/llvm-ar"
rustup toolchain install stable --profile minimal && rustup target add aarch64-linux-android
git clone --depth 1 https://github.com/dkaraush/tinyasr.git third_party/tinyasr
(cd third_party/tinyasr && cargo build --release --features c-api --target aarch64-linux-android)
```

Critical CMake/JNI glue:
```cmake
add_library(tinyasr_static STATIC IMPORTED)
set_target_properties(tinyasr_static PROPERTIES
    IMPORTED_LOCATION "${CMAKE_CURRENT_SOURCE_DIR}/lib/${ANDROID_ABI}/libtinyasr.a")
add_library(tinyasr_engine SHARED tinyasr_jni.c)
target_include_directories(tinyasr_engine PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}/include")
target_link_libraries(tinyasr_engine tinyasr_static log)
```
```c
#define ENGINE(name) Java_com_example_tinyasrvoice_NativeEngine_##name
JNIEXPORT jlong JNICALL ENGINE(nativeLoad)(JNIEnv *env, jclass c, jstring asrPath,
                                          jstring vadPath, jstring paraPath) { ... }
```

All 17 JNI/Kotlin function names (must stay in sync):
`nativeVersion`, `nativeLoad`, `nativeFree`, `nativeLangCount`, `nativeLang`,
`nativeSessionNew`, `nativeSessionPush`, `nativeSessionFinish`, `nativeSessionFree`,
`nativeFileNew`, `nativeFilePush`, `nativeFileFinish`, `nativeFileNext`, `nativeFileFree`,
`nativeLidLoad`, `nativeLidDetect`, `nativeLidFree`.

---

## 11. Open items / suggested next steps for successor agent

1. Build the APK with real Android SDK/NDK, install on an arm64 phone, test bn/en/de dictation and
   `tinylid` auto-detect with real speech; tune `eou` threshold and second-pass text joining.
2. Verify IME runtime `RECORD_AUDIO` permission flow on Android 13–15 (IMEs need a user-grant
   Activity; MainActivity is currently launched as fallback).
3. Optional: bundle packs in assets / Play Asset Delivery to remove `INTERNET` entirely.
4. Optional: add download size display + per-language delete/re-download UI (as in `ampl0/tinyasr`),
   and crash-recovery inflight marker for native failures.
5. Optional: fine-tune a custom bn+en code-switching pack using `checkpoints/float32/bn` and
   `train/finetune.sh` if mixed Bengali/English dictation is a core requirement.
6. Keep an eye on upstream API version changes (`tinyasr_version()` currently 10); Telegram-Android's
   pinned submodule is older, so always follow `include/tinyasr.h` from `main`.
