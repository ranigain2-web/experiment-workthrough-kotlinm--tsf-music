# HANDOFF — Lane `ui-core` (Wave 6a)

Branch: `lane/ui-core` · Started: 2026-12-20T08:50:27Z
Scope: `native/feature/core/` + this handoff only. No edits to `native/settings.gradle.kts`,
`native/gradle/libs.versions.toml`, `WHATS_NOT_BUILT.md`, `.github/workflows/*`, or other lanes.

## Spec lock (source of truth)

Behavior is ported from the shipped TypeScript in `src/` and locked by `tests/`:
- `src/theme/dynamic.ts` — 4-bit/channel 4096-bucket quantizer, alpha<128 skip,
  luminance fences, dominant/vibrant scoring, frequency fallback (last nonzero),
  HSL art direction, FNV-1a 8 curated fallbacks, LRU-64 touch-on-put, in-flight
  dedupe, never-reject fallback cached under the artwork URL (F13/F14/F15).
- `src/theme/aura.ts` + `src/components/AuraVisualizer.tsx` — pulse 5200→2100ms,
  glow 0.14→0.34 scaled `0.4+0.6e`, 3 gradient layers, opacity-only, phase
  `pulseMs/3`, frozen static opacities 0.5/0.2/0.8, calm 2× period (F16).
- `src/components/ParallaxArtwork.tsx` + `tests/waved_d1_parallax_locks.test.ts` —
  drift `clamp(scrollY*0.15, ±20)`, gates visible ∧ ¬reduceMotion ∧ ¬dataSaver,
  inner art oversized `size + 40` clipped at ±20, plain Artwork when gated (F27).
- `src/player/singalong.ts` + karaoke/singalong locks — parseLrc (offset,
  multi-stamp expansion, fraction truncation, sort), activeLrcIndex,
  withWordSpans integer char-weighted 1ms-floor allocation, activeWord,
  kineticLineSpec, kineticScrollTarget, SingAlong testIDs (F24).
- `src/player/miniModel.ts`, `src/player/likeBatch.ts`, `src/components/MiniPlayer.tsx`
  — miniDisplay, isDoubleTap(320), pickUnfavorited, MiniPlayer testIDs/controls (F25).
- `src/storage/libraryOrder.ts` + `src/player/queueOptimizer.ts` +
  `src/player/bookmarks.ts` + `src/player/{focus,playbackRate,crossfade}.ts` +
  `src/storage/memoryTags.ts` + `src/ai/artistTimeline.ts` (F19/F20/F24).
- `src/screens/{Home,Search,Library,Player,Playlist,Collection}Screen.tsx` and
  `docs/native-port/INVARIANTS.md` — all canonical testIDs (`F11`), PULSE motion
  (`F4`), tab bar (`F8`), adaptive window math (`F12` via `:core:designsystem`),
  screenshot-level state contracts (`F17`–`F20`, `F24`, `F25`).

Architecture decision: `:feature:core` remains self-contained over `:core:model`
and `:core:designsystem`. Feature-local data/provider seams (`PulseCatalogSource`,
`PulseLibraryStore`, `PulsePlayerFacade`, `PulseArtworkDecoder`, `PulseClipboard`,
`PulseClock`) are injected; tests use fakes against `:core:model` `Track`/`Playlist`/
`Collection`/`PlayerController` types. No test doubles are registered in production
code; no stubs, TODOs, empty catches, or fake-success toasts.

## Acceptance checklist

- [x] F4 motion primitives (PressableScale 0.965 + spring 22/6, sheets, pressables)
- [x] F8 PulseTabBar labels Front/Index/Crates/Wire, testIDs tab-*, MiniPlayer offset
- [x] F11 canonical testIDs across screens/components verified by Compose tests
- [x] F13 4096-bucket extraction + tiny URL + FNV-1a fallback + never-reject
- [x] F14 HSL art direction + boostForPlayer + mixHex/withAlpha
- [x] F15 LRU-64 + in-flight dedupe + fallback-first cache semantics
- [x] F16 Aura motion/mode/3 layers/phase/frozen/calm + aura-visualizer tag
- [x] F17 Home screen contract + adaptive quick tiles + endless feed states
- [x] F18 Search screen contract (debounce, typeahead, chips, browse grid, notes)
- [x] F19 Library screen contract (pinned-first crates, RECENT/A-Z, grid/list, heroes)
- [x] F20 Collection/Playlist real likeAll/downloadCrate/pin-before-toast flows
- [x] F24 Player contract (artwork, aura, progress, controls, lyrics, queue/sleep/focus)
- [x] F25 MiniPlayer + instant-tap tuning + toast placement
- [x] F27 Parallax math/gates/component

## Commands

- Lane: `cd native && ./gradlew :feature:core:testDebugUnitTest --no-daemon --stacktrace`
- Full: `cd native && ./gradlew testDebugUnitTest assembleDebug --no-daemon --stacktrace`
- Gate: `python3 .github/scripts/verify_invariants.py`

