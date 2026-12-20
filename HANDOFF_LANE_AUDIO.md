# HANDOFF — lane/audio (Wave 5)

**Updated:** 2026-12-20T13:31:18Z (UTC)
**Branch:** `lane/audio` (local checkpoints only; no lane code pushed)
**Allowed paths:** `native/core/audio/` and this handoff only.

## Spec Lock (acceptance checklist)

- [x] Recover WIP `wip/lane-audio-50604875301` in-lane files (no verified work rewritten).
- [x] P0 #3 root cause fixed: `NO_SILENT_CATCH` at `HiddenPoWebViewHost.kt:323` (JS shim).
- [x] D1–D44 each backed by a named, passing JUnit lock test in `:core:audio`.
- [x] A33 hidden WebView host implemented + tested (verifier still excludes the ID — see blockers).
- [x] `./gradlew testDebugUnitTest assembleDebug` green; `verify_invariants.py` exit 0.
- [x] P0 #15 (add/add merge conflict) root cause gone: `lane/audio` tip `5029b0b` is a clean
  fast-forward of `native-kotlin-compose` (`abc6ef4`), proven by an isolated real merge (0 conflicts).
- [ ] Verifier counts A33 (requires factory-side removal from `REVERTED_IDS` — outside lane ownership).
- [ ] Runner integrates the **full** lane tip `5029b0b` into `native-kotlin-compose` — see the
  integration-gap note below (outside lane ownership; no push/merge performed here).

## Completed / in tree

- **WIP recovery (FIRST action):** checked out only `native/core/audio/**` + this handoff from
  `origin/wip/lane-audio-50604875301`. Out-of-lane WIP edits (`.github/*`, `WHATS_NOT_BUILT.md`,
  `native/core/mindbeat/**`) were deliberately NOT merged.
- **Wave 5 implementation (recovered):** Android library `:core:audio` with Media3 1.9.4 dual-ExoPlayer
  engine (`Media3AudioEngine.kt`), `MediaSessionService`-delegating service core (`PlaybackServiceCore.kt`),
  controller core (`PlayerControllerCore.kt`), real `BaseAudioProcessor` DSP gain+limiter and 2048-point
  FFT/24-band visualizer tap (`DspAudioProcessors.kt`), offline downloads + `ResolvingDataSource`
  stale-URL rewrite (`AudioStorageAndDownloads.kt`), queue persistence (`QueuePersistence.kt`),
  prewarm/rescue/timers/karaoke/cinema/haptics/ownership/spread-shuffle pure cores, and the A33 hidden
  1×1 WebView PO-token host (`HiddenPoWebViewHost.kt` + `yt_po_page_engine.js` asset).
