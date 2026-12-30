#!/usr/bin/env bash
set -uo pipefail
# Backup egress chain for the factory — the redundancy the shipped Wazi Code
# 3.0.0 Linux app does not actually have.
#
# Brutal end-to-end testing of the app's own methods showed:
#   * usque MASQUE (l4-http-proxy) is the ONLY transport the engine can ride
#     natively (HTTP proxy) and the only working rotation leg;
#   * the app's WireGuard leg is double-broken (malformed shipped config +
#     SOCKS5-only, which the engine/gateway cannot address);
#   * psiphon tunnels fine but needs an HTTP front for the engine;
#   * the bundled tor needs LD_LIBRARY_PATH and an HTTP front.
#
# So when MASQUE dies, the app has no live backup. This script builds one:
# it starts, verifies (stable exit + a sandboxed `opencode run --standalone`
# FC_OK probe), and PUBLISHES an engine-rideable HTTP proxy URL from the
# first method that passes, in preference order:
#
#   1. wireguard  wgcf + wireproxy([Socks5]) behind the HTTP->SOCKS5 bridge
#   2. psiphon    tunnel-core local HTTP proxy (or SOCKS behind the bridge)
#   3. tor        bundled tor behind the bridge
#
# Modes: start (default) | stop | status. On success `start` writes the URL to
# $WAZI_BACKUP_DIR/active.url (and echoes it) — consumers export it as the
# engine's HTTP_PROXY/HTTPS_PROXY/WAZI_PROXY for standalone calls.

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
WAZI_HOME="${WAZI_HOME:-$HOME/wazi}"
TUN="$WAZI_HOME/app/wazicode-linux-x64/resources/tunnel/linux"
BACKUP_DIR="${WAZI_BACKUP_DIR:-/tmp/wazi-backup}"
PROBE_MODEL="${WAZI_AUDIT_PROBE_MODEL:-opencode/deepseek-v4.1-flash-free}"
PROBE_S="${WAZI_AUDIT_PROBE_S:-90}"
TRACE_WAIT_S="${WAZI_AUDIT_TRACE_WAIT_S:-60}"
BACKUP_METHODS="${WAZI_BACKUP_METHODS:-wireguard,psiphon,tor}"

if [ -x "$HOME/.local/bin/opencode" ]; then
  OC_BIN="$HOME/.local/bin/opencode"
else
  OC_BIN="$(command -v opencode)"
fi

log() { echo "[backup-egress] $*"; }

free_port() {
  python3 - "$1" <<'PY'
import socket
import sys

start = int(sys.argv[1])
for port in range(start, start + 60):
    with socket.socket() as sock:
        try:
            sock.bind(("127.0.0.1", port))
        except OSError:
            continue
        print(port)
        raise SystemExit(0)
print(start)
PY
}

trace_once() {
  curl -s --max-time 12 -x "$1" https://www.cloudflare.com/cdn-cgi/trace 2>/dev/null \
    | grep -E '^(ip|warp|colo)=' | sort
}

wait_for_trace() {
  local proxy_url="$1" budget="$2" waited=0 trace
  while [ "$waited" -lt "$budget" ]; do
    trace="$(trace_once "$proxy_url")"
    if echo "$trace" | grep -q '^ip='; then
      echo "$trace"
      return 0
    fi
    sleep 4
    waited=$((waited+4))
  done
  return 1
}

# Sandbox FC_OK probe (the app's Zu recipe). Sets PROBE_RESULT.
fc_ok_probe() {
  local proxy_url="$1"
  local sandbox="$BACKUP_DIR/probe"
  rm -rf "$sandbox"
  mkdir -p "$sandbox"/{data,config,state,cache}
  local out="$sandbox/out.txt" err="$sandbox/err.txt" rc
  env HTTP_PROXY="$proxy_url" HTTPS_PROXY="$proxy_url" WAZI_PROXY="$proxy_url" \
      http_proxy="$proxy_url" https_proxy="$proxy_url" \
      NO_PROXY="127.0.0.1,localhost,::1" no_proxy="127.0.0.1,localhost,::1" \
      XDG_DATA_HOME="$sandbox/data" XDG_CONFIG_HOME="$sandbox/config" \
      XDG_STATE_HOME="$sandbox/state" XDG_CACHE_HOME="$sandbox/cache" \
    timeout "$PROBE_S" "$OC_BIN" run --standalone --archived --auto \
      --model "$PROBE_MODEL" \
      "Reply with exactly FC_OK and nothing else." \
      </dev/null >"$out" 2>"$err"
  rc=$?
  local combined
  combined="$( { cat "$out" "$err" 2>/dev/null; } )"
  if echo "$combined" | grep -q "FC_OK"; then
    PROBE_RESULT="ok"
  elif echo "$combined" | grep -qiE 'FreeUsageLimit|Free usage limit|usage limit reached|usage limit exceeded|rate.?limit|\b429\b'; then
    PROBE_RESULT="rotate"
  elif echo "$combined" | grep -qiE 'FreeTierError|FreeTier'; then
    PROBE_RESULT="sticky"
  else
    PROBE_RESULT="unverified (rc=${rc})"
  fi
  return 0
}

