# MovSub Portable Desktop Subtitle App Design

**Date:** 2026-07-21

**Status:** Approved for implementation planning

## Goal

Turn the existing `subtitle_tool` Python CLI into a Windows x64 portable desktop application for the current RTX 4060 Ti 16 GB computer. The user can launch it by double-clicking `MovSub.exe`, drag in videos or choose a directory, observe real processing progress, and produce a new MKV containing the generated bilingual subtitle as a selectable internal track.

## Success Criteria

- The release is a ZIP archive that runs after extraction without installing Python.
- `MovSub.exe` opens a graphical interface by double-click.
- The interface accepts one or more dragged videos and dragged or selected directories.
- Directory input supports optional recursive discovery.
- A queue displays the current video, processing stage, real stage counts or media time, and elapsed time.
- The default final artifact is `<source_stem>_中字.mkv` with a selectable, default-enabled bilingual subtitle track.
- The original video is never modified or deleted.
- Video and audio streams are copied during subtitle muxing and are not re-encoded.
- SRT and ASS sidecars are not left beside the video by default, but users may enable their export.
- Cancellation and retry preserve valid stage caches.
- Packaging and one real end-to-end run are verified on the current RTX 4060 Ti machine.

## Scope

### In Scope

- PySide6 desktop GUI.
- Reuse of the existing Python media, ASR, translation, subtitle rendering, cache, and CLI modules.
- Windows 10/11 x64 and NVIDIA CUDA operation on the current computer.
- Single-video and sequential batch processing.
- Internal ASS subtitle muxing into MKV.
- Portable one-folder packaging with PyInstaller.
- First-run runtime/model validation and persistent portable settings.

### Out of Scope for the First Release

- An installer or system-wide file associations.
- AMD or Intel GPU acceleration.
- Multiple simultaneous inference jobs.
- Permanent burned-in subtitles.
- Editing subtitle text or timing in the GUI.
- Bundling the multi-gigabyte Qwen model inside the application archive.
- Downloading a Qwen model without an explicit future distribution decision.

## Chosen Approach

Use PySide6 for the GUI and call the existing Python core directly from a background worker. Package the application with PyInstaller in one-folder mode.

This approach preserves the existing tested pipeline and provides the controls needed for drag-and-drop, a task table, settings, progress, and cancellation. One-folder mode is preferred over a single self-extracting executable because it starts faster, makes bundled native libraries explicit, and is less likely to trigger antivirus heuristics. The ZIP is still a no-install portable distribution and contains `MovSub.exe` as its launch point.

Rejected alternatives:

- Tkinter reduces GUI dependencies but is less suitable for the desired task table, status presentation, and maintainable modern interface.
- A .NET GUI around a Python subprocess would introduce a second application stack and a process protocol while retaining the same Python runtime requirements.

## Architecture

The application has four layers with explicit interfaces:

1. **Desktop UI** owns widgets, drag-and-drop, settings dialogs, task presentation, and user actions. It does not perform media or model work.
2. **Queue controller and worker** execute one video at a time outside the GUI thread. They convert core progress callbacks to Qt signals and coordinate cancellation.
3. **Subtitle core** reuses media extraction, ASR, translation, subtitle rendering, reporting, and stage caching. The CLI remains supported as another consumer of this core.
4. **MKV muxer** adds the generated bilingual ASS as an internal subtitle track, verifies the result, and promotes a temporary output to the final path.

The UI must call the core API rather than spawn the existing CLI. The CLI and GUI share configuration objects, progress event types, cancellation semantics, and pipeline services so that business behavior remains testable without Qt.

## Processing Flow

For each queued video:

```text
probe source
  -> extract 16 kHz mono PCM audio
  -> detect and recognize speech with SenseVoice
  -> translate cues with Qwen through CUDA llama.cpp
  -> render bilingual SRT and ASS inside the stage cache
  -> mux the ASS into a temporary MKV without re-encoding
  -> verify the MKV streams with ffprobe
  -> atomically promote it to <source_stem>_中字.mkv
```

Valid audio, ASR, and translation caches use the existing fingerprints and survive cancellation or later output regeneration. Final subtitle files and the report live in the per-source cache unless sidecar export is enabled.

## Portable Runtime and Settings

The release directory contains:

- `MovSub.exe` and the bundled Python/PySide6 runtime;
- `ffmpeg.exe` and `ffprobe.exe`;
- the CUDA `llama-cli.exe` runtime and its required adjacent DLLs;
- application source/resources collected by PyInstaller;
- a writable `data/` directory for settings and logs.

Qwen GGUF and SenseVoice model paths are external settings. First launch checks the existing default paths from the current project environment and otherwise asks the user to choose model locations. Settings are stored in `data/settings.json`. Application resources are resolved relative to the frozen executable directory, never relative to the current working directory or source checkout.

The runtime check validates ffmpeg, ffprobe, llama.cpp execution, the GGUF file, the required SenseVoice files, CUDA availability, output-directory writability, and reasonable free disk space. A configuration error disables the Start button and links to the setting that needs attention.

## Main Window

The first release uses one primary window:

- A compact environment strip shows CUDA, ASR model, Qwen model, and available GPU memory state.
- A prominent drop area accepts supported videos and folders.
- Toolbar actions add videos, add a folder, clear the queue, and open settings.
- A task table shows file name, selected/detected language, current stage, stage progress, elapsed time, and result.
- Bottom actions start processing, cancel the current video, and open the output directory after completion.

Supported source extensions remain `.mp4`, `.mkv`, `.mov`, `.avi`, `.webm`, `.m4v`, `.ts`, `.mts`. Inputs are normalized to resolved paths and deduplicated. Folder discovery is non-recursive by default with an explicit recursive option.

