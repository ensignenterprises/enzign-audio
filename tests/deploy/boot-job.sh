#!/usr/bin/env bash
# Runs the functions that nas-update.sh gives its boot job against a stand-in
# for Docker that fails the way Docker 29.6 does at boot. Needs no Docker and
# takes seconds; smoke.sh runs the same functions against a real server.
# shellcheck disable=SC2329 # the functions under test call docker and sleep

set -euo pipefail
cd "$(git rev-parse --show-toplevel)"

eval "$(sed -n '/^# ---- Functions the boot job shares/,/^# ---- End of the shared functions/p' deploy/nas-update.sh)"
export BOOT_CHECK_SECONDS=0
# shellcheck disable=SC2034 # the functions use it
project=enzign-archive
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

# Files hold the state, because the functions call docker in subshells:
#   NAME      running, exited or, without the file, not created
#   NAME.net  exists while the container has its network
#   policy    the server's restart policy
#   services  what the Compose file turns on
#   up-fails  how many more times `up` fails
#   ups       every `up`, one per line
#   checks    how often the server's network was looked at
#   drop-at   the check at which the server loses its network
docker() {
  if [ -f silent ] && [ "$1" = ps ]; then return 1; fi
  case "$*" in
    "compose up "*)
      echo "${*:3}" >>ups
      local left; left=$(cat up-fails)
      if [ "$left" -gt 0 ]; then echo $((left - 1)) >up-fails; return 1; fi
      local name
      case "$*" in
        *--force-recreate*) name=${*: -1}; echo running >"$name"; : >"$name.net" ;;
        *" updater")
          [ "$(wc -l <ups)" != "$(cat repaired-at 2>/dev/null)" ] || rm broken
          [ -f broken ] || echo running >updater ;;
        *) # keeps a lost network lost
          while read -r name; do echo running >"$name"; done <services
          echo always >policy ;;
      esac ;;
    "compose config --services") cat services ;;
    "ps -q "*"label=com.docker.compose.oneoff=False")
      local all=$*; local service=${all#*compose.service=}; service=${service%% *}
      [ -f "$service" ] || return 0
      [ "$3" = -a ] || [ "$(cat "$service")" = running ] || return 0
      echo "$service" ;;
    "inspect -f {{.State.Status}} {{len"*)
      local name=$4 ports=0 net=
      if [ "$name" = server ]; then
        ports=1
        echo $(($(cat checks) + 1)) >checks
        [ "$(cat checks)" != "$(cat drop-at)" ] || rm -f server.net
      fi
      [ ! -f "$name.net" ] || net=+
      echo "$(cat "$name") $ports $net" ;;
    "inspect -f {{.State.Status}} "*) cat "$4" ;;
    "inspect -f {{.HostConfig.RestartPolicy.Name}} "*) cat policy ;;
    "port server") [ ! -f no-answer ] || return 1; [ ! -f server.net ] || echo "4533/tcp -> 192.0.2.1:4533" ;;
    *) echo "unexpected: docker $*" >&2; return 1 ;;
  esac
}

scene() { # starts from a server that is down but would start normally
  rm -rf "$work/scene" && mkdir "$work/scene" && cd "$work/scene"
  echo exited >server; : >server.net
  echo server >services; echo always >policy; echo 0 >up-fails; echo 0 >checks; echo never >drop-at; : >ups
}
fail() { echo "FAILED: $*; docker compose up ran with:" >&2; cat ups >&2; exit 1; }
recreated() { grep -c -- "--force-recreate $1\$" ups || true; }

scene
keep_starting >log || fail "a server that starts normally"
[ "$(wc -l <ups)" = 1 ] || fail "a healthy server was started more than once"
echo "ok: a server that starts normally is left alone"

scene; echo 3 >up-fails
keep_starting >log || fail "a start that fails three times"
[ "$(wc -l <ups)" = 4 ] || fail "want three failed attempts and one that works"
echo "ok: a failed start is tried again"

scene; rm server.net
keep_starting >log || fail "a server without its network"
[ "$(recreated server)" = 1 ] || fail "want one new container for the server"
echo "ok: a server without its network gets a new container"

