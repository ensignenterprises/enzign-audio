#!/usr/bin/env bash
# Invoked by Gradle from apps/desktop after jpackage has created the JVM image.
set -euo pipefail
cd build
app='image/Enzign Archive'
# dbus-java authenticates to the session bus using UnixSystem in this module.
grep -qw jdk.security.auth "$app/lib/runtime/release" || { echo "Missing jdk.security.auth" >&2; exit 1; }
dest='packages/Enzign-Archive-x86_64.AppImage'
mkdir -p packages
runtime=${1:?expected verified AppImage runtime}
# The download cache uses private temporary files. SquashFS assigns root
# ownership, so the installed library and corresponding source must be readable.
sources="$app/lib/app/licenses/libmpv/linux-x86_64/sources"
chmod a+r "$app/lib/app/libmpv_linux-x86_64.so" "$sources"/*
# jpackage may drop the execute bit, and the mounted image is read-only.
chmod a+rx "$app/lib/app/enzign-engine"
(cd "$sources" && sha256sum --check --strict SHA256SUMS)
cp ../src/main/resources/audio.png "$app/audio.png"
ln -s audio.png "$app/.DirIcon"
cat > "$app/enzign-audio.desktop" <<'DESKTOP'
[Desktop Entry]
Type=Application
Name=Enzign Archive
Icon=audio
Exec=AppRun
Categories=AudioVideo;Audio;Player;
Terminal=false
DESKTOP
cat > "$app/AppRun" <<'LAUNCH'
#!/bin/sh
exec "$(dirname "$0")/bin/Enzign Archive" "$@"
LAUNCH
chmod +x "$app/AppRun"
mksquashfs "$app" image.squashfs -noappend -all-root -processors 2 -no-progress
cat "$runtime" image.squashfs > "$dest"
chmod +x "$dest"
"$dest" --appimage-extract 'audio.png' >/dev/null
