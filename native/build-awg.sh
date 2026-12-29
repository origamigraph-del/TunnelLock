#!/usr/bin/env bash
# Tests native/awg (AmneziaWG and WireGuard behind a SOCKS proxy) and builds it for Android
# (arm64-v8a, armeabi-v7a, and x86_64 for the emulator tests) as libawgexec.so: an
# executable with a library name, so Android unpacks it into the app's native library
# directory, the only place an app may run programs from.
#
# amneziawg-go and everything else it uses are pinned by native/awg/go.mod and go.sum:
# Go refuses a module whose checksum differs.
#
# Usage: native/build-awg.sh <android-ndk-dir> <output-dir>
# Output: <output-dir>/<abi>/libawgexec.so
set -Eeuo pipefail

NDK=$(realpath "$1")
OUT=$(realpath -m "$2")
API=28
cd "$(dirname "$0")/awg"
PATH="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin:$PATH"

run() { # <title> <command...>
    local title=$1 log
    shift
    log=$(mktemp)
    if ! "$@" >"$log" 2>&1; then
        echo "::error title=$title failed::$(tail -30 "$log" | cut -c1-300 | sed -e 's/%/%25/g' | sed ':a;N;$!ba;s/\n/%0A/g')"
        exit 1
    fi
}

export GOFLAGS=-mod=readonly
run "AmneziaWG vet" go vet .
run "AmneziaWG tests" go test -count=1 .

for ABI in arm64-v8a armeabi-v7a x86_64; do
    case $ABI in
        arm64-v8a) export GOARCH=arm64 CC=aarch64-linux-android$API-clang ;;
        armeabi-v7a) export GOARCH=arm GOARM=7 CC=armv7a-linux-androideabi$API-clang ;;
        x86_64) export GOARCH=amd64 CC=x86_64-linux-android$API-clang ;;
    esac
    mkdir -p "$OUT/$ABI"
    # cgo, so that names are looked up the way Android wants. 16 KB pages: newer phones need them.
    run "AmneziaWG build $ABI" env GOOS=android CGO_ENABLED=1 go build -buildmode=pie -trimpath \
        -ldflags "-s -w -extldflags=-Wl,-z,max-page-size=16384" -o "$OUT/$ABI/libawgexec.so" .
    needed=$(llvm-readelf -d "$OUT/$ABI/libawgexec.so" | grep NEEDED | sed -E 's/.*\[(.*)\]/\1/' | tr '\n' ' ')
    echo "::notice title=AmneziaWG $ABI::$(du -k "$OUT/$ABI/libawgexec.so" | cut -f1) KB, needs: $needed"
done
