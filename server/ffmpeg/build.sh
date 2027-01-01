#!/usr/bin/env bash
# Builds ffmpeg and ffprobe with only what the server uses: local files, every
# audio decoder FFmpeg has, and an AAC encoder. The only other library is zlib,
# for compressed MP4 headers and ID3 tags, so the source archive beside them is
# all the source that FFmpeg's license (LGPL-2.1-or-later) asks for. That also
# keeps out DVD decryption, which distributions' FFmpeg packages can pull in.
#
# Usage: server/ffmpeg/build.sh windows|linux OUTPUT-DIR
#   windows  for the installer (ADR 0030). Needs gcc-mingw-w64-x86-64-win32
#            and libz-mingw-w64-dev.
#   linux    for the Docker image, which runs this in deploy/Dockerfile. Needs
#            clang, lld, llvm, and TARGET and SYSROOT (with zlib) for the machine
#            to build for.
# Both need nasm, make, curl and xz on Linux. The archive's checksum is that of
# the release signed by FFmpeg's key FCF986EA15E6E293A5644F10B4322F04D67658D8.
set -euo pipefail

version=9.1
sha256=1a4d394ae63d190a526cd052eb4415c156b5c5e2df37efab41a7de0b8fde2433
usage="usage: server/ffmpeg/build.sh windows|linux OUTPUT-DIR"
system="${1:?$usage}"
out="${2:?$usage}"
mkdir -p "$out"
out="$(cd "$out" && pwd)"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

archive="ffmpeg-$version.tar.xz"
[ -f "$out/$archive" ] || curl -fsSL --retry 3 -o "$out/$archive" "https://ffmpeg.org/releases/$archive"
echo "$sha256  $out/$archive" | sha256sum -c - >/dev/null || { rm -f "$out/$archive"; exit 1; }
tar -xf "$out/$archive" -C "$work"
cd "$work/ffmpeg-$version"

# A library can hold anything, so leave out no audio format on purpose. FFmpeg
# lists most audio decoders together, and a few between the video ones. A handful
# for video games stay out, because their authors want them in GPL builds only.
decoders=$(sed -n '\|^/\* audio codecs \*/|,\|^/\* subtitles \*/|s/^extern const FFCodec ff_\(.*\)_decoder;.*/\1/p' \
  libavcodec/allcodecs.c | grep -vx hdr | paste -sd, -)
case ",$decoders," in
  *,mp3,*,pcm_s16le,*,adpcm_ms,*) ;;
  *) echo "FFmpeg's list of audio decoders has moved" >&2; exit 1 ;;
esac
decoders+=,anull,comfortnoise,dvaudio,eightsvx_exp,eightsvx_fib,rka,s302m,speex

# The demuxers match audioproc.StandaloneFormats, and the filters what the
# server asks for (adeclick is Clean up voice). Covers are copied, never decoded.
options=(
  --disable-debug --disable-doc --disable-ffplay
  --disable-autodetect --disable-network --disable-everything --enable-zlib
  --enable-protocol="file,fd,pipe"
  --enable-demuxer="aac,aiff,ape,asf,caf,flac,mov,mp3,ogg,wav,wv,w64"
  --enable-decoder="$decoders"
  --enable-parser="aac,aac_latm,ac3,adx,amr,cook,dca,dolby_e,dvaudio,flac,ftr,g723_1,g729,gsm,misc4,mjpeg,mlp,mpegaudio,opus,png,sbc,sipr,tak,vorbis,xma"
  --enable-encoder="aac,pcm_f32le,pcm_s16le"
  --enable-muxer="image2pipe,mp4,null,pcm_f32le,pcm_s16le,wav"
  --enable-bsf="aac_adtstoasc"
  --enable-filter="abuffer,abuffersink,adeclick,aformat,anull,aresample,atrim,ebur128"
)
case "$system" in
  windows)
    exe=.exe compiler=mingw-w64
    options+=(--target-os=mingw32 --arch=x86_64 --cross-prefix=x86_64-w64-mingw32- --extra-ldflags=-static)
    ;;
  linux)
    exe='' compiler="clang for $TARGET"
    options+=(
      --enable-cross-compile --target-os=linux --arch="${TARGET%%-*}"
      --cc="clang --target=$TARGET --sysroot=$SYSROOT" --extra-ldflags=-fuse-ld=lld --host-cc=clang
      --ar=llvm-ar --nm=llvm-nm --ranlib=llvm-ranlib --strip=llvm-strip
    )
    ;;
  *) echo "$usage" >&2; exit 2 ;;
esac
./configure "${options[@]}" >"$work/configure.log" || { tail -n 40 "$work/configure.log" ffbuild/config.log; exit 1; }
make -j"$(nproc)" "ffmpeg$exe" "ffprobe$exe" >"$work/make.log" 2>&1 || { tail -n 60 "$work/make.log"; exit 1; }
cp "ffmpeg$exe" "ffprobe$exe" "$out/" # make has stripped them
cp COPYING.LGPLv2.1 "$out/LICENSE.txt"
cat >"$out/README.txt" <<TEXT
FFmpeg $version, under the GNU Lesser General Public License, version 2.1 or
later (LICENSE.txt). The server starts ffmpeg and ffprobe as separate programs.
You may replace them with your own builds. They use zlib, by Jean-loup Gailly and
Mark Adler (https://zlib.net), under the zlib license.

$archive in this folder is the unchanged source from
https://ffmpeg.org/releases/$archive
Enzign Archive built it with $compiler and these commands:

./configure $(printf '%q ' "${options[@]}")
make ffmpeg$exe ffprobe$exe
TEXT
ls -l "$out"
