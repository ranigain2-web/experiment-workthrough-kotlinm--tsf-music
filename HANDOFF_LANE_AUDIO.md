# HANDOFF — lane/audio (Wave 5)

**Updated:** 2026-12-20T12:59:15Z (UTC)
**Branch:** `lane/audio` (local checkpoints only; no lane code pushed)
**Allowed paths:** `native/core/audio/` and this handoff only.

## Spec Lock (acceptance checklist)

- [x] Recover WIP `wip/lane-audio-50604875301` in-lane files (no verified work rewritten).
- [x] P0 #3 root cause fixed: `NO_SILENT_CATCH` at `HiddenPoWebViewHost.kt:323` (JS shim).
- [x] D1–D44 each backed by a named, passing JUnit lock test in `:core:audio`.
- [x] A33 hidden WebView host implemented + tested (verifier still excludes the ID — see blockers).
- [x] `./gradlew testDebugUnitTest assembleDebug` green; `verify_invariants.py` exit 0.
- [ ] Verifier counts A33 (requires factory-side removal from `REVERTED_IDS` — outside lane ownership).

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

## Build / test status (exact)

- `cd native && ./gradlew :core:audio:testDebugUnitTest --no-daemon` → **BUILD SUCCESSFUL**; **77 passed / 77 total** across 12 XML reports, 0 failed, 0 skipped (final post-fix incremental run: 25s).
- `cd native && ./gradlew testDebugUnitTest assembleDebug --no-daemon --stacktrace` → **BUILD SUCCESSFUL** in 24s (329 actionable tasks: 7 executed, 322 up-to-date; all debug APK tasks `UP-TO-DATE`, APK present at `native/app/build/outputs/apk/debug/app-debug.apk`; no warnings emitted for `:core:audio`).
- `python3 .github/scripts/verify_invariants.py` → **exit 0**; `PASS (0 stubs, 0 forbidden RNG)`;
  **176 / 220** verified (`A:46/47 · B:27/27 · C:39/50 · D:44/44 · E:12/12 · F:7/32 · G:1/8`);
  **408 passed / 408 total** across 72 XML reports, 0 failed, 0 skipped.

## Unresolved blockers

- **A33 verifier exclusion:** `REVERTED_IDS = {"A33", "G8"}` in `.github/scripts/verify_invariants.py`
  means the A33 lock test is green but the ID is not counted. The verifier and tracker are outside lane
  ownership; factory-side action is required to mark A33 verified. Not a code gap.
- *(Resolved in this checkpoint)* `CancellationException` swallowing at audio catch sites; all guards
  and cancellation-state lock tests are in tree and green. No open `lane:audio` issues remain.

## P0 #3 closure / WIP cleanup (done)

- Fixing commit: `e1da6e3fba49900a5d26a39a09cf17efaca4ce7f` (`e1da6e3`) on `lane/audio`.
- Issue #3 closed as COMPLETED with comment `7886504371` citing that SHA and the exact gate output.
- Recovered branch `wip/lane-audio-50604875301` deleted via `git push origin --delete`.
- `gh issue list --state open --label lane:audio` → `[]`; no open `P0-blocker` issues remain.

## Next bounded task

1. (Factory-side, outside lane ownership) remove A33 from `REVERTED_IDS` and mark A33 `[x]` in the
   tracker, then re-run the gate to lift the verified count from 176/220 to 177/220. Shared Wave 5
   status remains blocked only on that factory-side A33 exclusion; do not mark it fully complete from
   inside this lane while the gate still reports 176/220.
2. Lane-side post-Wave-5 audit fixes above are complete and tested; no open `lane:audio` issues or
   unsatisfied lane-owned acceptance items remain. If a new `lane:audio` issue appears, fix it before
   any expansion; otherwise leave the lane idle.
