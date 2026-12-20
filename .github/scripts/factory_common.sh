#!/usr/bin/env bash
set -uo pipefail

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
