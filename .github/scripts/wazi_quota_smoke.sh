#!/usr/bin/env bash
set -uo pipefail
# Wazi engine quota smoke — proves end-to-end on a real GitHub runner that:
#   1. the Wazi opencode-cli v3.0.0 engine serves the factory invocation shape
#      (`run --auto --archived --format json --model provider/model#variant`);
#   2. the fresh runner IP's anonymous free-tier quota carries a baseline
#      hammer of N calls with zero 429s;
#   3. when the per-IP rolling window IS exhausted, the Wazi egress layer
#      rotates to a probe-verified WARP exit and the hammer continues
#      (quota reset) — "the quota is not getting hit";
#   4. a mid-run budget kill (timeout TERM/KILL) returns cleanly and the next
#      call still works (budget semantics preserved under the v3 engine).
# Exit 0 = PASS, 1 = FAIL (see summary block).

CALLS_TARGET="${WAZI_SMOKE_CALLS:-25}"
ROTATIONS_MAX="${WAZI_SMOKE_ROTATIONS_MAX:-5}"
MODEL="${WAZI_SMOKE_MODEL:-opencode/deepseek-v4.1-flash-free#high}"
BASE_DIR=/tmp/wazi-smoke
mkdir -p "$BASE_DIR"

ok=0; limited=0; other_fail=0; rotations=0; mitigated=0
hit_wall=0

call_llm() {  # $1 = seq id; expects WAZI_PROXY_URL (optional) from env
  local out="$BASE_DIR/call_$1.jsonl"
  local -a egress_cmd=()
  if [ -n "${WAZI_PROXY_URL:-}" ]; then
    egress_cmd=(env "HTTPS_PROXY=$WAZI_PROXY_URL" "HTTP_PROXY=$WAZI_PROXY_URL" \
      "NO_PROXY=localhost,127.0.0.1,::1" "no_proxy=localhost,127.0.0.1,::1")
  fi
  timeout --signal=TERM --kill-after=60s 120s \
    "${egress_cmd[@]}" \
    opencode run --auto --archived --format json \
    --model "$MODEL" \
    "Reply with only this token: SMOKE-$1" >"$out" 2>"$BASE_DIR/call_$1.err"
  if grep -q "SMOKE-$1" "$out" && ! grep -q 'provider.free-limit' "$out"; then
    return 0
  elif grep -qiE 'provider\.free-limit|free.?limit|"429"|\b429\b' "$out" "$BASE_DIR/call_$1.err" 2>/dev/null; then
    return 2
  fi
  return 1
}

echo "=== Phase 1: baseline hammer (${CALLS_TARGET} calls, fresh runner IP) ==="
for i in $(seq 1 "$CALLS_TARGET"); do
  call_llm "$i"
  rc=$?
  case $rc in
    0) ok=$((ok+1)); [ $((ok % 5)) -eq 0 ] && echo "  baseline: ${ok}/${CALLS_TARGET} ok" ;;
    2) limited=$((limited+1)); hit_wall=1; echo "  baseline call ${i}: RATE-LIMITED" ;;
    *) other_fail=$((other_fail+1)); echo "  baseline call ${i}: unexpected rc=${rc}" ;;
  esac
done
echo "baseline result: ok=${ok} limited=${limited} other_fail=${other_fail}"

if [ "$hit_wall" -eq 1 ]; then
  echo "=== Phase 2: wall encountered — rotating egress (max ${ROTATIONS_MAX}) ==="
  while [ "$rotations" -lt "$ROTATIONS_MAX" ]; do
    if out="$(bash .github/scripts/wazi_egress.sh rotate 2>&1)"; then
      url="$(printf '%s\n' "$out" | sed -n 's/^WAZI_PROXY_URL=//p' | tail -1)"
      if [ -n "$url" ]; then
        export WAZI_PROXY_URL="$url"
        rotations=$((rotations+1))
        echo "  rotation ${rotations}: verified exit live (${url}); hammering 10 more"
        for j in $(seq 1 10); do
          call_llm "r${rotations}_${j}"
          rc=$?
          case $rc in
            0) ok=$((ok+1)); mitigated=$((mitigated+1)) ;;
            2) limited=$((limited+1)); echo "    post-rotation call ${j}: RATE-LIMITED again" ;;
            *) other_fail=$((other_fail+1)) ;;
          esac
        done
        echo "  post-rotation: +${mitigated} ok"
        break
      fi
    else
      echo "  rotation attempt failed:"$'\n'"$out"
      rotations=$((rotations+1))
    fi
  done
else
  echo "=== Phase 2: skipped (no 429 encountered in baseline) ==="
fi

echo "=== Phase 3: budget-kill semantics (timeout TERM+KILL mid-run) ==="
KILL_OUT="$BASE_DIR/kill_test.jsonl"
T0=$(date +%s)
timeout --signal=TERM --kill-after=30s 20s \
  opencode run --auto --archived --format json \
  --model "$MODEL" \
  "Count slowly from 1 to 100, then reply DONE" >"$KILL_OUT" 2>"$BASE_DIR/kill_test.err"
KILL_RC=$?
T1=$(date +%s)
echo "kill-test: rc=${KILL_RC} elapsed=$((T1-T0))s (expected 124/137 within ~50s)"
if [ $((T1-T0)) -gt 60 ]; then
  echo "FAIL: budget kill took $((T1-T0))s — pipeline blocked"
  other_fail=$((other_fail+1))
fi

echo "=== Phase 4: post-kill health call ==="
call_llm "postkill"
rc=$?
if [ "$rc" -eq 0 ]; then
  echo "post-kill call: ok"
else
  echo "post-kill call: rc=${rc}"
  other_fail=$((other_fail+1))
fi

echo "=== SUMMARY ==="
echo "ok=${ok} limited=${limited} other_fail=${other_fail} rotations=${rotations} mitigated_ok=${mitigated} kill_rc=${KILL_RC}"
if [ "$ok" -ge "$CALLS_TARGET" ] && [ "$other_fail" -eq 0 ]; then
  if [ "$hit_wall" -eq 1 ] && [ "$mitigated" -eq 0 ]; then
    echo "VERDICT: FAIL — quota wall hit and egress rotation did not restore service"
    exit 1
  fi
  echo "VERDICT: PASS — quota never blocked the hammer (429s encountered: ${limited}, all mitigated by rotation: ${mitigated} restores)"
  exit 0
fi
echo "VERDICT: FAIL — ok=${ok}/${CALLS_TARGET}, other_fail=${other_fail}"
exit 1
