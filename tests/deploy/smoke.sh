#!/usr/bin/env bash
# Starts deploy/compose.yaml with the built image, synthetic audio and a
# temporary data folder, then checks health, the published HTTPS port, a
# home-only pairing through `docker compose exec`, a library scan, an upload
# into the library folder and recovery from a start without a network.
# Needs Docker with Compose, curl, jq, openssl and out/fixtures
# (`mise run fixtures`). Runs as its own Compose project on loopback.
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"

image=${IMAGE:-enzign-archive:local}
port=${SMOKE_PORT:-14533}
ip=127.0.0.1
work=out/deploy-smoke
fixtures=out/fixtures
[ -f "$fixtures/chapters.m4b" ] || { echo "missing $fixtures; run mise run fixtures" >&2; exit 1; }

rm -rf "$work"
mkdir -p "$work/library/Music" "$work/library/Stories"
install -d -m 0700 "$work/data"
cp "$fixtures"/tagged.* "$work/library/Music/"
cp "$fixtures/chapters.m4b" "$work/library/Stories/"
# The same track in formats the fixtures leave out, for the FFmpeg check below.
while read -r name codec extra; do
  # shellcheck disable=SC2086 # extra is options
  ffmpeg -nostdin -v error -i "$fixtures/tagged.flac" -map 0:a -ar 32000 -c:a "$codec" $extra "$work/library/Music/$name"
done <<'EOF'
lossless.m4a alac
voice.ogg libspeex
pack.wv wavpack
windows.wma wmav2
apple.aiff pcm_s16be -write_id3v2 1
packed.m4a ac3 -f mp4
EOF
# Some programs compress an MP4 file's header, which FFmpeg needs zlib for.
python3 - "$work/library/Music/packed.m4a" <<'EOF'
import struct, sys, zlib
box = lambda kind, data: struct.pack(">I4s", len(data) + 8, kind) + data
data = open(sys.argv[1], "rb").read()
at = data.index(b"moov") - 4
size = struct.unpack(">I", data[at:at + 4])[0]
assert at + size == len(data), "the header must come last, or the audio moves"
moov = data[at:]
packed = box(b"dcom", b"zlib") + box(b"cmvd", struct.pack(">I", size) + zlib.compress(moov))
open(sys.argv[1], "wb").write(data[:at] + box(b"moov", box(b"cmov", packed)))
EOF
cat >"$work/.env" <<EOF
IMAGE=$image
LAN_IP=$ip
APP_PORT=$port
APP_UID=$(id -u)
APP_GID=$(id -g)
ENZIGN_DATA=$PWD/$work/data
LIBRARY_SHARE=$PWD/$work/library
LIBRARY_ROOTS="music=/library/Music\nspoken=/library/Stories"
REMOTE=false
EOF

# Compose prefers exported variables over --env-file, so start from an empty
# environment: a developer's NAS settings (ENZIGN_DATA, LAN_IP, COMPOSE_FILE
# and so on) must never reach the smoke test.
compose() {
  env -i PATH="$PATH" HOME="$HOME" \
    ${DOCKER_HOST:+DOCKER_HOST="$DOCKER_HOST"} ${DOCKER_CONTEXT:+DOCKER_CONTEXT="$DOCKER_CONTEXT"} \
    ${DOCKER_CONFIG:+DOCKER_CONFIG="$DOCKER_CONFIG"} ${XDG_RUNTIME_DIR:+XDG_RUNTIME_DIR="$XDG_RUNTIME_DIR"} \
    docker compose -p enzign-archive-smoke --env-file "$work/.env" -f deploy/compose.yaml "$@"
}
admin() { compose exec -T server curl -fsS --unix-socket /data/admin.sock "$@" </dev/null; }
cleanup() {
  status=$?
  [ "$status" = 0 ] || compose logs --no-color server >&2 || true
  compose down --timeout 20 >/dev/null 2>&1 || true
  exit "$status"
}
trap cleanup EXIT

echo "Starting $image on $ip:$port"
compose up -d --wait --wait-timeout 120
admin http://admin/api/v1/system/health | jq -e '.status == "ok"' >/dev/null
echo "ok: container is healthy and the admin socket answers"

policy=$(docker inspect -f '{{.HostConfig.RestartPolicy.Name}}' "$(compose ps -q server)")
[ "$policy" = always ] || { echo "restart policy is $policy, want always" >&2; exit 1; }
echo "ok: the server restarts with Docker after a reboot"

code=$(curl -sk -o /dev/null -w '%{http_code}' "https://$ip:$port/api/v1/system/health")
[ "$code" = 401 ] || { echo "published HTTPS port answered $code, want 401" >&2; exit 1; }
echo "ok: published HTTPS port requires a paired device"

pairing=$(compose exec -T server enzign-audio pair -profile Owner -home-only)
link=$(sed -n 's/^Pairing link: //p' <<<"$pairing")
case "$link" in
  "enzign-audio://pair?addr=https%3A%2F%2F$ip%3A$port&"*) ;;
  # Print only the address: the rest of the link is a live pairing secret.
  *) echo "pairing link advertises $(sed -n 's/.*[?&]addr=\([^&]*\).*/\1/p' <<<"$link"), want https://$ip:$port" >&2; exit 1 ;;
