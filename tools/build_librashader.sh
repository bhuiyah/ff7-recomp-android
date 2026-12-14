#!/usr/bin/env bash
# Build librashader (RetroArch slang shader presets, #114) for Android arm64: the Vulkan and OpenGL (ES) runtimes (#125).
# Needs rustup with the aarch64-linux-android target. Output: build/librashader/librashader.so
# Source: external/librashader at librashader-capi-v0.12.1 (MPL-2.0 OR GPL-3.0).
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
source "$(dirname "${BASH_SOURCE[0]}")/env.sh"
NDKBIN="$ANDROID_SDK_ROOT/ndk/28.2.13676358/toolchains/llvm/prebuilt/windows-x86_64/bin"
export PATH="$HOME/.cargo/bin:$PATH"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$NDKBIN/aarch64-linux-android29-clang.cmd"
export CC_aarch64_linux_android="$NDKBIN/aarch64-linux-android29-clang.cmd"
export CXX_aarch64_linux_android="$NDKBIN/aarch64-linux-android29-clang++.cmd"
export AR_aarch64_linux_android="$NDKBIN/llvm-ar.exe"
export CARGO_PROFILE_RELEASE_STRIP=symbols
# The APK has no libc++_shared.so: link the C++ runtime (glslang, SPIRV-Cross) statically.
export CXXSTDLIB_aarch64_linux_android=c++_static
# No build-machine folders in the library: crate sources (panic locations) as cargo/..., the
# tree as librashader/..., the C++ parts' __FILE__ the same way (FF7_PREFIX_MAP for the rest).
HOME_W="$(cygpath -w "$HOME")"
SRC_W="$(cygpath -w "$ROOT/external/librashader")"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS="-C link-arg=-lc++abi -C link-arg=-Wl,-soname,librashader.so --remap-path-prefix=$HOME_W=home --remap-path-prefix=$HOME_W\\.cargo=cargo --remap-path-prefix=$SRC_W=librashader"
export CFLAGS_aarch64_linux_android="$FF7_PREFIX_MAP -ffile-prefix-map=$(cygpath -m "$HOME")=home"
export CXXFLAGS_aarch64_linux_android="$CFLAGS_aarch64_linux_android"
cd "$ROOT/external/librashader"
cargo build -p librashader-capi --release --target aarch64-linux-android \
  --no-default-features --features runtime-vulkan,runtime-opengl --lib
mkdir -p "$ROOT/build/librashader"
cp target/aarch64-linux-android/release/liblibrashader_capi.so "$ROOT/build/librashader/librashader.so"
cp include/librashader.h include/librashader_ld.h "$ROOT/build/librashader/"
ls -la "$ROOT/build/librashader"