## Progress log

- 2026-12-20T08:50Z — Recon complete; Robolectric+Compose probe passed (1 test).
  Spec locked. Starting red/green implementation.
- 2026-12-20T12:01Z — **WIP recovery + P0 #2 fixed.** Open issue #2 (`P0-blocker`)
  cited WIP branch `wip/lane-ui-core-50603023602`, whose sole lane commit `467aadd`
  ("checkpoint verified lane work", 39 files / +12,462 lines, allowed paths only)
  was cherry-picked cleanly onto this branch as `e0d038e` — zero prior verified
  work rewritten.
  - **Root cause of gate failure:** `PlayerScreenTest.kt:216` found
    `karaoke-active-line` in the *merged* semantics tree; that `Text` is a child
    of a `clickable` Box (which merges descendant semantics), so the node exists
    only in the *unmerged* tree. `ComponentComposeTest.kt:395` already used
    `useUnmergedTree = true` for the same tag. Fix: add `useUnmergedTree = true`
    at `PlayerScreenTest.kt:216` (1-line precise fix; production semantics correct).
  - **Verification (real output):** `./gradlew :feature:core:testDebugUnitTest
    --no-daemon` → BUILD SUCCESSFUL; `./gradlew testDebugUnitTest assembleDebug
    --no-daemon --stacktrace` → BUILD SUCCESSFUL (443 passed / 443 total, 0 failed,
    0 skipped across 73 XML reports); `python3 .github/scripts/verify_invariants.py`
    → exit 0 / `PASS (0 stubs, 0 forbidden RNG)`.
  - **Coverage:** ui-core contributes 112 passing tests; all 14 acceptance F-IDs
    (F4, F8, F11, F13–F20, F24, F25, F27) appear in passing named tests. Dashboard
    F slice rose `7/32 → 21/32`; total `132/220 → 146/220`.
  - **Unresolved blockers:** none for this lane. Other lanes still own their slices
    (D:0/44 audio, C:11/50 mindbeat, G:1/8, plus F9/F10/F12/F21–F23/F26/F28–F31
    handled by `:core:designsystem`/`ui-ai`). Shared wave status NOT marked complete.
  - **Next bounded task:** adversarial audit of ui-core main/test against `src/`
    TypeScript + `tests/` locks (verify no vacuous assertions / hidden no-ops), then
    hand off for runner boundary enforcement + CI re-run.

- 2026-12-20T12:16Z — **Adversarial audit complete; two real logic defects, one
  redundant fetch, and nine weak/vacuous locks fixed (Red→Green proven).**
  - **Production fixes (root causes, TS-parity):**
    - `player/Timers.kt` `FocusEngine`: added the `finishing` re-entrancy guard
      (`try/finally`) mirroring `src/player/focus.ts:99-132`. A tick racing
      `skipPhase()` previously double-fired `onPause`. Red test proved
      `expected <1> but was <2>`; now single-fire under a deterministic
      `CompletableDeferred` race.
    - `player/PlayerControls.kt` `BookmarkSpec.DOT_HOLD_PX`: `6 → 4`, matching TS
      `BOOKMARKS.dotDeletePx = 4` (narrow hold-to-DELETE radius, distinct from the
      14px tap-to-JUMP radius). Red test proved `expected <4> but was <6>`.
    - `screens/LibraryScreen.kt`: first CRATES chip tap fetched smart crates twice
      (`LaunchedEffect(chip)` + direct call). Now the direct call only re-resolves
      an already-selected CRATES tap; first entry resolves once via the effect.
  - **Test hardening (no vacuous assertions / exact locks):** removed the
    zero-assertion `ComposeRuntimeProbeTest` body (now asserts toast render +
    auto-hide); tightened `isNotEmpty()`/`>=` to exact counts in Home/Library/
    Player screen tests; added a gated persist-before-toast proof for playlist pin;
    added an under-selected-tab navdot proof for F8. All 14 acceptance F-IDs remain
    backed by named passing tests.
  - **Verification (real output):** `./gradlew :feature:core:testDebugUnitTest`
    → BUILD SUCCESSFUL (114 tests); full `./gradlew testDebugUnitTest assembleDebug`
    → BUILD SUCCESSFUL (**445 passed / 445 total**, 0 failed, 0 skipped, 73 XML
    reports); `python3 .github/scripts/verify_invariants.py` → exit 0 /
    `PASS (0 stubs, 0 forbidden RNG)`, F `21/32`, total `146/220`.
  - **Residual notes:** F11 canonical testIDs are asserted across F17–F20/F24/F25
    screen tests rather than in one consolidated test — the invariant is genuinely
    verified but telemetry credits it via the mini-player F25/F11 test. No open
    `lane:ui-core` issues; remaining P0/P1 issues belong to other lanes and were
    left untouched. Shared wave status NOT marked complete.
  - **Next bounded task (optional):** consolidated F11 lock test; otherwise hand
    off for runner boundary enforcement + CI re-run.
