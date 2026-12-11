#!/usr/bin/env bash
# Topology and NAT rules adapted from the MIT-licensed openmusic-tailcat-spike.
# See LICENSE alongside this script.
#
#   srv 10.1.0.2 ── rh (home router) ─┐
#                                     ├─ 203.0.113.0/24, private DERP/STUN .10
#   cli 10.2.0.2 ── rc (cell router) ─┘
set -euo pipefail
umask 077

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
RELAY=203.0.113.10
RELAY_NAME=relay.netlab.test
WRONG_RELAY_NAME=wrong.netlab.test
DERP_PORT=8443
STUN_PORT=3479

if [[ ${1:-} != --inside ]]; then
  for tool in go unshare nsenter ip nft mount openssl ffmpeg ffprobe curl timeout; do
    command -v "$tool" >/dev/null || { echo "netlab requires $tool" >&2; exit 2; }
  done
  flags=(--mount --net --propagation private)
  if [[ $(id -u) != 0 ]]; then flags+=(--map-root-user); fi
  if ! unshare "${flags[@]}" true; then
    echo "netlab requires network and mount namespaces (unprivileged user namespaces for rootless runs)" >&2
    exit 2
  fi
  mkdir -p "$ROOT/out/netlab"
  OUT=$(mktemp -d "$ROOT/out/netlab/run.XXXXXX")
  echo "netlab artifacts: $OUT"
  (
    cd "$ROOT/server"
    # The lab never fetches toolchains or modules. Prepare the cache with
    # the ordinary server build/check before running on a fresh machine.
    export GOPROXY=off GOSUMDB=off GOTOOLCHAIN=local
    go build -o "$OUT/enzign-audio" ./cmd/enzign-audio
    go build -o "$OUT/netlab" ./cmd/netlab
  )
  export NETLAB_PARENT_NETNS
  export NETLAB_PARENT_MNTNS
  NETLAB_PARENT_NETNS=$(readlink /proc/self/ns/net)
  NETLAB_PARENT_MNTNS=$(readlink /proc/self/ns/mnt)
  exec unshare "${flags[@]}" bash "$0" --inside "$OUT"
fi

if [[ -z ${NETLAB_PARENT_NETNS:-} || -z ${NETLAB_PARENT_MNTNS:-} ||
  $(readlink /proc/self/ns/net) == "$NETLAB_PARENT_NETNS" ||
  $(readlink /proc/self/ns/mnt) == "$NETLAB_PARENT_MNTNS" ]]; then
  echo "netlab must run inside its own network and mount namespaces" >&2
  exit 2
fi

OUT=$2
mkdir -p "$OUT/music" "$OUT/empty-certs"
mount -t tmpfs none /run
mkdir -p /run/netns
nsx() { local ns=$1; shift; nsenter --net="/run/netns/$ns" "$@"; }

# No interfaces to the host exist. Drop forwarding in the bridge namespace
# as well, so the simulated routers cannot use it as an internet gateway.
ip link set lo up
echo 1 >/proc/sys/net/ipv6/conf/all/disable_ipv6
echo 0 >/proc/sys/net/ipv4/ip_forward
ip link add br0 type bridge
ip addr add 203.0.113.1/24 dev br0
ip addr add "$RELAY/24" dev br0
ip link set br0 up
printf '127.0.0.1 localhost\n%s %s %s\n' "$RELAY" "$RELAY_NAME" "$WRONG_RELAY_NAME" >"$OUT/hosts"
mount --bind "$OUT/hosts" /etc/hosts

# Strip proxy/debug and application settings from every tested process.
lab_env=(env -i "PATH=$PATH" "HOME=$OUT" "TMPDIR=${TMPDIR:-/tmp}"
  "SSL_CERT_FILE=$OUT/ca.pem" "SSL_CERT_DIR=$OUT/empty-certs")
openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:P-256 -nodes -days 1 \
  -subj '/CN=Enzign netlab CA' -addext 'basicConstraints=critical,CA:TRUE' \
  -keyout "$OUT/ca.key" -out "$OUT/ca.pem" >"$OUT/cert.log" 2>&1
openssl req -new -newkey ec -pkeyopt ec_paramgen_curve:P-256 -nodes \
  -subj '/CN=Enzign netlab relay' -keyout "$OUT/relay.key" -out "$OUT/relay.csr" >>"$OUT/cert.log" 2>&1
