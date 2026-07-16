# Debug Session: speech-recognition-not-working

Status: [OPEN]

## Symptom
用户反馈：语音识别完全不工作。

## Scope
Android App runtime pipeline:
MediaProjection/AudioRecord -> SpeechChunker -> WhisperEngine/JNI -> TranslationEngine -> FloatingSubtitleService UI.

## Hypotheses
1. H1: 音频采集源没有真正启动或 AudioRecord.read 一直返回非正数，导致没有 PCM 帧进入分片器。
2. H2: PCM 帧进入了分片器，但被静音过滤或 chunk 生成条件阻断，导致没有 SpeechChunk.Ready。
3. H3: whisper 模型没有成功安装/复制/加载，导致 transcribe 实际返回错误或空文本。
4. H4: JNI whisper_full 调用失败或返回空 segment，导致识别文本为空。
5. H5: 识别成功但 UI 更新/线程回调异常，导致用户看不到结果。

## Instrumentation Plan
Add minimal Android Logcat instrumentation only around existing runtime boundaries:
- FloatingSubtitleService service start, model loading, capture source switch, chunker states, transcribe result, translation result.
- PlaybackCaptureSource and MicCaptureSource AudioRecord read lifecycle.
- WhisperEngine payload parsing.
- Whisper JNI model load / full result / segment count.

## Instrumentation Added
- `MovSubDebug service_start`
- `MovSubDebug model_files`, `model_load`, `whisper_load`, `native_load_model`
- `MovSubDebug capture_start`, `playback_capture_config`, `mic_capture_config`, read errors
- `MovSubDebug chunk_ready`
- `MovSubDebug whisper_transcribe_start`, `native_whisper_full`, `native_segments`, `whisper_transcribe_payload`, `transcribe_result`

Build: `./gradlew.bat :app:assembleDebug` succeeded.

## Evidence
User logcat shows repeated:
- `whisper_transcribe_payload length=28 firstLine=[whisper.cpp] 模型未加载，请先放置模型文件`
- `transcribe_result language=unknown textLength=28 text=[whisper.cpp] 模型未加载，请先放置模型文件`

Confirmed:
- H3 is confirmed: whisper model is not loaded at transcribe time.
- H1/H2 are unlikely because transcribe is reached, which requires SpeechChunk.Ready.

## Fix
Implemented minimal fix:
- `ModelManager` now recopies bundled model when installed file length differs from asset size, using a temp file then rename.
- `FloatingSubtitleService` tracks `isModelLoaded`.
- Capture and transcribe are blocked when no model is loaded.
- Added `capture_blocked` and `transcribe_blocked` diagnostics.

Build: `./gradlew.bat :app:assembleDebug` succeeded.
