#!/usr/bin/env bash
# Generates apps/ios/EnzignArchive.xcodeproj with the pinned XcodeGen and pins
# its Swift packages to apps/ios/EnzignKit/Package.resolved. macOS only.
set -euo pipefail
cd "$(dirname "$0")/.."
python3 tools/prepare-kokoro.py assets
tools/build-kokoro-ios.sh
version=2.49.1
sha256=85a9fc411a8d0c1679093b9cd56f6cc4d6b360758eb8a0819cc730e10730f63b
tool=out/tools/xcodegen-$version/xcodegen/bin/xcodegen
if [ ! -x "$tool" ]; then
  mkdir -p "out/tools/xcodegen-$version"
  zip="out/tools/xcodegen-$version.zip"
  curl -fsSL -o "$zip" "https://github.com/yonaskolb/XcodeGen/releases/download/$version/xcodegen.zip"
  echo "$sha256  $zip" | shasum -a 256 -c - >/dev/null
  unzip -q -o "$zip" -d "out/tools/xcodegen-$version"
fi
spec=apps/ios/project.yml
if [ -n "${SPOTIFY_CLIENT_ID:-}" ]; then spec=apps/ios/project-spotify.yml; fi
"$tool" generate --spec "$spec" --quiet
resolved=apps/ios/EnzignArchive.xcodeproj/project.xcworkspace/xcshareddata/swiftpm
mkdir -p "$resolved"
cp apps/ios/EnzignKit/Package.resolved "$resolved/Package.resolved"
