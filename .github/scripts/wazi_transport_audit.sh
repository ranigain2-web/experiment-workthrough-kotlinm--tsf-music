#!/usr/bin/env bash
set -uo pipefail
# Per-transport, standalone end-to-end audit of the WARP/egress methods the
# Wazi Code app itself uses — driven EXACTLY the way the app drives them
# (same binaries, same command lines, same probe recipe, recovered from the
# shipped app bundle):
#
#   masque    usque register --accept-tos --config <cfg>
#             usque l4-http-proxy --config <cfg> --bind 127.0.0.1
#                 --port <port> --username wazi --password wazi
#   wireguard wgcf --config <acct.toml> register --accept-tos
#             wgcf --config <acct.toml> generate -p <profile.conf>
#             wireproxy -c <wireproxy.conf>
#             (TWO variants: the app-exact config template as shipped, and a
#              corrected [Socks5] variant — see AUDIT findings)
#   psiphon   psiphon-tunnel-core -config <conf> -serverList server-list.dat
#                 -dataRootDirectory <dir>   (local SOCKS proxy)
#   tor       tor --SocksPort 127.0.0.1:<port> --DataDirectory <dir>
#
# Per transport the audit proves, end to end:
#   1. spawn      the transport process starts and listens,
#   2. exit       two traces via https://www.cloudflare.com/cdn-cgi/trace
#                 through the transport's local proxy agree (stable exit IP),
#   3. engine     a sandboxed `opencode run --standalone` FC_OK probe rides
#                 the transport (the app's own probe recipe: XDG-isolated env
#                 + proxy envs; verdict classified exactly like the app).
#
# Verdicts follow the app's classifier: ok | rotate | sticky | unverified:
#   ok         engine answered FC_OK through the transport
#   rotate     engine REACHED the provider through the transport and got the
#              free-limit/429 message (transport functional; exit's window is
#              exhausted) — connectivity is proven, quota is per-IP.
#   sticky     provider FreeTier block for this exit
#   unverified transport could not carry the probe
#
# Env: WAZI_TRANSPORTS (comma list; default masque,wireguard,psiphon,tor),
#      WAZI_AUDIT_PROBE_MODEL (default opencode/deepseek-v4.1-flash-free),
#      WAZI_AUDIT_TRACE_WAIT_S (default 45; psiphon/tor get 120),
#      WAZI_AUDIT_PROBE_S (default 90), WAZI_AUDIT_ARTIFACT_DIR (/tmp/wazi-audit),
#      WAZI_AUDIT_STRICT (1 = psiphon/tor also gate the overall verdict).
# Exit 0 = every required transport (masque, wireguard-fixed) passed.

WAZI_HOME="${WAZI_HOME:-$HOME/wazi}"
APP_DIR="$WAZI_HOME/app/wazicode-linux-x64"
TUN="$APP_DIR/resources/tunnel/linux"
AUDIT_DIR="${WAZI_AUDIT_ARTIFACT_DIR:-/tmp/wazi-audit}"
PROBE_MODEL="${WAZI_AUDIT_PROBE_MODEL:-opencode/deepseek-v4.1-flash-free}"
TRACE_WAIT_S="${WAZI_AUDIT_TRACE_WAIT_S:-45}"
PROBE_S="${WAZI_AUDIT_PROBE_S:-90}"

if [ -x "$HOME/.local/bin/opencode" ]; then
  OC_BIN="$HOME/.local/bin/opencode"
elif command -v opencode >/dev/null 2>&1; then
  OC_BIN="$(command -v opencode)"
else
  echo "::error:: the patched engine binary is required (run install_wazi_cli.sh first)." >&2
  exit 2
fi

mkdir -p "$AUDIT_DIR"
log() { echo "[audit] $*"; }

# --- helpers ------------------------------------------------------------------

# Free loopback port from a start port (mirrors the app's own td() scan).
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

# trace through a proxy: $1 = curl -x proxy URL, rest = curl flags
trace_once() {
  local proxy_url="$1"
  curl -s --max-time 12 -x "$proxy_url" https://www.cloudflare.com/cdn-cgi/trace 2>/dev/null \
    | grep -E '^(ip|warp|colo)=' | sort
}

# Wait until the transport's exit answers traces (bounded).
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

# The app's own probe recipe (Zu): XDG-isolated env + proxy envs + a
# standalone engine run. Verdict classified exactly like the app's Xu().
fc_ok_probe() {
  local proxy_url="$1"
  local name="$2"
  local sandbox="$AUDIT_DIR/probe-$name"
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
  elif echo "$combined" | grep -qiE 'FreeTierError|FreeTier'; then
    PROBE_RESULT="sticky"
  elif echo "$combined" | grep -qiE 'FreeUsageLimit|Free usage limit|usage limit reached|usage limit exceeded|rate.?limit|\b429\b'; then
    PROBE_RESULT="rotate"
  else
    PROBE_RESULT="unverified (rc=${rc})"
  fi
  return 0
}

