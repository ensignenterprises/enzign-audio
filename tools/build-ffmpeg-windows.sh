#!/usr/bin/env bash
# Builds ffmpeg.exe and ffprobe.exe for the Windows server (ADR 0030), with
# only what the server uses: local files, audio decoders and an AAC encoder.
# No other library goes in, so the source archive beside them is all of the
# source (LGPL-2.1-or-later). Usage: tools/build-ffmpeg-windows.sh OUTPUT-DIR
#
# Needs gcc-mingw-w64-x86-64-win32, nasm, make, curl and xz on Linux. The archive's checksum is
# that of the release signed by FFmpeg's key FCF986EA15E6E293A5644F10B4322F04D67658D8.
set -euo pipefail

version=9.0.3
sha256=ca9648b3add91f598ae8fecdddc18d8e58adc210efff22fd14a3ed39664aa7da
out="${1:?usage: tools/build-ffmpeg-windows.sh OUTPUT-DIR}"
mkdir -p "$out"
out="$(cd "$out" && pwd)"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

archive="ffmpeg-$version.tar.xz"
[ -f "$out/$archive" ] || curl -fsSL --retry 3 -o "$out/$archive" "https://ffmpeg.org/releases/$archive"
echo "$sha256  $out/$archive" | sha256sum --check --quiet || { rm -f "$out/$archive"; exit 1; }
tar -xf "$out/$archive" -C "$work"
cd "$work/ffmpeg-$version"

# The demuxers match audioproc.StandaloneFormats. Covers are copied, never decoded.
# shellcheck disable=SC2054 # FFmpeg takes lists with commas
options=(
  --target-os=mingw32 --arch=x86_64 --cross-prefix=x86_64-w64-mingw32-
  --extra-ldflags=-static --disable-debug --disable-doc --disable-ffplay
  --disable-autodetect --disable-network --disable-everything
  --enable-protocol=file,fd,pipe
  --enable-demuxer=aac,aiff,ape,asf,caf,flac,mov,mp3,ogg,wav,wv,w64
  --enable-decoder=aac,aac_latm,ac3,adpcm_g722,adpcm_g726,adpcm_g726le,adpcm_ima_dk3,adpcm_ima_dk4,adpcm_ima_qt,adpcm_ima_wav,adpcm_ms,adpcm_swf,adpcm_yamaha,alac,als,amrnb,amrwb,ape,atrac3,atrac3p,dca,dsd_lsbf,dsd_msbf,eac3,flac,g729,gsm,gsm_ms,ilbc,mace3,mace6,mp1,mp1float,mp2,mp2float,mp3,mp3adu,mp3adufloat,mp3float,mp3on4,mp3on4float,opus,pcm_alaw,pcm_bluray,pcm_dvd,pcm_f32be,pcm_f32le,pcm_f64be,pcm_f64le,pcm_mulaw,pcm_s16be,pcm_s16be_planar,pcm_s16le,pcm_s16le_planar,pcm_s24be,pcm_s24le,pcm_s24le_planar,pcm_s32be,pcm_s32le,pcm_s32le_planar,pcm_s8,pcm_u16be,pcm_u16le,pcm_u24be,pcm_u24le,pcm_u32be,pcm_u32le,pcm_u8,qdm2,qdmc,speex,truespeech,vorbis,wavpack,wmalossless,wmapro,wmav1,wmav2,wmavoice
  --enable-parser=aac,aac_latm,ac3,amr,dca,gsm,flac,mjpeg,mpegaudio,opus,png,vorbis
  --enable-encoder=aac,pcm_f32le,pcm_s16le
  --enable-muxer=image2pipe,mp4,null,pcm_f32le,pcm_s16le,wav
  --enable-bsf=aac_adtstoasc
  --enable-filter=abuffer,abuffersink,aformat,anull,aresample,atrim,ebur128
)
./configure "${options[@]}" >"$work/configure.log" || { tail -n 40 "$work/configure.log" ffbuild/config.log; exit 1; }
make -j"$(nproc)" ffmpeg.exe ffprobe.exe >"$work/make.log" 2>&1 || { tail -n 60 "$work/make.log"; exit 1; }
x86_64-w64-mingw32-strip ffmpeg.exe ffprobe.exe
cp ffmpeg.exe ffprobe.exe "$out/"
cp COPYING.LGPLv2.1 "$out/LICENSE.txt"
cat >"$out/README.txt" <<TEXT
FFmpeg $version, under the GNU Lesser General Public License, version 2.1 or
later (LICENSE.txt). The server starts ffmpeg.exe and ffprobe.exe as separate
programs. You may replace them with your own builds.

$archive in this folder is the unchanged source from
https://ffmpeg.org/releases/$archive
Enzign Archive built it with this command and mingw-w64, then ran strip:

./configure ${options[*]}
make ffmpeg.exe ffprobe.exe
TEXT
ls -l "$out"
