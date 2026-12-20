#!/usr/bin/env bash
set -uo pipefail

ROOT="$(git rev-parse --show-toplevel)" || exit 2
cd "$ROOT" || exit 2
source .github/scripts/factory_common.sh

INTEGRATION_BRANCH="native-kotlin-compose"
RUN_ID="${GITHUB_RUN_ID:-local-$(date +%s)}"
REQUESTED_MODEL="${OPENCODE_MODEL_INPUT:-opencode/deepseek-v4.1-flash-free#max}"
BUDGET_MINUTES="${OPENCODE_BUDGET_MINUTES:-105}"
CHAIN_DISPATCH_TOKEN="${CHAIN_DISPATCH_TOKEN:-}"
COAUTHOR_TRAILER="Co-authored-by: copilot-swe-agent[bot] <198982749+Copilot@users.noreply.github.com>"
[[ "$BUDGET_MINUTES" =~ ^[0-9]+$ ]] || BUDGET_MINUTES=105
if [ "$BUDGET_MINUTES" -lt 1 ] || [ "$BUDGET_MINUTES" -gt 105 ]; then
  BUDGET_MINUTES=105
fi
RUN_STARTED="$(date +%s)"
LANES=(audio ui-core ui-ai)
MERGED_LANES=()
EVENT_LOG="/tmp/opencode-orchestrator-${RUN_ID}.jsonl"
ERROR_LOG="/tmp/opencode-orchestrator-${RUN_ID}.stderr.log"
: > "$EVENT_LOG"
: > "$ERROR_LOG"

for label in "P0-blocker" "lane:integration" "lane:audio" "lane:ui-core" "lane:ui-ai" "opencode-builder"; do
  if ! gh label create "$label" --color "B60205" --force >/dev/null 2>&1; then
    echo "::warning::Could not ensure GitHub issue label ${label}."
  fi
done

git fetch origin "+refs/heads/${INTEGRATION_BRANCH}:refs/remotes/origin/${INTEGRATION_BRANCH}" || exit 2
git checkout -B "$INTEGRATION_BRANCH" "origin/${INTEGRATION_BRANCH}" || exit 2
INITIAL_HEAD="$(git rev-parse HEAD)"
for lane in "${LANES[@]}"; do
  lane_branch="lane/${lane}"
  if ! git ls-remote --exit-code --heads origin "$lane_branch" >/dev/null 2>&1; then
    echo "No remote lane branch yet: ${lane_branch}"
    continue
  fi
  if ! git fetch origin "+refs/heads/${lane_branch}:refs/remotes/origin/${lane_branch}"; then
    echo "Unable to fetch ${lane_branch}; continuing with remaining lanes." >&2
    continue
  fi
  AHEAD="$(git rev-list --count "origin/${INTEGRATION_BRANCH}..origin/${lane_branch}")"
  if [ "$AHEAD" -eq 0 ]; then
    continue
  fi
  echo "=== Testing ${lane_branch} (${AHEAD} commit(s) ahead) ==="
  MERGE_BASE="$(git rev-parse HEAD)"
  if ! git merge --no-ff --no-commit "origin/${lane_branch}"; then
    MERGE_ERROR="$(git status --short; git diff --name-only --diff-filter=U)"
    git merge --abort
    printf -v ISSUE_BODY 'Unable to merge `%s` into `%s`.\n\nConflict details:\n```text\n%s\n```' "$lane_branch" "$INTEGRATION_BRANCH" "$MERGE_ERROR"
    gh issue create \
      --title "P0: ${lane_branch} merge conflict" \
      --body "$ISSUE_BODY" \
      --label "P0-blocker" --label "lane:${lane}" || echo "::warning::Unable to report merge conflict for ${lane_branch}."
    continue
  fi
  (cd native && ./gradlew testDebugUnitTest assembleDebug --no-daemon --stacktrace) > "/tmp/opencode-orchestrator-${RUN_ID}-${lane}.gradle.log" 2>&1
  GRC=$?
  python3 .github/scripts/verify_invariants.py > "/tmp/opencode-orchestrator-${RUN_ID}-${lane}.invariants.log" 2>&1
  VRC=$?
  if [ "$GRC" -eq 0 ] && [ "$VRC" -eq 0 ]; then
    git commit -m "merge(${lane}): integrate verified lane" -m "$COAUTHOR_TRAILER"
    if [ "$?" -eq 0 ]; then
      MERGED_LANES+=("$lane")
      echo "Integrated green lane ${lane}."
    else
      git merge --abort
      echo "Unable to create merge commit for ${lane_branch}." >&2
    fi
  else
    ERROR_TAIL="$(tail -n 100 "/tmp/opencode-orchestrator-${RUN_ID}-${lane}.gradle.log")"
    ERROR_TAIL="${ERROR_TAIL}"$'\n'"$(tail -n 100 "/tmp/opencode-orchestrator-${RUN_ID}-${lane}.invariants.log")"
    git merge --abort
    printf -v ISSUE_BODY 'Candidate `%s` failed integration verification (Gradle=%s, invariants=%s).\n\n```text\n%s\n```' "$lane_branch" "$GRC" "$VRC" "$ERROR_TAIL"
    gh issue create \
      --title "P0: ${lane} lane fails integration gate" \
      --body "$ISSUE_BODY" \
      --label "P0-blocker" --label "lane:${lane}" || echo "::warning::Unable to report failed lane ${lane}."
  fi
