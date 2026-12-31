#!/usr/bin/env bash
# Updates an Enzign Archive Docker Compose install on a NAS or home server,
# makes sure it starts again after the machine reboots, and prints a status
# report to share when asking for help.
#
# Put this script in a folder with the new compose.yaml, then run it as below.
# It downloads the image named in .env, or loads enzign-archive.tar.gz from
# `docker save` when that file is next to it.
#
#   sudo bash nas-update.sh            update, then print the status report
#   sudo bash nas-update.sh --status   only print the status report
#   sudo bash nas-update.sh --boot-job only replace the job that starts the
#                                      server after a reboot. The server is
#                                      left alone unless it has no network.
#
# The install folder is found from the enzign-archive Compose project; pass
# it as the last argument if that fails. Running it again is safe. It
# changes only the enzign-archive project, its folder and one boot job.
# Other containers, such as Local Audio, are listed but never stopped,
# started, removed or changed.
set -euo pipefail

project=${ENZIGN_PROJECT:-enzign-archive}
boot_dir=/etc/enzign-archive
boot_script=$boot_dir/start-after-boot.sh
unit=enzign-archive-start.service
unit_path=/etc/systemd/system/$unit

status_only=false boot_job_only=false
case ${1:-} in
  --status) status_only=true && shift ;;
  --boot-job) boot_job_only=true && shift ;;
  -*) echo "unknown option $1" >&2 && exit 2 ;;
esac
src=$(cd "$(dirname "$0")" && pwd)

say() { printf '\n==> %s\n' "$*"; }
note() { printf '    %s\n' "$*"; }
indent() { sed 's/^/      /'; }
die() {
  printf '\nSTOPPED: %s\n' "$*" >&2
  exit 1
}

[ "$(id -u)" = 0 ] || die "run this with sudo."
command -v docker >/dev/null || die "docker is not installed or not on PATH."
docker compose version >/dev/null 2>&1 || die "Docker Compose v2 is missing."

container() {
  docker ps -aq --filter "label=com.docker.compose.project=$project" \
    --filter label=com.docker.compose.service=server \
    --filter label=com.docker.compose.oneoff=False | head -n1
}

dir=${1:-}
if [ -z "$dir" ]; then
  id=$(container)
  [ -z "$id" ] || dir=$(docker inspect -f '{{index .Config.Labels "com.docker.compose.project.working_dir"}}' "$id")
fi
[ -n "$dir" ] || die "could not find the install folder. Pass it: sudo bash $0 /path/to/enzign-archive"
[ -f "$dir/.env" ] && [ -f "$dir/compose.yaml" ] || die "$dir has no .env and compose.yaml."
dir=$(cd "$dir" && pwd -P)
cd "$dir"