printf 'subjectAltName=DNS:%s\nextendedKeyUsage=serverAuth\n' "$RELAY_NAME" >"$OUT/relay.ext"
openssl x509 -req -in "$OUT/relay.csr" -CA "$OUT/ca.pem" -CAkey "$OUT/ca.key" -CAcreateserial \
  -days 1 -extfile "$OUT/relay.ext" -out "$OUT/relay.pem" >>"$OUT/cert.log" 2>&1
openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:P-256 -nodes -days 1 \
  -subj '/CN=Unrelated netlab CA' -addext 'basicConstraints=critical,CA:TRUE' \
  -keyout "$OUT/unrelated.key" -out "$OUT/unrelated.pem" >>"$OUT/cert.log" 2>&1

ffmpeg -nostdin -v error -f lavfi -i 'sine=frequency=440:duration=8' \
  -metadata title=Netlab -c:a pcm_s16le "$OUT/music/netlab.wav"

relay_pid= server_pid=
cleanup() {
  for pid in "$server_pid" "$relay_pid"; do
    if [[ -n $pid ]]; then kill "$pid" 2>/dev/null || true; wait "$pid" 2>/dev/null || true; fi
  done
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

"${lab_env[@]}" "$OUT/netlab" relay "$RELAY:$DERP_PORT" "$RELAY:$STUN_PORT" "$OUT/relay.pem" "$OUT/relay.key" \
  >"$OUT/relay.log" 2>&1 &
relay_pid=$!
if ! "${lab_env[@]}" curl --silent --show-error --fail --output /dev/null --retry 10 --retry-max-time 10 --retry-connrefused \
  --max-time 2 "https://$RELAY_NAME:$DERP_PORT/ready" 2>"$OUT/relay-ready.log"; then
  cat "$OUT/relay-ready.log" "$OUT/relay.log" >&2
  exit 1
fi

# make_site <router-ns> <host-ns> <wan-ip> <lan-prefix> <nat: easy|hard> <block-udp: yes|no>
make_site() {
  local r=$1 h=$2 wan=$3 lan=$4 nat=$5 block=$6
  ip netns add "$r"; ip netns add "$h"
  for ns in "$r" "$h"; do
    nsx "$ns" ip link set lo up
    nsx "$ns" sh -c 'echo 1 >/proc/sys/net/ipv6/conf/all/disable_ipv6'
  done
  ip link add "$r-wan" type veth peer name "$r-up"
  ip link set "$r-up" master br0 up
  ip link set "$r-wan" netns "$r"
  nsx "$r" ip link set "$r-wan" name wan
  nsx "$r" ip addr add "$wan/24" dev wan
  nsx "$r" ip link set wan up
  nsx "$r" ip route add default via 203.0.113.1

  ip link add "$r-lan" type veth peer name "$h-eth"
  ip link set "$r-lan" netns "$r"; ip link set "$h-eth" netns "$h"
  nsx "$r" ip link set "$r-lan" name lan
  nsx "$r" ip addr add "$lan.1/24" dev lan
  nsx "$r" ip link set lan up
  nsx "$h" ip link set "$h-eth" name eth0
  nsx "$h" ip addr add "$lan.2/24" dev eth0
  nsx "$h" ip link set eth0 up
  nsx "$h" ip route add default via "$lan.1"

  nsx "$r" sh -c 'echo 1 >/proc/sys/net/ipv4/ip_forward'
  # easy = Linux's usual port-preserving NAT (most home routers);
  # hard = a fresh random port per destination (symmetric NAT, like many
  # mobile carriers). "block" drops all UDP from the LAN, like strict
  # corporate or guest Wi-Fi.
  local masq="masquerade"
  [ "$nat" = hard ] && masq="masquerade fully-random"
  local drop=""
  [ "$block" = yes ] && drop='iifname "lan" meta l4proto udp drop'
  nsx "$r" nft -f - <<EOF
table ip nat {
  chain post {
    type nat hook postrouting priority 100;
    oifname "wan" $masq
  }
}
table inet filter {
  chain forward {
    type filter hook forward priority 0;
    $drop
  }
  # Like every home router: drop unsolicited traffic to the router itself.
  # This matters for NAT traversal, not just realism: an accepted stray
  # packet leaves a conntrack entry that forces the NAT onto a new port.
  chain input {
    type filter hook input priority 0; policy drop;
    iifname "lan" accept
    iifname "lo" accept
    ct state established,related accept
  }
}
EOF
}

teardown() {
  for ns in rh srv rc cli; do ip netns del "$ns"; done
}

start_server() {
  local case_dir=$1 trust=$2
  shift 2
  nsx srv "${lab_env[@]}" "SSL_CERT_FILE=$OUT/$trust" "$@" \
    >"$case_dir/server.log" 2>&1 &
  server_pid=$!
  if ! nsx srv "${lab_env[@]}" curl --silent --show-error --fail --output /dev/null --retry 10 --retry-max-time 10 \
    --retry-all-errors --max-time 2 --unix-socket "$case_dir/data/admin.sock" http://admin/api/v1/system/health \
    2>"$case_dir/server-ready.log"; then
    cat "$case_dir/server-ready.log" "$case_dir/server.log" >&2
    exit 1
  fi
}

stop_server() {
  kill "$server_pid"
  wait "$server_pid"
  server_pid=
}

run_case() {
  local name=$1 home_nat=$2 phone_nat=$3 block=$4 expected=$5
  local case_dir="$OUT/$name"
  mkdir -p "$case_dir"
  make_site rh srv 203.0.113.2 10.1.0 "$home_nat" no
  make_site rc cli 203.0.113.3 10.2.0 "$phone_nat" "$block"
  local server=("$OUT/enzign-audio" -data-dir "$case_dir/data" -library "music=$OUT/music" -log-level debug)
  local ports=(-derp-port "$DERP_PORT" -stun-port "$STUN_PORT")
  local pair=("$OUT/netlab" pair "$case_dir/data/admin.sock" "$case_dir/device.json" "$RELAY_NAME" "$DERP_PORT" "$STUN_PORT")

  if [[ $name == easy-nat ]]; then
    start_server "$case_dir" unrelated.pem "${server[@]}" -derp-host "$RELAY_NAME" "${ports[@]}"
    if nsx cli "${lab_env[@]}" timeout 10s "${pair[@]}" >"$case_dir/untrusted.log" 2>&1 ||
      ! grep -q 'certificate signed by unknown authority' "$case_dir/server.log"; then
      echo "expected pairing to fail with an untrusted relay certificate" >&2
      exit 1
    fi
    stop_server
    mv "$case_dir/server.log" "$case_dir/untrusted-server.log"
    echo 'TLS: server rejected an untrusted DERP certificate'

    start_server "$case_dir" ca.pem "${server[@]}" -derp-host "$WRONG_RELAY_NAME" "${ports[@]}"
    if nsx cli "${lab_env[@]}" timeout 10s "$OUT/netlab" pair "$case_dir/data/admin.sock" \
      "$case_dir/device.json" "$WRONG_RELAY_NAME" "$DERP_PORT" "$STUN_PORT" >"$case_dir/wrong-name.log" 2>&1 ||
      ! grep -Fq "server cert for \"$WRONG_RELAY_NAME\" failed both system roots" "$case_dir/server.log"; then
      echo "expected pairing to fail when the DERP certificate is for a different DNS name" >&2
      exit 1
    fi
    stop_server
    mv "$case_dir/server.log" "$case_dir/wrong-name-server.log"
    echo 'TLS: server rejected a DERP certificate for a different hostname'
  fi

  local launch
  if [[ $name == udp-blocked ]]; then
    launch=("ENZIGN_AUDIO_DERP_HOST=$RELAY_NAME" "ENZIGN_AUDIO_DERP_PORT=$DERP_PORT" \
      "ENZIGN_AUDIO_STUN_PORT=$STUN_PORT" "${server[@]}")
  else
    launch=("${server[@]}" -derp-host "$RELAY_NAME" "${ports[@]}")
  fi
  start_server "$case_dir" ca.pem "${launch[@]}"
  nsx cli "${lab_env[@]}" timeout 60s "${pair[@]}"
  local play=("$OUT/netlab" play "$case_dir/device.json" "$OUT/music/netlab.wav" "$expected")
  printf '%s: ' "$name"
  nsx cli "${lab_env[@]}" timeout 60s "${play[@]}"
  stop_server

  mv "$case_dir/server.log" "$case_dir/before-restart.log"
  start_server "$case_dir" ca.pem "${launch[@]}"
  printf '%s after restart: ' "$name"
  nsx cli "${lab_env[@]}" timeout 60s "${play[@]}"
  stop_server
  teardown
}

run_case easy-nat easy easy no direct
run_case udp-blocked easy easy yes relay
run_case hard-phone-nat easy hard no any
run_case hard-both-nats hard hard no any
