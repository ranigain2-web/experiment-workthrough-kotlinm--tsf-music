# HANDOFF — lane `ui-ai` (Wave 6b)

- **Branch:** `lane/ui-ai` · **Integration:** `native-kotlin-compose` (do not merge/push; runner owns boundary + publication)
- **Allowed paths:** `native/feature/ai/`, `HANDOFF_LANE_UI_AI.md` only.
- **Last updated (UTC):** `2026-12-20 12:41 UTC`

## 1. P0 recovery (issue #14 — DONE)

Open issue **#14 `P0: ui-ai worker gate failed (50621841700)`** carried the gate's Gradle
stacktrace tail. WIP branch `wip/lane-ui-ai-50621841700` was fetched; its three in-lane
production files (`Radar.kt`, `TasteDna.kt`, `Wrapped.kt`) and the two `build.gradle.kts`
dependency lines were recovered via `git checkout <wip> -- native/feature/ai/` **before any
new work** (the WIP's out-of-bounds `run_orchestrator.sh` change was deliberately excluded).

- **Exact root cause (reproduced locally, not inferred):** `:feature:ai:compileDebugKotlin`
  failed at `Wrapped.kt:85` and `:93` — *"Argument type mismatch: actual type is 'String?', but
  'String' was expected."* `ListenRecord.title` is `String?` (`core/mindbeat/Types.kt:32`),
  but `TrackPlay.title` is non-null. Kotlin does not smart-cast a nullable property through
  `isNullOrEmpty()` when it is used inside an Elvis expression.
- **Fix:** capture `val title = l.title` into a local, guard with `title != null && title.isNotEmpty()`
  (exactly TS `if (l.title)` in `src/ai/wrapped.ts`), then use the smart-cast non-null local in both
  `TrackPlay` constructions. No behavior changed for titled listens; untitled listens remain
  excluded from track/midnight aggregates.
- **Self-audit fix:** `decodeTasteDna`'s broad `catch` now rethrows `CancellationException`
  before returning honest `null` for corrupt/wrong-version/malformed codes — a cancellation is
  never an honest decode failure.

## 2. Spec Lock — acceptance checklist (behavior source of truth: `src/` + `tests/`)

Recovered pure-logic slice (this checkpoint):

- [x] F21 rewind: 30s stream rule (29s out / 30s in), honest 9→null / 10→cards floor,
      31-day window exclusion, plays-desc/name-asc deterministic ranks, midnight 00:00–03:59
      both edges + honest null, closed-set aura + split boundary + NaN fallback, streak anchored
      at last-active day at noon, null titles never fabricated into rankings.
- [x] F22 Taste DNA: lossless encode/decode (incl. Hindi UTF-8), base64url no padding,
      closed six-key aggregate-only payload (no raw events / trackIds / URLs), corrupt/blank/
      wrong-version → null, whitespace-tolerant paste, `buildTasteDna` excludes `__mood` and caps
      20 artists / 8 genres with day precision, `computeBlend` deterministic with truthful
      shared/bridge sets.
- [x] F21 taste radar: 30s gate, saturation clamps, deterministic key/share text, six-spoke geometry.

Still OPEN (bounded next tasks, in this order):

- [ ] Brutalist **Compose screens** wired to `:core:model` / `:core:mindbeat` contracts:
      AI (deep-link), MindbeatWire, Taste, Stats ("The Audit"), GenreExplorer, Premium.
- [ ] Taste DNA **JSON/code export UI** (share + paste + create, honest per-status toasts;
      serverless, `G6` no backend).
- [ ] `WindowSizeClass` adaptive layouts for the above (`F12` math stays in `:core:designsystem`;
      do not duplicate or edit it).
- [ ] Compose/Robolectric screen tests against `:core:model` interfaces (fake `PlayerController`
      through the stable contract only — no test doubles in release DI, `F30`).

## 3. Verification evidence (real commands / output)

- `cd native && ./gradlew :feature:ai:compileDebugKotlin --no-daemon` — initially FAILED with the
  exact two `String?`→`String` errors; after fix: task succeeds.
- `cd native && ./gradlew :feature:ai:testDebugUnitTest --no-daemon` — **14 tests completed, 0 failed**
  (14/14 in `AiIntelligenceLockTest`).
- `cd native && ./gradlew testDebugUnitTest assembleDebug --no-daemon` — **BUILD SUCCESSFUL**,
  317 actionable tasks, debug APK assembled.
- `python3 .github/scripts/verify_invariants.py` — exit **0**:
  `134 / 220` invariants (`F:9/32` — F21 + F22 now credited from real JUnit XML),
  `345 passed / 345 total`, `0 failed`, `0 skipped` across 61 XML reports,
  `Anti-Cheat Gate: PASS (0 stubs, 0 forbidden RNG)`.
- Lock tests: `AiIntelligenceLockTest` —
  `F21 · 30-second stream boundary and honest 9/10 floor`,
  `F21 · range window excludes 31-day-old listens`,
  `F21 · top lists rank by plays desc then name asc`,
  `F21 · midnight window pins both edges and stays honest when empty`,
  `F21 · aura closed set, split boundary, and NaN fallback`,
  `F21 · streak counts consecutive active days and carries its own end`,
  `F21 · null titles never enter track/midnight aggregates (P0 compile regression)`,
  `F22 · encode/decode round-trip is lossless including Hindi artists`,
  `F22 · payload is aggregates only — closed key set, no raw events or URLs`,
  `F22 · corrupt, blank, and wrong-version codes decode to null`,
  `F22 · build excludes __mood buckets and bounds both lists`,
  `F22 · computeBlend is deterministic with truthful shared and bridge sets`,
  `F21 · radar axes honour the 30-second gate and saturation clamps`,
  `radar geometry builds six spokes and frame/data edges deterministically`.
- During TDD, two initially-red assertions were corrected after checking the TS truth
  (`wrapped.ts` streak anchor = last-active day **at noon**, and radar diversity counts only
  the two 30s+ rows from one artist) — production was already correct; the expectations were not.

## 4. Unresolved blockers / contracts

- **No `:core:model` / `:core:mindbeat` contract change needed.** All recovered code consumes
  the shipped interfaces as-is (`ListenRecord`, `TasteProfile`, `AffinityEntry`, constants).
  No `lane:contract-request` issue is warranted.
- The WIP branch `wip/lane-ui-ai-50621841700` must be deleted after the P0 fix is published:
  `git push origin --delete wip/lane-ui-ai-50621841700` (runner owns pushes; do not push lanes).
- `.github/scripts/run_orchestrator.sh` in the WIP was out of scope and was **not** applied.
- `:feature:core` (ui-core lane) is a separate lane — no files there were read for editing or changed.

## 5. Next bounded task (single coherent slice)

Add the **Taste screen** scaffold to `native/feature/ai/` as a pure Composable driven by a
`@Composable`-safe state holder over `TasteProfile` (boost/mute + belief glance + 7-code reason
vocabulary + DNA export/share/paste/create entry points), with Robolectric/Compose tests against
the `:core:model` contracts. Keep it self-contained in `:feature:ai`; re-run
`:feature:ai:testDebugUnitTest` then the full gate before checkpointing. Do not touch shared
`:core:*`, `:feature:core`, workflows, or the dashboard.
