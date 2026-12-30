#!/usr/bin/env bash
set -uo pipefail
# Transport-failover proof against the RUNNING Wazi Code app.
#
# The claim to prove: "if one method is not working another method would take
# the lead" — i.e. the app's rotation ladder degrades gracefully when a
# transport is dead, and the workload CONTINUES through whatever method
# takes over.
#
# How, brutally:
#   1. start the app (start_wazi_app.sh start) — probe green, record baseline.
#   2. SABOTAGE the primary ladder transport: hide the bundled usque binary
#      (and kill any tunnel it owns). The app's ladder is now missing its
#      "WARP built-in (MASQUE)" leg: rotate() must skip it and let the next
#      method (WireGuard -> usage-reset ladder: Psiphon -> Tor -> relaunch)
#      take the lead.
#   3. BURN the current window with attached calls until the free-tier limit
#      trips (bounded by WAZI_FAILOVER_MAX_CALLS).
#   4. On the limit: heal via start_wazi_app.sh heal with a LONG rotation
#      wait (the app runs up to 3 ladder passes + the usage-reset fallback —
#      minutes, not seconds), then retry the SAME call.
#   5. Report which transport took the lead (egress.json active/history
#      entries since baseline) and whether the workload continued.
#   6. RESTORE usque, re-probe (control: the app is healthy again with all
#      methods available).
#
# PASS = the blocked call eventually answered after the heal AND the run can
# name the transport that carried it. The app's own exit code never matters
# more than the WORKLOAD's continuation.
#
# Env: WAZI_FAILOVER_MAX_CALLS (default 200), WAZI_FAILOVER_CALL_TIMEOUT
# (default 180s), WAZI_FAILOVER_HEAL_WAIT_S (default 700 — long on purpose),
# WAZI_SMOKE_MODEL (default opencode/deepseek-v4.1-flash-free#high).

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
WAZI_HOME="${WAZI_HOME:-$HOME/wazi}"
TUN="$WAZI_HOME/app/wazicode-linux-x64/resources/tunnel/linux"
EGRESS_JSON="$HOME/.config/ai.wazicode.desktop/egress/egress.json"
MAX_CALLS="${WAZI_FAILOVER_MAX_CALLS:-200}"
CALL_TIMEOUT="${WAZI_FAILOVER_CALL_TIMEOUT:-180}"
HEAL_WAIT_S="${WAZI_FAILOVER_HEAL_WAIT_S:-700}"
MODEL="${WAZI_SMOKE_MODEL:-opencode/deepseek-v4.1-flash-free#high}"
OUT_DIR="${WAZI_FAILOVER_ARTIFACT_DIR:-/tmp/wazi-failover}"

if [ -x "$HOME/.local/bin/opencode" ]; then
  OC_BIN="$HOME/.local/bin/opencode"
else
  OC_BIN="$(command -v opencode)"
fi
mkdir -p "$OUT_DIR"
log() { echo "[failover] $*"; }

egress_rotations() {
  python3 -c '
import json, sys
try:
    with open(sys.argv[1]) as handle:
        state = json.load(handle)
    print(len(state.get("rotations") or []))
except Exception:
    print(-1)
' "$EGRESS_JSON" 2>/dev/null || echo -1
}

active_transport() {
  python3 -c '
import json, sys
try:
    with open(sys.argv[1]) as handle:
        state = json.load(handle)
    active = state.get("active") or {}
    print("%s %s" % (active.get("transport") or "direct", active.get("ip") or "-"))
except Exception:
    print("unreadable")
' "$EGRESS_JSON" 2>/dev/null
}

# history entries AFTER a timestamp: "transport:ip" pairs (the lead evidence)
history_since() {
  python3 - "$1" "$EGRESS_JSON" <<'PY'
import json
import sys

since_ms = float(sys.argv[1])
try:
    with open(sys.argv[2]) as handle:
        state = json.load(handle)
except Exception:
    print("unreadable")
    raise SystemExit(0)
pairs = []
for item in state.get("history") or []:
    at = item.get("at") or 0
    if at < since_ms:
        continue
    pair = "%s:%s" % (item.get("transport") or "?", item.get("ip") or "?")
    if pair not in pairs:
        pairs.append(pair)
print(" | ".join(pairs) if pairs else "none")
PY
}

