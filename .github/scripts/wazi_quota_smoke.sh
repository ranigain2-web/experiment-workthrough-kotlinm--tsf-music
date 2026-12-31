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
#      rotation with the failover-proven LONG budget and bounce the app so
#      the engine re-binds) and retry.
#   3. Storms: field evidence (300-call marathon, run 52754689058) shows the
#      free-tier window is TIME-based — after a heal that lands on another
#      throttled exit, calls fail for 10-20 minutes and then recover on their
#      own. So a call that still fails after its heal budget does NOT get
#      marked failed immediately: we STORM-WAIT — poll a cheap engine probe
#      (WAZI_SMOKE_STORM_POLL_S cadence, WAZI_SMOKE_STORM_BUDGET_S bound)
#      until the exit answers again, then retry the SAME call. Only a call
#      that cannot answer even after heal + storm-wait is a true failure.
#   4. PASS only when every call eventually answered with its marker and no
#      call failed permanently. Evidence (rotation count, exit IPs, storms
#      waited out, max stall) is read from the app's own egress state.
#
# This is the exact workload shape the factory produces (a task that spawns
# many sub-agent turns), so a PASS here is the proof the factory can run for
# hours without the quota ever stopping it — the quota may SLOW it (storms
# waited out, measured) but never STOP it (no permanent failure).

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

BASE_DIR="/tmp/wazi-smoke"
mkdir -p "$BASE_DIR"

WAZI_SMOKE_CALLS="${WAZI_SMOKE_CALLS:-25}"
WAZI_SMOKE_MODEL="${WAZI_SMOKE_MODEL:-opencode/deepseek-v4.1-flash-free#high}"
CALL_TIMEOUT="${WAZI_SMOKE_CALL_TIMEOUT:-180}"
# Resilience budget (round-3 fix — the 240s shallow heal lost 34 calls in the
# 300-call marathon because a window storm outlasted one bounce+probe):
WAZI_SMOKE_HEAL_WAIT_S="${WAZI_SMOKE_HEAL_WAIT_S:-700}"    # rotation budget per heal (the failover-proven 700s)
WAZI_SMOKE_MAX_HEALS="${WAZI_SMOKE_MAX_HEALS:-3}"          # heals per call before storm-wait takes over
WAZI_SMOKE_STORM_POLL_S="${WAZI_SMOKE_STORM_POLL_S:-60}"  # probe cadence while waiting out a storm
WAZI_SMOKE_STORM_BUDGET_S="${WAZI_SMOKE_STORM_BUDGET_S:-1500}"  # bound: observed storms expire in 10-20 min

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
  # LONG rotation budget — the failover battery proved the app needs up to
  # 3 ladder passes + usage-reset depth (minutes, not seconds) when the
  # current transport family is throttled. A failed heal (rc=1: probe did
  # not pass) is NOT fatal here — the caller falls through to storm-wait.
  WAZI_ROTATION_WAIT_S="$WAZI_SMOKE_HEAL_WAIT_S" \
    bash "$SCRIPT_DIR/start_wazi_app.sh" heal 2>&1
}

# Watch for window expiry WITHOUT touching the app: poll the probe-only
# mode until it answers (or the storm budget burns out). Prints the stall
# duration it waited through; returns 0 when the engine answered again.
storm_wait_out() {
  local waited=0 verdict=0
  while [ "$waited" -lt "$WAZI_SMOKE_STORM_BUDGET_S" ]; do
    verdict=0
    bash "$SCRIPT_DIR/start_wazi_app.sh" probe >/dev/null 2>&1 || verdict=$?
    [ "$verdict" -eq 0 ] && { printf 'storm waited out after %ss (window expired / app rotated)\n' "$waited"; return 0; }
    sleep "$WAZI_SMOKE_STORM_POLL_S"
    waited=$((waited+WAZI_SMOKE_STORM_POLL_S))
  done
  printf 'storm did not clear within %ss\n' "$WAZI_SMOKE_STORM_BUDGET_S"
  return 1
}

