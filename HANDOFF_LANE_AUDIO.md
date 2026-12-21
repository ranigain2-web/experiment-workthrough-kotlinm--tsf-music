# HANDOFF — lane/audio (Wave 5)

**Updated:** 2026-12-21T15:38:49Z (UTC)
**Branch:** `lane/audio` (local commits only; no push performed)
**Allowed paths:** `native/core/audio/` and this handoff only.

## Current topology (verified UTC)

- Local checkpoint base: `c6c99aa` (`ci(apk): run the invariant gate from the repo root`);
  working tree was clean at session start.
- Local code commit created this session:
  - `327eead` — `fix(audio): crossfade cancel volume, live smart volume, rescue lock, queue notifications`
    - fixes #84 (P1), #85 (P1), #63 (P2), #62 (P2) with red/green regression tests.
- This handoff update is a local docs child commit on top of `327eead`.
- Open `lane:audio` issues addressed on this checkpoint (commented
  `Fixed on lane/audio @ 327eead; ready for integration`; left open for the runner/integration flow):
  - **#84** (`P1-bug`, D20 crossfade cancel restores active volume)
  - **#85** (`P1-bug`, D24 live Smart Volume toggle)
  - **#63** (`P2-gap`, SaavnRescueCore thread-safe negative cache)
  - **#62** (`P2-gap`, PlayerControllerCore queue/active notifications)
- No P0 or WIP recovery branches were open for `lane:audio`.
- **2026-12-21T15:38:49Z continuation check:** GitHub issue queue showed only #63/#62 open,
  both already fixed in `327eead` with "Fixed on lane/audio @ 327eead; ready for integration"
  comments; #84/#85 are closed. No new code changes this session — reconfirmed the tree green:
  `:core:audio:testDebugUnitTest` exit 0; full `testDebugUnitTest assembleDebug --no-daemon`
  exit 0; `verify_invariants.py` 220/220 verified invariants (A:47 B:27 C:50 D:44 E:12 F:32 G:8),
  1078/1078 JUnit passed, 0 stubs / 0 forbidden RNG.

## This checkpoint — fixes (red/green TDD)

### 1. P1 #84 — crossfade cancel restores active base gain (D20)

- Root cause: `Media3AudioEngine.cancelCrossfade()` reset `standbyPlayer` / flags but never
  re-applied active stream volume; `updateCrossfade()` early-returns when setting becomes 0
  or remaining > fade, leaving active player attenuated at equal-power gain.
- **Fix (`Media3AudioEngine.kt`):** `cancelCrossfade()` now calls `applyCurrentVolumes()` in
  both active and inactive branches. When not ramping, active volume returns to base output
  gain while standby is forced to `0`; higher-precedence bus fades (sleep/focus) and Smart
  Volume ≤1 factors remain honored through `baseNonCrossfadeGain`.
- **Tests (`AudioMedia3EngineTest.kt`, Robolectric):**
  - `D20_canceling_crossfade_on_setting_zero_restores_active_base_volume` — red before fix
    (active stayed `0.70710678f`), green after (`1.0f`, standby `0f`/stopped/empty).
  - `D20_backjump_canceling_crossfade_restores_base_keeping_higher_bus_fade` — red before fix
    (expected `0.5`, observed `0.35355338`), green after (restores `0.5`, not blindly `1.0`).

### 2. P1 #85 — live Smart Volume toggle (D24)

- Root cause: production UI toggle only wrote the persisted store; no live path re-applied
  `VolumeBus` smart multiplier until the next track transition.
- **Fix (`GainAndVolume.kt`, `PlayerControllerCore.kt`, `PlaybackServiceCore.kt`):**
  - Added `SmartVolumeCore.Engine.syncActive(on, energy)` to apply an already-persisted
    setting without double-writing the store.
  - Added `PlayerControllerCore.setSmartVolume(on)` and `PlaybackServiceCore.setSmartVolume(on)`
    seams: OFF sets `VolumeBus` multiplier to exactly `1.0` immediately; ON re-applies the
    active track's energy curve immediately; neither touches device volume.
  - Controller `updateProgress` and service `onTick` also detect external store-only changes
    (the current `AppPlaybackEnv` write path) and re-apply the multiplier on the next 1s tick.
    Service sync uses the active track energy so foreground provider-owned curves are never
    clobbered.
- **Tests (`AudioControllerTest.kt`, `AudioServiceTest.kt`):**
  - `D24_smart_volume_toggle_reapplies_live_multiplier_and_writer` — asserts store-only OFF on
    progress tick and direct seam OFF/ON apply `1.0` / `0.82` immediately and update writer.
  - `D24_headless_service_picks_up_smart_volume_toggle_on_tick` — headless tick observes
    store-only OFF and seam OFF/ON, asserting multiplier and writer.
  - `D24_foreground_service_tick_preserves_provider_smart_volume_curve` — verifies service
    tick does not clobber foreground provider curve and both directions update live.

### 3. P2 #63 — `SaavnRescueCore.failedIds` synchronization

- Root cause: plain `LinkedHashSet` mutated concurrently by parallel prewarm jobs and
  controller coroutines (`contains/add/eviction/failedCount/resetForTests`).
- **Fix (`SaavnRescueCore.kt`):** private lock + synchronized helpers (`isFailed`,
  `rememberFailure` with FIFO cap loop, `failedCount`, `resetForTests`); network fetch stays
  outside the lock; `CancellationException` still propagates and is never negative-cached.