stop_tree() {
  local pattern="$1"
  pkill -f "$pattern" >/dev/null 2>&1 || true
  sleep 1
  pkill -9 -f "$pattern" >/dev/null 2>&1 || true
}

# --- per-transport audits ------------------------------------------------------

audit_masque() {
  local d="$AUDIT_DIR/masque" port proxy_url
  rm -rf "$d"; mkdir -p "$d"
  if [ ! -x "$TUN/usque" ]; then echo "masque: unverified (usque binary missing)"; MASQUE_VERDICT="unverified"; return 0; fi
  log "masque: registering a WARP MASQUE identity (usque)..."
  if ! timeout 60 "$TUN/usque" register --accept-tos --config "$d/usque-config.json" >"$d/register.log" 2>&1; then
    echo "masque: unverified (registration failed)"; tail -2 "$d/register.log" | sed 's/^/  | /'
    MASQUE_VERDICT="unverified"; return 0
  fi
  port="$(free_port 49700)"
  proxy_url="http://wazi:wazi@127.0.0.1:${port}"
  setsid "$TUN/usque" l4-http-proxy --config "$d/usque-config.json" \
    --bind 127.0.0.1 --port "$port" --username wazi --password wazi \
    >"$d/usque.out" 2>&1 &
  sleep 2
  if ! pgrep -f "usque l4-http-proxy.*--port ${port}" >/dev/null; then
    echo "masque: unverified (proxy did not start)"; tail -3 "$d/usque.out" | sed 's/^/  | /'
    MASQUE_VERDICT="unverified"; return 0
  fi
  local t1 t2 ip1 ip2
  t1="$(wait_for_trace "$proxy_url" "$TRACE_WAIT_S")" || { echo "masque: unverified (no exit trace within ${TRACE_WAIT_S}s)"; stop_tree "usque l4-http-proxy"; MASQUE_VERDICT="unverified"; return 0; }
  t2="$(trace_once "$proxy_url")"
  ip1="$(echo "$t1" | grep '^ip=' | head -1)"
  ip2="$(echo "$t2" | grep '^ip=' | head -1)"
  fc_ok_probe "$proxy_url" "masque"
  echo "masque: $PROBE_RESULT | $ip1 $( [ "$ip1" = "$ip2" ] && echo 'stable' || echo "unstable($ip2)") $(echo "$t1" | grep '^warp=' | head -1)"
  MASQUE_VERDICT="$PROBE_RESULT"
  stop_tree "usque l4-http-proxy"
}

