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
(
  cd "$AUDIT_DIR" || exit 2
  GIT_CONFIG_COUNT=1 \
  GIT_CONFIG_KEY_0=remote.origin.pushurl \
  GIT_CONFIG_VALUE_0=/dev/null \
    run_opencode_live "$REQUESTED_MODEL" "$BUDGET_MINUTES" "$AUDIT_PROMPT" "$EVENT_LOG" "$ERROR_LOG"
)
OC_RC=$?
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