done

ALL_LANES_INTEGRATED=1
for lane in "${LANES[@]}"; do
  lane_branch="lane/${lane}"
  if ! git show-ref --verify --quiet "refs/remotes/origin/${lane_branch}" || \
      ! git merge-base --is-ancestor "origin/${lane_branch}" "HEAD"; then
    ALL_LANES_INTEGRATED=0
  fi
done
C_INVARIANTS_PENDING="$(python3 - <<'PY'
import importlib.util
from pathlib import Path

spec = importlib.util.spec_from_file_location("verify_invariants", ".github/scripts/verify_invariants.py")
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)
canonical = {item for item in module.load_canonical_invariants(Path("docs/native-port/INVARIANTS.md")) if item.startswith("C")}
junit = module.parse_junit_results(Path("native"), canonical)
verified = set(junit["verified_ids"])
print(int(bool(canonical - verified)))
PY
)" || C_INVARIANTS_PENDING=1

RUN_AGENT=0
if [ "${#MERGED_LANES[@]}" -eq 0 ] || [ "$C_INVARIANTS_PENDING" -eq 1 ] || [ "$ALL_LANES_INTEGRATED" -eq 1 ]; then
  RUN_AGENT=1
fi

OC_RC=0
if [ "$RUN_AGENT" -eq 1 ]; then
  PROMPT_FILE="/tmp/opencode-orchestrator-${RUN_ID}.md"
  cp .github/prompts/orchestrator.md "$PROMPT_FILE"
  OPENCODE_STARTED="$(date +%s)"
  run_opencode_live "$REQUESTED_MODEL" "$BUDGET_MINUTES" "$PROMPT_FILE" "$EVENT_LOG" "$ERROR_LOG"
  OC_RC=$?
  OPENCODE_ELAPSED=$(( $(date +%s) - OPENCODE_STARTED ))
  if [ "$OC_RC" -ne 0 ] && [ "$OPENCODE_ELAPSED" -lt 60 ] && [[ "$REQUESTED_MODEL" == *"#"* ]]; then
    FALLBACK_MODEL="${REQUESTED_MODEL%%#*}"
    echo "::warning::OpenCode failed quickly; retrying ${FALLBACK_MODEL}."
    run_opencode_live "$FALLBACK_MODEL" "$BUDGET_MINUTES" "$PROMPT_FILE" "$EVENT_LOG" "$ERROR_LOG"
    OC_RC=$?
  fi
else
  echo "Green lanes merged; Wave 4 is verified and Wave 7 is not ready. Skipping orchestrator model run."
fi

