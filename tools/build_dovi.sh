#!/bin/bash
# Builds SamFlix's Dolby Vision converter (native/dovi: libdovi + JNI bridge) for the four
# Android ABIs into app/src/main/jniLibs, where Gradle packs it into the APK. Needs Rust with
# the Android targets and the NDK (CI runners have it). Without it the app still builds; the
# Profile 7 conversion just isn't there.
set -eu
export ANDROID_NDK_HOME=${ANDROID_NDK_LATEST_HOME:-${ANDROID_NDK_HOME:-}}
command -v cargo-ndk >/dev/null || cargo install cargo-ndk --version 4.1.2 --locked
cd "$(dirname "$0")/../native/dovi"
cargo ndk -t arm64-v8a -t armeabi-v7a -t x86_64 -t x86 -P 23 -o ../../app/src/main/jniLibs build --release --locked
ls -la ../../app/src/main/jniLibs/*
