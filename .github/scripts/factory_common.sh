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

  timeout --signal=TERM --kill-after=60s "${budget_minutes}m" \
    opencode run --standalone --auto --archived --format json \
    --model "$model" \
    "$(cat "$prompt_file")" \
    2> >(tee -a "$error_log" >&2) \
    | tee -a "$event_log" \
    | python3 -u -c '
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
'
  local -a pipeline_status=("${PIPESTATUS[@]}")
  return "${pipeline_status[0]}"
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
