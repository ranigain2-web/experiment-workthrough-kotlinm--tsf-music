# HANDOFF — lane/audio (Wave 5)

**Updated:** 2026-12-20T15:30:29Z (UTC)
**Branch:** `lane/audio` (local commits only; no push performed)
**Allowed paths:** `native/core/audio/` and this handoff only.

## Current topology (verified UTC)

- Checkpoint base (`lane/audio` HEAD at start): `c42267e` ("docs(audio): verify P0 #15
  clean fast-forward, record integration gap and green gates"); this checkpoint's code, tests and
  handoff are in a local child commit on top of `c42267e`.
- `native-kotlin-compose` == `origin/native-kotlin-compose` == `db0aa51` (parent of `c42267e`).
  `git merge-base --is-ancestor native-kotlin-compose HEAD` and
  `git merge-base --is-ancestor origin/native-kotlin-compose HEAD` both exit `0`.
  The integration gap recorded in the previous handoff is resolved locally.
- `origin/lane/audio` == `2bd08ff`; it is **not** an ancestor of HEAD
  (`origin/lane/audio...HEAD` is 4 commits behind / 45 ahead). Do **not** push, rewind or
  force-push this ref from the lane; publication/integration is runner-owned.
- No open `lane:audio` issues (`gh issue list --state open --label "lane:audio"` returns `[]`).

## Spec Lock (acceptance checklist)

- [x] Recover WIP `wip/lane-audio-50604875301` in-lane files (no verified work rewritten).
- [x] P0 #3 root cause fixed: `NO_SILENT_CATCH` at `HiddenPoWebViewHost.kt` (JS shim); asset
  `send()` failures route to `AndroidPoBridge.reportBridgeError(String(e))`.
- [x] D1–D44 each backed by a named, passing JUnit lock test in `:core:audio` (verifier `D:44/44`).
- [x] A33 hidden WebView host implemented + tested; verifier now counts A33 (`A:47/47`;
  `REVERTED_IDS = {"G8"}` only).
- [x] P0 #15 add/add conflict root cause gone: local HEAD sits directly atop
  `native-kotlin-compose` / `origin/native-kotlin-compose` `db0aa51`.
- [x] `./gradlew testDebugUnitTest assembleDebug` green; `verify_invariants.py` exit 0.
- [x] No open `lane:audio` issues remain.

## This checkpoint — TS parity fixes (red/green TDD)

Adversarial parity audit against shipped `src/player/PlayerProvider.tsx` and
`src/player/service.ts` found and fixed three confirmed gaps, locked by 10 new tests
(85 → 95 in `:core:audio`):

- **`PlayerControllerCore.next()` (TS `PlayerProvider.tsx` ~716–737):**
  - Pending-skip evidence (`bridge.markPendingSkip()` + internal `pendingSkip = true`) is now
    recorded whenever the active index is non-null, even when the active queue row is missing
    (TS calls `markPendingSkip` whenever `idx != null`, regardless of `getTrack(idx)` result).
  - Failures reading the active index, reading the queue, or marking pending skip now fall
    through to a plain `engine.skipToNext()` (TS outer `catch` fallthrough), instead of being
    swallowed without any skip attempt.
  - The recommended-track branch still swallows a non-cancellation skip failure and returns
    without a second skip attempt, and cancellation continues to propagate at every layer.
  - 5 controller tests: fallthrough on active-index failure, queue failure, markPendingSkip
    failure; pendingSkip recorded when queue row is missing; recommended skip failure performs
    exactly one skip attempt (a structural guard for the refactor; the other 4 failed red).
- **`PlayerControllerCore.seek()` (TS `PlayerProvider.tsx` ~752–760):**
  - A failed `engine.getPositionMs()` now defaults the evidence origin to `0L` and still records
    `bridge.seek(0, target)` before attempting `engine.seekTo(target)` (TS
    `getProgress().catch(() => null)?.position ?? 0` then `mindbeat.seek(...)`), with
    `CancellationException` still propagating immediately.
  - 1 controller test (of the 6 controller tests above):
    `seek_records_zero_origin_evidence_when_position_read_fails`.
- **`PlaybackServiceCore.applyHeadlessTrack()` (TS `service.ts`):**
  - Headless transitions now apply **per-track** ReplayGain
    (`applyReplayGainForTrack(BakedAudioLookup.loudness(track))`), matching `service.ts`.
    The album-mode branch belongs only to the foreground `PlayerProvider.tsx` effect
    (added in TS `d49a245`) and was incorrectly duplicated in the headless path.
  - 1 service test using a synthetic `MapFeatureTable` proves a single-album queue with
    divergent baked loudness (`-10`/`-20` LUFS) applies the active track's `-4 dB` factor
    rather than the album mean's `+1 dB` factor.
- **Cancellation guards:** 3 tests in `AudioCancellationTest` lock propagation through
  `next()` active-index cancellation (no fallback skip), `seek()` position-read cancellation
  (no evidence/seek), and recommended-branch skip cancellation (no double skip). Test fixture
  `FakeAudioEngine`/`FakeBridge` gained one-shot failure-injection hooks plus
  `skipToNextCalls`.

## Prior checkpoints (in tree, verified)

- **Wave 5 implementation:** Android `:core:audio` library with Media3 1.9.4 dual-ExoPlayer
  engine (`Media3AudioEngine.kt`), `MediaSessionService`-delegating service core
  (`PlaybackServiceCore.kt`), controller core (`PlayerControllerCore.kt`), real
  `BaseAudioProcessor` DSP gain+limiter + 2048-point FFT 24-band visualizer
  (`DspAudioProcessors.kt`), offline downloads + stale-URL `ResolvingDataSource`
  (`AudioStorageAndDownloads.kt`), queue persistence (`QueuePersistence.kt`), prewarm/rescue/
  timers/karaoke/cinema/haptics/ownership/spread-shuffle pure cores, and the A33 hidden 1×1
  WebView PO-token host (`HiddenPoWebViewHost.kt` + `yt_po_page_engine.js`).
- **P0 #3:** JS bridge shim silent catch replaced with real `reportBridgeError(...)` reporter;
  asset `send()` routes failures to the same reporter. Fixing commit `e1da6e3`; issue #3 closed.
- **Cancellation hardening:** every `catch (Throwable)` in audio main sources is preceded by a
  `CancellationException` rethrow guard (or `onMainSuspend` forwards via
  `resumeWithException`); cancellation tests prove retryable/unlatched state across controller,
  service, prewarm, rescue, persistence, saver flush, focus and playback-rate boot.
- **Build wiring:** added `alias(libs.plugins.kotlin.serialization)` to
  `native/core/audio/build.gradle.kts` so `PersistedQueue` actually serializes.
- **Earlier parity hardening:** coherent `VolumeBus` `stream × dsp == effective` split and
  Smart Volume `>1.05×` lift; dual-player crossfade uses non-crossfade base so incoming tail is
  never dropped; per-player `GainLimiterAudioProcessor`/`FftVisualizerAudioProcessor`;
  `EngineSessionPlayer` forwards to live active slot; rate reapplied after engine reset;
  headless `heartbeat(positionMs)` per tick and pre-skip `lastTrackId`; sleep-timer/FFT/PO host
  fixes; optimistic-plant 8000 ms TTL timer with id/generation guards.
- **Retained audit decisions:** non-YT `buildPlayable` keeps download/localUri → prewarmed URL
  → row `streamUrl` → fresh resolve per frozen invariant D5 (frozen lane contract wins over
  TS code omission); foreground controller album-mode ReplayGain remains intact for TS parity.

## Verified evidence (UTC, fresh this run)

- **Red (before fixes):** `cd native && ./gradlew :core:audio:testDebugUnitTest --no-daemon
  --stacktrace` → `EXIT=1`, Failing tests = `6` (4 `next()` parity tests, the `seek()` evidence
  test, and the service headless ReplayGain test). Log: `/tmp/opencode/audio-red-test.log`.
- **Green (`:core:audio`):** same command after fixes → **BUILD SUCCESSFUL in 30s**,
  `EXIT=0`; **95 passed / 95 total**, 0 failed, 0 errors, 0 skipped across 12 XML reports:
  `AudioCancellationTest 22`, `AudioControllerTest 24`, `AudioGainVolumeTest 11`,
  `AudioPrewarmTest 5`, `AudioQueuePersistenceTest 5`, `AudioServiceTest 6`,
  `AudioCinemaHapticsTest 4`, `AudioQueueOptimizerTest 4`, `AudioVisualizerFftTest 4`,
  `HiddenPoWebViewHostTest 4`, `AudioSingalongTest 3`, `AudioTimersTest 3`.
  Log: `/tmp/opencode/audio-green-test.log`.
- **Full gate:** `cd native && ./gradlew testDebugUnitTest assembleDebug --no-daemon
  --stacktrace` → **BUILD SUCCESSFUL in 2m 26s**, `EXIT=0` (335 actionable tasks: 267
  executed, 68 up-to-date); debug APK present at
  `native/app/build/outputs/apk/debug/app-debug.apk` (`17,059,662` bytes).
  Log: `/tmp/opencode/audio-full-test.log`. (Two pre-existing `Unnecessary safe call`
  warnings remain at `PlayerControllerCore.kt:347` and `:426`; unrelated to this change.)
- **Invariant gate:** `python3 .github/scripts/verify_invariants.py` → **exit 0**;
  `PASS (0 stubs, 0 forbidden RNG)`; **208 / 220** verified
  (`A:47/47 · B:27/27 · C:50/50 · D:44/44 · E:12/12 · F:27/32 · G:1/8`);
  **753 passed / 753 total**, 0 failed, 0 skipped across 118 XML reports
  (deduped across `test` + `testDebugUnitTest`). Log:
  `/tmp/opencode/audio-verify-invariants.log`.

## Unresolved blockers

- **Lane-owned blockers: none.** No open `lane:audio` issues; no confirmed remaining parity
  gap inside `native/core/audio/` after this checkpoint. `HANDOFF_LANE_AUDIO.md` statements
  from the previous checkpoint (old tips `5029b0b` / `abc6ef4`, unresolved integration gap,
  A33 excluded from `REVERTED_IDS`) were stale and are corrected here.
- **Factory/shared gaps (outside lane ownership):** verifier is **208/220** with
  `REVERTED_IDS = {"G8"}`; G8 remains genuinely absent, and `F:27/32` / `G:1/8` are owned by
  other lanes. Do not edit `.github/*`, `WHATS_NOT_BUILT.md`, or other lanes from this lane.
- **Publication nuance (runner-owned):** `origin/lane/audio` is still `2bd08ff` and diverged
  from local HEAD (no push/rewind allowed here). Local `lane/audio` already contains the
  integrated `native-kotlin-compose` base `db0aa51`; publication/integration of the local child
  commit must be handled by the runner per policy, never by cherry-picking a subset or
  rewinding the remote ref.

## Next bounded task

1. **Lane-side:** idle unless a new `lane:audio` issue or a verified parity regression appears;
   if one appears, fix it in-lane with red/green TDD before any expansion. No code change is
   currently pending in `:core:audio`.
2. **Runner/factory (outside lane):** publish/integrate the local `lane/audio` child of
   `c42267e` per runner policy (do not rewind `origin/lane/audio` or cherry-pick subsets), and
   close remaining F/G/G8 gaps from their owning lanes. Keep shared tracker/verifier edits out
   of this lane.
