# Offline Live Subtitles V1 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build an installable iQOO 15 Android V1 that captures permitted system playback, performs fully offline Japanese ASR and Japanese-to-Chinese translation, and renders draggable global bilingual subtitles.

**Architecture:** Refactor the existing app around a foreground session service and replaceable ASR/translation interfaces. Audio, ASR, translation, and UI use bounded single-purpose workers; large model files are imported as a verified external pack rather than bundled in the APK.

**Tech Stack:** Kotlin, Android SDK 36, MediaProjection/AudioPlaybackCapture, WindowManager, sherpa-onnx 1.13.4 QNN, ONNX Runtime Android, SentencePiece, JUnit 4.

## Global Constraints

- Primary device: iQOO 15 / Qualcomm SM8850 / arm64-v8a.
- V1 source language: manually selected Japanese; API must also represent English for the next model pack.
- Runtime: completely offline after local model-pack import; no ML Kit, cloud API, or Python autosub.
- Latency targets: original text <= 1.5 seconds; stable Chinese translation <= 3 seconds.
- Stability target: 30 minutes continuous playback.
- UI: bottom bilingual caption window is non-touchable; separate capsule window handles drag and controls.
- MediaProjection cannot be restored silently after token/process death; require explicit reauthorization.

---

### Task 1: Domain contracts and subtitle stabilization

**Files:**
- Create: `app/src/main/java/com/lzz/movsub/session/SessionModels.kt`
- Create: `app/src/main/java/com/lzz/movsub/speech/TranscriptStabilizer.kt`
- Test: `app/src/test/java/com/lzz/movsub/speech/TranscriptStabilizerTest.kt`

**Interfaces:**
- Produces: `enum class SourceLanguage { JAPANESE, ENGLISH }`, `sealed interface SubtitleSessionState`, and `TranscriptStabilizer.accept(text: String, nowMs: Long): StabilizedTranscript`.

- [ ] Write tests proving blank/duplicate snapshots are ignored, common prefixes become partial text, unchanged text becomes stable after two snapshots, and reset removes prior state.
- [ ] Run `gradlew.bat :app:testDebugUnitTest --tests "*TranscriptStabilizerTest"` and verify failure because the API does not exist.
- [ ] Implement only the tested state models and stabilizer behavior.
- [ ] Re-run the focused test and the full `:app:testDebugUnitTest`; require zero failures.

### Task 2: Verified external model packs

**Files:**
- Create: `app/src/main/java/com/lzz/movsub/model/ModelPackManifest.kt`
- Replace: `app/src/main/java/com/lzz/movsub/model/ModelManager.kt`
- Create: `app/src/test/java/com/lzz/movsub/model/ModelPackManifestTest.kt`
- Create: `app/src/test/java/com/lzz/movsub/model/ZipEntryValidatorTest.kt`

**Interfaces:**
- Consumes: `SourceLanguage`.
- Produces: `ModelPackManager.install(uri): ModelInstallResult`, `activePack(language): InstalledModelPack?`, and manifest schema 1.

- [ ] Write failing tests for required manifest fields, supported engine names, SHA-256 format, duplicate paths, absolute paths, `..` traversal, and language lookup.
- [ ] Run the focused model tests and confirm expected failures.
- [ ] Implement manifest parsing without reflection-heavy frameworks, safe ZIP extraction to `<files>/model-packs/.staging-*`, per-file size/hash verification, free-space preflight, and atomic directory activation.
- [ ] Re-run focused and full unit tests; corrupt packs must leave the previous active pack untouched.

### Task 3: Rolling audio window and bounded work scheduling

**Files:**
- Create: `app/src/main/java/com/lzz/movsub/audio/RollingAudioWindow.kt`
- Create: `app/src/main/java/com/lzz/movsub/session/LatestTaskRunner.kt`
- Test: `app/src/test/java/com/lzz/movsub/audio/RollingAudioWindowTest.kt`
- Test: `app/src/test/java/com/lzz/movsub/session/LatestTaskRunnerTest.kt`

**Interfaces:**
- Produces: `RollingAudioWindow.append(frame): List<AudioSnapshot>` with 5,000 ms window/500 ms step and `LatestTaskRunner.submit(key, task)` with a maximum of one queued task.

