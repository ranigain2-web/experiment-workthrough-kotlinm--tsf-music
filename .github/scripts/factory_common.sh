#!/usr/bin/env bash
set -uo pipefail

# --- Model policy (Upgrade 2) -----------------------------------------------
# Single source of truth for the factory's free-model policy. The Muse Amber
# fallback is resolved DYNAMICALLY from `opencode models` at runtime — an ID
# is never hardcoded, so an unlisted/renamed model can never be selected.
FACTORY_BASE_MODEL="opencode/deepseek-v4.1-flash-free"

# Emit the live `opencode models` catalog (empty string when unavailable).
factory_models_catalog() {
  opencode models 2>/dev/null || true
}

# Resolve the Muse Amber free fallback from the live catalog: prefer a 1.1
# free entry, then any muse-amber. If Muse Amber is absent (or the catalog is
# unavailable), fall back cleanly to the DeepSeek V4.1 Flash base model.
resolve_muse_amber_model() {
  local catalog candidate
  catalog="$(factory_models_catalog)"
  if [ -n "$catalog" ]; then
    candidate="$(printf '%s\n' "$catalog" | python3 -c '
import re
import sys

best = None
for line in sys.stdin.read().splitlines():
    # Live catalog names the family "muse-ember" (also matches "amber" —
    # the same model family under either spelling) with a -free suffix.
    match = re.search(r"\S*muse\S*(?:amber|ember)\S*", line, flags=re.I)
    if match is None:
        continue
    model_id = match.group(0)
    score = 0
    if re.search(r"1\.1", model_id, flags=re.I):
        score += 2
    if re.search(r"free", model_id, flags=re.I):
        score += 1
    key = (-score, len(model_id), model_id)
    if best is None or key < best[0]:
        best = (key, model_id)
if best is not None:
    print(best[1])
' 2>/dev/null || true)"
    if [ -n "$candidate" ]; then
      echo "$candidate"
      return 0
    fi
  fi
  echo "$FACTORY_BASE_MODEL"
}

# Next lighter variant in the #high -> #xhigh -> base chain. Empty when the
# model has no `#variant` suffix left to fall back from.
next_variant_fallback() {
  local model="$1"
  case "$model" in
    *"#high") echo "${model%#*}#xhigh" ;;
    *"#xhigh"|"#"*) echo "${model%%#*}" ;;
    *) echo "" ;;
  esac
}

# --- Anti-429 chain cooldown (Upgrade 4) -------------------------------------
# Base cooldown + random 0-180s jitter, trimmed to the remaining job window
# so a long run is never killed by the GitHub job timeout while sleeping
# (the chained dispatch would be lost). Echoes the sleep seconds on success;
# returns 1 when the window cannot fit even the base cooldown (caller brakes
# and waits for the next cron).
chain_cooldown_seconds() {
  local cooldown="$1"
  local run_started="$2"
  local job_timeout_seconds="$3"
  local window_left sleep_sec
  window_left=$(( run_started + job_timeout_seconds - 90 - $(date +%s) ))
  if [ "$window_left" -lt "$cooldown" ]; then
    return 1
  fi
  sleep_sec=$((cooldown + RANDOM % 181))
  if [ "$sleep_sec" -gt "$window_left" ]; then
    sleep_sec="$window_left"
  fi
  echo "$sleep_sec"
}