# Reads one setting from .env without running the file as shell code.
setting() {
  local line
  line=$(grep -E "^$1=" .env | tail -n1) || true
  line=${line#*=}
  case $line in
    \"*) line=${line#\"} line=${line%%\"*} ;;
    \'*) line=${line#\'} line=${line%%\'*} ;;
    *) line=${line%%[[:space:]]#*} ;;
  esac
  printf '%s' "$line"
}
LAN_IP=$(setting LAN_IP)
APP_PORT=$(setting APP_PORT)
APP_PORT=${APP_PORT:-4533}
ENZIGN_DATA=$(setting ENZIGN_DATA)
LIBRARY_SHARE=$(setting LIBRARY_SHARE)
# Host folders of the library roots: a share's mount point can exist, empty,
# before its volume mounts, so the boot job waits for these instead.
roots=()
while IFS= read -r root; do
  root=${root#*=/library}
  [ -n "$LIBRARY_SHARE" ] && roots+=("$LIBRARY_SHARE$root")
done < <(printf '%b\n' "$(setting LIBRARY_ROOTS)" | grep -E '^(music|spoken)=/library(/|$)' || true)

# Writes and removes a hidden file in each library folder as the server's
# own user, inside the container, so the share's permissions and the mount
# are both tested. Uploads from the apps need this; nothing else does.
report_uploads() {
  local id rw uid gid line path host
  uid=$(setting APP_UID) gid=$(setting APP_GID)
  if [ "$(setting MEMBER_UPLOADS)" = true ]; then
    note "who may upload: admins and members (MEMBER_UPLOADS=true)"
  else
    note "who may upload: admins only (add MEMBER_UPLOADS=true to .env to let members upload)"
  fi
  id=$(container)
  if [ -z "$id" ] || [ "$(docker inspect -f '{{.State.Running}}' "$id")" != true ]; then
    note "library write check skipped: the server is not running"
    return
  fi
  rw=$(docker inspect -f '{{range .Mounts}}{{if eq .Destination "/library"}}{{.RW}}{{end}}{{end}}' "$id")
  if [ "$rw" != true ]; then
    note "UPLOADS OFF: the library is mounted read-only by an older compose.yaml."
    note "Put the new compose.yaml next to this script and run it again without --status."
    return
  fi
  while IFS= read -r line; do
    path=${line#*=}
    host=$LIBRARY_SHARE${path#/library}
    if docker exec "$id" sh -c 'f=$(mktemp "$1/.enzign-write-check.XXXXXXXX") && rm -f "$f"' sh "$path" \
      </dev/null >/dev/null 2>&1; then
      note "$line: writable by the server"
    else
      note "$line: NOT WRITABLE by the server's user $uid:$gid, so uploads to it will fail."
      note "  Give $uid:$gid write access to $host on the NAS, then run: sudo bash $0 --status"
    fi
  done < <(printf '%b\n' "$(setting LIBRARY_ROOTS)" | grep -E '^(music|spoken)=/library(/|$)' || true)
}

# ---- Functions the boot job shares ----
# It gets copies of these, so they must only call each other and use nothing
# but $project. They run in the install folder.
#
# When Docker 29.6 cannot publish the port, as at boot before the LAN address
# is up, it takes the container off its network. Later starts then succeed
# without one: the server runs and reports healthy, but nothing can reach it. A
# restart keeps it that way; a new container gets the network back.

# The container of a service, with -a even if it doesn't run. Compose would
# also list one-off containers, such as those the updater tries versions in.
service_id() {
  local ids
  ids=$(docker ps -q ${2:+"$2"} --no-trunc --filter "label=com.docker.compose.project=$project" \
    --filter "label=com.docker.compose.service=$1" \
    --filter label=com.docker.compose.oneoff=False) || return
  printf '%s\n' "${ids%%$'\n'*}"
}

# Whether a service's container runs without its network, or without the port
# it should publish. An extra network can hide that the port's one is gone.
lost_network() {
  local id state ports
  id=$(service_id "$1") && [ -n "$id" ] || return
  state=$(docker inspect -f '{{.State.Status}} {{len .HostConfig.PortBindings}} {{range .NetworkSettings.Networks}}{{if .EndpointID}}+{{end}}{{end}}' "$id") || return
  case $state in
    'running 0 +'*) return 1 ;;
    running*+) ports=$(docker port "$id") && [ -z "$ports" ] ;;
    running*) return 0 ;;
    *) return 1 ;;
  esac
}

# Recreates only what lost its network. Arguments go to `up`.
reconnect() {
  local service
  for service in server updater; do
    lost_network "$service" || continue
    echo "the $service runs without its network; recreating its container"
    docker compose up -d --no-deps --force-recreate "$@" "$service" || return
  done
}

# Starts everything, or at least the server if the updater can't start.
start_server() {
  docker compose up -d "$@" || docker compose up -d --no-deps "$@" server || return
  [ -n "$(service_id server)" ] || return
  reconnect "$@"
}

