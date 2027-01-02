# LtsEBD — Bangla · English · Deutsch voice keyboard for Android (offline)

Bangla · English · Deutsch voice typing for Android, powered by
[Telegram's TinyASR](https://github.com/dkaraush/tinyasr) — 100% on-device,
no cloud, no API key, no INTERNET permission. Audio never leaves the phone.

Full research/verification notes live in [`AGENT_HANDOFF.md`](AGENT_HANDOFF.md).

## What you get

1. **Full keyboard (IME)** — type anywhere Android allows a keyboard:
   - Voice toolbar: mic toggle, live partial preview, floating-mic launch,
     emoji panel, keyboard switcher, hide. Keys pop a big preview on press
     with haptic feedback; long-press Space cycles Bangla → English →
     Deutsch; the
     Enter key shows the editor's action (Send/Search/Done/…)
   - **Suggestion strip** above the keys: clipboard-history button (📋 —
     tap an entry to paste it, long-press to delete it, "Clear all" to
     wipe; everything LtsEBD copies anywhere lands here), cursor keys
     ◀ ▶ (long-press = line start/end), and up to 3 on-device word
     suggestions from curated Bengali/English/German common-word lists —
     tap to replace the current word; Space autocorrects one-edit typos,
     and ↩ in the strip undoes the last correction. Toggles (suggestions,
     autocorrect, preview/vibration, clipboard retention) live in the
     keyboard settings screen (gear icon in system keyboard settings, or
     the app's KEYBOARD & FLOATING MIC card).
   - **বাংলা layout**: vowels, consonants, matras + virama (type ক + ্ + ষ
     for ক্ষ), a second letter row (য় ড় ঢ় ৎ ং ঃ ঁ ৳), danda ।, space,
     backspace with long-press repeat, Enter
   - **ENG layout**: QWERTY with shift + numbers row (for English words)
   - **Symbols layout**: ASCII + Bengali numerals (০-৯) and punctuation
   - **DEUTSCH layout**: QWERTZ with ä ö ü ß (shift for Ä Ö Ü SS)
   - **Emoji layout**: category tabs (faces/food/things) + your frequent
     emoji, one tap to insert
   - **Voice dictation follows the layout language** (বাংলা → Bangla model,
     EN → English model, DE → Deutsch model) and commits text directly
     into the focused field (partials are composing text; finals committed)
2. **Floating mic overlay** — a draggable 🎤 bubble over any app; tap it,
   dictate in the app-selected language in the popup (editable before copying),
   and the text is auto-copied to the clipboard to paste anywhere. The
   bubble snaps to the nearest screen edge when dragged and hides on
   long-press. (Android doesn't let overlays inject text into other
   apps' fields — only an IME can — hence clipboard. The keyboard itself
   inserts directly.)
3. **Standalone app** — pick বাংলা/English/Deutsch, speak → editable
   transcript → Copy/Share, plus one-tap buttons to enable the keyboard
   and start/stop the overlay. Colours follow the system light/dark mode.

On Xiaomi/HyperOS also allow **Autostart**, set battery to
**No restrictions**, and grant the overlay its **Display over other apps**
permission (the app links you there).

## Why these three languages, why TinyASR

- The dedicated `bn` pack is TinyASR's killer feature: FLEURS WER 14.4 /
  CER 4.6 — far ahead of Apple Speech for Bengali (71.4), and something
  Google ML Kit doesn't offer. CPU-only, ~39–48× realtime on modern phones.
- `en` (en-ru-uk pack, FLEURS 7.8) and `de` (fr-de pack, FLEURS 7.7) cover
  the owner's other two languages, in both the keyboard layouts and the
  voice models. All three packs are bundled (~110 MB APK); only one pack
  is resident in RAM at a time (~100–120 MiB) and it unloads when idle.
- TinyASR C API v10 takes exactly one language per session — the active
  keyboard layout (or the app's language chips) picks bn/en/de.
- Code, packs and checkpoints are **Apache-2.0** (since 29 Dec 2026).

## Bundled model (in APK assets, unpacked on first launch)

| File | Role | SHA-256 (of the `.gz`) |
|---|---|---|
| `bn.tzf.gz` | Bangla recognizer (TZF7) | `acf676cd…cba791` |
| `en-ru-uk.tzf.gz` | English recognizer (TZF3) | `5215d4e6…2f53` |
| `fr-de.tzf.gz` | German recognizer (TZF5) | `bad82450…b226` |
| `silero_vad.onnx.gz` | Voice activity (required) | `4f4fd094…c13` |
| `tinypar.tpar.gz` | Paragraphing (optional) | `cc84c450…da50` |

At build time CI fetches the `.gz` files and SHA-256-verifies them into
`assets/models/` (AAPT2 decompresses `.gz` assets at packaging time, so the
APK contains `bn.tzf` etc. — the app accepts either form and CI fails the
build if any pack is missing). Full hashes live in
[`Models.kt`](app/src/main/java/com/zahid/voice/Models.kt).

## Build

### GitHub Actions (the normal path)

- **Build check** (`.github/workflows/build-check.yml`) runs on every push
  and PR: installs SDK 35 + NDK 27 + CMake 3.22.1, sets up Rust, bundles the
  verified Bangla packs into `assets/models/`, builds the TinyASR engine
  with `scripts/build-engine.sh`, generates the Gradle 8.9 wrapper,
  assembles a debug APK, verifies its version, all 14 JNI exports and the
  bundled assets, and uploads `LtsEBD-<version>-debug.apk`.
- **Create Release** (`.github/workflows/create-release.yml`) runs on
  `v*.*.*` tags: same engine build, `assembleRelease`, zipalign +
  `apksigner` signing, then a GitHub Release with the APK and
  `SHA256SUMS.txt`. Version name comes from the tag; version code from
  line 2 of [`BUILD_VERSION.txt`](BUILD_VERSION.txt).

### Locally

Requirements: JDK 17, Android SDK 35 (platform + build-tools), NDK 27,
CMake 3.22.1, Rust stable.

```bash
export ANDROID_HOME=/path/to/android-sdk
./scripts/fetch-models.sh --gz-only --no-lid --to app/src/main/assets/models
./scripts/build-engine.sh        # Rust → app/src/main/cpp/lib/arm64-v8a/libtinyasr.a
gradle wrapper --gradle-version 8.9   # once, or use Android Studio
./gradlew assembleDebug
```

`scripts/build-engine.sh` clones `dkaraush/tinyasr` at the pinned commit
(`388ffb2…`, override with `TINYASR_COMMIT`) into `third_party/` (gitignored)
and cross-compiles with the NDK clang. Build from git, **not** crates.io:
the published `tinyasr 0.1.0` crate is still GPL-3.0, while git `main` is
Apache-2.0.

### Signing releases

CI signs with repository secrets when they exist:

| Secret | Value |
|---|---|
| `KEYSTORE_FILE` | base64-encoded keystore (JKS or PKCS#12) |
| `KEYSTORE_PASSWORD` | keystore password |
| `KEY_ALIAS` | signing key alias |
| `KEY_PASSWORD` | key password |

Without them the release workflow generates an ephemeral per-run key (the
APK installs but won't update over other builds). See README history/PR for
how the current release key was provisioned.

## Architecture

```
IME / overlay / activity mic
  → AudioRecord(VOICE_RECOGNITION, 16 kHz, mono, PCM16, 100 ms reads)
  → PCM16-to-float32 inside JNI
  → ONE HandlerThread ("tinyasr-engine") owns every native handle:
      pin to big cores → tinyasr_load_file(active pack + VAD) → set_threads(<=4)
      → tinyasr_session_new(activeLang) → push <=320 ms slices
      → JSON events: commit / replace / partial / eou
      → optional full-context second pass (tinyasr_file_*) replaces text
  → IME: composing preview → commitText · Overlay: clipboard · App: transcript
```

The JNI shim (`app/src/main/cpp/tinyasr_jni.c`, 14 exports) is original code
written against upstream `tinyasr.h` v10 — nothing copied from
Telegram-Android (GPL-2.0). Headers in `app/src/main/cpp/include/` are
verbatim upstream (Apache-2.0, see `TINYASR_LICENSE`).

Stack: Gradle 8.9 · AGP 8.7.3 · Kotlin 2.0.21 · JDK 17 · minSdk 26 ·
targetSdk 35 · arm64-v8a only · no AndroidX dependencies.

## Limitations

- Three explicit languages (bn/en/de), one model per session — there is
  no auto language detection. Mixed-language speech is heard through the
  active language's model and may be transliterated phonetically; switch
  layout (or app language chips) to match what you are saying.
- The overlay cannot insert text into other apps (Android security model);
  it copies to the clipboard for pasting. Direct insertion is the IME's job.
- Number/zero-count errors and weak multi-speaker audio are known TinyASR
  weaknesses — hence editable transcript + optional second pass.
- CI compiles and verifies the APK; on-device testing (IME in several
  apps, overlay drag/popup on HyperOS) is the owner's feedback loop.

## Credits & licensing

- Engine + models: [dkaraush/tinyasr](https://github.com/dkaraush/tinyasr)
  and [TelegramMessenger/TinyASR](https://huggingface.co/TelegramMessenger/TinyASR),
  Apache-2.0. Silero VAD is MIT; training corpus YODAS v3 is CC BY 3.0.
- This app's Kotlin/JNI/build code is original work written for this repo.
- Not affiliated with Telegram.
