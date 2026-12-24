#!/usr/bin/env bash
# Updates a real server with a real updater from deploy/compose.yaml: a good
# version, one that ruins the database, one whose update is cut off, and one
# that someone finishes by hand. The
# images come from a registry this script runs, and the updater is built to
# trust it (UPDATER_TAGS=smoke), because only the release workflow can sign.
# Needs Docker with Buildx and Compose, jq and out/fixtures (`mise run fixtures`).
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"

project=enzign-archive-updater-smoke
repo=localhost:15000/enzign-archive
registry=$project-registry
work=$PWD/out/updater-smoke
registry_image=registry@sha256:b16f50434f3fc0f545c4b340b166b0d80f229c027859729bff1407396d006586

compose() {
  (cd "$work/project" && env -i PATH="$PATH" HOME="$HOME" PWD="$work/project" \
    ${DOCKER_HOST:+DOCKER_HOST="$DOCKER_HOST"} ${DOCKER_CONTEXT:+DOCKER_CONTEXT="$DOCKER_CONTEXT"} \
    ${DOCKER_CONFIG:+DOCKER_CONFIG="$DOCKER_CONFIG"} docker compose "$@")
}
admin() { compose exec -T server curl -fsS --unix-socket /data/admin.sock "$@" </dev/null; }
api=http://admin/api/v1
fail() { echo "FAILED: $*" >&2; exit 1; }
cleanup() {
  status=$?
  if [ -f "$work/project/compose.yaml" ]; then
    [ "$status" = 0 ] || compose logs --no-color --tail 200 2>/dev/null | grep -v msg=request >&2 || true
    docker rm -f "$project-trial" >/dev/null 2>&1 || true
    docker rm -fv "$registry" >/dev/null 2>&1 || true
    # With its profile, or the updater and its volume would stay.
    compose --profile updates down --volumes --timeout 20 >/dev/null 2>&1 || true
  fi
  docker images --quiet "$repo" | sort -u | xargs -r docker image rm -f >/dev/null 2>&1 || true
  exit "$status"
}
trap cleanup EXIT

build() { # version, target, title, tag, source
  docker buildx build -q --load -f deploy/Dockerfile ${2:+--target "$2"} --build-arg VERSION="$1" \
    --build-arg UPDATER_TAGS=smoke --label org.opencontainers.image.version="$1" \
    --label org.opencontainers.image.title="$3" -t "$repo:$4" "${5:-server}" >/dev/null
  docker push -q "$repo:$4" >/dev/null
}
offer() { # version: the beta channel moves to it
  docker tag "$repo:$1" "$repo:beta-next"
  docker push -q "$repo:beta-next" >/dev/null
  digest=$(docker buildx imagetools inspect "$repo:beta-next" --format '{{.Manifest.Digest}}')
  docker buildx imagetools create -t "$repo:beta" "$repo@$digest" >/dev/null 2>&1
}
# Waits until the update status matches a jq filter. The server is away for a
# moment while it restarts.
wait_for() {
  local now=
  for _ in $(seq 180); do
    now=$(admin "$api/system/update" 2>/dev/null || true)
    if [ -n "$now" ] && jq -e "$1" <<<"$now" >/dev/null 2>&1; then return 0; fi
    sleep 1
  done
  fail "waited for $1, last status: $now"
}
start_update() { # version
  admin -X POST "$api/system/update/check" >/dev/null
  wait_for ".state == \"available\" and .version == \"$1\""
  admin -X POST -H 'Content-Type: application/json' -d "{\"version\":\"$1\"}" "$api/system/update" >/dev/null
}
kill_during_trial() {
  for _ in $(seq 600); do
    [ -z "$(docker ps -q --filter "name=^/$project-trial$")" ] || break
    sleep 0.1
  done
  docker kill "$(container updater)" >/dev/null
}
# The container of a service, which `compose ps -a` mixes up with the trial.
container() {
  docker ps -aq --filter "label=com.docker.compose.project=$project" \
    --filter "label=com.docker.compose.service=$1" --filter label=com.docker.compose.oneoff=False
}
add_profile() { admin -X POST -H 'Content-Type: application/json' -d "{\"displayName\":\"$1\"}" "$api/profiles" >/dev/null; }
profiles() { admin "$api/profiles" | jq -c '[.items[].displayName] | sort'; }
expect() { # version, profiles
  got=$(admin "$api/system/info" | jq -r .version)
  [ "$got" = "$1" ] || fail "the server runs $got, want $1"
  got=$(profiles)
  [ "$got" = "$2" ] || fail "profiles are $got, want $2"
}