- [ ] Write failing tests for exact window size, zero padding before five seconds, 500 ms cadence, reset, stale-work replacement, and shutdown rejection.
- [ ] Run focused tests and confirm they fail because the APIs are absent.
- [ ] Implement ring-buffer storage and single-worker latest-task scheduling without unbounded collections.
- [ ] Run focused tests and full unit tests.

### Task 4: sherpa-onnx QNN Moonshine recognizer

**Files:**
- Create: `app/src/main/java/com/lzz/movsub/speech/SpeechRecognizer.kt`
- Create: `app/src/main/java/com/lzz/movsub/speech/SherpaQnnMoonshineRecognizer.kt`
- Create: `app/src/test/java/com/lzz/movsub/speech/SpeechRecognizerContractTest.kt`
- Modify: `app/build.gradle.kts`
- Modify: `app/src/main/AndroidManifest.xml`
- Remove: `app/src/main/cpp/whisper_jni.cpp`, `app/src/main/java/com/lzz/movsub/speech/WhisperEngine.kt`, `app/src/main/java/com/lzz/movsub/speech/WhisperNative.kt`

**Interfaces:**
- Consumes: `InstalledModelPack.asr`, mono PCM snapshots.
- Produces: `SpeechRecognizer.load(pack)`, `recognize(samples, sampleRate): RecognitionSnapshot`, `close()`.

- [ ] Write a failing contract test using a fake recognizer to prove load-before-recognize, language propagation, close idempotence, and error mapping.
- [ ] Run the contract test and confirm the missing interface failure.
- [ ] Import the official sherpa-onnx 1.13.4 Kotlin/JNI Android runtime and required QNN HTP arm64 libraries; configure Moonshine with external `libencoder.so`, `libdecoder.so`, and `tokens.txt` paths.
- [ ] Convert `ShortArray` PCM to normalized float samples, run decode only on the ASR worker, return model text, and map native initialization/decode exceptions to `RecognizerError`.
- [ ] Remove whisper CMake/native build and bundled ggml model handling; run unit tests and `assembleDebug`.

### Task 5: Offline NLLB translation engine

**Files:**
- Create: `app/src/main/java/com/lzz/movsub/translate/NllbTranslationEngine.kt`
- Create: `app/src/main/java/com/lzz/movsub/translate/NllbTokenizer.kt`
- Create: `app/src/test/java/com/lzz/movsub/translate/TranslationCoordinatorTest.kt`
- Modify: `app/src/main/java/com/lzz/movsub/translate/TranslationEngine.kt`
- Modify: `app/build.gradle.kts`
- Remove: `app/src/main/java/com/lzz/movsub/translate/MlKitTranslationEngine.kt`

**Interfaces:**
- Consumes: NLLB model paths from `InstalledModelPack.translation`, stable source text, `SourceLanguage`.
- Produces: `suspend fun translate(text, sourceLanguage): TranslationResult` and `close()`; target is always simplified Chinese.

- [ ] Write failing coordinator tests for stable-only translation, duplicate cache hits, latest pending request replacement, timeout, and preservation of the last successful Chinese line during failure.
- [ ] Run focused tests and confirm expected failures.
- [ ] Port only RTranslator's NLLB encoder/decoder/KV-cache and SentencePiece logic behind the existing translation interface; remove ML Kit dependency and network model downloads.
- [ ] Add a bounded LRU cache keyed by `(sourceLanguage, normalizedText)` and a single cancellable translation worker.
- [ ] Run translation tests, full unit tests, and `assembleDebug`.

### Task 6: Foreground session service and state machine

**Files:**
- Create: `app/src/main/java/com/lzz/movsub/session/SubtitleSessionController.kt`
- Create: `app/src/main/java/com/lzz/movsub/session/SubtitleSessionService.kt`
- Create: `app/src/test/java/com/lzz/movsub/session/SubtitleSessionControllerTest.kt`
- Modify: `app/src/main/AndroidManifest.xml`
- Remove: `app/src/main/java/com/lzz/movsub/overlay/FloatingSubtitleService.kt`