Default job options are:

- source language: automatic, with Japanese and English overrides;
- output: an MKV with a bilingual internal subtitle track;
- output directory: beside each source, with an optional common output directory;
- source preservation: always enabled and not configurable;
- sidecar export: disabled, with optional SRT and ASS checkboxes;
- existing-output policy: skip, with overwrite and auto-number alternatives.

## Progress Model

The core emits immutable progress events, and the GUI only renders them. It does not infer fabricated progress.

Stages are `preparing`, `audio`, `asr`, `translation`, `muxing`, `verifying`, `completed`, `skipped`, `cancelled`, and `failed`.

- Audio extraction and muxing report processed media time over source duration from ffmpeg progress output.
- ASR reports completed speech regions over total planned regions.
- Translation reports completed cues over total cues.
- Queue context reports the current video index over the total video count.
- Elapsed time is monotonic and continues across stage transitions for the current queue run.

An example display is `视频 2/10 | 翻译 48/320 | 15% | 已用时 00:01:24`.

## Internal Subtitle Muxing

The generated ASS contains original Japanese or English on the first line and simplified Chinese on the second. MKV is the required default container because it supports ASS styling and broad stream copying without restricting the source codecs.

The muxer maps every source stream plus the generated ASS input, copies existing streams, encodes only the subtitle input as ASS when required, and sets subtitle metadata:

- language: `chi`;
- title: `中日双语` for Japanese input or `中英双语` for English input;
- disposition: default.

It writes to a uniquely named temporary file in the destination directory. After ffmpeg succeeds, ffprobe must prove that the result has the expected source video/audio streams and a new subtitle stream with the requested metadata. Only then is the temporary file renamed to the final destination.

When sidecar export is disabled, the pipeline never writes SRT, ASS, or the report beside the source. Optional sidecars use the final output stem and UTF-8 BOM, preserving current Windows player compatibility.

## Queueing, Cancellation, and Recovery

Only one job runs at a time. This avoids competing model instances and unpredictable GPU memory exhaustion on the 16 GB GPU.

Cancellation is cooperative at Python stage boundaries and actively terminates the currently owned ffmpeg or llama.cpp child process. Cancellation does not delete valid completed caches. It removes incomplete temporary MKV files and marks the job `cancelled`. A later retry starts from the most recent cache entry whose fingerprint is valid.

A file-specific failure marks that row failed and continues to the next queued video. A global model-load, CUDA, or GPU-memory failure pauses the queue because subsequent jobs would encounter the same condition. The user can open settings, lower GPU layers if appropriate, and resume or retry.

The queue controller owns every child process it starts and must terminate the process tree during cancellation and application shutdown. Closing the window while work is active asks for confirmation before cancellation.

## Output Collision and Safety Rules

- `skip`: do not process a source whose valid final output already exists.
- `overwrite`: write and verify a temporary replacement before atomically replacing the existing output.
- `auto-number`: choose `<stem>_中字 (2).mkv`, incrementing until unused.

The source path can never equal the destination path. The application never overwrites or deletes a source video. A failed or cancelled run cannot promote a temporary output. Material cleanup is limited to temporary files created and tracked by the current job.

## Logging and User-Facing Errors

The GUI shows a short actionable error and offers `查看详细日志` and `重试`. Logs are stored under `data/logs/` and retain the most recent ten runs. Logs include commands with sensitive path values safely quoted, exit codes, exception types, and stage context, but omit full recognized and translated subtitle text.

Errors fall into three categories:

- **Configuration:** block queue start and link to the invalid setting.
- **File-specific:** fail one row and continue the queue.
- **Global runtime:** pause the queue and require configuration or runtime recovery before resuming.

## Testing Strategy

### Unit Tests

- Input discovery, recursive behavior, extension filtering, path normalization, and deduplication.
- Queue ordering and state transitions, including continue-after-file-failure and pause-after-global-failure.
- Progress event values and Qt-signal adaptation.
- Portable resource resolution and settings load/save validation.
- Output naming and all collision policies.
- Mux command construction, stream mapping, language/title metadata, and temporary-file rules.
- Cancellation propagation, child-process termination hooks, cache retention, and cleanup.
- Optional sidecar export behavior.

Qt-facing tests use `unittest` and Qt's test support where possible. Core behavior remains independent of Qt and uses injected backends and process runners.

### Integration Tests

Use bundled or test-discovered ffmpeg to synthesize a short video with audio and a small ASS file. Mux it with the real muxer and inspect it with ffprobe. Prove that:

- the result is a readable MKV;
- source video and audio codecs are unchanged;
- the internal subtitle stream and its metadata exist;
- sidecars are absent by default;
- the source file hash is unchanged;
- a failed verification cannot replace the final output.

Existing CLI, backend, cache, pipeline, SRT, and ASS tests remain green.

### Packaging and Machine Acceptance

Build the PyInstaller one-folder release, archive it, extract it to a clean directory, and verify on the current RTX 4060 Ti machine:

1. `MovSub.exe` starts without a separately installed Python.
2. A dragged single video produces a playable MKV with a switchable bilingual subtitle.
3. A selected directory processes sequentially with real queue and stage progress.
4. Cancellation followed by retry reuses completed caches.
5. Restarting retains model paths and user options.
6. A processing error leaves the source and any previously valid output intact.

## Implementation Boundaries

Keep GUI widgets, queue orchestration, domain progress events, media subprocess management, and mux verification in separate focused modules. The core pipeline must be callable from both CLI and GUI without importing PySide6. No unrelated Android application changes are part of this work.