run_opencode_live() {
  local model="$1"
  local budget_minutes="$2"
  local prompt_file="$3"
  local event_log="$4"
  local error_log="$5"

  # Wazi engine (OpenCode v3) notes:
  # - `--standalone` (stdio private server) is replaced by the background
  #   service mode the Wazi desktop itself uses; `--auto/--archived/
  #   --format json/--model provider/model#variant` are all v3-compatible.
  # - Output is captured to FILES, not pipes: the background service is a
  #   grandchild process, and a piped capture can block on EOF forever after
  #   a budget-timeout kill. File capture keeps the factory's budget-kill
  #   semantics exactly as they were under v2.
  # - WAZI_PROXY_URL (set by the egress rotation layer on a verified fresh
  #   WARP exit) routes ONLY the engine traffic through it.
  local -a egress_cmd=()
  if [ -n "${WAZI_PROXY_URL:-}" ]; then
    egress_cmd=(env "HTTPS_PROXY=$WAZI_PROXY_URL" "HTTP_PROXY=$WAZI_PROXY_URL" \
      "NO_PROXY=localhost,127.0.0.1,::1" "no_proxy=localhost,127.0.0.1,::1")
  fi
  local raw_out="/tmp/.oc-raw-$$.jsonl"
  local raw_err="/tmp/.oc-raw-$$.stderr"
  timeout --signal=TERM --kill-after=60s "${budget_minutes}m" \
    "${egress_cmd[@]}" \
    opencode run --auto --archived --format json \
    --model "$model" \
    "$(cat "$prompt_file")" \
    >"$raw_out" 2>"$raw_err"
  local rc=$?
  cat "$raw_out" >> "$event_log"
  cat "$raw_err" >> "$error_log"
  # Post-run filtered tail (the process tree has exited, so no live pipe is
  # involved). Full JSONL + stderr still land in the uploaded artifacts.
  tail -n 200 "$raw_out" | python3 -u -c '
import json
import sys

for line in sys.stdin:
    value = line.strip()
    if not value:
        continue
    try:
        event = json.loads(value)
    except json.JSONDecodeError:
        print(value[:400], flush=True)
        continue
    kind = event.get("type") or event.get("event") or "event"
    if kind in {"tool_use", "tool_call", "tool", "step_start", "step_finish", "error"}:
        name = event.get("name") or event.get("tool") or ""
        message = event.get("message") or event.get("error") or ""
        print(f"[opencode:{kind}] {name} {str(message)[:200]}".strip(), flush=True)
    elif kind in {"text", "message", "assistant"}:
        text = event.get("text") or event.get("content") or ""
        if text:
            print(str(text)[:400], flush=True)
    else:
        print(f"[opencode:{kind}] {value[:240]}", flush=True)
' || true
  rm -f "$raw_out" "$raw_err"
  return "$rc"
}

# Rotate the runner's egress to a fresh, probe-verified Cloudflare WARP exit
# (bundled `usque`). On success WAZI_PROXY_URL is exported for subsequent
# run_opencode_live calls and every later run routes through the fresh exit;
# the anonymous free-tier per-IP rolling window is thereby reset without
# burning a chained-run cooldown. Returns 1 (caller falls back to the
# factory's model-rotation path) when rotation is unavailable — never fatal.
factory_rotate_egress() {
  if [ ! -f .github/scripts/wazi_egress.sh ]; then
    return 1
  fi
  local out url
  if ! out="$(bash .github/scripts/wazi_egress.sh rotate 2>&1)"; then
    echo "::warning::Wazi egress rotation found no verified exit; falling back to model rotation." >&2
    printf '%s\n' "$out" >&2
    return 1
  fi
  url="$(printf '%s\n' "$out" | sed -n 's/^WAZI_PROXY_URL=//p' | tail -1)"
  if [ -z "$url" ]; then
    echo "::warning::Wazi egress rotation produced no proxy URL." >&2
    return 1
  fi
  export WAZI_PROXY_URL="$url"
  echo "::notice::Wazi egress rotated to a verified fresh WARP exit (${url}); free-tier window reset."
  return 0
}

# Detect a fast-fail rate-limit (429 / provider.free-limit) from the OpenCode
# JSONL event log and stderr log. $1 = event log, $2 = stderr log, $3 = elapsed
# seconds, $4 = max elapsed for a "fast" fail.
opencode_hit_rate_limit() {
  local event_log="$1" stderr_log="$2" elapsed="$3" max_elapsed="$4"
  [ "$elapsed" -lt "$max_elapsed" ] || return 1
  [ -f "$event_log" ] || [ -f "$stderr_log" ] || return 1
  { cat "$event_log" 2>/dev/null || true; cat "$stderr_log" 2>/dev/null || true; } \
    | grep -qiE 'provider\.free-limit|free.?limit|"429"|\b429\b' 2>/dev/null
}

