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
# Give SwiftPM static libraries. With framework slices Xcode also embeds an
# empty onnxruntime.framework and fills it with an ad hoc signed stub.
slices=()
for framework in "$build"/framework_out/onnxruntime.xcframework/*/onnxruntime.framework; do
  library="$(dirname "$framework")/libonnxruntime.a"
  cp "$framework/onnxruntime" "$library"
  slices+=(-library "$library" -headers "$framework/Headers")
  # Every header the C API includes, directly or not, must belong to the module,
  # or Clang rejects it as a non-modular include. They are textual because some
  # (onnxruntime_ep_c_api.h) have no include guard and only work when included
  # from onnxruntime_c_api.h. The C++ headers stay out.
  headers=(onnxruntime_c_api.h)
  index=0
  while [ "$index" -lt "${#headers[@]}" ]; do
    while IFS= read -r included; do
      [ -f "$framework/Headers/$included" ] || continue
      case " ${headers[*]} " in *" $included "*) ;; *) headers+=("$included") ;; esac
    done < <(sed -n 's/^[[:space:]]*#[[:space:]]*include[[:space:]]*"\([^"]*\)".*/\1/p' "$framework/Headers/${headers[$index]}")
    index=$((index + 1))
  done
  {
    echo 'module onnxruntime {'
    printf '  header "%s"\n' "${headers[0]}"
    for header in "${headers[@]:1}"; do printf '  textual header "%s"\n' "$header"; done
    echo '  export *'
    echo '}'
  } > "$framework/Headers/module.modulemap"
done
output="$package/onnxruntime.xcframework"
if [ -d "$output" ]; then
  python3 -c 'import shutil, sys; shutil.rmtree(sys.argv[1])' "$output"
fi
xcrun xcodebuild -create-xcframework "${slices[@]}" -output "$output"
printf '%s\n' "$input" > "$stamp"