esac
pin=$(sed -n 's/.*[?&]pin=\([^&]*\).*/\1/p' <<<"$link")
served=$(openssl s_client -connect "$ip:$port" </dev/null 2>/dev/null |
  openssl x509 -pubkey -noout | openssl pkey -pubin -outform der |
  openssl dgst -sha256 -binary | basenc --base64url | tr -d '=')
[ "$pin" = "$served" ] || { echo "pairing pin $pin does not match the served key $served" >&2; exit 1; }
echo "ok: docker compose exec printed a home-only pairing for https://$ip:$port with the served key's pin"

scan=$(admin -X POST http://admin/api/v1/library/scans | jq -r .id)
for _ in $(seq 60); do
  state=$(admin "http://admin/api/v1/library/scans/$scan" | jq -r .state)
  [ "$state" = running ] || break
  sleep 1
done
[ "$state" = completed ] || { echo "scan ended $state" >&2; exit 1; }
albums=$(admin http://admin/api/v1/library/albums | jq '.items | length')
books=$(admin http://admin/api/v1/library/books | jq '.items | length')
[ "$albums" -gt 0 ] && [ "$books" -gt 0 ] || { echo "scan indexed $albums albums, $books books" >&2; exit 1; }
echo "ok: scan completed with $albums album(s) and $books book(s)"

# Uploads write into the library mount, so it must be writable; member
# uploads stay off unless .env turns them on.
member=$(compose exec -T server printenv ENZIGN_AUDIO_MEMBER_UPLOADS </dev/null)
[ "$member" = false ] || { echo "member uploads default to $member, want false" >&2; exit 1; }
stories=$(admin http://admin/api/v1/uploads/policy | jq -r '.folders[] | select(.kind == "spoken") | .rootId')
# The library has the fixture already, so an empty box at the end makes this another book.
book="$work/Smoke.m4b"
{ cat "$fixtures/chapters.m4b"; printf '\0\0\0\010free'; } >"$book"
size=$(wc -c <"$book")
send_book() { # prints the finished upload
  local id
  id=$(admin -X POST -H 'Content-Type: application/json' \
    -d "{\"rootId\":\"$stories\",\"fileName\":\"$1\",\"folder\":\"Uploads\",\"size\":$size}" \
    http://admin/api/v1/uploads | jq -r .id)
  compose exec -T server curl -fsS --unix-socket /data/admin.sock \
    -X PATCH -H 'Content-Type: application/octet-stream' -H 'Upload-Offset: 0' --data-binary @- \
    "http://admin/api/v1/uploads/$id" <"$book" >/dev/null
  admin -X POST "http://admin/api/v1/uploads/$id/complete"
}
send_book Smoke.m4b | jq -e '.completed and .path == "Uploads/Smoke.m4b" and .existing == false' >/dev/null
cmp -s "$work/library/Stories/Uploads/Smoke.m4b" "$book" || { echo "uploaded book not in the library folder" >&2; exit 1; }
send_book Smoke.m4b | jq -e '.completed and .path == "Uploads/Smoke.m4b" and .existing' >/dev/null
[ "$(ls "$work/library/Stories/Uploads")" = Smoke.m4b ] || { echo "a second copy of the book was stored" >&2; exit 1; }
echo "ok: an upload landed once in the writable library folder; member uploads are off by default"

# FFmpeg must work on the read-only root filesystem: ask for AAC in MP4,
# which transcodes every music fixture that isn't already AAC, and probe what
# came back inside the container (its /tmp is a tmpfs).
codecs=
while IFS=$'\t' read -r codec url; do
  got=$(compose exec -T server sh -c 'curl -fsS --unix-socket /data/admin.sock -o /tmp/smoke.m4a "$1" &&
    ffprobe -v error -select_streams a:0 -show_entries stream=codec_name:format=format_name -of csv=p=0 /tmp/smoke.m4a;
    status=$?; rm -f /tmp/smoke.m4a; exit $status' sh "http://admin/api/v1${url#/api/v1}?formats=mp4:aac" </dev/null | tr '\n' ' ')
  case "$got" in
    aac*mp4*) ;;
    *) echo "$codec track came back as: $got (want AAC in MP4)" >&2; exit 1 ;;
  esac
  codecs="$codecs $codec"
done < <(admin http://admin/api/v1/library/albums | jq -r '.items[].id' | while read -r album; do
  admin "http://admin/api/v1/library/albums/$album" | jq -r '.tracks[] | [.codec, .mediaUrl] | @tsv'
done)
for codec in aac ac3 alac flac mp3 opus pcm_s16be pcm_s16le speex wavpack wmav2; do
  [[ " $codecs " = *" $codec "* ]] || { echo "no $codec track was transcoded, only:$codecs" >&2; exit 1; }
done
echo "ok: FFmpeg made AAC from:$codecs"

# The project ships nothing that gets around copy protection and no GPL FFmpeg,
# and the image has the licenses of what it does ship.
# Looking for ffprobe too shows that the search works.
found=$(compose exec -T server sh -c 'find / -xdev "(" -name "*dvdcss*" -o -name ffprobe ")" 2>/dev/null || true' </dev/null)
[ "$found" = /usr/local/bin/ffprobe ] || { echo "looked for libdvdcss and FFprobe, found: $found" >&2; exit 1; }
built=$(compose exec -T server ffmpeg -version </dev/null)
[[ "$built" = *configuration:* && "$built" != *--enable-gpl* ]] || { echo "not an LGPL FFmpeg: $built" >&2; exit 1; }
compose exec -T server sh -c 'cd /usr/local/share/enzign-audio && test -s go-modules.txt && test -s ffmpeg/LICENSE.txt &&
  test -s "$(echo ffmpeg/ffmpeg-*.tar.xz)"' </dev/null || { echo "the image misses a license or FFmpeg's source" >&2; exit 1; }
echo "ok: no DVD decryption or GPL FFmpeg, and the licenses are there"

# The denoiser and its model must work on the read-only root filesystem too.
admin http://admin/api/v1/system/info | jq -e '.capabilities | index("voice-cleanup")' >/dev/null ||
  { echo "the image can't clean voices" >&2; exit 1; }
cleaned=$(admin http://admin/api/v1/library/books | jq -r '.items[0].id')
story=$(admin "http://admin/api/v1/library/books/$cleaned" | jq -r '.parts[0].mediaUrl')
ready=false
for _ in $(seq 12); do
  ready=$(admin -X POST -H 'Content-Type: application/json' -d '{"positionMs":0}' "http://admin$story/voice" | jq -r .ready)
  [ "$ready" = false ] || break
done
[ "$ready" = true ] || { echo "cleaning a story did not finish" >&2; exit 1; }
got=$(compose exec -T server sh -c 'curl -fsS --unix-socket /data/admin.sock -o /tmp/clean.wav "$1" &&
  ffprobe -v error -show_entries stream=codec_name,sample_rate,channels -of csv=p=0 /tmp/clean.wav;
  status=$?; rm -f /tmp/clean.wav; exit $status' sh "http://admin$story?voice=clean" </dev/null)
[ "$got" = pcm_s16le,16000,1 ] || { echo "a cleaned story came back as: $got" >&2; exit 1; }
echo "ok: a story was cleaned"

# The backup and restore commands from deploy/README.md, with a server that
# keeps running through the backup and a profile added after it.
album=$(admin http://admin/api/v1/library/albums | jq -r '.items[0].id')
backup=$(compose exec -T server enzign-audio backup </dev/null | sed -n 's/^Backed up to //p')
admin -X POST -H 'Content-Type: application/json' -d '{"displayName":"After"}' http://admin/api/v1/profiles >/dev/null
compose stop --timeout 20 server >/dev/null 2>&1
compose run --rm -T server restore "$backup" </dev/null >/dev/null
compose up -d --wait --wait-timeout 120 >/dev/null 2>&1
names=$(admin http://admin/api/v1/profiles | jq -c '[.items[].displayName]')
[ "$names" = '["Owner"]' ] || { echo "restored profiles are $names, want only Owner" >&2; exit 1; }
admin "http://admin/api/v1/library/albums/$album" >/dev/null
echo "ok: a backup of the running server was restored"

# Docker 29.6 takes the container off its network when it cannot publish the
# port, as at boot before a NAS has its LAN address, and a plain `up` then
# starts the server without one. Other versions don't, so take it off by hand
# after the plain `up`. nas-update.sh's own start function, which its boot job
# also runs (boot-job.sh tests the rest of that), must notice and make the server reachable again, and must leave a
# server that has its network alone.
(
  eval "$(sed -n '/^# ---- Functions the boot job shares/,/^# ---- End of the shared functions/p' deploy/nas-update.sh)"
  # shellcheck disable=SC2034 # the functions use it
  project=enzign-archive-smoke
  detach=false
  # shellcheck disable=SC2329 # start_server calls it
  docker() {
    [ "$1" = compose ] || { command docker "$@"; return; }
    compose "${@:2}" || return
    case "$detach $* " in
      false* | *" --force-recreate "*) ;;
      *" up "*) command docker network disconnect enzign-archive-smoke_default "$(compose ps -q server)" ;;
    esac
  }
  before=$(compose ps -q server)
  start_server --wait --wait-timeout 120
  [ "$(compose ps -q server)" = "$before" ] || { echo "a healthy server was recreated" >&2; exit 1; }
  detach=true
  start_server --wait --wait-timeout 120
)
code=$(curl -sk -o /dev/null -w '%{http_code}' "https://$ip:$port/api/v1/system/health" || true)
[ "$code" = 401 ] || { echo "after losing its network the published port answered $code, want 401" >&2; exit 1; }
echo "ok: a server that started without its network is recreated and reachable"