BASE_COMMIT="$(git merge-base HEAD "origin/${INTEGRATION_BRANCH}" 2>/dev/null || git rev-parse HEAD)"
WORKFLOW_PATHS_FILE="$(mktemp)"
trap 'rm -f -- "$WORKFLOW_PATHS_FILE"' EXIT
git diff --name-only -z "$BASE_COMMIT" HEAD -- .github/workflows/ >> "$WORKFLOW_PATHS_FILE" || exit 2
git diff --name-only -z HEAD -- .github/workflows/ >> "$WORKFLOW_PATHS_FILE" || exit 2
git ls-files --others --exclude-standard -z -- .github/workflows/ >> "$WORKFLOW_PATHS_FILE" || exit 2
sort -zu -o "$WORKFLOW_PATHS_FILE" "$WORKFLOW_PATHS_FILE" || exit 2
while IFS= read -r -d '' path; do
  [ -n "$path" ] || continue
  echo "Restoring prohibited workflow change: $path"
  if git cat-file -e "${BASE_COMMIT}:${path}" 2>/dev/null; then
    git restore --source="$BASE_COMMIT" --staged --worktree -- "$path" || exit 1
  elif git ls-files --error-unmatch -- "$path" >/dev/null 2>&1; then
    git rm --force -- "$path" || exit 1
  else
    rm -f -- "$path" || exit 1
  fi
done < "$WORKFLOW_PATHS_FILE"

REAL_PROGRESS=0
if [ "$(git rev-parse HEAD)" != "$INITIAL_HEAD" ] || ! git diff --quiet "$INITIAL_HEAD" -- || [ -n "$(git ls-files --others --exclude-standard)" ]; then
  REAL_PROGRESS=1
fi
GRC=0
VRC=0
(cd native && ./gradlew testDebugUnitTest assembleDebug --no-daemon --stacktrace) > "/tmp/opencode-orchestrator-${RUN_ID}.gradle.log" 2>&1
GRC=$?
cat "/tmp/opencode-orchestrator-${RUN_ID}.gradle.log"
python3 .github/scripts/verify_invariants.py > "/tmp/opencode-orchestrator-${RUN_ID}.invariants.log" 2>&1
VRC=$?
cat "/tmp/opencode-orchestrator-${RUN_ID}.invariants.log"

if [ "$REAL_PROGRESS" -eq 1 ] && [ -n "$(git status --porcelain)" ]; then
  git add -A
  if ! git diff --cached --quiet; then
    git commit -m "chore(orchestrator): checkpoint verified integration" -m "$COAUTHOR_TRAILER"
    [ "$?" -eq 0 ] || GRC=1
  fi
fi
if [ "$GRC" -eq 0 ] && [ "$VRC" -eq 0 ] && [ "$REAL_PROGRESS" -eq 1 ]; then
  python3 .github/scripts/verify_invariants.py --update-dashboard
  DASHBOARD_RC=$?
  if [ "$DASHBOARD_RC" -eq 0 ] && [ -n "$(git status --porcelain)" ]; then
    git add WHATS_NOT_BUILT.md
    git commit -m "docs: refresh verified invariant telemetry" -m "$COAUTHOR_TRAILER"
    [ "$?" -eq 0 ] || GRC=1
  elif [ "$DASHBOARD_RC" -ne 0 ]; then
    GRC=1
  fi
fi

FINAL_RESULT="green"
if [ "$GRC" -ne 0 ] || [ "$VRC" -ne 0 ]; then
  FINAL_RESULT="red"
