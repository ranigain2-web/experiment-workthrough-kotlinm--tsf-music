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

- [ ] F4 motion primitives (PressableScale 0.965 + spring 22/6, sheets, pressables)
- [ ] F8 PulseTabBar labels Front/Index/Crates/Wire, testIDs tab-*, MiniPlayer offset
- [ ] F11 canonical testIDs across screens/components verified by Compose tests
- [ ] F13 4096-bucket extraction + tiny URL + FNV-1a fallback + never-reject
- [ ] F14 HSL art direction + boostForPlayer + mixHex/withAlpha
- [ ] F15 LRU-64 + in-flight dedupe + fallback-first cache semantics
- [ ] F16 Aura motion/mode/3 layers/phase/frozen/calm + aura-visualizer tag
- [ ] F17 Home screen contract + adaptive quick tiles + endless feed states
- [ ] F18 Search screen contract (debounce, typeahead, chips, browse grid, notes)
- [ ] F19 Library screen contract (pinned-first crates, RECENT/A-Z, grid/list, heroes)
- [ ] F20 Collection/Playlist real likeAll/downloadCrate/pin-before-toast flows
- [ ] F24 Player contract (artwork, aura, progress, controls, lyrics, queue/sleep/focus)
- [ ] F25 MiniPlayer + instant-tap tuning + toast placement
- [ ] F27 Parallax math/gates/component

## Commands

- Lane: `cd native && ./gradlew :feature:core:testDebugUnitTest --no-daemon --stacktrace`
- Full: `cd native && ./gradlew testDebugUnitTest assembleDebug --no-daemon --stacktrace`
- Gate: `python3 .github/scripts/verify_invariants.py`

## Progress log

- 2026-12-20T08:50Z — Recon complete; Robolectric+Compose probe passed (1 test).
  Spec locked. Starting red/green implementation.