rm -rf "$work"
mkdir -p "$work/project" "$work/library/Music" "$work/library/Stories"
install -d -m 0700 "$work/data"
cp deploy/compose.yaml "$work/project/"
cp out/fixtures/tagged.* "$work/library/Music/" # so that the trial has audio to play
cat >"$work/project/.env" <<ENV
COMPOSE_PROJECT_NAME=$project
COMPOSE_PROFILES=updates
IMAGE=$repo:beta
UPDATER_IMAGE=$repo:updater-beta
LAN_IP=127.0.0.1
APP_PORT=${SMOKE_PORT:-14534}
APP_UID=$(id -u)
APP_GID=$(id -g)
ENZIGN_DATA=$work/data
LIBRARY_SHARE=$work/library
LIBRARY_ROOTS="music=/library/Music\nspoken=/library/Stories"
REMOTE=false
ENV

echo "Building and publishing test versions"
docker rm -fv "$registry" >/dev/null 2>&1 || true
docker run -d --name "$registry" -p 127.0.0.1:15000:5000 "$registry_image" >/dev/null
for v in 1 2 4 5; do build "0.2.0-dev.$v" "" "Enzign Archive" "0.2.0-dev.$v"; done
for v in 1 2; do build "0.2.0-dev.$v" updater "Enzign Archive updater" "updater-0.2.0-dev.$v"; done
# Version 3 destroys the database as soon as it starts, and its migration can't
# work, so that its restore command refuses every backup too.
cp -R server "$work/server-3"
migrations=$work/server-3/internal/platform/db/migrations
last=$(find "$migrations" -name '[0-9]*.sql' -printf '%f\n' | sort | tail -n 1)
printf -- '-- +goose Up\nINSERT INTO no_such_table VALUES (1);\n' >"$migrations/$(printf '%05d' $((10#${last%%_*} + 1)))_broken.sql"
build 0.2.0-dev.3 "" "Enzign Archive" 0.2.0-dev.3-base "$work/server-3"
# Docker's own builder, because a separate one doesn't see local images.
docker buildx build --builder default -q --load --label org.opencontainers.image.version=0.2.0-dev.3 -t "$repo:0.2.0-dev.3" - >/dev/null <<DOCKERFILE
FROM $repo:0.2.0-dev.3-base
ENTRYPOINT ["sh", "-c", "rm -f /data/enzign-audio.db-*; echo ruined >/data/enzign-audio.db; exit 1"]
DOCKERFILE
docker push -q "$repo:0.2.0-dev.3" >/dev/null
offer 0.2.0-dev.1
docker tag "$repo:updater-0.2.0-dev.1" "$repo:updater-beta"
docker image rm "$repo:updater-0.2.0-dev.1" >/dev/null

compose up -d --wait --wait-timeout 120 >/dev/null 2>&1
docker network connect --alias registry "${project}_default" "$registry"
first_updater=$(docker inspect -f '{{.Image}}' "$(container updater)")
add_profile Before
admin -X POST "$api/system/update/check" >/dev/null
wait_for '.state == "current" and .channel == "beta"'
if compose exec -T server test -e /var/run/docker.sock </dev/null; then fail "the server can see Docker"; fi
echo "ok: the server is up to date and has no access to Docker"

for _ in $(seq 60); do # until the first scan has found the audio
  songs=$(admin "$api/library/music?limit=1" | jq '.items | length')
  [ "$songs" = 0 ] || break
  sleep 1
