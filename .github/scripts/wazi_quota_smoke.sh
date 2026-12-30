#!/usr/bin/env bash
set -uo pipefail
# End-to-end quota proof against the RUNNING WAZI CODE APP (not a detached
# CLI): every call attaches to the app's background service, so the app's
# egress gateway carries the engine traffic behind its verified WARP exit.
#
#   1. Hammer WAZI_SMOKE_CALLS one-shot runs (fresh session each).
#   2. Whenever a call hits the anonymous free-tier per-IP window ("Free
#      usage limit reached" / provider.free-limit), let the app heal itself
#      (its watchdog rotates to a fresh verified exit; we wait for that
#      rotation and bounce the app so the engine re-binds) and retry.
#   3. PASS only when every call eventually answered with its marker and no
#      call failed permanently. Evidence (rotation count, exit IPs) is read
#      from the app's own egress state.
#
# This is the exact workload shape the factory produces (a task that spawns
# many sub-agent turns), so a PASS here is the proof the factory can run for
# hours without the quota ever stopping it.

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

BASE_DIR="/tmp/wazi-smoke"
mkdir -p "$BASE_DIR"

WAZI_SMOKE_CALLS="${WAZI_SMOKE_CALLS:-25}"
WAZI_SMOKE_MODEL="${WAZI_SMOKE_MODEL:-opencode/deepseek-v4.1-flash-free#high}"
CALL_TIMEOUT="${WAZI_SMOKE_CALL_TIMEOUT:-180}"

EGRESS_JSON="$HOME/.config/ai.wazicode.desktop/egress/egress.json"

if [ -x "$HOME/.local/bin/opencode" ]; then
  OC_BIN="$HOME/.local/bin/opencode"
elif command -v opencode >/dev/null 2>&1; then
  OC_BIN="$(command -v opencode)"
else
  OC_BIN="$HOME/.local/bin/opencode"
fi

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

egress_exits() {
  python3 -c '
import json, sys
try:
    with open(sys.argv[1]) as handle:
        state = json.load(handle)
    seen = []
    for item in state.get("history") or []:
        ip = item.get("ip")
        if ip and ip not in seen:
            seen.append(ip)
    active = (state.get("active") or {}).get("ip")
    if active and active not in seen:
        seen.append(active)
    print(" ".join(seen) if seen else "direct")
except Exception:
    print("unknown")
' "$EGRESS_JSON" 2>/dev/null || echo unknown
}

# Per-rotation evidence: every history entry the app wrote carries the
# transport that was promoted + its exit IP — print "transport:ip" pairs so
# the smoke proves WHICH method carried the workload through each rotation.
egress_transport_history() {
  python3 -c '
import json, sys
try:
    with open(sys.argv[1]) as handle:
        state = json.load(handle)
    pairs = []
    for item in state.get("history") or []:
        transport = item.get("transport") or "?"
        ip = item.get("ip") or "?"
        pair = "%s:%s" % (transport, ip)
        if pair not in pairs:
            pairs.append(pair)
    active = state.get("active") or {}
    if active.get("transport"):
        pair = "*%s:%s" % (active.get("transport"), active.get("ip") or "?")
        if pair not in pairs:
            pairs.append(pair)
    print(" | ".join(pairs) if pairs else "none")
except Exception as exc:
    print("unreadable: %s" % exc)
' "$EGRESS_JSON" 2>/dev/null || echo unknown
}

# 0 = ok, 2 = free-limit, 3 = other failure.
call_llm() {
  local seq="$1"
  local out="$BASE_DIR/call_${seq}.out"
  local err="$BASE_DIR/call_${seq}.err"
  timeout --signal=TERM --kill-after=30s "${CALL_TIMEOUT}s" \
    "$OC_BIN" run --auto --archived --model "$WAZI_SMOKE_MODEL" \
    "Reply with exactly SMOKE-${seq} and nothing else." \
    </dev/null >"$out" 2>"$err"
  local rc=$?
  if grep -q "SMOKE-${seq}" "$out" 2>/dev/null && \
     ! grep -qiE 'free usage limit|provider\.free-limit' "$out" 2>/dev/null; then
    return 0
  fi
  if { cat "$out" "$err" 2>/dev/null; } | grep -qiE 'free usage limit|provider\.free-limit'; then
    return 2
  fi
  echo "call_${seq} exited ${rc} without its marker:" >&2
  tail -3 "$out" "$err" 2>/dev/null | sed 's/^/  | /' >&2
  return 3
}

heal_via_app() {
  bash "$SCRIPT_DIR/start_wazi_app.sh" heal 2>&1
}

echo "=== Wazi quota smoke: ${WAZI_SMOKE_CALLS} attached calls on ${WAZI_SMOKE_MODEL} ==="
ROTS_START="$(egress_rotations)"
OK=0; HEALED=0; FAILED=0
START_TS="$(date +%s)"

seq=1
while [ "$seq" -le "$WAZI_SMOKE_CALLS" ]; do
  verdict=0; call_llm "$seq" || verdict=$?
  if [ "$verdict" -eq 0 ]; then
    OK=$((OK+1))
    printf 'call %3d/%d: ok\n' "$seq" "$WAZI_SMOKE_CALLS"
    seq=$((seq+1))
    continue
  fi
  if [ "$verdict" -eq 2 ]; then
    printf 'call %3d/%d: free-tier window hit — app self-heal engaged\n' "$seq" "$WAZI_SMOKE_CALLS"
    if heal_via_app; then
      # Retry the SAME call after the heal (fresh exit re-bound).
      verdict=0; call_llm "$seq" || verdict=$?
      if [ "$verdict" -eq 0 ]; then
        HEALED=$((HEALED+1))
        printf 'call %3d/%d: healed (fresh exit)\n' "$seq" "$WAZI_SMOKE_CALLS"
        seq=$((seq+1))
        continue
      fi
    fi
  fi
  FAILED=$((FAILED+1))
  printf 'call %3d/%d: FAILED (verdict=%d)\n' "$seq" "$WAZI_SMOKE_CALLS" "$verdict"
  seq=$((seq+1))
done

ROTS_END="$(egress_rotations)"
ELAPSED=$(( $(date +%s) - START_TS ))
{
  echo "=== Wazi quota smoke summary ==="
  echo "calls_ok: ${OK}/${WAZI_SMOKE_CALLS}"
  echo "calls_healed_after_rotation: ${HEALED}"
  echo "calls_failed: ${FAILED}"
  echo "app_rotations_during_run: ${ROTS_START} -> ${ROTS_END}"
  echo "exit_ips_seen: $(egress_exits)"
  echo "transport_history: $(egress_transport_history)"
  echo "elapsed_s: ${ELAPSED}"
  if [ "$FAILED" -eq 0 ]; then
    echo "VERDICT: PASS — every call answered; quota never stopped the workload."
  else
    echo "VERDICT: FAIL — ${FAILED} call(s) failed even after app self-healing."
  fi
} | tee "$BASE_DIR/summary.txt"

[ "$FAILED" -eq 0 ]