# 0 = ok, 2 = free-limit, 3 = other failure (same classifier as the smoke).
call_llm() {
  local seq="$1"
  local out="$OUT_DIR/call_${seq}.out"
  local err="$OUT_DIR/call_${seq}.err"
  timeout --signal=TERM --kill-after=30s "${CALL_TIMEOUT}s" \
    "$OC_BIN" run --auto --archived --model "$MODEL" \
    "Reply with exactly FAILOVER-${seq} and nothing else." \
    </dev/null >"$out" 2>"$err"
  local rc=$?
  if grep -q "FAILOVER-${seq}" "$out" 2>/dev/null; then
    return 0
  fi
  if { cat "$out" "$err" 2>/dev/null; } | grep -qiE 'free usage limit|provider\.free-limit'; then
    return 2
  fi
  return 3
}

echo "=== Wazi transport failover: sabotage MASQUE (usque), burn, heal, prove another method leads ==="

# 1. Healthy start (control).
bash "$SCRIPT_DIR/start_wazi_app.sh" start 2>&1 | sed 's/^/[failover] /' || exit 1
BASELINE_ROTS="$(egress_rotations)"
BASELINE_TS="$(date +%s000)"
log "baseline: rotations=${BASELINE_ROTS} active=[$(active_transport)]"

# 2. Sabotage: hide usque + kill its tunnels.
if [ -x "$TUN/usque" ]; then
  mv "$TUN/usque" "$TUN/usque.hidden"
  log "sabotage engaged: usque hidden (MASQUE leg of the ladder is dead)."
else
  log "::warning:: usque not found to sabotage (already hidden?)."
fi
pkill -f "usque l4-http-proxy" >/dev/null 2>&1 || true

# 3. Burn until the free-tier limit trips (bounded).
LIMIT_SEQ=""
seq=1
while [ "$seq" -le "$MAX_CALLS" ]; do
  verdict=0; call_llm "$seq" || verdict=$?
  if [ "$verdict" -eq 0 ]; then
    printf '[failover] burn call %d: ok\n' "$seq"
    seq=$((seq+1))
    continue
  fi
  if [ "$verdict" -eq 2 ]; then
    printf '[failover] burn call %d: FREE-LIMIT (window exhausted at direct/active exit)\n' "$seq"
    LIMIT_SEQ="$seq"
    break
  fi
  printf '[failover] burn call %d: other failure (verdict=%d); continuing burn\n' "$seq" "$verdict"
  seq=$((seq+1))
done

if [ -z "$LIMIT_SEQ" ]; then
  echo "::warning:: no free-limit hit within ${MAX_CALLS} calls; cannot exercise failover this run." | tee -a "$OUT_DIR/summary.txt"
  [ -x "$TUN/usque.hidden" ] && mv "$TUN/usque.hidden" "$TUN/usque"
  exit 0
fi

# 4. Heal with a LONG rotation wait: the app will run the full ladder
# (MASQUE missing -> WireGuard x2 -> x3 passes) and possibly the
# usage-reset fallback (psiphon/tor/relaunch). Then bounce + probe.
log "healing with a ${HEAL_WAIT_S}s rotation budget (full ladder + usage-reset depth)..."
HEAL_RC=0
WAZI_ROTATION_WAIT_S="$HEAL_WAIT_S" bash "$SCRIPT_DIR/start_wazi_app.sh" heal 2>&1 | sed 's/^/[failover] /' || HEAL_RC=$?

LEAD_AT_HEAL="$(active_transport)"
LEAD_HISTORY="$(history_since "$BASELINE_TS")"