- **Test (`AudioPrewarmTest.kt`):**
  - `D43_saavn_rescue_parallel_resolvers_are_thread_safe_and_capped` — 8 parallel workers ×
    80 failing distinct ids (`Dispatchers.Default`, fetch yields) over cap 200; asserts no
    exception and exact cap, plus deterministic FIFO eviction of oldest five and newest cached.
    Confirmed red against old `SaavnRescueCore.kt` (failed), green with lock fix.

### 4. P2 #62 — queue/active change notifications on shuffle/next/prev/auto-advance

- Root cause: `deps.onQueueChanged` missed `setShuffle`, plain/recommended `next`, `prev`,
  and `handleActiveTrackChange` active changes.
- **Fix (`PlayerControllerCore.kt`):**
  - Centralized notification in `notifyQueueChanged(queue, activeId)` (logs non-cancellation
    callback errors, rethrows `CancellationException`).
  - Wired after `setShuffle` UI queue update, both `next()` skip branches, `prev()` after a
    successful `skipToPrevious` (now also calls `refreshQueue`), and
    `handleActiveTrackChange` when active id changes. Existing queue mutation paths now use
    the helper too.
- **Tests (`AudioControllerTest.kt`):**
  - `P2_setShuffle_notifies_new_queue_order_and_active`
  - `P2_next_notifies_on_plain_and_recommended_skip_branches`
  - `P2_prev_refreshes_ui_and_notifies_previous_active`
  - `P2_handleActiveTrackChange_notifies_only_when_active_id_changes`

## Verified evidence (UTC, fresh this session)

- **Module tests:** `cd native && ./gradlew :core:audio:testDebugUnitTest --quiet --console=plain`
  → exit 0; **117 passed / 117 total** across 13 `:core:audio` XML reports
  (0 failed/errors/skipped).
- **Full gate (final):** `cd native && ./gradlew testDebugUnitTest assembleDebug --no-daemon
  --quiet --console=plain` → exit 0 (BUILD SUCCESSFUL, no failure output);
  app debug/release XML each **84/84** passed; `:core:audio` **117/117** passed.
  - Note: an earlier full-gate attempt hit `AppPlaybackFeedbackTest` timeout because an
    added `refreshQueue()` inside `handleActiveTrackChange` dispatched Media3 main-looper
    getters from the container background scope while Robolectric main looper was not idling.
    That unnecessary refresh was removed (notification now uses the already-mirrored
    `_ui.value.queue`); targeted app test and full gate then passed.
- **Invariant gate:** `python3 .github/scripts/verify_invariants.py` (from repo root) → exit 0;
  **220/220** verified invariants (`A:47/47 · B:27/27 · C:50/50 · D:44/44 · E:12/12 · F:32/32 · G:8/8`),
  **1078/1078** JUnit suite passed across 174 XML reports, **PASS (0 stubs, 0 forbidden RNG)**.
- **Scope check:** only `native/core/audio/` files plus this handoff touched; no stubs/TODOs
  introduced; every catch rethrows `CancellationException`; no out-of-lane edits.

## Unresolved blockers / notes

- **Lane-owned blockers: none.** All four open lane issues #84/#85/#63/#62 are fixed in
  `327eead` with tests and issue comments posted; issue closure/merge is runner-owned.
- **Out-of-lane #85 wiring note (do not edit from this lane):**
  `native/app/src/main/kotlin/com/tsf/music/AppPlaybackEnv.kt:204-208` still only calls
  `store.setSmartVolume(on)`. Audio lane now applies that persisted change on the next 1s
  service/controller tick and exposes immediate `setSmartVolume(on)` seams on
  `PlayerControllerCore`/`PlaybackServiceCore`; calling the seam from the app env for zero-tick
  immediacy requires an out-of-lane app change.
- **Publication:** local commit `327eead` + this handoff commit are unpushed; runner owns
  rebase/gate/publication.

## Next bounded task

1. **Runner/integration:** integrate `327eead` on `lane/audio`, verify gates, close #84/#85/#63/#62.
2. **Lane-side:** idle unless new `lane:audio` issues or parity regressions appear; fix in-lane
   with red/green TDD, module + full gates, and verifier before committing.
3. **Out-of-lane optional follow-up:** wire `AppPlaybackEnv.setSmartVolume` to the live audio
   controller/service seam for zero-tick toggle responsiveness in the app layer.

## Prior checkpoints (in tree, verified)

- `19dbee4`: D11 vibe-queue estimator parity, `DebouncedQueueSaver` flush/cancel durability (#32),
  `PlayerControllerCore.next()` pending-skip fallthrough and `seek()` zero-origin evidence,
  headless per-track ReplayGain; P0 #35 triaged as transient out-of-lane flake.
- Wave 5 implementation: Android `:core:audio` library with Media3 1.9.4 dual-ExoPlayer engine,
  headless `PlaybackServiceCore`, `PlayerControllerCore`, DSP gain/limiter + FFT visualizer,
  downloads/stale-URL resolver, queue persistence, prewarm/rescue/timers/karaoke/cinema/haptics/
  ownership/spread-shuffle pure cores, hidden 1×1 WebView PO-token host.
- Earlier fixes: JS bridge error reporting, cancellation hardening, VolumeBus split / Smart
  Volume lift, crossfade engine, DSP processors, session forwarding, rate reapplication, timers,
  optimistic-plant TTL.
