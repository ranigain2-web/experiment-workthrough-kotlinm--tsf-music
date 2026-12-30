#!/usr/bin/env bash
set -uo pipefail
# Wazi WARP egress manager — the factory's free-tier quota self-healing layer.
#
# The OpenCode Community free tier is an anonymous per-IP rolling window
# (~30 req/hour). A GitHub runner's own fresh IP is the primary quota source;
# when that window is exhausted mid-run, this layer rotates the egress to a
# Cloudflare WARP MASQUE exit (`usque`, bundled with the Wazi engine) and
# PROMOTES it only after a real free-usage probe succeeds — the same
# verified-exit policy the Wazi Code desktop router uses.
#
# Commands:
#   status   show current egress state
#   rotate   bring up a fresh, probe-verified WARP exit; on success the last
#            line is WAZI_PROXY_URL=<url> for the caller to export
#   stop     tear the proxy down (direct egress resumes)
#
# State lives in $WAZI_HOME/egress. Never fatal: any failure returns 1 and
# the caller falls back to the factory's model-rotation path.

WAZI_HOME="${WAZI_HOME:-$HOME/wazi}"
USQUE="$WAZI_HOME/tunnel/linux/usque"
EGRESS_DIR="$WAZI_HOME/egress"
WAZI_PROXY_PORT="${WAZI_PROXY_PORT:-18437}"
PROXY_URL="http://127.0.0.1:${WAZI_PROXY_PORT}"
WAZI_PROBE_MODEL="${WAZI_PROBE_MODEL:-opencode/deepseek-v4.1-flash-free#high}"
# Cloudflare WARP MASQUE endpoint pool (different /24s egress differently).
WARP_ENDPOINTS=(162.159.198.2 162.159.198.6 162.159.192.10 162.159.193.10 162.159.198.14)

log() { echo "[wazi-egress] $*"; }

proxy_pid() { [ -f "$EGRESS_DIR/usque.pid" ] && cat "$EGRESS_DIR/usque.pid" || true; }

