#!/usr/bin/env bash
set -uo pipefail

ROOT="$(git rev-parse --show-toplevel)" || exit 2
cd "$ROOT" || exit 2
source .github/scripts/factory_common.sh

INTEGRATION_BRANCH="native-kotlin-compose"
RUN_ID="${GITHUB_RUN_ID:-local-$(date +%s)}"
REQUESTED_MODEL="${OPENCODE_MODEL_INPUT:-opencode/deepseek-v4.1-flash-free#high}"
BUDGET_MINUTES="${OPENCODE_BUDGET_MINUTES:-45}"
[[ "$BUDGET_MINUTES" =~ ^[0-9]+$ ]] || BUDGET_MINUTES=45
if [ "$BUDGET_MINUTES" -lt 1 ] || [ "$BUDGET_MINUTES" -gt 45 ]; then
  BUDGET_MINUTES=45
fi

git fetch origin "+refs/heads/${INTEGRATION_BRANCH}:refs/remotes/origin/${INTEGRATION_BRANCH}" || exit 2
git checkout -B "$INTEGRATION_BRANCH" "origin/${INTEGRATION_BRANCH}" || exit 2
INITIAL_HEAD="$(git rev-parse HEAD)"

DRAIN_LEVEL_INPUT="${DRAIN_LEVEL_INPUT:-P2}"
OPEN_WAVES="$(python3 - <<'PY'
from pathlib import Path

tracker = Path("WHATS_NOT_BUILT.md")
print(sum(1 for line in tracker.read_text(encoding="utf-8").splitlines() if line.startswith("- [ ] **Wave ")) if tracker.is_file() else 1)
PY
)" || OPEN_WAVES=1
TOTAL_DRAIN_ISSUES="$(count_open_drain_issues "ALL" "$DRAIN_LEVEL_INPUT")"

# --- Clean QA auto-stop -------------------------------------------------------
# With every wave done, an empty drain queue, and this exact HEAD already
# audited green by a prior QA run, exit 0 with zero LLM calls. Any unknown
# (gh error sentinel, unreadable history) keeps the audit running — QA never
# skips on an assumption. The head_sha check uses the latest successful
# QA workflow runs on this branch; [skip ci] pushes skip the Android gates,
# so the check looks back across recent green runs (up to 10) for a match.
qa_head_already_audited() {
  local want="$1"
  local runs_json
  if ! runs_json="$(gh run list --workflow=opencode-tester.yml --branch "$INTEGRATION_BRANCH" --limit 10 --status success --json headSha,conclusion 2>/dev/null)"; then
    return 1
  fi
  printf '%s' "$runs_json" | python3 -c '
import json
import sys

try:
    runs = json.load(sys.stdin)
except Exception:
    raise SystemExit(1)
want = sys.argv[1].strip()
for run in runs:
    if (run.get("headSha") or "").strip() == want:
        raise SystemExit(0)
raise SystemExit(1)
' "$want"
}

if [ "${FORCE_RUN_INPUT:-false}" = "true" ]; then
  echo "::notice::FORCE_RUN=true; QA auto-stop bypassed for this run."
elif [ "$OPEN_WAVES" = "0" ] && [ "$TOTAL_DRAIN_ISSUES" = "0" ]; then
  if qa_head_already_audited "$INITIAL_HEAD"; then
    echo "::notice::QA complete: 220/220, 0 open drain issues at level ${DRAIN_LEVEL_INPUT}, HEAD ${INITIAL_HEAD:0:8} already audited green — exiting cleanly with 0 LLM calls."
    append_step_summary "Read-only Native QA" "skipped-complete" "$INTEGRATION_BRANCH" \
      "220/220 invariants; 0 open drain issues (${DRAIN_LEVEL_INPUT}); HEAD already audited"
    exit 0
  else
    echo "::notice::Waves done and drain queue empty at level ${DRAIN_LEVEL_INPUT}, but HEAD ${INITIAL_HEAD:0:8} was not audited by a green QA run yet — auditing now."
  fi
fi

GRADLE_LOG="/tmp/opencode-tester-${RUN_ID}.gradle.log"
VERIFY_LOG="/tmp/opencode-tester-${RUN_ID}.invariants.log"
(cd native && ./gradlew testDebugUnitTest assembleDebug --no-daemon --stacktrace) > "$GRADLE_LOG" 2>&1
GRC=$?
cat "$GRADLE_LOG"
python3 .github/scripts/verify_invariants.py > "$VERIFY_LOG" 2>&1
VRC=$?
cat "$VERIFY_LOG"

AUDIT_DIR="/tmp/opencode-tester-worktree-${RUN_ID}"
if [ -e "$AUDIT_DIR" ]; then
  echo "Refusing to overwrite existing audit worktree path: ${AUDIT_DIR}" >&2
  exit 2