# The updater forbids restarts while it has the server stopped for an update,
# and goes on with that itself after a reboot. Starting the server then could
# get in the way of the database being put back, or run a version that failed.
# Returns 1 if the server is free to start, and 2 if Docker didn't say.
held_by_updater() {
  local id policy
  id=$(service_id updater -a) || return 2
  [ -n "$id" ] || return 1
  id=$(service_id server -a) || return 2
  [ -n "$id" ] || return 1
  policy=$(docker inspect -f '{{.HostConfig.RestartPolicy.Name}}' "$id") || return 2
  [ "$policy" = no ]
}

# Whether everything that is turned on runs with its network.
settled() {
  local services service id
  services=$(docker compose config --services) && [ -n "$services" ] || return
  for service in $services; do
    id=$(service_id "$service") && [ -n "$id" ] || return
    [ "$(docker inspect -f '{{.State.Status}}' "$id")" = running ] || return
    ! lost_network "$service" || return
  done
}

# Starts the server and tries again until it has kept its network for two
# minutes, for up to 15 minutes: a start can fail, and the address or Docker
# itself can go away again while the machine is still booting.
keep_starting() {
  local good=0 started=false alone=0 held updater
  for _ in $(seq 90); do
    # Being up already isn't enough at first: `up` also applies a changed .env.
    held=0
    held_by_updater || held=$?
    updater=$(service_id updater) || held=2
    if $started && settled; then
      good=$((good + 1))
      [ "$good" -le 12 ] || return 0
    elif [ "$held" = 2 ]; then
      good=0
      echo "Docker does not answer; trying again"
    elif [ "$held" = 0 ] && [ -n "$updater" ]; then
      good=0
    elif [ "$held" = 0 ] && [ "$alone" -lt 30 ]; then
      # Not without an end: an updater that can't start must not keep the server down.
      good=0 alone=$((alone + 1))
      docker compose up -d --no-deps updater || true
    elif start_server; then
      good=1 started=true
    else
      good=0
      echo "not everything started; trying again"
    fi
    sleep "${BOOT_CHECK_SECONDS:-10}"
  done
  echo "gave up: not everything runs with its network"
  return 1
}
# ---- End of the shared functions ----

has_systemd() { [ -d /run/systemd/system ] && command -v systemctl >/dev/null; }
has_journal() { has_systemd && command -v journalctl >/dev/null; }

report_container() {
  local id
  id=$(container)
  if [ -z "$id" ]; then
    note "container: not created"
    return
  fi
  docker inspect -f '    state: {{.State.Status}}, health: {{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}}, restart policy: {{.HostConfig.RestartPolicy.Name}}
    started: {{.State.StartedAt}}, stopped: {{.State.FinishedAt}}, exit code: {{.State.ExitCode}}, restarts: {{.RestartCount}}
    last start error: {{if .State.Error}}{{.State.Error}}{{else}}none{{end}}
    network: {{range $name, $_ := .NetworkSettings.Networks}}{{$name}} {{else}}none, so no device can reach it{{end}}
    image: {{.Config.Image}} {{.Image}}' "$id"
}

say "Install folder: $dir"
note "host: $(uname -m), booted $(uptime -s 2>/dev/null || echo unknown), Docker $(docker version -f '{{.Server.Version}}')"
if has_journal; then
  note "recent boots (a gap means the machine was off):"
  journalctl --list-boots --no-pager 2>/dev/null | tail -n 5 | indent || true
fi

say "Server before this run"
report_container
if has_journal; then
  note "Docker's messages about starting it since this boot:"
  journalctl -b -u docker --no-pager -o cat 2>/dev/null |
    grep -iE "$project|bind|assign requested address|mount|no such file|port is already" | tail -n 15 | indent || true
fi

