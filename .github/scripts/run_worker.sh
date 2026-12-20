#!/usr/bin/env bash
set -uo pipefail

ROOT="$(git rev-parse --show-toplevel)" || exit 2
cd "$ROOT" || exit 2
source .github/scripts/factory_common.sh

LANE_ID="${LANE_ID:-}"
if [ -z "$LANE_ID" ]; then
  echo "LANE_ID must be audio, ui-core, or ui-ai." >&2
  exit 2
fi

mapfile -t LANE_CONFIG < <(python3 - "$LANE_ID" <<'PY'
import json
import sys

with open(".github/factory/lanes.json", encoding="utf-8") as handle:
    config = json.load(handle)
lane = next((item for item in config["lanes"] if item["id"] == sys.argv[1]), None)
if lane is None:
    raise SystemExit(f"Unknown lane: {sys.argv[1]}")
print(config["integration_branch"])
print(config["default_model"])
print(config["healing_model"])
print(lane["branch"])
print(lane["handoff"])
print(lane["artifact_prefix"])
print(lane["issue_label"])
print(lane["scope"])
print(*lane["allowed_paths"], sep="\n")
PY
)
if [ "${#LANE_CONFIG[@]}" -lt 10 ]; then
  echo "Unable to load valid lane configuration for ${LANE_ID}." >&2
  exit 2
fi
INTEGRATION_BRANCH="${LANE_CONFIG[0]}"
DEFAULT_MODEL="${LANE_CONFIG[1]}"
HEALING_MODEL="${LANE_CONFIG[2]}"
LANE_BRANCH="${LANE_CONFIG[3]}"
HANDOFF_FILE="${LANE_CONFIG[4]}"
ARTIFACT_PREFIX="${LANE_CONFIG[5]}"
ISSUE_LABEL="${LANE_CONFIG[6]}"
LANE_SCOPE="${LANE_CONFIG[7]}"
ALLOWED_PATHS=("${LANE_CONFIG[@]:8}")
COAUTHOR_TRAILER="Co-authored-by: copilot-swe-agent[bot] <198982749+Copilot@users.noreply.github.com>"

# Stage lane-owned changes without dying when an allowed path (e.g. a lane
# handoff file) does not exist yet. `git add -A -- dir/ missing.md` fails
# ATOMICALLY ("fatal: pathspec ... did not match any files", staging
# NOTHING), which silently skipped the checkpoint commit and later broke
# the integration rebase with unstaged changes, losing a full green lane
# session (live failure: run 50602805422). Stage each pathspec only when
# it exists on disk or is still tracked (so deletions stay staged).
lane_git_add() {
  local path rc=0
  for path in "${ALLOWED_PATHS[@]}"; do
    if [ -e "$path" ] || git ls-files --error-unmatch -- "$path" >/dev/null 2>&1; then
      git add -A -- "$path" || rc=1
    fi
  done
  return $rc
}

RUN_ID="${GITHUB_RUN_ID:-local-$(date +%s)}"
RUN_STARTED="$(date +%s)"
FORCE_RUN="${FORCE_RUN_INPUT:-false}"
BUILDER_PAUSED="${BUILDER_PAUSED_VAR:-${BUILDER_PAUSED:-false}}"
CHAIN_DEPTH="${CHAIN_DEPTH_INPUT:-0}"
MAX_CHAIN="${MAX_CHAIN_VAR:-8}"
BUDGET_MINUTES="${OPENCODE_BUDGET_MINUTES:-105}"
REQUESTED_MODEL="${OPENCODE_MODEL_INPUT:-$DEFAULT_MODEL}"
COOLDOWN_SECONDS="${CHAIN_COOLDOWN_SECONDS:-180}"
[[ "$CHAIN_DEPTH" =~ ^[0-9]+$ ]] || CHAIN_DEPTH=0
[[ "$MAX_CHAIN" =~ ^[0-9]+$ ]] || MAX_CHAIN=8
[[ "$BUDGET_MINUTES" =~ ^[0-9]+$ ]] || BUDGET_MINUTES=105
if [ "$BUDGET_MINUTES" -lt 1 ] || [ "$BUDGET_MINUTES" -gt 105 ]; then
  BUDGET_MINUTES=105
fi
[[ "$COOLDOWN_SECONDS" =~ ^[0-9]+$ ]] || COOLDOWN_SECONDS=180
if [ "$COOLDOWN_SECONDS" -lt 180 ]; then
  COOLDOWN_SECONDS=180
