# HANDOFF — lane/audio (Wave 5)

**Updated:** 2026-12-30T22:08:00Z (UTC)
**Branch:** `lane/audio` (local commits only; no push performed)
**Allowed paths:** `native/core/audio/` and this handoff only.

## Current topology (verified UTC)

- Local HEAD: `c52a10a` (`docs(audio): re-verify P0 #112 infra gate (no code change)`) on `lane/audio` (ahead of `origin/lane/audio@80a60a9` locally; no push).
- Open `lane:audio` issues: **#112** (P0-blocker, "P0: audio lane fails integration gate") — infra (Maven Central 429 during CI dep resolution), not a lane-code defect; no in-lane fix possible.
- No `wip/lane-audio-*` remote branches referenced by #112. No P1/P2 lane:audio issues open.
- W5 scope (D1–D44 + A33) complete/verified in tree; no new lane-code work needed.

## This checkpoint — recon + P0 #112 verification (2026-12-30T22:08:00Z UTC, no code change)

- **Recon:** read `HANDOFF_LANE_AUDIO.md`, `WHATS_NOT_BUILT.md`, `docs/native-port/INVARIANTS.md` (D1–D44), git log/stat, full `native/core/audio/` source+test inventory (22 main Kotlin files + 14 test classes + `yt_po_page_engine.js`), and open lane issues (`gh issue list --state open --label "lane:audio"` → only #112). No `wip/lane-audio-*` branches. No TODO/FIXME/NotImplementedError in `native/core/audio/src/main/`. Working tree clean.
- **Issue #112 (P0-blocker, infra):** root cause is Maven Central HTTP 429 during CI dependency resolution (build failed before JUnit ran; "no JUnit test cases found" is downstream). Not fixable inside allowed paths. Did **not** close (lane-branch rule). Posted factual evidence comment: https://github.com/ranigain2-web/experiment-workthrough-kotlinm--tsf-music/issues/112#issuecomment-8236157423.
- **Verification (this run, local `lane/audio@c52a10a`, no code changes):**
  - `cd native && ./gradlew :core:audio:testDebugUnitTest --quiet --console=plain` → EXIT 0. **119/119 passed, 0 failed, 0 skipped** (14 suites: AudioCancellationTest 22, AudioCinemaHapticsTest 4, AudioControllerTest 33, AudioGainVolumeTest 12, AudioMedia3EngineTest 2, AudioPrewarmTest 8, AudioQueueOptimizerTest 4, AudioQueuePersistenceTest 11, AudioServiceTest 8, AudioSingalongTest 3, AudioTimersTest 3, AudioVisualizerFftTest 4, HiddenPoWebViewHostTest 4, Media3CrossfadeCancelTest 1).
  - `python3 .github/scripts/verify_invariants.py` → **220/220 verified** (`A:47/47 · B:27/27 · C:50/50 · D:44/44 · E:12/12 · F:32/32 · G:8/8`), **1193/1193** JUnit passed, 0 failed, 0 skipped, 209 XML reports, Anti-Cheat PASS (0 stubs, 0 forbidden RNG).
  - Full `testDebugUnitTest assembleDebug` **not run this session** (no code change; same commit previously green per handoff; #112 demonstrates full-gate Maven 429 infra flake risk; would be redundant/confounding). Module + invariants gates are green.
- **Code changes:** none. No commit made.

## This checkpoint — P0 #112 infra-gate re-verification (2026-12-30T21:47:56Z UTC, no code change)

- **Recon:** read `HANDOFF_LANE_AUDIO.md`, `WHATS_NOT_BUILT.md`, `docs/native-port/INVARIANTS.md` (D1-D44 scope), git log, and lane audio source; no `wip/lane-audio-*` branches; no TODO/FIXME/NotImplementedError in `native/core/audio/src/main/`; working tree clean for lane-owned paths.
- **Open issue:** #112 (`P0-blocker`, `lane:audio`) only. Root cause is CI infra (Maven Central HTTP 429 during dependency resolution; "no JUnit test cases were found" was downstream of build failure). Not a lane-code defect and not fixable inside `native/core/audio/`. Existing evidence comment already present on #112.
- **Verification (this run, local `lane/audio@0c84c23`, no code changes):**
  - `cd native && ./gradlew :core:audio:testDebugUnitTest --quiet --console=plain` → EXIT 0.
  - `python3 .github/scripts/verify_invariants.py` → 220/220 verified, 1193/1193 JUnit passed, 0 failed, 0 skipped, Anti-Cheat PASS.
  - Full `testDebugUnitTest assembleDebug` not re-run (no code change; prior same-commit handoff already records a green full gate; avoids redundant infra-flake exposure).
- **Action:** no code change; no new issue comment needed (existing comment carries same-commit evidence). Did **not** close #112 (lane-branch rule; orchestrator/QA closes after verified merge on `native-kotlin-compose`).
- **Code changes:** none.

## This checkpoint — D30 flaky-test root-cause fix (no open issue)

- **Recon finding (real red baseline):** `:core:audio:testDebugUnitTest` initially failed
  (`119 tests completed, 1 failed`) at
  `AudioQueuePersistenceTest.D30_cancel_drops_in_flight_debounced_write_without_requeue()`
  (`expected: <false> but was: <true>` — cancelled in-flight write landed).
- **Root cause:** test race, not a D30 contract change. The test released `gate.complete()`
  immediately after `saver.cancel()`; `CompletableDeferred.await()` gate completion can win the
  dispatch race against job cancellation on `Dispatchers.Default`, so the simulated `setRaw`
  committed before cancellation was observed. `DebouncedQueueSaver.cancel()` is documented as
  cooperative (and already cancels in-flight jobs / bumps generation / drops pending).
- **Fix (red/green, in-lane):**
  - `native/core/audio/src/test/kotlin/com/tsf/music/core/audio/AudioQueuePersistenceTest.kt`:
    after `gate.await()` the fake `setRaw` now re-observes coroutine cancellation before
    committing the simulated write (`currentCoroutineContext()[Job].isActive` check). This
    preserves the assertion meaning (cancelled in-flight write must not land) while making the
    cooperative-cancellation contract deterministic.
  - `native/core/audio/src/main/kotlin/com/tsf/music/core/audio/QueuePersistence.kt`:
    `writeSnapshot` now skips writes when `snap.generation != generation` (defense-in-depth so a
    cancelled-generation snapshot cannot land in the window before mutex acquisition / before a
    cooperative suspension point). No behavior change for non-cancelled writes; flush still writes
    its own generation.
- **No new product-scope feature added** (no open lane-audio issues; W5 target slices already complete).

## Verified evidence (UTC, fresh this session)

- **Targeted repro (red):** `./gradlew :core:audio:testDebugUnitTest --tests "com.tsf.music.core.audio.AudioQueuePersistenceTest" --quiet --console=plain`
  → FAIL before fix (`D30_cancel_drops_in_flight_debounced_write_without_requeue`).
- **Targeted after fix (green):** same command → exit 0.
- **Module tests:** `cd native && ./gradlew :core:audio:testDebugUnitTest --quiet --console=plain`
  → exit 0; **119 passed / 119 total**, 0 failed, 0 skipped (`:core:audio`).
- **Full gate (final, once):** `cd native && ./gradlew testDebugUnitTest assembleDebug --no-daemon --quiet --console=plain`
  → exit 0 (BUILD SUCCESSFUL).
- **Invariant gate:** `python3 .github/scripts/verify_invariants.py` (repo root) → exit 0;
  **220/220** verified (`A:47/47 · B:27/27 · C:50/50 · D:44/44 · E:12/12 · F:32/32 · G:8/8`),
  **1193/1193** JUnit passed, 0 failed, 0 skipped, 209 XML reports, Anti-Cheat PASS (0 stubs, 0 forbidden RNG).
- **Scope check:** only `native/core/audio/src/main/kotlin/com/tsf/music/core/audio/QueuePersistence.kt`,
  `native/core/audio/src/test/kotlin/com/tsf/music/core/audio/AudioQueuePersistenceTest.kt`,
  and this handoff changed; no stubs/TODOs introduced; `CancellationException` remains propagated.

## Unresolved blockers / notes

- **Lane-owned blockers: none.** No open `lane:audio` issues.
- **Out-of-lane #85 wiring note (unchanged):** `native/app/src/main/kotlin/com/tsf/music/AppPlaybackEnv.kt`
  still only calls `store.setSmartVolume(on)`; audio lane already exposes immediate
  `setSmartVolume(on)` seams on `PlayerControllerCore`/`PlaybackServiceCore` and the next 1s
  tick picks up store-only changes. Calling the seam from app env for zero-tick immediacy
  requires an out-of-lane app change.
- **Publication:** local commits only; runner owns rebase/gate/publication.

## Next bounded task

1. **Runner/integration:** retry integration gate for `lane/audio` when Maven Central is reachable;
   verify on `native-kotlin-compose`, then close #112 with the verified merge SHA (do not close from lane branch).
2. **Lane-side:** idle unless a new `lane:audio` P0/P1/P2 issue or a real parity regression appears;
   fix in-lane with red/green TDD, module + full gates, and verifier before committing.
3. **Out-of-lane optional follow-up:** wire `AppPlaybackEnv.setSmartVolume` to the live audio
   controller/service seam for zero-tick toggle responsiveness in the app layer (app-owned).

## Previous checkpoint (2026-12-21, 327eead) — fixes (red/green TDD)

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