start_bridge() {
  local socks_port="$1" user="$2" password="$3"
  local bridge_port
  bridge_port="$(free_port 49900)"
  setsid python3 "$SCRIPT_DIR/http_socks5_bridge.py" \
    "$bridge_port" 127.0.0.1 "$socks_port" "$user" "$password" \
    >"$BACKUP_DIR/bridge.log" 2>&1 &
  sleep 1
  echo "$bridge_port"
}

# --- candidate starters (each: spawn + trace + probe; echo "url method" on success)

try_wireguard() {
  local d="$BACKUP_DIR/wireguard"
  rm -rf "$d"; mkdir -p "$d"
  [ -x "$TUN/wgcf" ] && [ -x "$TUN/wireproxy" ] || return 1
  log "candidate: WARP WireGuard (wgcf + wireproxy + bridge)..."
  timeout 60 "$TUN/wgcf" --config "$d/wgcf-account.toml" register --accept-tos >"$d/register.log" 2>&1 || return 1
  timeout 30 "$TUN/wgcf" --config "$d/wgcf-account.toml" generate -p "$d/wgcf-profile.conf" >"$d/generate.log" 2>&1 || return 1
  local socks_port
  socks_port="$(free_port 49800)"
  printf 'WGConfig = %s\n[Socks5]\nBindAddress = 127.0.0.1:%s\nUsername = wazi\nPassword = wazi\n' \
    "$d/wgcf-profile.conf" "$socks_port" > "$d/wireproxy.conf"
  setsid "$TUN/wireproxy" -c "$d/wireproxy.conf" >"$d/wireproxy.out" 2>&1 &
  sleep 3
  pgrep -f "wireproxy -c $d/wireproxy.conf" >/dev/null || return 1
  wait_for_trace "socks5h://wazi:wazi@127.0.0.1:${socks_port}" "$TRACE_WAIT_S" >/dev/null || { stop_tree "wireproxy -c $d"; return 1; }
  local bridge_port
  bridge_port="$(start_bridge "$socks_port" wazi wazi)"
  local proxy_url="http://127.0.0.1:${bridge_port}"
  fc_ok_probe "$proxy_url"
  case "$PROBE_RESULT" in ok|rotate) echo "$proxy_url wireguard"; return 0 ;; esac
  stop_tree "wireproxy -c $d"; stop_tree "http_socks5_bridge.py"
  return 1
}

try_psiphon() {
  local d="$BACKUP_DIR/psiphon"
  rm -rf "$d"; mkdir -p "$d/root"
  [ -x "$TUN/psiphon-tunnel-core-linux-amd64" ] || return 1
  log "candidate: Psiphon (tunnel core + local HTTP proxy)..."
  local socks_port http_port
  socks_port="$(free_port 49300)"
  http_port=$((socks_port+1))
  python3 - "$TUN/psiphon.json" "$d/psiphon.conf" "$socks_port" "$http_port" <<'PY'
import json
import sys

base = json.load(open(sys.argv[1]))
base.update({
    "ClientPlatform": "Linux",
    "UseLocalSocksProxy": True,
    "LocalSocksProxyPort": int(sys.argv[3]),
    "UseLocalHttpProxy": True,
    "LocalHttpProxyPort": int(sys.argv[4]),
})
json.dump(base, open(sys.argv[2], "w"), indent=1)
PY
  setsid "$TUN/psiphon-tunnel-core-linux-amd64" -config "$d/psiphon.conf" \
    -serverList "$TUN/server-list.dat" -dataRootDirectory "$d/root" \
    -formatNotices >"$d/psiphon.out" 2>&1 &
  sleep 5
  pgrep -f "psiphon-tunnel-core.*$d/psiphon.conf" >/dev/null || return 1
  wait_for_trace "socks5h://127.0.0.1:${socks_port}" 120 >/dev/null || { stop_tree "psiphon-tunnel-core"; return 1; }
  local proxy_url="http://127.0.0.1:${http_port}"
  fc_ok_probe "$proxy_url"
  case "$PROBE_RESULT" in ok|rotate) echo "$proxy_url psiphon"; return 0 ;; esac
  # psiphon's HTTP port did not carry the engine: front the SOCKS port.
  local bridge_port
  bridge_port="$(start_bridge "$socks_port" - -)"
  proxy_url="http://127.0.0.1:${bridge_port}"
  fc_ok_probe "$proxy_url"
  case "$PROBE_RESULT" in ok|rotate) echo "$proxy_url psiphon-bridge"; return 0 ;; esac
  stop_tree "psiphon-tunnel-core"; stop_tree "http_socks5_bridge.py"
  return 1
}