scene; echo 6 >drop-at
keep_starting >log || fail "a network lost after the first check"
[ "$(recreated server)" = 1 ] || fail "want one new container for the server"
echo "ok: a network lost later in the boot is noticed"

scene; printf 'server\nupdater\n' >services
keep_starting >log || fail "an updater without its network"
[ "$(recreated updater)" = 1 ] && [ "$(recreated server)" = 0 ] || fail "want a new container for the updater only"
echo "ok: an updater without its network gets a new container, and the server doesn't"

# The updater stops the server for a while, after the job's first start.
scene; echo running >updater; : >updater.net
sleep() {
  local n; n=$(($(cat naps 2>/dev/null || echo 0) + 1)); echo "$n" >naps
  case $n in
    3) echo no >policy; echo exited >server ;;
    8) echo always >policy; echo running >server ;;
  esac
}
keep_starting >log || fail "a server that the updater stopped"
[ "$(wc -l <ups)" = 1 ] || fail "the job started a server that the updater had stopped"
sleep() { :; }
echo "ok: a server that the updater stopped is left to it"

scene; echo running >updater; : >updater.net; echo no >policy
sleep() { echo x >>naps; [ "$(wc -l <naps)" != 5 ] || echo always >policy; }
keep_starting >log || fail "an update that was in progress at the start"
[ "$(wc -l <naps)" -gt 15 ] || fail "the job started the server during an update"
sleep() { :; }
echo "ok: a server is left to an update that was already in progress"

# Then the updater must be up before the server, which could be a failed version.
scene; echo exited >updater; : >updater.net; echo no >policy
sleep() { [ "$(cat updater)" != running ] || echo always >policy; }
keep_starting >log || fail "a reboot during an update"
[ "$(head -n1 ups)" = "-d --no-deps updater" ] || fail "the server was started before the updater"
echo "ok: after a reboot during an update, the updater starts first"

scene; echo exited >updater; : >updater.net; echo no >policy; : >broken
sleep() { :; }
keep_starting >log || fail "an updater that never starts"
[ "$(cat server)" = running ] || fail "an updater that can't start kept the server down"
echo "ok: an updater that can't start doesn't keep the server down"

scene; echo exited >updater; : >updater.net; echo no >policy; : >broken; echo 30 >repaired-at
sleep() { echo x >>naps; [ "$(wc -l <naps)" != 40 ] || echo always >policy; }
keep_starting >log || fail "an updater that starts at the last attempt"
[ "$(sed -n 31p ups)" = -d ] && [ "$(wc -l <naps)" -gt 40 ] || fail "want 30 starts of the updater, then one of everything"
[ "$(wc -l <ups)" = 31 ] || fail "want 31 starts"
echo "ok: an updater that starts at the last attempt is left to its work"

scene; echo running >updater; : >updater.net; echo no >policy; : >silent
sleep() { echo x >>naps; rm -f silent; [ "$(wc -l <naps)" != 5 ] || echo always >policy; }
keep_starting >log || fail "Docker not answering during an update"
[ "$(wc -l <naps)" -gt 15 ] || fail "the job started the server because Docker didn't answer"
sleep() { :; }
echo "ok: a server isn't started while Docker doesn't say whether it may"

scene; echo running >server; : >no-answer
! lost_network server || fail "a failed question to Docker counts as a lost network"
echo "ok: a failed question to Docker is no reason for a new container"

scene; printf 'server\nupdater\n' >services; : >updater.net
sleep() { echo x >>naps; [ "$(wc -l <naps)" != 4 ] || echo exited >updater; }
keep_starting >log || fail "an updater that stopped"
[ "$(cat updater)" = running ] && [ "$(wc -l <ups)" = 2 ] || fail "the updater was not started again"
sleep() { :; }
echo "ok: an updater that stops is started again"

scene; echo running >server; rm server.net; echo running >updater; : >updater.net
reconnect >log || fail "reconnecting"
[ "$(cat ups)" = "-d --no-deps --force-recreate server" ] || fail "reconnecting touched more than the server"
echo "ok: reconnecting recreates only what lost its network"

scene; echo 1000 >up-fails
! keep_starting >log || fail "it reported success for a server that never started"
grep -q "gave up" log || fail "it didn't say that it gave up"
echo "ok: a server that never starts is reported"