prune_artifacts() {
  local prefix="$1"
  local keep_existing="${2:-2}"
  local repository="${GITHUB_REPOSITORY:-}"
  if [ -z "$repository" ] || ! command -v gh >/dev/null 2>&1; then
    echo "::warning::Cannot prune artifacts: repository context or gh CLI is unavailable."
    return 0
  fi
  local artifact_data
  if ! artifact_data="$(gh api "repos/${repository}/actions/artifacts?per_page=100")"; then
    echo "::warning::Unable to list workflow artifacts for pruning."
    return 0
  fi
  local stale_ids
  stale_ids="$(python3 -c '
import json
import sys

prefix = sys.argv[1]
keep = int(sys.argv[2])
items = json.load(sys.stdin).get("artifacts", [])
items = sorted(
    (item for item in items if item.get("name", "").startswith(prefix)),
    key=lambda item: item.get("created_at", ""),
    reverse=True,
)
for item in items[keep:]:
    print(item["id"])
' "$prefix" "$keep_existing" <<< "$artifact_data")" || {
    echo "::warning::Unable to parse workflow artifact inventory."
    return 0
  }
  while IFS= read -r artifact_id; do
    [ -n "$artifact_id" ] || continue
    if ! gh api --method DELETE "repos/${repository}/actions/artifacts/${artifact_id}" >/dev/null; then
      echo "::warning::Could not delete old artifact ${artifact_id}."
    fi
  done <<< "$stale_ids"
}

package_logs() {
  local artifact_path="$1"
  shift
  local -a existing_files=()
  local path
  mkdir -p "$(dirname "$artifact_path")"
  for path in "$@"; do
    if [ -f "$path" ]; then
      existing_files+=("$path")
    fi
  done
  if [ "${#existing_files[@]}" -eq 0 ]; then
    echo "No run logs exist to package at ${artifact_path}." >&2
    return 1
  fi
  tar -czf "$artifact_path" -- "${existing_files[@]}"
}

append_step_summary() {
  local heading="$1"
  local result="$2"
  local branch="$3"
  local detail="$4"
  if [ -n "${GITHUB_STEP_SUMMARY:-}" ]; then
    {
      printf '## %s\n\n' "$heading"
      printf '| Result | Branch | Detail |\n|---|---|---|\n'
      printf '| %s | `%s` | %s |\n' "$result" "$branch" "$detail"
    } >> "$GITHUB_STEP_SUMMARY"
  fi
}

# --- Goal-convergent issue-drain gate (Upgrade: drain mode) ------------------
# The factory's stop condition is no longer "waves done" — it is "waves done
# AND the open-issue queue at FACTORY_DRAIN_LEVEL is drained to a verified
# zero". One shared implementation backs the worker, orchestrator and tester
# so the three roles can never disagree about when to stop.
#
# FACTORY_DRAIN_LEVEL (default P2; valid P0/P1/P2) selects the drain horizon:
#   P0 → open P0-blocker
#   P1 → open P0-blocker + P1-bug
#   P2 → open P0-blocker + P1-bug + P2-gap

# Normalize a drain-level candidate to P0/P1/P2 (anything invalid → P2).
factory_normalize_drain_level() {
  local candidate="${1:-P2}"
  case "$candidate" in
    P0|P1|P2) echo "$candidate" ;;
    *) echo "P2" ;;
  esac
}