try_tor() {
  local d="$BACKUP_DIR/tor"
  rm -rf "$d"; mkdir -p "$d/root"
  local torex="$TUN/tor/tor"
  [ -x "$torex" ] || return 1
  log "candidate: Tor (bundled tor + bridge)..."
  local socks_port
  socks_port="$(free_port 49400)"
  LD_LIBRARY_PATH="$TUN/tor" setsid "$torex" --SocksPort "127.0.0.1:${socks_port}" \
    --DataDirectory "$d/root" \
    --GeoIPFile "$TUN/tor/geoip" --GeoIPv6File "$TUN/tor/geoip6" \
    >"$d/tor.out" 2>&1 &
  local waited=0
  while [ "$waited" -lt 120 ]; do
    grep -q "Bootstrapped 100" "$d/tor.out" 2>/dev/null && break
    pgrep -f "tor --SocksPort" >/dev/null || return 1
    sleep 4; waited=$((waited+4))
  done
  grep -q "Bootstrapped 100" "$d/tor.out" 2>/dev/null || { stop_tree "tor --SocksPort"; return 1; }
  wait_for_trace "socks5h://127.0.0.1:${socks_port}" 60 >/dev/null || { stop_tree "tor --SocksPort"; return 1; }
  local bridge_port
  bridge_port="$(start_bridge "$socks_port" - -)"
  local proxy_url="http://127.0.0.1:${bridge_port}"
  fc_ok_probe "$proxy_url"
  case "$PROBE_RESULT" in ok|rotate) echo "$proxy_url tor"; return 0 ;; esac
  stop_tree "tor --SocksPort"; stop_tree "http_socks5_bridge.py"
  return 1
}

stop_tree() {
  local pattern="$1"
  pkill -f "$pattern" >/dev/null 2>&1 || true
  sleep 1
  pkill -9 -f "$pattern" >/dev/null 2>&1 || true
}

do_stop() {
  stop_tree "http_socks5_bridge.py"
  stop_tree "wireproxy -c $BACKUP_DIR"
  stop_tree "psiphon-tunnel-core"
  stop_tree "tor --SocksPort"
  rm -f "$BACKUP_DIR/active.url" "$BACKUP_DIR/active.method"
  log "backup egress stopped."
}

do_status() {
  local url=""
  [ -f "$BACKUP_DIR/active.url" ] && url="$(cat "$BACKUP_DIR/active.url")"
  echo "backup_active_url: ${url:-none}"
  echo "backup_active_method: $(cat "$BACKUP_DIR/active.method" 2>/dev/null || echo none)"
  [ -n "$url" ]
}

# --- run ------------------------------------------------------------------------

MODE="${1:-start}"
case "$MODE" in
  stop) do_stop; exit 0 ;;
  status) do_status; exit $? ;;
  start) ;;
  *) echo "usage: wazi_backup_egress.sh [start|stop|status]" >&2; exit 2 ;;
esac

mkdir -p "$BACKUP_DIR"
if do_status >/dev/null; then
  log "a backup egress is already active: $(cat "$BACKUP_DIR/active.url") ($(cat "$BACKUP_DIR/active.method"))"
  cat "$BACKUP_DIR/active.url"
  exit 0
fi

echo "=== Wazi backup egress: trying methods in order: $BACKUP_METHODS ==="
for method in ${BACKUP_METHODS//,/ }; do
  result=""
  case "$method" in
    wireguard) result="$(try_wireguard || true)" ;;
    psiphon)   result="$(try_psiphon || true)" ;;
    tor)       result="$(try_tor || true)" ;;
  esac
  if [ -n "$result" ]; then
    url="$(echo "$result" | cut -d' ' -f1)"
    chosen="$(echo "$result" | cut -d' ' -f2)"
    echo "$url" > "$BACKUP_DIR/active.url"
    echo "$chosen" > "$BACKUP_DIR/active.method"
    echo "backup egress ACTIVE: method=$chosen url=$url"
    echo "$url"
    exit 0
  fi
  log "method $method could not carry the engine; trying the next."
done

echo "::error:: no backup method could carry the engine." >&2
exit 1