audit_wireguard() {
  local d="$AUDIT_DIR/wireguard"
  rm -rf "$d"; mkdir -p "$d"
  if [ ! -x "$TUN/wgcf" ] || [ ! -x "$TUN/wireproxy" ]; then
    echo "wireguard: unverified (wgcf/wireproxy binary missing)"; WIREGUARD_VERDICT="unverified"; return 0
  fi
  log "wireguard: registering a WARP account (wgcf) + generating the profile..."
  if ! timeout 60 "$TUN/wgcf" --config "$d/wgcf-account.toml" register --accept-tos >"$d/register.log" 2>&1 \
     || ! timeout 30 "$TUN/wgcf" --config "$d/wgcf-account.toml" generate -p "$d/wgcf-profile.conf" >"$d/generate.log" 2>&1; then
    echo "wireguard: unverified (wgcf register/generate failed)"; tail -2 "$d/register.log" 2>/dev/null | sed 's/^/  | /'
    WIREGUARD_VERDICT="unverified"; return 0
  fi

  # Variant 1 — the app-exact template as it is embedded in the shipped bundle
  # (recovered verbatim from the app bundle; note the malformed section line).
  printf 'WGConfig = %s\nttp]\nBindAddress = 127.0.0.1:49800\nUsername = wazi\nPassword = wazi\n' \
    "$d/wgcf-profile.conf" > "$d/wireproxy-app-exact.conf"
  timeout 6 "$TUN/wireproxy" -c "$d/wireproxy-app-exact.conf" >"$d/app-exact.log" 2>&1 || true
  local app_exact_err
  app_exact_err="$(head -2 "$d/app-exact.log" 2>/dev/null | head -1)"
  if grep -qiE 'key-value delimiter|parse|invalid|error' "$d/app-exact.log" 2>/dev/null; then
    echo "wireguard(app-exact config): BROKEN-CONFIG — wireproxy rejects the app's shipped template: ${app_exact_err}"
    APP_EXACT="broken"
  else
    echo "wireguard(app-exact config): accepted"
    APP_EXACT="accepted"
  fi

  # Variant 2 — the corrected [Socks5] template (what the app clearly meant).
  local port proxy_url
  port="$(free_port 49800)"
  proxy_url="socks5h://wazi:wazi@127.0.0.1:${port}"
  printf 'WGConfig = %s\n[Socks5]\nBindAddress = 127.0.0.1:%s\nUsername = wazi\nPassword = wazi\n' \
    "$d/wgcf-profile.conf" "$port" > "$d/wireproxy-fixed.conf"
  setsid "$TUN/wireproxy" -c "$d/wireproxy-fixed.conf" >"$d/wireproxy.out" 2>&1 &
  sleep 3
  if ! pgrep -f "wireproxy -c $d/wireproxy-fixed.conf" >/dev/null; then
    echo "wireguard(fixed config): unverified (wireproxy did not start)"; tail -3 "$d/wireproxy.out" | sed 's/^/  | /'
    WIREGUARD_VERDICT="unverified"; return 0
  fi
  local t1 t2 ip1 ip2
  t1="$(wait_for_trace "$proxy_url" 60)" || { echo "wireguard(fixed config): unverified (handshake/trace did not complete — check UDP egress)"; stop_tree "wireproxy -c $d"; WIREGUARD_VERDICT="unverified"; return 0; }
  t2="$(trace_once "$proxy_url")"
  ip1="$(echo "$t1" | grep '^ip=' | head -1)"
  ip2="$(echo "$t2" | grep '^ip=' | head -1)"
  # Engine probe: try the socks URL first; fall back to the http:// form the
  # app passes for wireproxy (records which scheme the engine honors).
  fc_ok_probe "$proxy_url" "wg-socks"
  local socks_verdict="$PROBE_RESULT"
  fc_ok_probe "http://wazi:wazi@127.0.0.1:${port}" "wg-http"
  local http_verdict="$PROBE_RESULT"
  if [ "$socks_verdict" = "ok" ] || [ "$socks_verdict" = "rotate" ]; then
    WIREGUARD_VERDICT="$socks_verdict (engine honors socks5:// proxy env)"
  elif [ "$http_verdict" = "ok" ] || [ "$http_verdict" = "rotate" ]; then
    WIREGUARD_VERDICT="$http_verdict (engine honors the app's http:// form)"
  else
    WIREGUARD_VERDICT="unverified (socks=$socks_verdict http=$http_verdict)"
  fi
  echo "wireguard(fixed config): $WIREGUARD_VERDICT | $ip1 $( [ "$ip1" = "$ip2" ] && echo 'stable' || echo "unstable($ip2)") $(echo "$t1" | grep '^warp=' | head -1)"
  stop_tree "wireproxy -c $d"
}

audit_psiphon() {
  local d="$AUDIT_DIR/psiphon" port
  rm -rf "$d"; mkdir -p "$d/root"
  if [ ! -x "$TUN/psiphon-tunnel-core-linux-amd64" ]; then
    echo "psiphon: unverified (psiphon binary missing)"; PSIPHON_VERDICT="unverified"; return 0
  fi
  port="$(free_port 49300)"
  python3 - "$TUN/psiphon.json" "$d/psiphon.conf" "$port" <<'PY'
import json
import sys

base = json.load(open(sys.argv[1]))
base.update({
    "ClientPlatform": "Linux",
    "UseLocalSocksProxy": True,
    "LocalSocksProxyPort": int(sys.argv[3]),
    "UseLocalHttpProxy": False,
})
json.dump(base, open(sys.argv[2], "w"), indent=1)
PY
  log "psiphon: starting the tunnel core (server-list.dat)..."
  setsid "$TUN/psiphon-tunnel-core-linux-amd64" -config "$d/psiphon.conf" \
    -serverList "$TUN/server-list.dat" -dataRootDirectory "$d/root" \
    -formatNotices >"$d/psiphon.out" 2>&1 &
  sleep 5
  if ! pgrep -f "psiphon-tunnel-core.*$d/psiphon.conf" >/dev/null; then
    echo "psiphon: unverified (tunnel core did not start)"; tail -3 "$d/psiphon.out" | sed 's/^/  | /'
    PSIPHON_VERDICT="unverified"; return 0
  fi
  local proxy_url="socks5h://127.0.0.1:${port}" t1 t2 ip1 ip2
  t1="$(wait_for_trace "$proxy_url" 120)" || { echo "psiphon: unverified (tunnel did not establish in 120s)"; stop_tree "psiphon-tunnel-core"; PSIPHON_VERDICT="unverified"; return 0; }
  t2="$(trace_once "$proxy_url")"
  ip1="$(echo "$t1" | grep '^ip=' | head -1)"
  ip2="$(echo "$t2" | grep '^ip=' | head -1)"
  fc_ok_probe "$proxy_url" "psiphon"
  echo "psiphon: $PROBE_RESULT | $ip1 $( [ "$ip1" = "$ip2" ] && echo 'stable' || echo "unstable($ip2)")"
  PSIPHON_VERDICT="$PROBE_RESULT"
  stop_tree "psiphon-tunnel-core"
}