fi

echo "=== OpenCode lane ${LANE_ID} (${RUN_ID}) ==="
if [ "$BUILDER_PAUSED" = "true" ] && [ "$FORCE_RUN" != "true" ]; then
  echo "::notice::BUILDER_PAUSED=true; worker skipped."
  exit 0
fi

OPEN_WAVES="$(python3 - <<'PY'
from pathlib import Path

tracker = Path("WHATS_NOT_BUILT.md")
count = sum(
    1 for line in tracker.read_text(encoding="utf-8").splitlines()
    if line.startswith("- [ ] **Wave ")
) if tracker.is_file() else 1
print(count)
PY
)" || exit 2
if [ "$OPEN_WAVES" = "0" ] && [ "$FORCE_RUN" != "true" ]; then
  echo "::notice::All waves are complete; worker skipped."
  exit 0
fi

for label in "P0-blocker" "P1-bug" "$ISSUE_LABEL" "opencode-builder"; do
  if ! gh label create "$label" --color "B60205" --force >/dev/null 2>&1; then
    echo "::warning::Could not ensure GitHub issue label ${label}."
  fi
done
OPEN_BLOCKERS="$(gh issue list --state open --label "P0-blocker" --label "$ISSUE_LABEL" --json number,title --limit 100)" || {
  echo "Unable to query lane blocker issues; refusing to bypass the strike breaker." >&2
  exit 2
}
BREAKER_COUNT="$(python3 -c 'import json,sys; print(len(json.load(sys.stdin)))' <<< "$OPEN_BLOCKERS")" || exit 2
if [ "$BREAKER_COUNT" -ge 2 ] && [ "$FORCE_RUN" != "true" ]; then
  echo "::warning::Lane ${LANE_ID} 2-strike P0 breaker is open; worker skipped."
  exit 0
fi

git fetch origin "+refs/heads/${INTEGRATION_BRANCH}:refs/remotes/origin/${INTEGRATION_BRANCH}" || {
  echo "Unable to fetch integration branch ${INTEGRATION_BRANCH}." >&2
  exit 2
}
REMOTE_LANE_SHA=""
if git ls-remote --exit-code --heads origin "$LANE_BRANCH" >/dev/null 2>&1; then
  git fetch origin "+refs/heads/${LANE_BRANCH}:refs/remotes/origin/${LANE_BRANCH}" || exit 2
  REMOTE_LANE_SHA="$(git rev-parse "origin/${LANE_BRANCH}")"
  git checkout -B "$LANE_BRANCH" "origin/${LANE_BRANCH}" || exit 2
  if ! git rebase "origin/${INTEGRATION_BRANCH}"; then
    git rebase --abort
    echo "Unable to rebase ${LANE_BRANCH} onto ${INTEGRATION_BRANCH}." >&2
    exit 1
  fi
else
  git checkout -B "$LANE_BRANCH" "origin/${INTEGRATION_BRANCH}" || exit 2
fi

INITIAL_HEAD="$(git rev-parse HEAD)"
BASE_COMMIT="$(git merge-base HEAD "origin/${LANE_BRANCH}" 2>/dev/null || git merge-base HEAD "origin/${INTEGRATION_BRANCH}")"
echo "INITIAL_HEAD=${INITIAL_HEAD}"
echo "BASE_COMMIT=${BASE_COMMIT}"

ACTIVE_MODEL="$REQUESTED_MODEL"
if [ "$BREAKER_COUNT" -eq 1 ]; then
  ACTIVE_MODEL="$HEALING_MODEL"
  echo "::notice::Strike 1 active; rotating to ${ACTIVE_MODEL}."
fi

PROMPT_FILE="/tmp/opencode-worker-${RUN_ID}.md"
python3 - "$LANE_ID" "$LANE_BRANCH" "$LANE_SCOPE" "${ALLOWED_PATHS[*]}" "$PROMPT_FILE" <<'PY'
from pathlib import Path
import sys