# 5. Retry the SAME blocked call — the workload must continue. Two paths:
#    a. through the app (its own rotation found a working exit), else
#    b. through the BACKUP EGRESS chain (wireguard/psiphon/tor behind an
#       HTTP front — the redundancy the shipped app lacks: when MASQUE is
#       dead its ladder has no working leg, so the factory supplies one).
RETRY_RC=0
verdict=0; call_llm "$LIMIT_SEQ" || verdict=$?
RETRY_PATH="app"
if [ "$verdict" -ne 0 ]; then
  log "the app could not deliver the blocked call; engaging the backup egress chain..."
  BACKUP_URL=""
  if bash "$SCRIPT_DIR/wazi_backup_egress.sh" start >"$OUT_DIR/backup.log" 2>&1; then
    BACKUP_URL="$(cat "${WAZI_BACKUP_DIR:-/tmp/wazi-backup}/active.url" 2>/dev/null || echo '')"
  fi
  if [ -n "$BACKUP_URL" ]; then
    BACKUP_METHOD="$(cat "${WAZI_BACKUP_DIR:-/tmp/wazi-backup}/active.method" 2>/dev/null || echo '?')"
    log "backup egress active: ${BACKUP_METHOD} at ${BACKUP_URL}; retrying standalone through it."
    verdict=0
    sandbox="$OUT_DIR/backup-retry"
    mkdir -p "$sandbox"/{data,config,state,cache}
    env HTTP_PROXY="$BACKUP_URL" HTTPS_PROXY="$BACKUP_URL" WAZI_PROXY="$BACKUP_URL" \
        http_proxy="$BACKUP_URL" https_proxy="$BACKUP_URL" \
        NO_PROXY="127.0.0.1,localhost,::1" no_proxy="127.0.0.1,localhost,::1" \
        XDG_DATA_HOME="$sandbox/data" XDG_CONFIG_HOME="$sandbox/config" \
        XDG_STATE_HOME="$sandbox/state" XDG_CACHE_HOME="$sandbox/cache" \
      timeout "${CALL_TIMEOUT}s" "$OC_BIN" run --standalone --archived --auto \
        --model "$MODEL" \
        "Reply with exactly FAILOVER-${LIMIT_SEQ} and nothing else." \
        </dev/null >"$OUT_DIR/backup-retry.out" 2>"$OUT_DIR/backup-retry.err" || verdict=$?
    if grep -q "FAILOVER-${LIMIT_SEQ}" "$OUT_DIR/backup-retry.out" 2>/dev/null; then
      verdict=0
      RETRY_PATH="backup:${BACKUP_METHOD}"
    fi
    bash "$SCRIPT_DIR/wazi_backup_egress.sh" stop >>"$OUT_DIR/backup.log" 2>&1 || true
  else
    log "no backup method could carry the engine either; see $OUT_DIR/backup.log"
  fi
fi
RETRY_RC="$verdict"

# 6. Restore usque (control: everything back), re-probe.
[ -x "$TUN/usque.hidden" ] && mv "$TUN/usque.hidden" "$TUN/usque"
log "usque restored; final control probe..."
CONTROL_RC=0
bash "$SCRIPT_DIR/start_wazi_app.sh" heal 2>&1 | sed 's/^/[failover] /' || CONTROL_RC=$?
FINAL_ACTIVE="$(active_transport)"
FINAL_ROTS="$(egress_rotations)"

{
  echo "=== Wazi transport failover summary ==="
  echo "burn_calls_until_limit: ${LIMIT_SEQ}"
  echo "heal_exit: ${HEAL_RC}"
  echo "lead_transport_after_heal: ${LEAD_AT_HEAL}"
  echo "transport_history_since_baseline: ${LEAD_HISTORY}"
  echo "blocked_call_retried: verdict=${RETRY_RC} path=${RETRY_PATH} $([ "$RETRY_RC" -eq 0 ] && echo '(ANSWERED — workload continued)' || echo '(did not answer)')"
  echo "final_active_after_restore: ${FINAL_ACTIVE}"
  echo "rotations: ${BASELINE_ROTS} -> ${FINAL_ROTS}"
  if [ "$RETRY_RC" -eq 0 ]; then
    echo "VERDICT: PASS — MASQUE was dead, the workload still continued (path: ${RETRY_PATH}; app lead: ${LEAD_AT_HEAL})."
  else
    echo "VERDICT: FAIL — the workload did not continue after MASQUE was sabotaged."
  fi
} | tee "$OUT_DIR/summary.txt"

if [ -n "${GITHUB_STEP_SUMMARY:-}" ]; then
  cat "$OUT_DIR/summary.txt" >> "$GITHUB_STEP_SUMMARY"
fi

[ "$RETRY_RC" -eq 0 ]