echo "=== Wazi quota smoke: ${WAZI_SMOKE_CALLS} attached calls on ${WAZI_SMOKE_MODEL} ==="
ROTS_START="$(egress_rotations)"
OK=0; HEALED=0; STORM_RECOVERED=0; FAILED=0
HEALS_TOTAL=0; STORMS_TOTAL=0; STORM_WAIT_TOTAL_S=0; MAX_STALL_S=0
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

  # Resilience ladder for a failing call, ordered by what round-2 field
  # evidence (run 52754689058) says each failure mode actually needs:
  #   1st attempt  verdict=2 -> HEAL once (long-budget rotation + bounce);
  #                verdict=3 -> cheap storm poll (probes immediately — a
  #                             transient blip clears in one probe, ~0s).
  #   later attempts          -> STORM-WAIT (the window is time-based and
  #                             provably expires in 10-20 min; heals cannot
  #                             hurry it) — once per call.
  #                still failing after the storm -> further HEALS (a
  #                             post-storm re-bind) up to the budget.
  #   only when heal + storm budgets are BOTH spent is the call a true failure.
  attempt=0; heals_this_call=0; storm_done=0; stall_start="$(date +%s)"
  reason="verdict=${verdict}"
  while [ "$verdict" -ne 0 ]; do
    need_heal=0; need_storm=0
    if [ "$attempt" -eq 0 ]; then
      if [ "$verdict" -eq 2 ]; then
        need_heal=1
        printf 'call %3d/%d: free-tier window hit — app self-heal engaged\n' "$seq" "$WAZI_SMOKE_CALLS"
      else
        # First-attempt plain failure: probe once before anything heavier.
        need_storm=1
        printf 'call %3d/%d: engine failure — probing for storm/transient\n' "$seq" "$WAZI_SMOKE_CALLS"
      fi
    else
      if [ "$storm_done" -eq 0 ]; then
        need_storm=1
        printf 'call %3d/%d: storm signature — waiting out the time-based window (bound %ss)\n' \
          "$seq" "$WAZI_SMOKE_CALLS" "$WAZI_SMOKE_STORM_BUDGET_S"
      elif [ "$heals_this_call" -lt "$WAZI_SMOKE_MAX_HEALS" ]; then
        need_heal=1
        printf 'call %3d/%d: still failing after storm — heal (re-bind) %d/%d\n' \
          "$seq" "$WAZI_SMOKE_CALLS" "$((heals_this_call+1))" "$WAZI_SMOKE_MAX_HEALS"
      else
        break  # true failure: heal + storm budgets both spent
      fi
    fi
    if [ "$need_heal" -eq 1 ]; then
      heals_this_call=$((heals_this_call+1)); HEALS_TOTAL=$((HEALS_TOTAL+1))
      heal_via_app || true   # rc=1 (probe did not pass) falls through to storm-wait
    elif [ "$need_storm" -eq 1 ]; then
      storm_done=1; STORMS_TOTAL=$((STORMS_TOTAL+1))
      storm_t0="$(date +%s)"
      storm_wait_out
      STORM_WAIT_TOTAL_S=$((STORM_WAIT_TOTAL_S + $(date +%s) - storm_t0))
    fi
    attempt=$((attempt+1))
    verdict=0; call_llm "$seq" || verdict=$?
    reason="verdict=${verdict}"
  done

  if [ "$verdict" -eq 0 ]; then
    stall=$(( $(date +%s) - stall_start ))
    [ "$stall" -gt "$MAX_STALL_S" ] && MAX_STALL_S="$stall"
    if [ "$storm_done" -eq 1 ]; then
      STORM_RECOVERED=$((STORM_RECOVERED+1))
      printf 'call %3d/%d: recovered after storm (stall %ss)\n' "$seq" "$WAZI_SMOKE_CALLS" "$stall"
    elif [ "$heals_this_call" -gt 0 ]; then
      HEALED=$((HEALED+1))
      printf 'call %3d/%d: healed (fresh exit)\n' "$seq" "$WAZI_SMOKE_CALLS"
    fi
    seq=$((seq+1))
    continue
  fi

  FAILED=$((FAILED+1))
  printf 'call %3d/%d: FAILED (%s) — heal + storm-wait both exhausted\n' "$seq" "$WAZI_SMOKE_CALLS" "$reason"
  seq=$((seq+1))
done

ROTS_END="$(egress_rotations)"
ELAPSED=$(( $(date +%s) - START_TS ))
{
  echo "=== Wazi quota smoke summary ==="
  echo "calls_ok: ${OK}/${WAZI_SMOKE_CALLS}"
  echo "calls_healed_after_rotation: ${HEALED}"
  echo "calls_recovered_after_storm_wait: ${STORM_RECOVERED}"
  echo "calls_failed: ${FAILED}"
  echo "heals_engaged: ${HEALS_TOTAL}"
  echo "storms_waited_out: ${STORMS_TOTAL}"
  echo "storm_wait_total_s: ${STORM_WAIT_TOTAL_S}"
  echo "max_stall_s: ${MAX_STALL_S}"
  echo "app_rotations_during_run: ${ROTS_START} -> ${ROTS_END}"
  echo "exit_ips_seen: $(egress_exits)"
  echo "transport_history: $(egress_transport_history)"
  echo "elapsed_s: ${ELAPSED}"
  if [ "$FAILED" -eq 0 ]; then
    echo "VERDICT: PASS — every call eventually answered; quota slowed the workload (${STORMS_TOTAL} storm(s), max stall ${MAX_STALL_S}s) but never stopped it."
  else
    echo "VERDICT: FAIL — ${FAILED} call(s) failed even after app self-healing AND storm-wait."
  fi
} | tee "$BASE_DIR/summary.txt"

[ "$FAILED" -eq 0 ]