# Count open drain issues for a scope. $1 = scope label ("ALL" for the whole
# repository, or a lane label such as "lane:audio"); $2 = drain level
# (defaults to FACTORY_DRAIN_LEVEL, then P2). `gh issue list` applies AND
# semantics across multiple --label flags, so a lane-scoped severity query
# returns exactly that lane's issues at that severity. Results are deduplicated
# by issue number in Python so one issue carrying several labels is never
# double-counted across severity queries.
#
# Echoes the deduplicated count, or the sentinel -1 when gh is missing, the
# API errored, or any payload is unparseable. Callers MUST treat -1 as
# "unknown, keep running" — a broken query may never masquerade as "complete".
count_open_drain_issues() {
  local scope="${1:-ALL}"
  local level
  level="$(factory_normalize_drain_level "${2:-${FACTORY_DRAIN_LEVEL:-P2}}")"
  local -a severities=("P0-blocker")
  case "$level" in
    P1|P2) severities+=("P1-bug") ;;
  esac
  if [ "$level" = "P2" ]; then
    severities+=("P2-gap")
  fi
  local -a base=(--state open --json number --limit 200)
  if [ "$scope" != "ALL" ]; then
    base+=(--label "$scope")
  fi
  local payload="" sev out
  for sev in "${severities[@]}"; do
    if out="$(gh issue list "${base[@]}" --label "$sev" 2>/dev/null)"; then
      payload+="${out}"$'\n'
    else
      payload+="__GH_QUERY_FAILED__"$'\n'
    fi
  done
  DRAIN_PAYLOAD="$payload" python3 - <<'PY'
import json
import os

payload = os.environ.get("DRAIN_PAYLOAD", "")
failed = "__GH_QUERY_FAILED__" in payload
numbers = set()
for chunk in payload.splitlines():
    chunk = chunk.strip()
    if not chunk or chunk == "__GH_QUERY_FAILED__":
        continue
    try:
        for item in json.loads(chunk):
            numbers.add(int(item["number"]))
    except Exception:
        failed = True
print(-1 if failed else len(numbers))
PY
}

# Same queries as count_open_drain_issues, but echoes the sorted issue numbers
# ("#59 #62 #63") for run logs and step summaries. Empty string when none;
# "#gh-error" when the count is unavailable.
drain_issue_numbers() {
  local scope="${1:-ALL}"
  local level
  level="$(factory_normalize_drain_level "${2:-${FACTORY_DRAIN_LEVEL:-P2}}")"
  local count
  count="$(count_open_drain_issues "$scope" "$level")"
  if [ "$count" = "-1" ]; then
    echo "#gh-error"
    return 0
  fi
  if [ "$count" = "0" ]; then
    echo ""
    return 0
  fi
  local -a severities=("P0-blocker")
  case "$level" in
    P1|P2) severities+=("P1-bug") ;;
  esac
  if [ "$level" = "P2" ]; then
    severities+=("P2-gap")
  fi
  local -a base=(--state open --json number --limit 200)
  if [ "$scope" != "ALL" ]; then
    base+=(--label "$scope")
  fi
  local payload="" sev out
  for sev in "${severities[@]}"; do
    if out="$(gh issue list "${base[@]}" --label "$sev" 2>/dev/null)"; then
      payload+="${out}"$'\n'
    else
      payload+="__GH_QUERY_FAILED__"$'\n'
    fi
  done
  DRAIN_PAYLOAD="$payload" python3 - <<'PY'
import json
import os

numbers = set()
for chunk in os.environ.get("DRAIN_PAYLOAD", "").splitlines():
    chunk = chunk.strip()
    if not chunk or chunk == "__GH_QUERY_FAILED__":
        continue
    try:
        for item in json.loads(chunk):
            numbers.add(int(item["number"]))
    except Exception:
        continue
print(" ".join(f"#{n}" for n in sorted(numbers)))
PY
}

# Pure stop/run decision shared by every role. Echoes "skip" ONLY for a
# verified clean state: waves done AND a verified-zero drain count. The -1
# sentinel (gh unavailable/errored) and any non-zero state echo "run", so the
# factory fails open — it keeps working when it cannot prove it is done.
factory_drain_decision() {
  local open_waves="$1" drain_issues="$2"
  if [ "$open_waves" = "0" ] && [ "$drain_issues" = "0" ]; then
    echo "skip"
  else
    echo "run"
  fi
}