**Interfaces:**
- Consumes: capture source, rolling window, recognizer, stabilizer, translator, model manager.
- Produces: observable `SubtitleSessionState`; service actions `START`, `PAUSE`, `RESUME`, `SWITCH_SOURCE`, `SWITCH_LANGUAGE`, `STOP`.

- [ ] Write failing state-machine tests for start, pause/resume, user-confirmed microphone fallback, model-switch rollback, MediaProjection revocation, and idempotent stop.
- [ ] Run focused tests and confirm state transitions are absent.
- [ ] Implement the controller with injected interfaces and bounded workers, then implement the foreground service as an Android adapter.
- [ ] Register the MediaProjection callback before capture, start foreground immediately, acquire/release WakeLock with the session, and release every native/window/audio resource on stop.
- [ ] Run focused tests, all unit tests, and `assembleDebug`.

### Task 7: Two-window subtitle overlay and launcher

**Files:**
- Create: `app/src/main/java/com/lzz/movsub/overlay/CaptionOverlay.kt`
- Create: `app/src/main/java/com/lzz/movsub/overlay/ControlCapsuleOverlay.kt`
- Create: `app/src/main/java/com/lzz/movsub/overlay/OverlayPreferences.kt`
- Modify: `app/src/main/java/com/lzz/movsub/MainActivity.kt`
- Create: `app/src/androidTest/java/com/lzz/movsub/overlay/OverlayWindowTest.kt`

**Interfaces:**
- Consumes: `SubtitleSessionState` and service action intents.
- Produces: non-touch caption window, touchable draggable capsule, persisted portrait/landscape position/width/font/opacity.

- [ ] Write failing instrumentation assertions for caption `FLAG_NOT_TOUCHABLE|FLAG_NOT_FOCUSABLE`, capsule touchability, drag synchronization, and preference restoration.
- [ ] Write JVM tests for coordinate clamping and orientation-specific preferences, then verify red.
- [ ] Implement the bottom two-line caption and auto-collapsing control capsule; the launcher shows permission/model/language readiness and starts MediaProjection only after all prerequisites pass.
- [ ] Add visible states for capture blocked, QNN failure, translation timeout, switching language, paused, and projection revoked.
- [ ] Run unit tests, instrumentation tests on the iQOO 15 when connected, and `assembleDebug`.

### Task 8: Model-pack assembly, diagnostics, and acceptance

**Files:**
- Create: `tools/model-pack/build-ja-v1.ps1`
- Create: `docs/model-pack-ja-v1.md`
- Create: `app/src/main/java/com/lzz/movsub/diagnostics/DiagnosticsSnapshot.kt`
- Test: `app/src/test/java/com/lzz/movsub/diagnostics/DiagnosticsSnapshotTest.kt`

**Interfaces:**
- Produces: reproducible `movsub-ja-v1.zip`, hashes/NOTICE, and a copyable diagnostics report containing device/SoC/runtime/model/session metrics without audio content.

- [ ] Write a failing test for redaction and required diagnostic fields.
- [ ] Implement a PowerShell pack builder that validates exact sherpa/NLLB filenames, generates schema-1 JSON and SHA-256 values, and creates the ZIP without downloading private/user data.
- [ ] Build the Japanese pack from the locally downloaded Moonshine files plus RTranslator NLLB release files; run pack import tests against the produced ZIP.
- [ ] Run `gradlew.bat clean testDebugUnitTest lintDebug assembleDebug` and record exact results.
- [ ] On iQOO 15, execute the 30-minute acceptance matrix from the design document and record latency, memory, temperature, capture-blocked fallback, overlay interaction, rotation, pause/resume, and cleanup evidence.

### Task 9: Requirement audit and handoff

**Files:**
- Create: `docs/v1-acceptance-report.md`
- Modify: `README.md` if present, otherwise create it.

- [ ] Map every V1 requirement to a unit test, build artifact, instrumentation result, or device observation; mark missing evidence as incomplete rather than inferred.
- [ ] Confirm the APK and external model pack contain no ML Kit, cloud translation, ggml Whisper model, or unsupported ABI.
- [ ] Document install/import/start/stop steps and Android/iQOO battery-unrestricted guidance.
- [ ] Re-run the full verification command and include its fresh output summary plus APK/model-pack SHA-256 in the acceptance report.