fi
if ! git worktree add --detach "$AUDIT_DIR" "$INITIAL_HEAD"; then
  echo "Unable to create isolated tester worktree." >&2
  exit 2
fi
chmod -R a-w "$AUDIT_DIR" || {
  chmod -R u+w "$AUDIT_DIR"
  git worktree remove --force "$AUDIT_DIR"
  exit 2
}
AUDIT_PROMPT="/tmp/opencode-tester-${RUN_ID}.md"
cp .github/prompts/tester_qa.md "$AUDIT_PROMPT"
EVENT_LOG="/tmp/opencode-tester-${RUN_ID}.jsonl"
ERROR_LOG="/tmp/opencode-tester-${RUN_ID}.stderr.log"
: > "$EVENT_LOG"
: > "$ERROR_LOG"
OPENCODE_STARTED="$(date +%s)"
(
  cd "$AUDIT_DIR" || exit 2
  GIT_CONFIG_COUNT=1 \
  GIT_CONFIG_KEY_0=remote.origin.pushurl \
  GIT_CONFIG_VALUE_0=/dev/null \
    run_opencode_live "$REQUESTED_MODEL" "$BUDGET_MINUTES" "$AUDIT_PROMPT" "$EVENT_LOG" "$ERROR_LOG"
)
OC_RC=$?
OPENCODE_ELAPSED=$(( $(date +%s) - OPENCODE_STARTED ))
# Wazi app egress self-heal: on a free-tier 429, wait for the app's own
# rotation to a fresh verified WARP exit, bounce the app so the engine
# re-binds through it, then retry the same model before the model fallback
# below.
if [ "$OC_RC" -ne 0 ] && opencode_hit_rate_limit "$EVENT_LOG" "$ERROR_LOG" "$OPENCODE_ELAPSED" 120; then
  if factory_wazi_app_heal; then
    echo "::notice::Retrying ${REQUESTED_MODEL} after the app's egress self-heal."
    (
      cd "$AUDIT_DIR" || exit 2
      GIT_CONFIG_COUNT=1 GIT_CONFIG_KEY_0=remote.origin.pushurl GIT_CONFIG_VALUE_0=/dev/null \
        run_opencode_live "$REQUESTED_MODEL" "$BUDGET_MINUTES" "$AUDIT_PROMPT" "$EVENT_LOG" "$ERROR_LOG"
    )
    OC_RC=$?
  fi
fi
if [ "$OC_RC" -ne 0 ] && [ ! -s "$EVENT_LOG" ] && [[ "$REQUESTED_MODEL" == *"#"* ]]; then
  FALLBACK_MODEL="${REQUESTED_MODEL%%#*}"
  echo "::warning::Tester model failed before emitting events; retrying ${FALLBACK_MODEL}."
  (
    cd "$AUDIT_DIR" || exit 2
    GIT_CONFIG_COUNT=1 GIT_CONFIG_KEY_0=remote.origin.pushurl GIT_CONFIG_VALUE_0=/dev/null \
      run_opencode_live "$FALLBACK_MODEL" "$BUDGET_MINUTES" "$AUDIT_PROMPT" "$EVENT_LOG" "$ERROR_LOG"
  )
  OC_RC=$?
fi
WORKTREE_DIRTY="$(git -C "$AUDIT_DIR" status --porcelain)"
if [ -n "$WORKTREE_DIRTY" ] || [ "$(git -C "$AUDIT_DIR" rev-parse HEAD)" != "$INITIAL_HEAD" ]; then
  echo "Read-only tester changed its isolated checkout; audit is invalid." >&2
  printf '%s\n' "$WORKTREE_DIRTY" >&2
  OC_RC=1
fi
chmod -R u+w "$AUDIT_DIR"
git worktree remove --force "$AUDIT_DIR"
if [ "$?" -ne 0 ]; then
  echo "Unable to remove the isolated tester worktree ${AUDIT_DIR}." >&2
  OC_RC=1
fi
if [ "$(git rev-parse HEAD)" != "$INITIAL_HEAD" ] || [ -n "$(git status --porcelain)" ]; then
  echo "Tester changed the integration checkout; refusing all publication." >&2
  OC_RC=1
fi

ARTIFACT="/tmp/artifact-bundle/opencode-tester-${RUN_ID}.tar.gz"
package_logs "$ARTIFACT" "$GRADLE_LOG" "$VERIFY_LOG" "$EVENT_LOG" "$ERROR_LOG"
prune_artifacts "opencode-tester-" 2
append_step_summary "Read-only Native QA" "$([ "$GRC" -eq 0 ] && [ "$VRC" -eq 0 ] && [ "$OC_RC" -eq 0 ] && echo green || echo red)" "$INTEGRATION_BRANCH" \
  "Gradle=${GRC}; invariants=${VRC}; audit=${OC_RC}; source publication=disabled"

[ "$GRC" -eq 0 ] && [ "$VRC" -eq 0 ] && [ "$OC_RC" -eq 0 ]