lane_id, branch, scope, paths, output = sys.argv[1:]
text = Path(".github/prompts/worker_gauntlet.md").read_text(encoding="utf-8")
text = text.replace("LANE_ID", lane_id).replace("LANE_BRANCH", branch).replace("<ID>", lane_id)
text = text.replace("HANDOFF_LANE_<ID>.md", f"HANDOFF_LANE_{lane_id.upper().replace('-', '_')}.md")
text = text.replace("allowed paths", f"allowed paths ({paths})")
text = text.replace("lane scope", scope)
Path(output).write_text(text, encoding="utf-8")
PY
if [ -n "${EXTRA_INSTRUCTION_INPUT:-}" ]; then
  printf '\n\n## Run-specific focus\n\n%s\n' "$EXTRA_INSTRUCTION_INPUT" >> "$PROMPT_FILE"
fi

EVENT_LOG="/tmp/opencode-lane-${LANE_ID}-${RUN_ID}.jsonl"
ERROR_LOG="/tmp/opencode-lane-${LANE_ID}-${RUN_ID}.stderr.log"
: > "$EVENT_LOG"
: > "$ERROR_LOG"
OPENCODE_STARTED="$(date +%s)"
run_opencode_live "$ACTIVE_MODEL" "$BUDGET_MINUTES" "$PROMPT_FILE" "$EVENT_LOG" "$ERROR_LOG"
OC_RC=$?
OPENCODE_ELAPSED=$(( $(date +%s) - OPENCODE_STARTED ))
if [ "$OC_RC" -ne 0 ] && [ "$OPENCODE_ELAPSED" -lt 60 ] && [[ "$ACTIVE_MODEL" == *"#"* ]]; then
  ACTIVE_MODEL="${ACTIVE_MODEL%%#*}"
  echo "::warning::OpenCode exited in under 60 seconds; retrying model variant fallback ${ACTIVE_MODEL}."
  run_opencode_live "$ACTIVE_MODEL" "$BUDGET_MINUTES" "$PROMPT_FILE" "$EVENT_LOG" "$ERROR_LOG"
  OC_RC=$?
fi

if ! bash .github/scripts/enforce_lane_boundary.sh "$BASE_COMMIT" "origin/${INTEGRATION_BRANCH}" "${ALLOWED_PATHS[@]}"; then
  echo "Lane boundary enforcement failed." >&2
  exit 1
fi

LANE_TEST_TASK=""
case "$LANE_ID" in
  audio) LANE_TEST_TASK=":core:audio:testDebugUnitTest" ;;
  ui-core) LANE_TEST_TASK=":feature:core:testDebugUnitTest" ;;
  ui-ai) LANE_TEST_TASK=":feature:ai:testDebugUnitTest" ;;
esac
GRADLE_LOG="/tmp/opencode-lane-${LANE_ID}-${RUN_ID}.gradle.log"
(cd native && ./gradlew "$LANE_TEST_TASK" testDebugUnitTest assembleDebug --no-daemon --stacktrace) > "$GRADLE_LOG" 2>&1
GRC=$?
cat "$GRADLE_LOG"
python3 .github/scripts/verify_invariants.py > "/tmp/opencode-lane-${LANE_ID}-${RUN_ID}.invariants.log" 2>&1
VRC=$?
cat "/tmp/opencode-lane-${LANE_ID}-${RUN_ID}.invariants.log"

REAL_PROGRESS=0
if [ "$(git rev-parse HEAD)" != "$INITIAL_HEAD" ] || ! git diff --quiet "$INITIAL_HEAD" -- || [ -n "$(git ls-files --others --exclude-standard)" ]; then
  REAL_PROGRESS=1
fi

if [ "$REAL_PROGRESS" -eq 1 ] && [ -n "$(git status --porcelain)" ]; then
  if ! lane_git_add; then
    echo "Unable to stage lane-owned changes for the checkpoint commit." >&2
    GRC=1
  fi
  if ! git diff --cached --quiet; then
    COMMIT_RESULT="$(git commit -m "feat(${LANE_ID}): checkpoint verified lane work" -m "$COAUTHOR_TRAILER" 2>&1)"
    COMMIT_RC=$?
    printf '%s\n' "$COMMIT_RESULT"
    if [ "$COMMIT_RC" -ne 0 ]; then
      GRC=1
    fi
  fi
fi

