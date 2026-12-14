#!/usr/bin/env bash
# Builds the tailcat bridge (transport/mobile) into an Android library with
# gomobile. Usage: tools/build-transport.sh OUTPUT.aar
#
# Needs Go (pinned in mise.toml) and the Android NDK: set ANDROID_NDK_HOME,
# or ANDROID_HOME with the NDK under ndk/. The Android Gradle build calls
# this with the NDK it resolved.
set -euo pipefail

out="${1:?usage: tools/build-transport.sh OUTPUT.aar}"
root="$(cd "$(dirname "$0")/.." && pwd)"
case "$out" in /*) ;; *) out="$PWD/$out" ;; esac

if [ -z "${ANDROID_NDK_HOME:-}" ]; then
  sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
  [ -n "$sdk" ] || { echo "Set ANDROID_NDK_HOME or ANDROID_HOME." >&2; exit 2; }
  ANDROID_NDK_HOME="$(find "$sdk/ndk" -mindepth 1 -maxdepth 1 -type d 2>/dev/null | sort -V | tail -n 1)"
  [ -n "$ANDROID_NDK_HOME" ] || { echo "No NDK under $sdk/ndk." >&2; exit 2; }
fi
export ANDROID_NDK_HOME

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
gomobile bind \
  -target=android/arm64,android/arm,android/amd64 \
  -androidapi 29 \
  -javapkg com.ensignenterprises.audio \
  -tags "$tags" \
  -trimpath -ldflags "-s -w -buildid=" \
  -o "$out" ./mobile
rm -f "${out%.aar}-sources.jar"
