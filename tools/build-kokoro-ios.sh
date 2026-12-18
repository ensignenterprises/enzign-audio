#!/usr/bin/env bash
# Build a CPU-only static ORT framework for iOS and the hosted arm64 simulator.
set -euo pipefail
cd "$(dirname "$0")/.."
pin=fab30a46491a40f5e4c968b80e8a59acbbb91b53
source="$PWD/out/kokoro/ort-source"
build="$PWD/out/kokoro/ort-build"
package="$PWD/apps/ios/KokoroRuntime/build"
settings="$PWD/tools/kokoro-ios-settings.json"
stamp="$package/ort-input.sha256"
input="$(shasum -a 256 tools/build-kokoro-ios.sh "$settings" | shasum -a 256 | cut -d ' ' -f1)"
if [ -d "$package/onnxruntime.xcframework" ] && [ -f "$stamp" ] && [ "$(cat "$stamp")" = "$input" ]; then
  exit 0
fi
mkdir -p "$source" "$package"
if [ ! -d "$source/.git" ]; then
  git -C "$source" init -q
  git -C "$source" remote add origin https://github.com/microsoft/onnxruntime.git
fi
git -C "$source" fetch --depth=1 origin "$pin"
git -C "$source" checkout --detach "$pin"
git -C "$source" submodule update --init --recursive --depth 1
python3 "$source/tools/ci_build/github/apple/build_apple_framework.py" --build_dir "$build" "$settings"
for platform in iphoneos iphonesimulator; do
  cache="$build/intermediates/${platform}_arm64/Release/CMakeCache.txt"
  grep -Fxq 'onnxruntime_USE_TELEMETRY:BOOL=OFF' "$cache"
  grep -Fxq 'onnxruntime_USE_WINDOWS_TELEMETRY:BOOL=OFF' "$cache"
done
ditto "$build/framework_out/onnxruntime.xcframework" "$package/onnxruntime.xcframework"
for framework in "$package"/onnxruntime.xcframework/*/onnxruntime.framework; do
  mkdir -p "$framework/Modules"
  cat > "$framework/Modules/module.modulemap" <<'MODULE'
framework module onnxruntime {
  header "onnxruntime_c_api.h"
  export *
}
MODULE
done
printf '%s\n' "$input" > "$stamp"
