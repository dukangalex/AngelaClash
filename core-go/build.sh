#!/usr/bin/env bash
# Build libclash_core.so (mihomo v1.19.35, c-shared) for arm64-v8a and
# x86_64 into ../app/src/main/jniLibs/. Reproducible: pinned mihomo tree
# via go.mod replace, pinned NDK, -trimpath.
#
# Env overrides: GO_BIN, NDK_HOME, ANDROID_API (default 26), OUT_DIR.
set -euo pipefail
cd "$(dirname "$0")"

GO_BIN="${GO_BIN:-$HOME/go/bin/go}"
NDK_HOME="${NDK_HOME:-$HOME/workspace/.buildtools/android-sdk/ndk/28.2.13676358}"
ANDROID_API="${ANDROID_API:-26}"
OUT_DIR="${OUT_DIR:-../app/src/main/jniLibs}"
MIHOMO_VERSION="v1.19.35"

# Keep Go caches off the small /tmp tmpfs; GOPATH must not equal GOROOT
# (~/go holds the toolchain here).
export GOROOT="${GOROOT:-$HOME/go}"
export GOPATH="${GOPATH:-$HOME/workspace/.gopath}"
export GOCACHE="${GOCACHE:-$HOME/workspace/.gocache}"
export GOTMPDIR="${GOTMPDIR:-$HOME/workspace/.gotmp}"
export TMPDIR="$GOTMPDIR"
mkdir -p "$GOTMPDIR" "$GOPATH" "$GOCACHE"

TOOLCHAIN="$NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin"
[ -x "$TOOLCHAIN/clang" ] || { echo "NDK clang not found under $NDK_HOME" >&2; exit 1; }

build() { # abi goarch clang-target
  local abi="$1" goarch="$2" target="$3"
  mkdir -p "$OUT_DIR/$abi"
  echo "== $abi ($goarch) =="
  CGO_ENABLED=1 GOOS=android GOARCH="$goarch" \
  CC="$TOOLCHAIN/${target}${ANDROID_API}-clang" \
  CXX="$TOOLCHAIN/${target}${ANDROID_API}-clang++" \
  "$GO_BIN" build -buildmode=c-shared -tags "foss with_gvisor cmfa" -trimpath \
    -ldflags "-X github.com/metacubex/mihomo/constant.Version=$MIHOMO_VERSION -s -w" \
    -o "$OUT_DIR/$abi/libclash_core.so" .
  # c-shared also emits a .h next to the .so; keep it in core-go/ as the
  # ABI reference instead of shipping it in jniLibs.
  mv -f "$OUT_DIR/$abi/libclash_core.h" "./libclash_core.h"
  ls -lh "$OUT_DIR/$abi/libclash_core.so"
}

build arm64-v8a arm64 aarch64-linux-android
build x86_64    amd64 x86_64-linux-android
echo "done"
