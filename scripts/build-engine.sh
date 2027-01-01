#!/usr/bin/env bash
#
# Build the TinyASR Rust engine (dkaraush/tinyasr, Apache-2.0) as a static
# library for arm64 Android and install it where CMake expects it:
#   app/src/main/cpp/lib/arm64-v8a/libtinyasr.a
#
# The upstream C API is v10; build from git, NOT crates.io (the published
# crates.io crate is still GPL-3.0). The commit is pinned for reproducible
# builds; bump TINYASR_COMMIT (and the verbatim headers in
# app/src/main/cpp/include/) only deliberately.
#
# Requirements: Android NDK 27 (sdkmanager "ndk;27.0.12077973"), Rust stable
# with the aarch64-linux-android target. Rust is installed via rustup when
# missing; CI preinstalls it with dtolnay/rust-toolchain.
#
# Env overrides: ANDROID_HOME / ANDROID_SDK_ROOT, ANDROID_NDK_HOME,
# ANDROID_API (default 26 = minSdk), TINYASR_COMMIT, TINYASR_REPO.

set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TINYASR_REPO="${TINYASR_REPO:-https://github.com/dkaraush/tinyasr.git}"
TINYASR_COMMIT="${TINYASR_COMMIT:-388ffb2eb7d3ba39d9c6b39272f2d6a47b1dc454}"
ANDROID_API="${ANDROID_API:-26}"
DEST_DIR="$ROOT/app/src/main/cpp/lib/arm64-v8a"
SRC_DIR="$ROOT/third_party/tinyasr"

log() { printf '[build-engine] %s\n' "$*"; }
die() { printf '[build-engine] ERROR: %s\n' "$*" >&2; exit 1; }

# ---------------------------------------------------------------- SDK / NDK
SDK_ROOT="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [ -z "$SDK_ROOT" ]; then
    for d in "$HOME/Android/Sdk" "/usr/local/lib/android/sdk" "$HOME/Library/Android/sdk"; do
        if [ -d "$d" ]; then SDK_ROOT="$d"; break; fi
    done
fi
[ -n "$SDK_ROOT" ] && [ -d "$SDK_ROOT" ] || die "Android SDK not found (set ANDROID_HOME, or install to ~/Android/Sdk)"

NDK_ROOT="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"
if [ -z "$NDK_ROOT" ] || [ ! -d "$NDK_ROOT" ]; then
    NDK_ROOT=""
    if [ -d "$SDK_ROOT/ndk" ]; then
        NDK_ROOT="$(ls -d "$SDK_ROOT"/ndk/27.* 2>/dev/null | sort -V | tail -n 1 || true)"
        [ -n "$NDK_ROOT" ] || NDK_ROOT="$(ls -d "$SDK_ROOT"/ndk/* 2>/dev/null | sort -V | tail -n 1 || true)"
    fi
fi
[ -n "$NDK_ROOT" ] && [ -d "$NDK_ROOT" ] || die "Android NDK not found under $SDK_ROOT/ndk (install: sdkmanager \"ndk;27.0.12077973\")"

case "$(uname -s)-$(uname -m)" in
    Linux-x86_64)    HOST_TAG="linux-x86_64" ;;
    Darwin-arm64)    HOST_TAG="darwin-arm64" ;;
    Darwin-x86_64)   HOST_TAG="darwin-x86_64" ;;
    *)               die "unsupported host: $(uname -s)-$(uname -m)" ;;
esac
TOOLCHAIN="$NDK_ROOT/toolchains/llvm/prebuilt/$HOST_TAG/bin"
CLANG="$TOOLCHAIN/aarch64-linux-android${ANDROID_API}-clang"
[ -x "$CLANG" ] || die "NDK clang missing: $CLANG"
[ -x "$TOOLCHAIN/llvm-ar" ] || die "NDK llvm-ar missing under $TOOLCHAIN"

log "SDK : $SDK_ROOT"
log "NDK : $NDK_ROOT"
log "API : $ANDROID_API (host $HOST_TAG)"
log "TinyASR @ $TINYASR_COMMIT"

# --------------------------------------------------------------------- Rust
if ! command -v cargo >/dev/null 2>&1; then
    log "cargo not found - installing rustup (stable, minimal profile)..."
    curl --proto '=https' --tlsv1.2 -sSf https://sh.rustup.rs \
        | sh -s -- -y --profile minimal --default-toolchain stable
    export PATH="$HOME/.cargo/bin:$PATH"
fi

if command -v rustup >/dev/null 2>&1; then
    # Upstream uses edition 2024 + stable target_feature: needs a recent stable.
    rustup toolchain install stable --profile minimal >/dev/null 2>&1 || true
    rustup default stable >/dev/null 2>&1 || true
    rustup target add aarch64-linux-android >/dev/null
else
    log "WARNING: rustup not on PATH - assuming the aarch64-linux-android target is already installed"
fi
log "rustc: $(rustc --version)"

# ------------------------------------------------- fetch pinned upstream tree
if [ ! -d "$SRC_DIR/.git" ]; then
    mkdir -p "$SRC_DIR"
    git -C "$SRC_DIR" init -q
    git -C "$SRC_DIR" remote add origin "$TINYASR_REPO"
fi
git -C "$SRC_DIR" fetch -q --depth=1 origin "$TINYASR_COMMIT"
git -C "$SRC_DIR" checkout -q --detach FETCH_HEAD
log "upstream checked out at $(git -C "$SRC_DIR" rev-parse --short HEAD)"

# --------------------------------------------------------------------- build
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$CLANG"
export AR="$TOOLCHAIN/llvm-ar"
export CC_aarch64_linux_android="$CLANG"
export CXX_aarch64_linux_android="$TOOLCHAIN/aarch64-linux-android${ANDROID_API}-clang++"

(cd "$SRC_DIR" && cargo build --release --features c-api --target aarch64-linux-android)

SRC_A="$SRC_DIR/target/aarch64-linux-android/release/libtinyasr.a"
[ -f "$SRC_A" ] || die "expected build output missing: $SRC_A"

mkdir -p "$DEST_DIR"
cp "$SRC_A" "$DEST_DIR/libtinyasr.a"

BYTES="$(wc -c < "$DEST_DIR/libtinyasr.a" | tr -d ' ')"
log "installed $DEST_DIR/libtinyasr.a ($BYTES bytes)"
if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$DEST_DIR/libtinyasr.a" | awk '{printf "[build-engine] sha256: %s\n", $1}'
elif command -v shasum >/dev/null 2>&1; then
    shasum -a 256 "$DEST_DIR/libtinyasr.a" | awk '{printf "[build-engine] sha256: %s\n", $1}'
fi

if "$TOOLCHAIN/llvm-nm" "$DEST_DIR/libtinyasr.a" 2>/dev/null | grep -q ' T tinyasr_version'; then
    log "symbol check OK: tinyasr_version exported"
else
    log "WARNING: symbol check did not find tinyasr_version in libtinyasr.a"
fi
log "done - now build the app: ./gradlew assembleDebug"
