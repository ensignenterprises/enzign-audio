#!/usr/bin/env bash
# Unpacks the archive at MEDIA_URL into a new folder, if its checksum is MEDIA_SHA256.
set -euo pipefail
archive="$RUNNER_TEMP/media.archive"
curl -fsSL --proto '=https' -o "$archive" "$MEDIA_URL"
echo "$MEDIA_SHA256  $archive" | shasum -a 256 -c -
mkdir -p "$1"
case "$MEDIA_URL" in
  *.zip) unzip -q "$archive" -d "$1" ;;
  *) tar -xzf "$archive" -C "$1" ;;
esac