audit_tor() {
  local d="$AUDIT_DIR/tor" port
  rm -rf "$d"; mkdir -p "$d/root"
  local torex="$TUN/tor/tor"
  if [ ! -x "$torex" ]; then
    echo "tor: unverified (tor binary missing)"; TOR_VERDICT="unverified"; return 0
  fi
  port="$(free_port 49400)"
  log "tor: bootstrapping..."
  setsid "$torex" --SocksPort "127.0.0.1:${port}" --DataDirectory "$d/root" \
    --GeoIPFile "$TUN/tor/geoip" --GeoIPv6File "$TUN/tor/geoip6" \
    >"$d/tor.out" 2>&1 &
  local waited=0
  while [ "$waited" -lt 120 ]; do
    grep -q "Bootstrapped 100" "$d/tor.out" 2>/dev/null && break
    pgrep -f "tor --SocksPort" >/dev/null || { echo "tor: unverified (tor exited)"; tail -2 "$d/tor.out" | sed 's/^/  | /'; TOR_VERDICT="unverified"; return 0; }
    sleep 4; waited=$((waited+4))
  done
  grep -q "Bootstrapped 100" "$d/tor.out" 2>/dev/null || { echo "tor: unverified (bootstrap incomplete in 120s)"; stop_tree "tor --SocksPort"; TOR_VERDICT="unverified"; return 0; }
  local proxy_url="socks5h://127.0.0.1:${port}" t1 t2 ip1 ip2
  t1="$(wait_for_trace "$proxy_url" 60)" || { echo "tor: unverified (no exit trace)"; stop_tree "tor --SocksPort"; TOR_VERDICT="unverified"; return 0; }
  t2="$(trace_once "$proxy_url")"
  ip1="$(echo "$t1" | grep '^ip=' | head -1)"
  ip2="$(echo "$t2" | grep '^ip=' | head -1)"
  fc_ok_probe "$proxy_url" "tor"
  echo "tor: $PROBE_RESULT | $ip1 $( [ "$ip1" = "$ip2" ] && echo 'stable' || echo "unstable($ip2)")"
  TOR_VERDICT="$PROBE_RESULT"
  stop_tree "tor --SocksPort"
}

# --- run ------------------------------------------------------------------------

TRANSPORTS="${WAZI_TRANSPORTS:-masque,wireguard,psiphon,tor}"
echo "=== Wazi transport audit: $TRANSPORTS | engine $(  "$OC_BIN" --version 2>/dev/null | head -1) ==="
MASQUE_VERDICT="-"; WIREGUARD_VERDICT="-"; APP_EXACT="-"; PSIPHON_VERDICT="-"; TOR_VERDICT="-"

case ",$TRANSPORTS," in *,masque,*) audit_masque ;; esac
case ",$TRANSPORTS," in *,wireguard,*) audit_wireguard ;; esac
case ",$TRANSPORTS," in *,psiphon,*) audit_psiphon ;; esac
case ",$TRANSPORTS," in *,tor,*) audit_tor ;; esac

# Overall verdict: the required transports (masque + wireguard-fixed) must be
# functional (ok or rotate = traffic proven through the method). psiphon/tor
# gate the verdict only under WAZI_AUDIT_STRICT=1.
functional() { case "$1" in ok|rotate|"ok "*|"rotate "*) return 0 ;; *) return 1 ;; esac }
PASS=1
functional "$MASQUE_VERDICT" || PASS=0
functional "$WIREGUARD_VERDICT" || PASS=0
if [ "${WAZI_AUDIT_STRICT:-0}" = "1" ]; then
  functional "$PSIPHON_VERDICT" || PASS=0
  functional "$TOR_VERDICT" || PASS=0
fi

{
  echo "=== Wazi transport audit summary ==="
  echo "masque (usque l4-http-proxy):        $MASQUE_VERDICT"
  echo "wireguard app-exact shipped config:  ${APP_EXACT}"
  echo "wireguard corrected [Socks5] config:  $WIREGUARD_VERDICT"
  echo "psiphon (tunnel core + server list): $PSIPHON_VERDICT"
  echo "tor (bundled tor + geoip):            $TOR_VERDICT"
  echo "probe_model: $PROBE_MODEL"
  if [ "$PASS" -eq 1 ]; then
    echo "VERDICT: PASS — every required transport carries engine traffic end to end."
  else
    echo "VERDICT: FAIL — at least one required transport could not carry engine traffic."
  fi
} | tee "$AUDIT_DIR/summary.txt"

[ "$PASS" -eq 1 ]