if ! $status_only && ! $boot_job_only; then
  say "Updating"
  image=$(setting IMAGE)
  # Docker takes the part before the slash as a registry when it has a dot.
  if [[ "$image" == *.*/* ]]; then
    if docker compose pull --quiet server; then
      note "downloaded $image"
    elif docker image inspect "$image" >/dev/null 2>&1; then
      note "could not download $image; keeping the one already here"
    else
      die "could not download $image. Check IMAGE in $dir/.env and the network."
    fi
    [ ! -f "$src/enzign-archive.tar.gz" ] || note "enzign-archive.tar.gz is not used, because IMAGE in .env is downloaded"
  elif [ -f "$src/enzign-archive.tar.gz" ]; then
    docker load -i "$src/enzign-archive.tar.gz" | sed 's/^/    /'
  else
    note "no enzign-archive.tar.gz next to this script; keeping the current image"
  fi
  if [ "$src" != "$dir" ]; then
    for f in compose.yaml compose.local-audio.yaml; do
      [ -f "$src/$f" ] || continue
      if cmp -s "$src/$f" "$dir/$f"; then
        note "$f is already current"
        continue
      fi
      [ ! -f "$dir/$f" ] || cp -p "$dir/$f" "$dir/$f.before-$(date +%Y%m%d-%H%M%S)"
      install -m 0644 "$src/$f" "$dir/$f"
      note "updated $f (the old one is kept beside it)"
    done
  fi

fi

install_boot_job() {
  local tmp root docker_unit current
  say "Starting after reboots"
  # Docker starts containers once, when it starts. If the data folder, the
  # library or the LAN address isn't there yet, that start fails and Docker
  # never tries again. This job waits for them, then starts the server and
  # stays until it has its network.
  install -d -m 0755 "$boot_dir"
  tmp=$(mktemp)
  {
    echo '#!/usr/bin/env bash'
    echo '# Written by nas-update.sh. Starts Enzign Archive once Docker, its'
    echo '# folders and its LAN address are ready, waiting up to 15 minutes.'
    echo 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin'
    printf 'project=%q\n' "$project"
    printf 'dir=%q\ndata=%q\nshare=%q\nip=%q\n' "$dir" "$ENZIGN_DATA" "$LIBRARY_SHARE" "$LAN_IP"
    printf 'roots=('
    for root in "${roots[@]}"; do printf ' %q' "$root"; done
    echo ' )'
    declare -f service_id lost_network reconnect start_server held_by_updater settled keep_starting
    cat <<'EOF'
missing=
for _ in $(seq 180); do
  missing=
  docker info >/dev/null 2>&1 || missing="$missing docker"
  [ -f "$dir/compose.yaml" ] || missing="$missing install-folder"
  [ -z "$data" ] || [ -d "$data" ] || missing="$missing data-folder"
  [ -z "$share" ] || [ -d "$share" ] || missing="$missing library-folder"
  for root in "${roots[@]}"; do [ -d "$root" ] || missing="$missing library-root"; done
  [ -z "$ip" ] || ip -o addr show 2>/dev/null | grep -qF " $ip/" || missing="$missing lan-address"
  [ -z "$missing" ] && break
  sleep 5
done
[ -z "$missing" ] || echo "still missing:$missing; starting anyway"
cd "$dir" && keep_starting
EOF
  } >"$tmp"
  install -m 0755 "$tmp" "$boot_script"
  rm -f "$tmp"
  note "wrote $boot_script"

  if has_systemd; then
    docker_unit=
    if systemctl cat docker.service >/dev/null 2>&1; then docker_unit=docker.service; fi
    cat >"$unit_path" <<EOF
[Unit]
Description=Start Enzign Archive once its folders and address are ready
After=network-online.target $docker_unit
Wants=network-online.target $docker_unit

[Service]
# exec, not oneshot: waiting for late storage must not hold up the boot.
Type=exec
ExecStart=/bin/bash $boot_script

[Install]
# docker.service too: a Docker that restarts later can lose the port again.
WantedBy=multi-user.target $docker_unit
EOF
    systemctl daemon-reload
    systemctl enable "$unit" >/dev/null 2>&1
    note "boot job $unit is $(systemctl is-enabled "$unit")"
    if [ -n "$docker_unit" ] && [ "$(systemctl is-enabled docker.service 2>/dev/null)" != enabled ]; then
      systemctl enable docker.service >/dev/null 2>&1 && note "Docker now starts at boot"
    fi
  elif ! command -v crontab >/dev/null; then
    note "no systemd and no crontab: run $boot_script after each boot yourself"
  else
    current=$(crontab -l 2>/dev/null || true)
    if ! grep -qF "$boot_script" <<<"$current"; then
      printf '%s\n@reboot /bin/bash %s\n' "$current" "$boot_script" | sed '/^$/d' | crontab -
    fi
    note "boot job: root crontab @reboot"
  fi
}

if $boot_job_only; then
  install_boot_job
  held=0
  held_by_updater || held=$?
  case $held in
    0) note "an update is in progress, so the server is left to it" ;;
    1) reconnect --wait --wait-timeout 180 || die "that did not work. Send the output above." ;;
    *) die "Docker did not say how the server is. Run this again." ;;
  esac
elif ! $status_only; then
  install_boot_job
  say "Restarting the server with the new settings (up to 3 minutes)"
  if ! start_server --wait --wait-timeout 180; then
    docker compose logs --no-color --tail 40 server
    die "the server did not become healthy. Send the output above."
  fi
fi

say "Status"
report_container
if has_systemd; then
  note "boot job: $(systemctl is-enabled "$unit" 2>/dev/null || echo missing), Docker at boot: $(systemctl is-enabled docker.service 2>/dev/null || echo unknown)"
  journalctl -b -u "$unit" --no-pager -o cat 2>/dev/null | tail -n 5 | indent || true
elif command -v crontab >/dev/null; then
  note "boot job: $(crontab -l 2>/dev/null | grep -cF "$boot_script" || true) crontab line(s)"
fi
if docker compose exec -T server curl -fsS -o /dev/null --unix-socket /data/admin.sock \
  http://admin/api/v1/system/health </dev/null >/dev/null 2>&1; then
  note "health: ok"
else
  note "health: no answer"
fi

say "Updates from the app"
updater=$(docker ps -a --filter "label=com.docker.compose.project=$project" \
  --filter label=com.docker.compose.service=updater --format '{{.Status}}' | head -n1)
case ",$(setting COMPOSE_PROFILES)," in
  *,updates,*) note "on, and its container is: ${updater:-not created}" ;;
  *)
    note "off: to update with one tap, add COMPOSE_PROFILES=updates to $dir/.env and run: docker compose up -d"
    [ -z "$updater" ] || note "but its container is still here ($updater). Remove it: docker compose rm -sf updater"
    ;;
esac

if ! $boot_job_only; then
  say "Uploads"
  report_uploads
fi

say "Port $APP_PORT"
docker ps --format '{{.Names}} {{.Ports}}' | grep -E ":$APP_PORT->" | sed 's/^/    /' || note "no container publishes it"
if command -v ss >/dev/null; then
  ss -ltnH "sport = :$APP_PORT" 2>/dev/null | awk '{print "    listening on " $4}' || true
fi

say "Paired devices (AWAY 'no' works on home Wi-Fi only; pair it again without -home-only)"
docker compose exec -T server enzign-audio devices </dev/null 2>&1 | sed 's/^/    /' || true

say "Remote access and library, from the server's log"
docker compose logs --no-color server 2>/dev/null |
  grep -E 'server started|remote access|library folder unavailable|library scan finished' |
  tail -n 12 | sed 's/^/    /' || true

say "Other Compose containers (listed only, never changed)"
docker ps -a --filter label=com.docker.compose.project \
  --format '{{.Label "com.docker.compose.project"}}/{{.Names}}: {{.Status}}' |
  grep -v "^$project/" | sed 's/^/    /' || note "none"
if command -v crontab >/dev/null && crontab -l >/dev/null 2>&1; then
  note "root crontab lines that run Docker:"
  crontab -l | grep -v '^[[:space:]]*#' | grep -iE 'docker|compose' | indent || note "  none"
fi

say "Done. Copy everything from 'Install folder' down and send it back."