fi
NEW_HEAD="$(git rev-parse HEAD)"
if [ "$FINAL_RESULT" = "green" ] && [ "$NEW_HEAD" != "$INITIAL_HEAD" ]; then
  # A rejected non-fast-forward push (e.g. a concurrent manual/runner push to
  # the integration branch during the OpenCode session, live failure
  # 50603081308) must rebase onto the new tip and RE-RUN both gates before
  # publishing — never force-push and never skip verification.
  PUBLISHED=0
  for push_attempt in 1 2; do
    if git push origin "HEAD:refs/heads/${INTEGRATION_BRANCH}"; then
      PUBLISHED=1
      break
    fi
    echo "::warning::Integration push attempt ${push_attempt} rejected; rebasing onto the new tip and re-verifying."
    if ! git fetch origin "+refs/heads/${INTEGRATION_BRANCH}:refs/remotes/origin/${INTEGRATION_BRANCH}"; then
      break
    fi
    if ! git rebase "origin/${INTEGRATION_BRANCH}"; then
      git rebase --abort
      echo "Unable to rebase onto the updated integration branch." >&2
      break
    fi
    (cd native && ./gradlew testDebugUnitTest assembleDebug --no-daemon --stacktrace) > "/tmp/opencode-orchestrator-${RUN_ID}.republish.gradle.log" 2>&1
    GRC_REPUBLISH=$?
    python3 .github/scripts/verify_invariants.py > "/tmp/opencode-orchestrator-${RUN_ID}.republish.invariants.log" 2>&1
    VRC_REPUBLISH=$?
    if [ "$GRC_REPUBLISH" -ne 0 ] || [ "$VRC_REPUBLISH" -ne 0 ]; then
      echo "Re-verification after rebase failed (Gradle=${GRC_REPUBLISH}, invariants=${VRC_REPUBLISH}); refusing to publish." >&2
      break
    fi
  done
  if [ "$PUBLISHED" -ne 1 ]; then
    FINAL_RESULT="red"
  else
    APK="native/app/build/outputs/apk/debug/app-debug.apk"
    if [ -f "$APK" ]; then
      if gh release view nightly-kotlin-debug >/dev/null 2>&1; then
        if ! gh release upload nightly-kotlin-debug "$APK" --clobber; then
          echo "::error::Failed to update rolling nightly-kotlin-debug release."
          FINAL_RESULT="red"
        fi
      else
        if ! gh release create nightly-kotlin-debug "$APK" --title "Nightly Kotlin Debug" --notes "Rolling debug APK for ${INTEGRATION_BRANCH}."; then
          echo "::error::Failed to create rolling nightly-kotlin-debug release."
          FINAL_RESULT="red"
        fi
      fi
    else
      echo "::warning::No debug APK was produced; release upload skipped."
    fi
    if [ -n "$CHAIN_DISPATCH_TOKEN" ]; then
      if ! GH_TOKEN="$CHAIN_DISPATCH_TOKEN" gh workflow run opencode-tester.yml --ref "$INTEGRATION_BRANCH"; then
        echo "::warning::Unable to dispatch the read-only tester."
      fi
    fi
  fi
fi
if [ "$GRC" -ne 0 ] || [ "$VRC" -ne 0 ]; then
  ERROR_TAIL="$(tail -n 100 "/tmp/opencode-orchestrator-${RUN_ID}.gradle.log" 2>/dev/null)"
  printf -v ISSUE_BODY 'Integration verification failed (Gradle=%s, invariants=%s). OpenCode exit=%s.\n\n```text\n%s\n```' "$GRC" "$VRC" "$OC_RC" "$ERROR_TAIL"
  if ! gh issue create \
    --title "P0: native integration gate failed (${RUN_ID})" \
    --body "$ISSUE_BODY" \
    --label "P0-blocker" --label "lane:integration" --label "opencode-builder"; then
    echo "Unable to create an integration blocker issue." >&2
  fi
fi

ARTIFACT="/tmp/artifact-bundle/opencode-orchestrator-${RUN_ID}.tar.gz"
package_logs "$ARTIFACT" "/tmp/opencode-orchestrator-${RUN_ID}.gradle.log" \
  "/tmp/opencode-orchestrator-${RUN_ID}.invariants.log" \
  "/tmp/opencode-orchestrator-${RUN_ID}.stderr.log" \
  "/tmp/opencode-orchestrator-${RUN_ID}.jsonl"
prune_artifacts "opencode-orchestrator-" 2
append_step_summary "Native Kotlin Orchestrator" "$FINAL_RESULT" "$INTEGRATION_BRANCH" \
  "OpenCode=${OC_RC}; Gradle=${GRC}; invariants=${VRC}; merged=${MERGED_LANES[*]:-none}; progress=${REAL_PROGRESS}"

[ "$FINAL_RESULT" = "green" ]
