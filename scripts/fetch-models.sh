#!/usr/bin/env bash
#
# Download the 6 TinyASR model files (3 language packs + VAD + tinylid +
# tinypar), verify each .gz against its pinned SHA-256 and gunzip them.
#
# Usage: scripts/fetch-models.sh [--to DIR] [--gz-only]
#        default DIR=/tmp/tinyasr-models
#
# Default mode also gunzips: for host-side verification (verification/verify.c).
# --gz-only keeps just the verified .gz files: CI uses it to bundle the packs
# into app/src/main/assets/models/ so the APK works fully offline.
# --bn-only bundles just bn + VAD + tinypar (the LtsEBD Bangla-only APK).
# The app
# unpacks them into filesDir/tinyasr/ on first launch; see ModelManager.kt).

set -euo pipefail

OUT="/tmp/tinyasr-models"
GZ_ONLY=0
BN_ONLY=0
NO_LID=0
while [ "$#" -gt 0 ]; do
    case "$1" in
        --to) OUT="$2"; shift 2 ;;
        --gz-only) GZ_ONLY=1; shift ;;
        --bn-only) BN_ONLY=1; shift ;;
        --no-lid) NO_LID=1; shift ;;
        -h|--help) echo "Usage: $0 [--to DIR] [--gz-only] [--bn-only] [--no-lid]"; exit 0 ;;
        *) echo "unknown argument: $1" >&2; exit 2 ;;
    esac
done

BASE="https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models"
mkdir -p "$OUT"
if [ "$BN_ONLY" -eq 1 ]; then
    # Drop any non-Bangla packs left in a restored CI cache / reused dir so
    # the bundled APK really stays Bangla-only.
    rm -f "$OUT/en-ru-uk.tzf.gz" "$OUT/en-ru-uk.tzf" \
          "$OUT/fr-de.tzf.gz" "$OUT/fr-de.tzf" \
          "$OUT/tinylid.bin.gz" "$OUT/tinylid.bin"
fi

sha256_of() {
    if command -v sha256sum >/dev/null 2>&1; then
        sha256sum "$1" | awk '{print $1}'
    else
        shasum -a 256 "$1" | awk '{print $1}'
    fi
}

# remote.gz  sha256-of-.gz  compressed-bytes
MODELS="
bn.tzf.gz acf676cdf33b97072f83224a5af7af105f1a4d86d7e448b6a4afc5d387cba791 35834382
en-ru-uk.tzf.gz 5215d4e6c90b9c119f1267862d83833ba5b6ea9c28c5df4ebefe4265e26f2f53 33400935
fr-de.tzf.gz bad824503ae2250abab9004e36e863746e540209e01200a2294314e185a6b226 32274593
silero_vad.onnx.gz 4f4fd094f7d05a852d037c5c190c91fd2c0b87047f4f788da63ad7322e7fbc13 1936861
tinylid.bin.gz 40237963d6012b31ac8a62a3efe887f0a1a1a07ed6dd99bf0b3e48b739029876 3877996
tinypar.tpar.gz cc84c450dd4e4fd84932e09f1e4154cced22ce2026a2e949d26ceeca072a4d50 714826
"

printf '%s\n' "$MODELS" | while read -r file sha size; do
    [ -n "$file" ] || continue
    if [ "$BN_ONLY" -eq 1 ]; then
        case "$file" in
            bn.tzf.gz|silero_vad.onnx.gz|tinypar.tpar.gz) ;;
            *) continue ;;
        esac
    fi
    if [ "$NO_LID" -eq 1 ] && [ "$file" = "tinylid.bin.gz" ]; then
        continue
    fi
    gz="$OUT/$file"
    if [ ! -f "$gz" ] || [ "$(sha256_of "$gz")" != "$sha" ]; then
        echo "==> downloading $file ($size bytes)"
        curl -fL --progress-bar -o "$gz.part" "$BASE/$file"
        mv "$gz.part" "$gz"
    else
        echo "==> already verified: $file"
    fi
    actual="$(sha256_of "$gz")"
    if [ "$actual" != "$sha" ]; then
        echo "ERROR: SHA-256 mismatch for $file" >&2
        echo "  expected $sha" >&2
        echo "  got      $actual" >&2
        rm -f "$gz"
        exit 1
    fi
    if [ "$GZ_ONLY" -eq 1 ]; then
        echo "    verified (bundled as .gz) -> $gz"
    else
        unpacked="$OUT/${file%.gz}"
        gzip -dc "$gz" > "$unpacked.part"
        mv "$unpacked.part" "$unpacked"
        echo "    verified + unpacked -> $unpacked"
    fi
done

echo
echo "All models ready in $OUT:"
ls -lh "$OUT"
