#!/usr/bin/env bash
# Starts deploy/compose.yaml with the built image, synthetic audio and a
# temporary data folder, then checks health, the published HTTPS port, a
# home-only pairing through `docker compose exec` and a library scan.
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

compose() { docker compose -p enzign-archive-smoke --env-file "$work/.env" -f deploy/compose.yaml "$@"; }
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

code=$(curl -sk -o /dev/null -w '%{http_code}' "https://$ip:$port/api/v1/system/health")
[ "$code" = 401 ] || { echo "published HTTPS port answered $code, want 401" >&2; exit 1; }
echo "ok: published HTTPS port requires a paired device"

pairing=$(compose exec -T server enzign-audio pair -profile Owner -home-only)
link=$(sed -n 's/^Pairing link: //p' <<<"$pairing")
case "$link" in
  "enzign-audio://pair?addr=https%3A%2F%2F$ip%3A$port&"*) ;;
  *) echo "pairing link does not advertise https://$ip:$port: $link" >&2; exit 1 ;;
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

# FFmpeg must work on the read-only root filesystem: ask for AAC in MP4,
# which transcodes every music fixture that isn't already AAC.
album=$(admin http://admin/api/v1/library/albums | jq -r '.items[0].id')
transcoded=0
while IFS=$'\t' read -r codec url; do
  bytes=$(admin -o /dev/null -w '%{size_download}' "http://admin/api/v1${url#/api/v1}?formats=mp4:aac")
  [ "$bytes" -gt 1000 ] || { echo "$codec track returned $bytes bytes" >&2; exit 1; }
  [ "$codec" = aac ] || transcoded=$((transcoded + 1))
done < <(admin "http://admin/api/v1/library/albums/$album" | jq -r '.tracks[] | [.codec, .mediaUrl] | @tsv')
[ "$transcoded" -gt 0 ] || { echo "no track needed transcoding" >&2; exit 1; }
echo "ok: FFmpeg transcoded $transcoded track(s) to AAC"
