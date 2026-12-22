#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")" && pwd)"
export JAVA_HOME="${JAVA_HOME:-/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home}"
export PATH="$HOME/.cargo/bin:$JAVA_HOME/bin:$PATH"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
export ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-$ANDROID_HOME/ndk/27.2.12479018}"

echo "==> [1/4] Rust unit tests"
(cd "$ROOT_DIR/rust-core" && cargo test)

echo "==> [2/4] UniFFI Kotlin bindings"
(cd "$ROOT_DIR/rust-core" && cargo build --release --lib && \
  cargo run --bin uniffi-bindgen -- generate \
    --library target/release/libcockpit_core.dylib \
    --language kotlin \
    --out-dir ../android/app/src/main/java)

# 16 KB pages, and no folder names of this computer inside the libraries
export RUSTFLAGS="-C link-arg=-Wl,-z,max-page-size=16384 --remap-path-prefix $HOME/.cargo=/cargo --remap-path-prefix $HOME/.rustup=/rustup --remap-path-prefix $ROOT_DIR=/src"
echo "==> [3/4] Android NDK cross-compile (arm64-v8a + armeabi-v7a)"
(cd "$ROOT_DIR/rust-core" && cargo ndk -t arm64-v8a -t armeabi-v7a -o ../android/app/src/main/jniLibs build --release)

echo "==> [4/4] Android Debug APK"
(cd "$ROOT_DIR/android" && ./gradlew assembleDebug)

APK="$ROOT_DIR/android/app/build/outputs/apk/debug/app-debug.apk"
echo "==> Done! APK ready at: $APK"
ls -lh "$APK"
