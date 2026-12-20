# HANDOFF — lane/audio (Wave 5)

**Updated:** 2026-12-20T16:12:10Z (UTC)
**Branch:** `lane/audio` (local commits only; no push performed)
**Allowed paths:** `native/core/audio/` and this handoff only.

## Current topology (verified UTC)

- Local checkpoint base: `19dbee4` ("fix(audio): close TS parity gaps in next/seek and
  headless ReplayGain"), which is the previous integrated audio checkpoint.
- Local code commits created in this session:
  - `a2e0e6c` — `fix(audio): use mindbeat estimator for vibe queue ordering (D11 parity)`
  - `1e2da1e` — `fix(audio): serialize debounced queue saver and await in-flight writes (#32)`
  - This handoff update is a local docs child commit on top of `1e2da1e`.
- `origin/lane/audio` == `19dbee4` (does **not** yet contain the three local child commits;
  the runner rebases and publishes after its own gate — never push manually from the lane).
- `origin/native-kotlin-compose` == `c2495c4` (fetched this session). It contains `19dbee4` via
  `775c714 merge(audio): integrate verified lane`; `19dbee4` is an ancestor of
  `origin/native-kotlin-compose`. The new local commits are not rebased onto `c2495c4` yet;
  the runner performs that rebase after the worker exits.
- Open `lane:audio` issues: **none** (`gh issue list --state open --label "lane:audio"` = `[]`).
  - **#32** (`P1-bug`, saver flush/race) verified fixed and closed 2026-12-20T16:11:53Z.
  - **#35** (`P0-blocker`, audio lane integration gate) closed 2026-12-20T16:11:55Z as
    transient/out-of-lane after exact-candidate reproduction passed (details below).
  - Earlier audio issues (#3, #15, etc.) remain closed.

## Spec Lock (acceptance checklist)

- [x] P1 #32 fixed with real concurrency/flush durability in `QueuePersistence.kt`; red/green
  tests added; cancellation semantics defined and verified.
- [x] D11 parity gap fixed: `optimizeQueueByVibe` uses `estimateFeatures` for all energies
  (baked → prior → title/album rules), matching TS `mindbeat.featuresForTrack`; no fabricated
  `0.5` missing-energy fallback for unbaked tracks.
- [x] P0 #35 triaged: exact candidate fresh full gate + invariants pass; no audio test ran in
  the failed gate; root cause is a transient/out-of-lane flake (likely the observed
  `LrclibCacheTest` A19 flake); no out-of-lane file edited.
- [x] `:core:audio` green at **101/101** across 12 XML reports (0 failed/errors/skipped).
- [x] Full gate green with fresh `--rerun-tasks` (335 executed) and final incremental gate;
  APK `native/app/build/outputs/apk/debug/app-debug.apk` = `17,059,662` bytes.
- [x] `verify_invariants.py` exit 0: **208/220**, `A:47/47 · B:27/27 · C:50/50 · D:44/44 ·
  E:12/12 · F:27/32 · G:1/8`, **762/762** tests across 118 XML, `PASS (0 stubs, 0 forbidden RNG)`.
- [x] Only `native/core/audio/` + `HANDOFF_LANE_AUDIO.md` touched; no stubs/TODOs/forbidden RNG;
  every `CancellationException` rethrown; no silent catches.

## This checkpoint — fixes (red/green TDD)

### 1. D11 vibe-queue estimator parity (`a2e0e6c`)

`PlayerControllerCore.optimizeQueueByVibe` previously passed only `BakedAudioLookup.energy(t)`
values into `QueueOptimizerCore`, so unbaked tracks (and an unbaked seed) hit
`MISSING_ENERGY = 0.5`. TS `src/ai/mindbeat.ts` resolves energies through
`mindbeat.featuresForTrack` → `estimateFeatures({artist,title,album})`:

- **Fix:** every upcoming track and the seed track now supply
  `com.tsf.music.core.mindbeat.estimateFeatures(artist, title, album).energy` to
  `QueueOptimizerCore.optimize`. Baked rows still win through the estimator's priority chain;
  unbaked rows use prior/title/album rules. `applyTrackAudio` Smart Volume / ReplayGain remains
  baked-only (`BakedAudioLookup`), matching TS `bakedEnergyFor`/`bakedLoudnessFor`.
- **Tests added in `AudioControllerTest`:**
  - `D11_optimize_vibe_uses_estimator_features_for_unbaked_tracks` (red before fix: greedy
    order/count/largestStep/honest flag and UI queue now use title-rule energies, not 0.5).
  - `D11_optimize_vibe_prefers_baked_energy_over_title_rules` (synthetic `MapFeatureTable`
    baked energies 0.70/0.20/0.80 vs unbaked rule values .32/.35; asserts estimator values,
    order `["cur","p2","p4","p3","p1"]`, count 4, largestStep 0.45, honest=false).
  - Both reset the global feature table in `finally`.

### 2. P1 #32 — `DebouncedQueueSaver` flush/cancel durability (`1e2da1e`)

Root cause: timer callback cleared `handle`/`pending` then launched `QueuePersistenceCore.save`
asynchronously, so `flush()` could return before the fired write completed; plain `pending`/
`handle` fields raced across caller, `tsf-queue-persist` executor and coroutine threads.

- **Fix (`QueuePersistence.kt`):**
  - One private `lock` confines `handle`, `pending`, `inFlight`, `seq`, `generation` across
    `save()`, timer callbacks (`onTimerFired`) and completion callbacks. Timer arming uses a
    unique token (`ArmedTimer`) so a `save()` racing with timer fire always arms a fresh fuse
    and the newest snapshot wins.
  - Every write is tracked as a `Job` in `inFlight` and records a monotonic snapshot `seq`;
    `writeMutex` serializes writes and `snap.seq <= lastWrittenSeq` skips stale snapshots so
    an old snapshot can never overwrite a newer one.
  - `flush()` clears the fuse, takes `pending`, awaits all in-flight writes, writes its pending
    snapshot via a tracked child job, and awaits in-flight work again before returning.
    Cancellation rethrows and re-queues only a same-generation snapshot when no newer pending
    exists; non-cancellation errors log via `AudioLog.warn`.
  - `cancel()` bumps the generation, clears fuse/pending, cooperatively cancels in-flight
    writes, suppresses requeue and leaves the saver reusable for later saves.
- **Tests added in `AudioQueuePersistenceTest`:**
  - `D30_flush_awaits_already_fired_debounced_write` (write latched on `deps.setRaw`; flush
    must not return until released).
  - `D30_concurrent_flush_awaits_in_flight_flush_write` (second flush waits for first flush's
    latched write).
  - `D30_save_during_in_flight_debounced_write_is_not_dropped` (save during in-flight fired
    write arms a new fuse, serializes behind the first write, persists newest queue/activeId).
  - `D30_cancel_drops_in_flight_debounced_write_without_requeue` (cancel cancels latched write,
    no requeue, saver still works afterwards).

### 3. P0 #35 triage — no lane defect; transient/out-of-lane flake

- Failed gate merged base `9a8ba85` + `origin/lane/audio` `19dbee4`. Its telemetry
  (`359 passed / 360 total`, 64 XML, `D:0/44`, `C:49/50`) shows only seven modules completed:
  `app`, `database`, `designsystem`, `model`, `mindbeat`, `network`, `testing`.
  `:core:audio`, `:core:search`, `:feature:core`, `:feature:ai` were skipped, so audio tests did
  not run in that gate. The issue tail contained only Gradle internal stack lines, no test name.
- **Exact-candidate reproduction** in clean detached worktree (`9a8ba85` merged with
  `origin/lane/audio` `19dbee4`):
  - `./gradlew testDebugUnitTest assembleDebug --no-daemon --stacktrace` → **BUILD SUCCESSFUL
    in 2m 41s**, 335 actionable tasks: **335 executed**, `EXIT=0`, **792/792** tests passed
    (0 failed/skipped across 120 XML). Log: `/tmp/opencode/p0-candidate-fresh.log`.
  - `verify_invariants.py` → exit 0, **208/220**, **792/792** across 120 XML, `PASS`.
    Log: `/tmp/opencode/p0-candidate-invariants.log`.
- Earlier in this session a full gate hit a flaky out-of-lane network test:
  `LrclibCacheTest > A19: concurrent identical lookups share one in-flight fetch and clear the
  slot` failed at `LrclibCacheTest.kt:281`, then passed on re-runs. `core/network` is outside
  this lane's allowed paths and was not edited. `origin/native-kotlin-compose` later integrated
  `19dbee4` via `775c714`. No lane-owned P0 remains.

## Prior checkpoints (in tree, verified)

- **`19dbee4` (previous checkpoint):** fixed `PlayerControllerCore.next()` pending-skip
  evidence/fallthrough and `seek()` zero-origin evidence on failed position reads; fixed
  headless `PlaybackServiceCore.applyHeadlessTrack()` to apply per-track ReplayGain (not
  album-mode); added controller/service/cancellation tests (85 → 95 audio tests).
- **Wave 5 implementation:** Android `:core:audio` library with Media3 1.9.4 dual-ExoPlayer
  engine (`Media3AudioEngine.kt`), `MediaSessionService`-delegating service core
  (`PlaybackServiceCore.kt`), controller core (`PlayerControllerCore.kt`), DSP gain+limiter +
  2048-point FFT visualizer (`DspAudioProcessors.kt`), offline downloads + stale-URL
  `ResolvingDataSource` (`AudioStorageAndDownloads.kt`), queue persistence (`QueuePersistence.kt`),
  prewarm/rescue/timers/karaoke/cinema/haptics/ownership/spread-shuffle pure cores, and A33
  hidden 1×1 WebView PO-token host (`HiddenPoWebViewHost.kt` + `yt_po_page_engine.js`).
- **Earlier fixes:** P0 #3 JS bridge silent catch replaced with real `reportBridgeError(...)`
  reporter; cancellation hardening across audio catches; build wiring for Kotlin serialization;
  coherent `VolumeBus` split / Smart Volume lift; dual-player crossfade; per-player DSP
  processors; engine session forwarding; rate reapplication after reset; headless heartbeat/
  pre-skip fixes; sleep-timer/FFT/PO host fixes; optimistic-plant 8000 ms TTL timer.
- **Retained audit decisions:** non-YT `buildPlayable` keeps download/localUri → prewarmed URL
  → row `streamUrl` → fresh resolve per frozen invariant D5; foreground controller album-mode
  ReplayGain remains intact for TS parity.

## Verified evidence (UTC, fresh this session)

- **P1 #32 red (old `QueuePersistence.kt`, new tests):**
  `/tmp/opencode/audio-p1-red-final.log` → `9 tests completed, 4 failed`:
  `D30_flush_awaits_already_fired_debounced_write` (failed),
  `D30_concurrent_flush_awaits_in_flight_flush_write` (failed),
  `D30_save_during_in_flight_debounced_write_is_not_dropped` (failed),
  `D30_cancel_drops_in_flight_debounced_write_without_requeue` (failed).
- **D11 green:** `/tmp/opencode/audio-d11-green.log` (first green after fix);
  `/tmp/opencode/audio-module-final.log` (97-test intermediate module run).
- **Final `:core:audio` green (after final cleanup):**
  `cd native && ./gradlew :core:audio:testDebugUnitTest --no-daemon --stacktrace` →
  **BUILD SUCCESSFUL in 22s**, `EXIT=0`; **101 passed / 101 total** across 12 XML reports
  (0 failed/errors/skipped): `AudioControllerTest 26`, `AudioCancellationTest 22`,
  `AudioGainVolumeTest 11`, `AudioQueuePersistenceTest 9`, `AudioServiceTest 6`,
  `AudioPrewarmTest 5`, `AudioCinemaHapticsTest 4`, `AudioQueueOptimizerTest 4`,
  `AudioVisualizerFftTest 4`, `HiddenPoWebViewHostTest 4`, `AudioSingalongTest 3`,
  `AudioTimersTest 3`. Log: `/tmp/opencode/audio-module-final3.log`.
- **Full fresh gate (`--rerun-tasks`) for #32 implementation:**
  `cd native && ./gradlew testDebugUnitTest assembleDebug --no-daemon --stacktrace --rerun-tasks`
  → **BUILD SUCCESSFUL in 2m 11s**, `EXIT=0`, 335 actionable tasks: **335 executed**;
  **762 passed / 762 total** across 118 XML reports; APK
  `native/app/build/outputs/apk/debug/app-debug.apk` = `17,059,662` bytes.
  Log: `/tmp/opencode/audio-full-rerun.log`.
- **Final full gate after no-behavior cleanup (`ownJob` tracking):**
  `cd native && ./gradlew testDebugUnitTest assembleDebug --no-daemon --stacktrace` →
  **BUILD SUCCESSFUL in 13s**, `EXIT=0`; 335 actionable tasks: 3 executed, 332 up-to-date.
  Log: `/tmp/opencode/audio-full-final3.log`.
- **Invariant gate (final):** `python3 .github/scripts/verify_invariants.py` → **exit 0**;
  **208/220** (`A:47/47 · B:27/27 · C:50/50 · D:44/44 · E:12/12 · F:27/32 · G:1/8`);
  **762 passed / 762 total** across 118 XML reports, 0 failed/skipped; `PASS (0 stubs, 0
  forbidden RNG)`. Log: `/tmp/opencode/audio-verify-invariants-final3.log`.
- **P0 #35 candidate reproduction:** `/tmp/opencode/p0-candidate-fresh.log` (2m 41s, 335 tasks
  executed, 792/792 tests across 120 XML, exit 0) and
  `/tmp/opencode/p0-candidate-invariants.log` (208/220, 792/792, exit 0). Temporary detached
  worktree was removed after evidence capture.

## Unresolved blockers

- **Lane-owned blockers: none.** No open `lane:audio` issues; #32 and #35 closed with verified
  evidence above. No pending code change inside `native/core/audio/`.
- **Out-of-lane / shared gaps (do not edit from this lane):** verifier is **208/220** with
  `REVERTED_IDS = {"G8"}`; F:27/32 and G:1/8 belong to other lanes. The observed flaky
  `LrclibCacheTest` A19 is in `:core:network` (out of lane, unchanged). `origin/lane/audio`
  publication of local commits is runner-owned; never push/rebase/rewind from the lane.
- **Publication nuance:** the runner fetches `origin/native-kotlin-compose`, rebases local
  `lane/audio` commits onto it, re-runs full gates and pushes `lane/audio` with lease. Local
  commits `a2e0e6c` + `1e2da1e` + this handoff commit sit on `19dbee4` until that happens.

## Next bounded task

1. **Lane-side:** idle unless a new `lane:audio` issue or confirmed parity regression appears;
   fix in-lane with red/green TDD and rerun module + full gates + verifier before committing.
2. **Runner/shared (outside lane):** rebase/publish `lane/audio` checkpoints `a2e0e6c` and
   `1e2da1e` onto `origin/native-kotlin-compose` (`c2495c4`), integrate via the normal gate, and
   address remaining F/G/G8 and flaky `:core:network` A19 gaps in their owning lanes.
