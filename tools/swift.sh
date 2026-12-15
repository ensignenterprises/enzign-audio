#!/usr/bin/env bash
# Runs `swift` with the arguments given: the local toolchain when there is one
# (macOS with Xcode, or Linux with swift.org's), otherwise the pinned swift.org
# image in Docker, so the Swift package builds and tests on any Linux machine.
# Usage: tools/swift.sh build --package-path apps/ios/EnzignKit
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
if command -v swift >/dev/null 2>&1 && swift --version >/dev/null 2>&1; then
  cd "$root"
  exec swift "$@"
fi
command -v docker >/dev/null 2>&1 || { echo "Install Swift (swift.org) or Docker to build the iOS package." >&2; exit 2; }
image="swift:6.2.4-noble@sha256:27e5cc21c07d96c69772d5ac5051c96fbb5c0ea4732ffcc598f173d8a29e4670"
cache="${XDG_CACHE_HOME:-$HOME/.cache}/enzign-swift"
mkdir -p "$cache"
exec docker run --rm -u "$(id -u):$(id -g)" -e HOME=/cache -v "$cache:/cache" -v "$root:/w" -w /w "$image" swift "$@"