if [ "$GRC" -eq 0 ] && [ "$VRC" -eq 0 ]; then
  if [ "$REAL_PROGRESS" -eq 1 ]; then
    if ! git fetch origin "+refs/heads/${INTEGRATION_BRANCH}:refs/remotes/origin/${INTEGRATION_BRANCH}"; then
      GRC=1
    elif ! git rebase "origin/${INTEGRATION_BRANCH}"; then
      git rebase --abort
      GRC=1
      echo "Latest integration rebase failed; lane will be retained as WIP." >&2
    else
      BASE_COMMIT="$(git merge-base HEAD "origin/${LANE_BRANCH}" 2>/dev/null || git merge-base HEAD "origin/${INTEGRATION_BRANCH}")"
      if ! bash .github/scripts/enforce_lane_boundary.sh "$BASE_COMMIT" "origin/${INTEGRATION_BRANCH}" "${ALLOWED_PATHS[@]}"; then
        GRC=1
      else
        (cd native && ./gradlew testDebugUnitTest assembleDebug --no-daemon --stacktrace) > "$GRADLE_LOG" 2>&1
        GRC=$?
        cat "$GRADLE_LOG"
        python3 .github/scripts/verify_invariants.py > "/tmp/opencode-lane-${LANE_ID}-${RUN_ID}.invariants.log" 2>&1
        VRC=$?
        cat "/tmp/opencode-lane-${LANE_ID}-${RUN_ID}.invariants.log"
        if [ -n "$(git status --porcelain)" ]; then
          lane_git_add
          if ! git diff --cached --quiet; then
            git commit -m "chore(${LANE_ID}): checkpoint integration sync" -m "$COAUTHOR_TRAILER"
            [ "$?" -eq 0 ] || GRC=1
          fi
        fi
      fi
    fi
  fi
fi

FINAL_RESULT="green"
if [ "$GRC" -ne 0 ] || [ "$VRC" -ne 0 ]; then
  FINAL_RESULT="red"
fi
if [ "$REAL_PROGRESS" -eq 1 ] && [ "$FINAL_RESULT" = "green" ]; then
  if [ -n "$REMOTE_LANE_SHA" ]; then
    if ! git push --force-with-lease="refs/heads/${LANE_BRANCH}:${REMOTE_LANE_SHA}" origin "HEAD:refs/heads/${LANE_BRANCH}"; then
      FINAL_RESULT="red"
    fi
  elif ! git push origin "HEAD:refs/heads/${LANE_BRANCH}"; then
    FINAL_RESULT="red"
  fi
fi
if [ "$FINAL_RESULT" = "red" ]; then
  WIP_BRANCH="wip/lane-${LANE_ID}-${RUN_ID}"
  git push origin "HEAD:refs/heads/${WIP_BRANCH}"
  WIP_PUSH_RC=$?
  if [ "$WIP_PUSH_RC" -eq 0 ]; then
    echo "WIP branch published: ${WIP_BRANCH}"
  else
    echo "Unable to publish WIP branch ${WIP_BRANCH} (exit ${WIP_PUSH_RC})." >&2
  fi
  # Surface the log that actually failed the gate. When Gradle passed
  # (GRC=0) but the Anti-Cheat invariant gate failed (VRC!=0), the Gradle log
  # is green noise and hides the real violation — live failure run 50604875301
  # filed issue #3 with a green assembleDebug tail while the true error was
  # `HiddenPoWebViewHost.kt:323 [NO_SILENT_CATCH]` from verify_invariants.py.
  if [ "$VRC" -ne 0 ]; then
    ERROR_TAIL="$(tail -n 100 "/tmp/opencode-lane-${LANE_ID}-${RUN_ID}.invariants.log" 2>/dev/null)"
    [ -n "$ERROR_TAIL" ] || ERROR_TAIL="$(tail -n 100 "$ERROR_LOG" 2>/dev/null)"
  elif [ "$GRC" -ne 0 ]; then
    ERROR_TAIL="$(tail -n 100 "$GRADLE_LOG" 2>/dev/null)"
    [ -n "$ERROR_TAIL" ] || ERROR_TAIL="$(tail -n 100 "$ERROR_LOG" 2>/dev/null)"
  else
    ERROR_TAIL="$(tail -n 100 "$ERROR_LOG" 2>/dev/null)"
  fi
  printf -v ISSUE_BODY 'Lane %s failed a required verification gate. WIP branch: `%s` (push exit %s).\n\n```text\n%s\n```' "$LANE_ID" "$WIP_BRANCH" "$WIP_PUSH_RC" "$ERROR_TAIL"
  if ! gh issue create \
    --title "P0: ${LANE_ID} worker gate failed (${RUN_ID})" \
    --body "$ISSUE_BODY" \
    --label "P0-blocker" --label "$ISSUE_LABEL" --label "opencode-builder"; then
    echo "Unable to create the required blocker issue for ${LANE_ID}." >&2
  fi