done
offer 0.2.0-dev.2
start_update 0.2.0-dev.2
wait_for '.last.outcome == "installed" and .last.version == "0.2.0-dev.2"'
grep -q 'checks_audio=true' <<<"$(compose logs --no-color updater)" || fail "the trial did not have to play audio"
expect 0.2.0-dev.2 '["Before","Owner"]'
for _ in $(seq 60); do
  updater=$(docker inspect -f '{{index .Config.Labels "org.opencontainers.image.version"}}' "$(container updater)" 2>/dev/null || true)
  [ "$updater" != 0.2.0-dev.2 ] || break
  sleep 1
done
[ "$updater" = 0.2.0-dev.2 ] || fail "the updater is still $updater"
wait_for '.state == "current" and .last.outcome == "installed"'
for _ in $(seq 30); do
  docker image inspect "$first_updater" >/dev/null 2>&1 || break
  sleep 1
done
if docker image inspect "$first_updater" >/dev/null 2>&1; then fail "the old updater image is still there"; fi
echo "ok: a new version was installed, and the updater replaced itself"

add_profile After
offer 0.2.0-dev.3
start_update 0.2.0-dev.3
wait_for '.last.outcome == "rolled-back" and .last.version == "0.2.0-dev.3"'
expect 0.2.0-dev.2 '["After","Before","Owner"]'
if grep -q 'trying again' <<<"$(compose logs --no-color updater)"; then fail "the rollback needed more than one try"; fi
echo "ok: a version that ruined the database was rolled back, with nothing lost"

offer 0.2.0-dev.4
start_update 0.2.0-dev.4
kill_during_trial
docker start "$(container updater)" >/dev/null
wait_for '.last.version == "0.2.0-dev.4" and .last.outcome == "rolled-back"'
expect 0.2.0-dev.2 '["After","Before","Owner"]'
[ -z "$(docker ps -aq --filter "name=^/$project-trial$")" ] || fail "the trial container is still there"
echo "ok: an update that was cut off was undone"

start_update 0.2.0-dev.4
wait_for '.last.version == "0.2.0-dev.4" and .last.outcome == "installed"'
expect 0.2.0-dev.4 '["After","Before","Owner"]'
code=$(curl -sk -o /dev/null -w '%{http_code}' "https://127.0.0.1:${SMOKE_PORT:-14534}/api/v1/system/health")
[ "$code" = 401 ] || fail "the published port answered $code, want 401"
kept=$(find "$work/data/backups" -name 'before-update-*.db' | wc -l)
[ "$kept" = 3 ] || fail "$kept backups are kept, want 3"
echo "ok: the same version installed afterwards, and three backups are kept"

policy() { docker inspect -f '{{.HostConfig.RestartPolicy.Name}}' "$(container server)"; }
[ "$(policy)" = always ] || fail "the server's restart policy is $(policy), want always"
offer 0.2.0-dev.5
start_update 0.2.0-dev.5
kill_during_trial
[ "$(policy)" = no ] || fail "Docker may start the stopped server at boot"
docker rm -f "$project-trial" >/dev/null
compose up -d --no-deps server >/dev/null 2>&1
for _ in $(seq 60); do
  add_profile Later 2>/dev/null && break
  sleep 1
done
docker start "$(container updater)" >/dev/null
wait_for '.last.version == "0.2.0-dev.5" and .last.outcome == "installed"'
expect 0.2.0-dev.5 '["After","Before","Later","Owner"]'
[ "$(policy)" = always ] || fail "the server's restart policy is $(policy), want always"
echo "ok: a server that someone started during an update kept what people did"

sed -i '/^COMPOSE_PROFILES/d' "$work/project/.env"
compose rm -sf updater >/dev/null 2>&1
[ -z "$(docker ps -aq --filter "label=com.docker.compose.project=$project" --filter label=com.docker.compose.service=updater)" ] ||
  fail "the updater is still there after turning it off"
wait_for '.state == "off"'
echo "ok: the updater can be turned off"
