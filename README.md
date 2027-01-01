# Ltsebd Voice — offline bn · en · de voice typing for Android

Android voice-typing app in **Bengali, English and German**, powered by
[Telegram's TinyASR](https://github.com/dkaraush/tinyasr) — 100% on-device,
no cloud, no API key, no per-minute cost. Audio and transcripts never leave
the phone. The model packs are **bundled inside the APK** and the app has no
`INTERNET` permission at all — it works fully offline from first launch.

Full research/verification notes live in [`AGENT_HANDOFF.md`](AGENT_HANDOFF.md).

## Why TinyASR

- Zero-dependency Rust engine (~60M params), INT4 Zipformer/Zapformer packs,
  CPU-only (ARM NEON/dotprod/i8mm), roughly 39–48× realtime on modern phones
  with ~100–120 MiB RAM for one loaded pack.
- **Bengali is the killer feature:** FLEURS WER 14.4 / CER 4.6 on the dedicated
  `bn` pack — far ahead of Apple Speech for Bengali (71.4) and something
  Google ML Kit doesn't offer at all.
- English 7.8 / German 7.7 FLEURS WER at ~33 MB per pack.
- Code, packs and checkpoints are **Apache-2.0** (since 29 Dec 2026).

**Hard constraint (C API v10): exactly one language per recognition session.**
No multi-language decoding and no mid-sentence code-switching in a single
pass. This app keeps one pack resident and reloads on switch; **Auto** mode
uses `tinylid` to pick bn/en/de from the first ~4 s of speech, then loads
that pack and replays the buffered audio so nothing is lost.

## Three ways to dictate

1. **Standalone app** (`MainActivity`) — language chips
   (বাংলা / English / Deutsch / Auto), mic button, editable transcript,
   Copy / Share / Clear. Unpacks the bundled packs on first launch.
2. **System voice input** (`VoiceTypingService : RecognitionService`) —
   Settings → System → Voice input; maps `EXTRA_LANGUAGE`
   (`bn-BD`, `en-*`, `de-*`) to a pack and streams partials/results.
3. **Voice keyboard** (`VoiceKeyboardService : InputMethodService`) —
   minimal bn/en/de/Auto + mic keyboard that commits text into any editor.

## Models (bundled in APK assets, unpacked into `filesDir/tinyasr/` on first launch)

| File | Pack | SHA-256 (of the `.gz`) |
|---|---|---|
| `bn.tzf.gz` | Bengali | `acf676cd…cba791` |
| `en-ru-uk.tzf.gz` | English | `5215d4e6…2f53` |
| `fr-de.tzf.gz` | German | `bad82450…e226` |
| `silero_vad.onnx.gz` | VAD (required) | `4f4fd094…c13` |
| `tinylid.bin.gz` | Auto language-ID (optional) | `40237963…9876` |
| `tinypar.tpar.gz` | Paragraphing (optional) | `cc84c450…da50` |

At build time CI fetches the `.gz` packs and SHA-256-verifies them into
`assets/models/`; at runtime `ModelManager` copies each pack out of the APK,
re-verifies its SHA-256 and gunzips it atomically (`.part` → rename) before
the native loader ever sees it — `tinyasr_load_file` does not decompress
`.gz` files itself. Full hashes live in
[`Models.kt`](app/src/main/java/com/example/tinyasrvoice/Models.kt).

## Build

### GitHub Actions (the normal path)

- **Build check** (`.github/workflows/build-check.yml`) runs on every push
  and PR: installs SDK 35 + NDK 27 + CMake 3.22.1, sets up Rust, bundles the
  SHA-256-verified model packs into `assets/models/`, builds the
  TinyASR engine with `scripts/build-engine.sh`, generates the Gradle 8.9
  wrapper, assembles a debug APK, verifies its version + all 17 JNI exports,
  and uploads `Ltsebd-<version>-debug.apk` as a workflow artifact.
- **Create Release** (`.github/workflows/create-release.yml`) runs on
  `v*.*.*` tags or manual dispatch: same engine build, `assembleRelease`,
  zipalign + `apksigner` signing, then a GitHub Release with the APK and
  `SHA256SUMS.txt`. Version name comes from the tag; version code from
  line 2 of [`BUILD_VERSION.txt`](BUILD_VERSION.txt).

### Locally

Requirements: JDK 17, Android SDK 35 (platform + build-tools), NDK 27,
CMake 3.22.1, Rust stable (≥ 1.86 era; edition-2024 upstream).

```bash
export ANDROID_HOME=/path/to/android-sdk
./scripts/fetch-models.sh --gz-only --to app/src/main/assets/models  # bundle packs (offline APK)
./scripts/build-engine.sh        # Rust → app/src/main/cpp/lib/arm64-v8a/libtinyasr.a
gradle wrapper --gradle-version 8.9   # once, or use Android Studio
./gradlew assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
```

`scripts/build-engine.sh` clones `dkaraush/tinyasr` at the pinned commit
(`388ffb2…`, override with `TINYASR_COMMIT`) into `third_party/` (gitignored)
and cross-compiles with the NDK clang (`aarch64-linux-android26-clang`).
Build from git, **not** crates.io: the published `tinyasr 0.1.0` crate is
still GPL-3.0, while git `main` is Apache-2.0.

Host-side engine verification (optional):

```bash
./scripts/fetch-models.sh --to /tmp/tinyasr-models
# build libtinyasr.a on the host, then:
cc -O2 -I third_party/tinyasr/include verification/verify.c \
   third_party/tinyasr/target/release/libtinyasr.a -lpthread -ldl -lm -o /tmp/verify
/tmp/verify /tmp/tinyasr-models
```

### Signing releases

CI signs with repository secrets when they exist (same names as in zBook):

| Secret | Value |
|---|---|
| `KEYSTORE_FILE` | base64-encoded `.jks`/`.p12` keystore |
| `KEYSTORE_PASSWORD` | keystore password |
| `KEY_ALIAS` | signing key alias |
| `KEY_PASSWORD` | key password |

Without them, the release workflow generates an **ephemeral per-run key**:
the APK installs, but will not update over other builds. Add the secrets
(Settings → Secrets and variables → Actions) for stable updateable releases.

## Architecture

```
mic ──► AudioRecord(VOICE_RECOGNITION, 16 kHz, mono, PCM16, 100 ms reads)
          │  PCM16 LE → float32 [-1,1] inside JNI (int16 / 32768.0f)
          ▼
ONE HandlerThread ("tinyasr-engine") — owns every native handle
   ├── nativeLoad(): pin thread to big cores → tinyasr_load_file()
   │                 → tinyasr_set_threads(≤4) → tinyasr_set_para_file()
   ├── Auto: tinylid_detect(prefix, "bn,en,de") → replay buffered prefix
   ├── tinyasr_session_new(lang) → push ≤320 ms slices → JSON events
   │     commit → append · replace → reset · partial → live preview · eou
   └── optional 2nd pass: tinyasr_file_* over the buffered audio replaces text
```

The JNI shim (`app/src/main/cpp/tinyasr_jni.c`, 17 exports) is original code
written against upstream `tinyasr.h` v10 — nothing copied from
Telegram-Android (GPL-2.0). Headers in `app/src/main/cpp/include/` are
verbatim upstream (Apache-2.0, see `TINYASR_LICENSE`).

Stack: Gradle 8.9 · AGP 8.7.3 · Kotlin 2.0.21 · JDK 17 · minSdk 26 ·
targetSdk 35 · arm64-v8a only · no AndroidX dependencies.

## Limitations (honest list)

- No mid-sentence bn↔en code-switching (API v10 is one-language-per-session);
  seamless mixing would need a custom fine-tuned pack (`train/finetune.sh`).
- Number/zero-count errors and weaker multi-speaker meeting audio are known
  TinyASR weaknesses — hence the editable transcript instead of auto-send.
- English/German trail Apple Speech slightly (7.8/7.7 vs 7.4/6.8 FLEURS WER).
- The APK is ~112 MB because the packs are bundled in assets — the price of
  true offline use with no `INTERNET` permission.
- CI compiles and verifies the APK; on-device dictation testing on a real
  arm64 phone (bn/en/de + Auto + IME permission flow) is still TODO.

## Credits & licensing

- Engine + models: [dkaraush/tinyasr](https://github.com/dkaraush/tinyasr)
  and [TelegramMessenger/TinyASR](https://huggingface.co/TelegramMessenger/TinyASR),
  Apache-2.0. Silero VAD is MIT; training corpus YODAS v3 is CC BY 3.0.
- This app's Kotlin/JNI/build code is original work written for this repo.
- Not affiliated with Telegram.
