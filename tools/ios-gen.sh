#!/usr/bin/env bash
# Generates the Swift API client (apps/ios/EnzignKit/Sources/EnzignAPI/generated)
# from api/public/openapi.yaml with the pinned swift-openapi-generator.
# Usage: tools/ios-gen.sh            regenerate in place
#        tools/ios-gen.sh --check    fail if the committed client is stale
set -euo pipefail
cd "$(dirname "$0")/.."
committed=apps/ios/EnzignKit/Sources/EnzignAPI/generated
out=$committed
if [ "${1:-}" = --check ]; then
  out=out/ios/generated-check
  rm -rf "$out"
fi
mkdir -p "$out"
tools/swift.sh run --package-path apps/ios/Generator swift-openapi-generator generate \
  --config apps/ios/EnzignKit/Sources/EnzignAPI/openapi-generator-config.yaml \
  --output-directory "$out" api/public/openapi.yaml >/dev/null
if [ "${1:-}" = --check ]; then
  if ! diff -ru "$committed" "$out" >/dev/null; then
    echo "$committed is stale: run 'mise run ios:gen' and commit the result." >&2
    diff -ru "$committed" "$out" | head -40 >&2
    exit 1
  fi
  echo "Generated Swift client is up to date."
fi
