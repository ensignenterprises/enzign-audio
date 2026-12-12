#!/usr/bin/env bash
# Invoked by Gradle from apps/desktop after jpackage has created the JVM image.
set -euo pipefail
cd build
app='image/Enzign Audio'
# dbus-java authenticates to the session bus using UnixSystem in this module.
grep -qw jdk.security.auth "$app/lib/runtime/release" || { echo "Missing jdk.security.auth" >&2; exit 1; }
dest='packages/Enzign-Audio-x86_64.AppImage'
mkdir -p packages downloads
runtime=downloads/runtime-x86_64
if [ ! -f "$runtime" ]; then
  curl -fLSs --retry 3 -H "Accept: application/octet-stream" \
    https://api.github.com/repos/AppImage/type2-runtime/releases/assets/657374641 -o "$runtime"
fi
echo "617aa77314d57c8b8e4fae9c3f0b35af7b30d5529cb69e98f64f92510ed98a46  $runtime" | sha256sum -c -
cp ../src/main/resources/audio.png "$app/audio.png"
ln -s audio.png "$app/.DirIcon"
cat > "$app/enzign-audio.desktop" <<'DESKTOP'
[Desktop Entry]
Type=Application
Name=Enzign Audio
Icon=audio
Exec=AppRun
Categories=AudioVideo;Audio;Player;
Terminal=false
DESKTOP
cat > "$app/AppRun" <<'LAUNCH'
#!/bin/sh
exec "$(dirname "$0")/bin/Enzign Audio" "$@"
LAUNCH
chmod +x "$app/AppRun"
mksquashfs "$app" image.squashfs -noappend -all-root -processors 2 -no-progress
cat "$runtime" image.squashfs > "$dest"
chmod +x "$dest"
"$dest" --appimage-extract 'audio.png' >/dev/null