proxy_up() {
  local pid
  pid="$(proxy_pid)"
  [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null
}

stop_proxy() {
  local pid
  pid="$(proxy_pid)"
  if [ -n "$pid" ]; then
    kill "$pid" 2>/dev/null || true
  fi
  # Belt and braces: kill every usque bound to our port (a stale pid file
  # must never leak a live proxy past a rotation/stop).
  pkill -f "usque http-proxy -b 127.0.0.1 -p ${WAZI_PROXY_PORT}" 2>/dev/null || true
  sleep 1
  if [ -n "$pid" ]; then
    kill -9 "$pid" 2>/dev/null || true
  fi
  rm -f "$EGRESS_DIR/usque.pid"
}

register_identity() {
  ( cd "$EGRESS_DIR" && rm -f config.json \
    && timeout 60 "$USQUE" register --accept-tos \
       -n "wazi-factory-$(date +%s)" >/dev/null 2>&1 )
}

spawn_proxy() {  # $1 = endpoint, $2 = extra flag ("http2" or "")
  local endpoint="$1" extra="$2"
  ( cd "$EGRESS_DIR" && cp config.json config.stash 2>/dev/null || true )
  sed -i "s/endpoint_v4 = .*/endpoint_v4 = ${endpoint}/" "$EGRESS_DIR/config.json"
  local -a args=(http-proxy -b 127.0.0.1 -p "$WAZI_PROXY_PORT" --always-reconnect)
  if [ "$extra" = "http2" ]; then
    args+=(--http2=true)
  fi
  ( cd "$EGRESS_DIR" && nohup "$USQUE" "${args[@]}" >"$EGRESS_DIR/usque.log" 2>&1 &
    echo $! > "$EGRESS_DIR/usque.pid" )
}

tunnel_ready() {  # WARP trace through the proxy (warp=on), within 25s
  local deadline=$(( $(date +%s) + 25 ))
  while [ "$(date +%s)" -lt "$deadline" ]; do
    if curl -sS -m 8 -x "$PROXY_URL" https://www.cloudflare.com/cdn-cgi/trace 2>/dev/null \
       | grep -q '^warp=on'; then
      return 0
    fi
    sleep 2
  done
  return 1
}

# Real free-usage probe: one tiny LLM call through the candidate exit.
# Promotes only when a text part arrives and no free-limit error is present.
probe_exit() {
  local out="/tmp/wazi-egress-probe.jsonl"
  : > "$out"
  timeout 90s env HTTPS_PROXY="$PROXY_URL" HTTP_PROXY="$PROXY_URL" \
    NO_PROXY="localhost,127.0.0.1,::1" no_proxy="localhost,127.0.0.1,::1" \
    opencode run --auto --archived --format json \
    --model "$WAZI_PROBE_MODEL" \
    "Reply with exactly: ok" >"$out" 2>/dev/null
  grep -q '"type":"text"' "$out" 2>/dev/null \
    && ! grep -q 'provider.free-limit' "$out" 2>/dev/null
}

try_endpoint() {  # $1 endpoint -> 0 when probe-verified live
  local endpoint="$1"
  stop_proxy
  if ! register_identity; then
    log "registration failed for ${endpoint}"
    return 1
  fi
  spawn_proxy "$endpoint" "quic"
  if ! tunnel_ready; then
    log "QUIC tunnel failed on ${endpoint}; retrying with HTTP/2 over TCP"
    stop_proxy
    if ! register_identity; then return 1; fi
    spawn_proxy "$endpoint" "http2"
    if ! tunnel_ready; then
      log "tunnel failed on ${endpoint} (quic+http2)"
      return 1
    fi
  fi
  local exit_ip
  exit_ip="$(curl -sS -m 10 -x "$PROXY_URL" https://www.cloudflare.com/cdn-cgi/trace 2>/dev/null | sed -n 's/^ip=//p')"
  if probe_exit; then
    echo "$exit_ip" > "$EGRESS_DIR/exit.ip"
    log "promoted exit ${exit_ip:-unknown} via ${endpoint} (probe verified)"
    return 0
  fi
  log "exit ${exit_ip:-unknown} via ${endpoint} failed the free-usage probe"
  return 1
}

cmd_status() {
  if proxy_up && curl -sS -m 8 -x "$PROXY_URL" https://www.cloudflare.com/cdn-cgi/trace 2>/dev/null | grep -q '^warp=on'; then
    echo "egress: WARP ${PROXY_URL} (exit $(cat "$EGRESS_DIR/exit.ip" 2>/dev/null || echo unknown))"
  else
    echo "egress: direct (no WARP proxy)"
  fi
}

cmd_stop() {
  stop_proxy
  log "egress stopped; direct path resumes"
}

cmd_rotate() {
  if [ ! -x "$USQUE" ]; then
    log "usque unavailable; rotation impossible"
    return 1
  fi
  mkdir -p "$EGRESS_DIR"
  local counter_file="$EGRESS_DIR/rotation.count"
  local count
  count="$(cat "$counter_file" 2>/dev/null || echo 0)"
  [[ "$count" =~ ^[0-9]+$ ]] || count=0
  local n_endpoints="${#WARP_ENDPOINTS[@]}"
  local idx candidate ok=1
  for (( i=0; i<n_endpoints; i++ )); do
    idx=$(( (count + i) % n_endpoints ))
    candidate="${WARP_ENDPOINTS[$idx]}"
    log "rotation ${count}: trying endpoint ${candidate}"
    if try_endpoint "$candidate"; then
      echo $(( count + 1 )) > "$counter_file"
      ok=0
      break
    fi
    stop_proxy
  done
  if [ "$ok" -ne 0 ]; then
    # No verified exit: leave nothing behind (direct path resumes).
    stop_proxy
    log "no probe-verified WARP exit available; staying direct"
    return 1
  fi
  echo "WAZI_PROXY_URL=${PROXY_URL}"
  return 0
}

case "${1:-status}" in
  status) cmd_status ;;
  rotate) cmd_rotate ;;
  stop)   cmd_stop ;;
  *) echo "usage: wazi_egress.sh [status|rotate|stop]" >&2; exit 2 ;;
esac