- **Root-cause fix (P0 #3):** the JS bridge shim's `catch (e) {}` was rewritten to call a real
  `@JavascriptInterface reportBridgeError(...)` reporter on the native side; the exact file/line named
  by the verifier is repaired. The asset's `send()` helper also routes a failed post to
  `AndroidPoBridge.reportBridgeError(String(e))`, so no silent catch remains in `.kt` or `.js`.
- **Cancellation propagation hardening:** explicit `catch (CancellationException) { throw ... }` guards
  now precede every `catch (Throwable)` in `:core:audio` (94 guards across controller, service, prewarm,
  persistence, SAAVN rescue, timers/rate, A33 host and Media3 engine); the remaining `onMainSuspend`
  catch already forwards the exception via `CancellationException`-preserving continuation. Cancellation
  no longer latches transient state: `playQueue` clears `optimistic`, `notifAsked` resets so the next
  non-cancelled call retries, `initHeadless` only sets `headlessInitialized` after all steps succeed,
  `PlaybackRateCore.initPlaybackRate` only sets `booted` after the read/apply completes, and
  `DebouncedQueueSaver` preserves the pending burst when `flush`/debounced save is cancelled.
- **Build wiring fix:** added `alias(libs.plugins.kotlin.serialization)` to
  `native/core/audio/build.gradle.kts` — without it, `PersistedQueue` serialization throws at runtime
  (D29/D30/D31 were not genuinely working). Removed the empty `AudioModule.kt` placeholder.
- **New lock tests (11 classes, 53 tests):** `AudioTestFixtures`, `AudioGainVolumeTest` (D20–D26),
  `AudioVisualizerFftTest` (D27/D28), `AudioQueuePersistenceTest` (D29–D31), `AudioPrewarmTest`
  (D32–D34/D43), `AudioTimersTest` (D35–D37), `AudioSingalongTest` (D38), `AudioCinemaHapticsTest`
  (D39–D42), `AudioQueueOptimizerTest` (D11/D12/D15/D44), `AudioControllerTest` (D1–D10/D13/D14),
  `AudioServiceTest` (D16–D19), `HiddenPoWebViewHostTest` (A33, Robolectric). Real shipped logic and
  injected deterministic seams only — no mocked shipped assertions, no vacuous checks.
- **Cancellation lock tests (additional class, 17 tests):** `AudioCancellationTest` proves cancellation
  propagation and retryable/unlatched state across controller `playQueue`/`ensureSetup`/`boot`/
  notification ask/smart-shuffle/background launch, service `onPlaybackError`/`onQueueEnded`/
  `initHeadless`/`onTick`, prewarm deferred, SAAVN rescue, queue save/load, debounced saver flush,
  focus phase/haptic, and playback-rate boot. All 17 failed red before the fix and pass after.

## Post-Wave-5 parity hardening (TDD, this checkpoint)

Adversarial audit against the shipped TS sources found and fixed these real parity/root-cause gaps,
each locked by a failing-then-passing test:

- **Volume Bus split + Smart Volume lift (D25/D26):** `VolumeBus` now exposes a coherent
  `stream × dsp == effective` split (`currentStreamGainFactor`, `currentDspGainFactor`), so the
  `>1.05×` Smart Volume lift is no longer lost when stream volume clamps to 1.0. Recompute dedups on
  the split too (split-only changes still reach DSP). `GainLimiterAudioProcessor` reads the DSP share.
  The dual-player crossfade uses `VolumeBus.crossfadeStreamGains(base, p)` from the non-crossfade
  base, so the incoming track is never dropped at the `cos → 0` tail and higher-precedence sleep/focus
  fades still attenuate both players.
- **Dual-player safety (D20/D21/D26):** each `ExoPlayer` now gets its own
  `GainLimiterAudioProcessor`/`FftVisualizerAudioProcessor` (no shared stateful/thread-unsafe
  `BaseAudioProcessor` during crossfade). `EngineSessionPlayer` overrides every `ForwardingPlayer`
  method (verified against Media3 1.9.4 bytecode) to resolve the live active slot after handoff,
  including playlist mutations, windows/timeline, audio/video/device controls and metadata.
- **Playback-rate restore (D37):** `Media3AudioEngine.reset()` restores 1.0× like `TrackPlayer.reset()`;
  `PlayerControllerCore.startEngine()` re-applies the persisted, snapped rate after `play()` (TS
  `reapplyPlaybackRate` parity).
- **Headless service parity (D16/D17):** `onTick` feeds `bridge.heartbeat(positionMs)` on every 1s
  tick (the ledger owns the 10s batching), not a local synthetic counter; `remoteNext` seeds
  `lastTrackId` with the pre-skip active track before skipping (TS `RemoteNext` parity).
- **Cancellation / lifecycle cleanup (D29, D35, D37, D28, A33):** `createQueueSaver` removes fired
  futures from its map under the schedule lock; `SleepTimerCore.fire` clears timer latch/fade/state and
  notifies in `finally` while still propagating `CancellationException`; `FftVisualizerAudioProcessor`
  keeps a sliding 2048-sample ring so frames inside the ~30fps interval are deferred rather than
  dropped (passthrough remains bit-exact); `isAllowedPoOrigin` rejects non-default ports and accepts
  normalized `:443`.
- **New lock tests (7 added; 70 → 77 in `:core:audio`):** split/DSP/crossfade gain invariants in
  `AudioGainVolumeTest`, rate reapply in `AudioControllerTest`, per-tick heartbeat + pre-skip
  `lastTrackId` in `AudioServiceTest`, FFT window coalescing in `AudioVisualizerFftTest`, sleep-timer
  cancellation cleanup in `AudioCancellationTest`, plus PO port assertions in
  `HiddenPoWebViewHostTest`.

## Adversarial audit completion + optimistic-plant TTL (TDD, this checkpoint)

Finished the Wave 5 parity audit against the shipped TS sources and closed the one remaining
confirmed gap:

- **Optimistic stale timer (D41 instant-tap plant, TS `staleTimer` 8000ms):** `AudioTuning.OPTIMISTIC_PLANT_TTL_MS`
  was previously unused and `PlayerControllerCore.playQueue` left `optimistic` set until engine
  success/failure with no TTL reset. Added injectable `setTimer`/`clearTimer` seams to `ControllerDeps`
  backed by a shared daemon `DefaultControllerTimer`. `playQueue` now:
  - plants/timer only when the planted row id is non-empty (TS `if (planted?.id)`);
  - cancels any prior plant timer before re-planting;
  - clears `optimistic` after `OPTIMISTIC_PLANT_TTL_MS` only if the optimistic id still matches
    (plus a generation guard so superseded/cancelled callbacks cannot clear a newer plant);
  - cancels the timer on queue-start success (`startEngine`), on `CancellationException`, and on
    caught setup/runtime failure;
  - clears the plant but intentionally leaves the id-guarded timer armed on early honest-failure
    returns (TS `staleTimer` nuance; callback is then a harmless no-op).
- **Audit findings deliberately retained (no code change):**
  - Non-YT `buildPlayable` ladder keeps download/localUri → prewarmed URL → row `streamUrl` → fresh
    resolve because it matches frozen invariant D5 (`INVARIANTS.md`); TS code truth omits the explicit
    non-YT `streamUrl` rung, so the frozen lane contract wins rather than silently diverging.
  - Crossfade ramp reset on queue start is already covered by `Media3AudioEngine.reset()` /
    `skipToMain()` clearing `VolumeBus`'s `crossfade` factor and `PlaybackServiceCore.onTick` resetting
    `CrossfadeCore.Engine` on active-id change/back-jump/queue end; no cross-component seam added.
- **New lock tests (6 added; 77 → 83 in `:core:audio`):** 5 in `AudioControllerTest` (8000ms TTL fire,
  replant cancel + stale-callback id guard, success cancel, setup-failure cancel, blank-id no-plant)
  and 1 in `AudioCancellationTest` (cancellation cancels the TTL timer). All 6 failed red first
  (`83 tests completed, 6 failed`), then passed after the fix.

## P0 #15 (lane/audio add/add merge conflict) — verified this run

Issue #15 was open at the start of this run. Its 19 conflicting paths were exactly the files
touched by the three post-Wave-5 audio commits, i.e. a branch-topology divergence, not a code
regression. The runner closed it as COMPLETED at `2026-12-20T13:27:58Z`; no open `lane:audio`
issues remain (`gh issue list --state open --label "lane:audio"` → `[]`).

Lane-side root-cause proof (no push, no merge into a named branch):

- `git merge-tree --write-tree native-kotlin-compose lane/audio` → exit `0`, conflict-free tree
  `655dfc75b7eb057b0c538e9d83f0b8b52adafe3f`.
- `git worktree add --detach /tmp/opencode/merge-verify native-kotlin-compose &&
  git merge --no-edit lane/audio` → `Updating abc6ef4..5029b0b`, `Fast-forward`, `MERGE_EXIT=0`,
  `git diff --name-only --diff-filter=U` empty, result HEAD `5029b0b4d4bfd41bbedbd82dac61180171468046`.
- `git merge-base --is-ancestor native-kotlin-compose lane/audio` → exit `0`.

All 1,657 insertions across the 19 files are preserved as a clean delta on top of the integration
HEAD — no verified slice rewritten. Fixing commit: `5029b0b4d4bfd41bbedbd82dac61180171468046`.

**Integration gap (verified, runner-owned — do not fix from this lane):** the runner's closing
comment says it resolved #15 by cherry-picking `f0fd07d` (= `6875f03`) and `9d1d704` (= `619bfc7`)
onto `native-kotlin-compose` and reports `:core:audio 77 tests`. As of this run (`13:31Z`,
after `git fetch origin native-kotlin-compose`):

- `origin/native-kotlin-compose` HEAD is still `abc6ef4`; **none** of the three post-Wave-5
  commits (`6875f03`, `619bfc7`, `5029b0b`) are on that ref.
- `f0fd07d` and `9d1d704` are on **no** fetched ref (`git branch -a --contains` empty for both).
- The `5029b0b` optimistic-plant TTL fix is absent upstream: `0` `OPTIMISTIC_PLANT_TTL_MS`/
  `clearOptimisticTimer` markers vs `7` on `lane/audio`; `0` TTL/staleTimer test markers vs `5`.
  The runner's `77` audio tests match commits 1+2 only; the full lane tip has `83`.

Correct resolution: fast-forward `native-kotlin-compose` to the **full** `lane/audio` tip
`5029b0b` (clean, proven above), rather than cherry-picking a subset. Publication remains the
runner's responsibility; this lane performed no push or branch merge.

## Build / test status (exact)

- `cd native && ./gradlew :core:audio:testDebugUnitTest --no-daemon` (red TDD run:
  `83 tests completed, 6 failed`) → fixed run **BUILD SUCCESSFUL** in 26s; **83 passed / 83 total**
  across 12 XML reports, 0 failed, 0 errors, 0 skipped (`AudioControllerTest` 18,
  `AudioCancellationTest` 19; other 10 reports unchanged).
- `cd native && ./gradlew testDebugUnitTest assembleDebug --no-daemon --stacktrace` → **BUILD
  SUCCESSFUL** in 12s (329 actionable tasks: 3 executed, 326 up-to-date; `:core:audio:bundleDebugAar`,
  `:core:audio:assembleDebug`, `:app:assembleDebug` complete; debug APK present at
  `native/app/build/outputs/apk/debug/app-debug.apk`; no warnings emitted for `:core:audio`).
- `python3 .github/scripts/verify_invariants.py` → **exit 0**; `PASS (0 stubs, 0 forbidden RNG)`;
  **176 / 220** verified (`A:46/47 · B:27/27 · C:39/50 · D:44/44 · E:12/12 · F:7/32 · G:1/8`);
  **414 passed / 414 total** across 72 XML reports, 0 failed, 0 skipped.

**Re-verified this run (2026-12-20T13:31Z, on `lane/audio` @ `5029b0b`):**

- `cd native && ./gradlew :core:audio:testDebugUnitTest assembleDebug --no-daemon --stacktrace`
  → **BUILD SUCCESSFUL in 1m 50s**, `GRADLE_EXIT=0`, 243 tasks executed; `:core:audio` **83/83**
  tests across 12 XML reports, 0 failed, 0 skipped (`AudioCancellationTest` 19,
  `AudioControllerTest` 18, `AudioGainVolumeTest` 11, `AudioPrewarmTest` 5,
  `AudioQueuePersistenceTest` 5, `AudioServiceTest` 5, `AudioCinemaHapticsTest` 4,
  `AudioQueueOptimizerTest` 4, `AudioVisualizerFftTest` 4, `AudioSingalongTest` 3,
  `AudioTimersTest` 3, `HiddenPoWebViewHostTest` 2); `:core:audio:assembleDebug` +
  `:app:assembleDebug` complete.
- `cd native && ./gradlew testDebugUnitTest --no-daemon --stacktrace` → **BUILD SUCCESSFUL in
  1m 38s**, `FULL_GRADLE_EXIT=0` (221 tasks: 89 executed, 132 up-to-date).
- `python3 .github/scripts/verify_invariants.py` → **exit 0**; `PASS (0 stubs, 0 forbidden RNG)`;
  **199 / 220** verified (`A:46/47 · B:27/27 · C:48/50 · D:44/44 · E:12/12 · F:21/32 · G:1/8`);
  **583 passed / 583 total** across 98 XML reports, 0 failed, 0 skipped. (Counts differ from the
  previous checkpoint because other lanes' newer tests are now in the tree; `D:44/44` unchanged.)
- Adversarial re-audit of the lane diff: no `TODO`/`FIXME`/`NotImplementedError`, no silent catch,
  no forbidden `Random`, no one-line `: Boolean = false` stub; every `catch (Throwable)` in audio
  main sources is preceded by a `CancellationException` rethrow guard (the one apparent exception
  is `onMainSuspend`, which forwards via `cont.resumeWithException(t)` — cancellation-preserving by
  design, documented above). All D1–D44 and A33 IDs appear in named audio lock tests.

## Unresolved blockers

- **A33 verifier exclusion:** `REVERTED_IDS = {"A33", "G8"}` in `.github/scripts/verify_invariants.py`
  means the A33 lock test is green but the ID is not counted. The verifier and tracker are outside lane
  ownership; factory-side action is required to mark A33 verified. Not a code gap.
- **Integration gap (runner-owned, verified 13:31Z):** `origin/native-kotlin-compose` is still at
  `abc6ef4` and carries none of `6875f03`/`619bfc7`/`5029b0b`; the runner's cherry-pick SHAs
  `f0fd07d`/`9d1d704` exist on no fetched ref, and the `5029b0b` optimistic-plant TTL fix (6 lock
  tests, 77 → 83) is absent upstream. Issue #15 was closed claiming resolution, but the full lane
  tip has not landed. No lane-side fix is possible or needed — the merge is a proven clean
  fast-forward. Not a code gap in `lane/audio`.
- *(Resolved in this checkpoint)* `CancellationException` swallowing at audio catch sites; all guards
  and cancellation-state lock tests are in tree and green. Optimistic-plant stale timer parity gap is
  now fixed and green. No open `lane:audio` issues remain.

## P0 #3 closure / WIP cleanup (done)

- Fixing commit: `e1da6e3fba49900a5d26a39a09cf17efaca4ce7f` (`e1da6e3`) on `lane/audio`.
- Issue #3 closed as COMPLETED with comment `7886504371` citing that SHA and the exact gate output.
- Recovered branch `wip/lane-audio-50604875301` deleted via `git push origin --delete`.
- `gh issue list --state open --label lane:audio` → `[]`; no open `P0-blocker` issues remain.

## Next bounded task

1. (Runner-owned, outside lane ownership) fast-forward `native-kotlin-compose` to the full
   `lane/audio` tip `5029b0b` — a clean, conflict-free merge proven above. Do **not** cherry-pick a
   subset: `5029b0b` carries the D41 optimistic-plant stale-timer fix plus 6 lock tests that the
   runner's two-commit cherry-pick omitted. Verify `:core:audio` reports **83** tests upstream.
2. (Factory-side, outside lane ownership) remove A33 from `REVERTED_IDS` and mark A33 `[x]` in the
   tracker, then re-run the gate to lift the verified count. Shared Wave 5 status remains blocked on
   the factory-side A33 exclusion and the integration item above; do not mark it fully complete from
   inside this lane while those are outstanding.
3. Lane-side post-Wave-5 audit is complete: the only remaining confirmed parity gap (optimistic
   stale timer) is fixed and locked; prewarm ladder and crossfade-reset audit decisions are recorded
   above. No open `lane:audio` issues or unsatisfied lane-owned acceptance items remain. If a new
   `lane:audio` issue appears, fix it before any expansion; otherwise leave the lane idle.