fi

# Recount open lane blockers AFTER this run's own P0 (if any) was filed, so a
# single legitimate gate catch (Strike 1) can still self-heal through the chain
# while Strike 2 (>= 2 open P0-blockers for this lane) still halts the lane
# cleanly via the 2-strike breaker on the next start. Fail-closed: if the
# recount itself fails we assume the breaker is tripped and do not chain red.
OPEN_P0_AFTER="$BREAKER_COUNT"
if [ "$FINAL_RESULT" = "red" ]; then
  if OPEN_P0_LIST="$(gh issue list --state open --label "P0-blocker" --label "$ISSUE_LABEL" --json number --limit 100 2>/dev/null)"; then
    OPEN_P0_AFTER="$(python3 -c 'import json,sys; print(len(json.load(sys.stdin)))' <<< "$OPEN_P0_LIST")"
    [[ "$OPEN_P0_AFTER" =~ ^[0-9]+$ ]] || OPEN_P0_AFTER=2
  else
    OPEN_P0_AFTER=2
  fi
fi
echo "Open lane P0-blockers after run: ${OPEN_P0_AFTER} (pre-run: ${BREAKER_COUNT})"

ARTIFACT="/tmp/artifact-bundle/${ARTIFACT_PREFIX}${RUN_ID}.tar.gz"
package_logs "$ARTIFACT" "$EVENT_LOG" "$ERROR_LOG" "$GRADLE_LOG" "/tmp/opencode-lane-${LANE_ID}-${RUN_ID}.invariants.log"
prune_artifacts "$ARTIFACT_PREFIX" 2
append_step_summary "OpenCode lane ${LANE_ID}" "$FINAL_RESULT" "$LANE_BRANCH" "OpenCode=${OC_RC}; Gradle=${GRC}; invariants=${VRC}; progress=${REAL_PROGRESS}"

RUN_ELAPSED=$(( $(date +%s) - RUN_STARTED ))
if [ "$RUN_ELAPSED" -lt 180 ]; then
  echo "::notice::Chain brake: worker exited in under 180 seconds."
elif [ "$REAL_PROGRESS" -eq 0 ]; then
  echo "::notice::Chain brake: no real progress was produced."
elif [ "$CHAIN_DEPTH" -ge "$MAX_CHAIN" ]; then
  echo "::notice::Chain brake: chain depth cap reached (${CHAIN_DEPTH}/${MAX_CHAIN}); waiting for the next cron."
elif [ -z "${CHAIN_DISPATCH_TOKEN:-}" ]; then
  echo "::notice::Chain brake: no CHAIN_DISPATCH_TOKEN; waiting for the next cron."
elif [ "$FINAL_RESULT" != "green" ] && [ "$OPEN_P0_AFTER" -ge 2 ]; then
  echo "::notice::Chain brake: 2-strike lane breaker open (${OPEN_P0_AFTER} open P0-blocker issues); lane halted for triage."
else
  # Chain when green, or on Strike 1 (a single legitimate gate catch): the
  # next run starts with BREAKER_COUNT=1, so it rotates to ${HEALING_MODEL} and
  # (per the worker prompt) recovers the WIP branch and closes the P0 issue.
  # Strike 2 (>= 2 open P0-blockers) halts via the branch above instead.
  if [ "$FINAL_RESULT" = "green" ]; then
    echo "Lane green; waiting ${COOLDOWN_SECONDS}s before chaining the next worker run."
  else
    echo "Strike 1 self-heal (${OPEN_P0_AFTER} open P0-blocker); waiting ${COOLDOWN_SECONDS}s before chaining a healing run that rotates to ${HEALING_MODEL} and recovers ${WIP_BRANCH}."
  fi
  sleep "$COOLDOWN_SECONDS"
  NEXT_DEPTH=$((CHAIN_DEPTH + 1))
  if ! GH_TOKEN="$CHAIN_DISPATCH_TOKEN" gh workflow run opencode-worker.yml \
    --ref "$INTEGRATION_BRANCH" \
    -f lane="$LANE_ID" -f model="$REQUESTED_MODEL" -f budget_minutes="$BUDGET_MINUTES" \
    -f chain_depth="$NEXT_DEPTH" -f force_run=false; then
    echo "::warning::Unable to chain the next worker run."
  fi
fi

[ "$FINAL_RESULT" = "green" ]
