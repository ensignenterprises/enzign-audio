#!/usr/bin/env bash
# Builds the apps' Go code with gomobile, for Android or iOS by the output's
# extension: the tailcat bridge (transport/mobile) and the on-device library
# engine (server/embedded). Usage:
#   tools/build-transport.sh OUTPUT.aar           Android library
#   tools/build-transport.sh OUTPUT.xcframework   iOS framework (macOS with Xcode)
#
# Needs Go (pinned in mise.toml). Android also needs the NDK: set
# ANDROID_NDK_HOME, or ANDROID_HOME with the NDK under ndk/. The Android Gradle
# build calls this with the NDK it resolved.
set -euo pipefail

out="${1:?usage: tools/build-transport.sh OUTPUT.aar|OUTPUT.xcframework}"
root="$(cd "$(dirname "$0")/.." && pwd)"
case "$out" in /*) ;; *) out="$PWD/$out" ;; esac

case "$out" in
  *.aar)
    if [ -z "${ANDROID_NDK_HOME:-}" ]; then
      sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
      [ -n "$sdk" ] || { echo "Set ANDROID_NDK_HOME or ANDROID_HOME." >&2; exit 2; }
      ANDROID_NDK_HOME="$(find "$sdk/ndk" -mindepth 1 -maxdepth 1 -type d 2>/dev/null | sort -V | tail -n 1)"
      [ -n "$ANDROID_NDK_HOME" ] || { echo "No NDK under $sdk/ndk." >&2; exit 2; }
    fi
    export ANDROID_NDK_HOME
    target=(-target=android/arm64,android/arm,android/amd64 -androidapi 29 -javapkg com.ensignenterprises.audio)
    ;;
  *.xcframework)
    [ "$(uname -s)" = Darwin ] || { echo "iOS frameworks build only on macOS with Xcode." >&2; exit 2; }
    # Matches the app's deployment target in apps/ios/project.yml.
    target=(-target=ios,iossimulator -iosversion 17.0)
    ;;
  *) echo "Output must end in .aar or .xcframework." >&2; exit 2 ;;
esac

cd "$root/transport"
work="$root/out/transport"
mkdir -p "$work/bin" "$work/tmp" "$(dirname "$out")"
# gomobile runs gobind from PATH, so build both from the module's pinned tools.
go build -o "$work/bin/" golang.org/x/mobile/cmd/gomobile golang.org/x/mobile/cmd/gobind
export PATH="$work/bin:$PATH"
# Large builds can exceed a small tmpfs.
export GOTMPDIR="$work/tmp" TMPDIR="$work/tmp"

# tailcat's release tags omit Tailscale features it doesn't use; the app
# needs no SSH or SFTP server either.
# go list -m reports no directory until the module is downloaded, as on a
# clean CI runner, so download it first.
go mod download github.com/tailscale/tailcat
tailcat="$(go list -m -f '{{.Dir}}' github.com/tailscale/tailcat)"
tags="$(tr -d '[:space:]' <"$tailcat/build-tags.txt"),ts_omit_ssh"
rm -rf "$out"
gomobile bind \
  "${target[@]}" \
  -tags "$tags" \
  -trimpath -ldflags "-s -w -buildid=" \
  -o "$out" ./mobile github.com/ensignenterprises/enzign-audio/server/embedded
rm -f "${out%.aar}-sources.jar"
