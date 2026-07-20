# MovSub Gen CLI Progress Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add a default single-line dynamic progress display to `movsub-gen generate` with real ASR/translation counts, batch video position, stage percentage, and elapsed time.

**Architecture:** A new dependency-free `progress.py` owns immutable progress events and terminal rendering. ASR and translation backends report real local counts to `GenerationPipeline`; the pipeline maps them into video-aware events, and the CLI selects dynamic, non-interactive log, or disabled rendering without contaminating stdout JSON.

**Tech Stack:** Python 3.10+, standard library (`dataclasses`, `time`, `typing`, terminal streams), `unittest`, existing argparse CLI.

## Global Constraints

- Interactive progress uses one terminal line and writes only to stderr.
- `--json` stdout remains directly parseable JSON.
- Non-interactive stderr uses deduplicated stage log lines and no carriage returns.
- `--no-progress` suppresses every progress event.
- Percent is `current / total` for the current stage; no estimated remaining time or fabricated percent.
- No new runtime dependency such as `rich` or `tqdm`.
- Existing subtitle content, cache fingerprints, model selection, exit codes, and SRT/ASS formats remain unchanged.

---

### Task 0: Record the Existing Subtitle Tool Baseline

**Files:**
- Add existing untracked tree: `subtitle_tool/`

**Interfaces:**
- Consumes: the already verified offline subtitle generator from the preceding project goal.
- Produces: a tracked, test-passing baseline so every progress commit has a complete and runnable parent.

- [ ] **Step 1: Verify the existing baseline before staging it**

```powershell
subtitle_tool\.venv\Scripts\python.exe -m unittest discover -s subtitle_tool/tests -v
git status --short --untracked-files=all
```

Expected: 33 existing tests pass; only the intended `subtitle_tool/` files are selected in the next step, while ignored `.venv`, caches, models, and `.test-output` remain absent.

- [ ] **Step 2: Commit only the existing tool baseline**

```powershell
git add subtitle_tool/.gitignore subtitle_tool/README.md subtitle_tool/*.cmd subtitle_tool/*.ps1 subtitle_tool/pyproject.toml subtitle_tool/src subtitle_tool/tests
git commit -m "feat: add offline subtitle generator"
```

Expected: the commit contains the complete runnable subtitle tool and no model binaries, virtual environment, cache, or generated test videos.

---

### Task 1: Progress Event and Terminal Renderer

**Files:**
- Create: `subtitle_tool/src/movsub_gen/progress.py`
- Create: `subtitle_tool/tests/test_progress.py`

**Interfaces:**
- Produces: `ProgressEvent`, `TerminalProgress.update(event)`, `TerminalProgress.finish()`, and `format_elapsed(seconds)`.
- Consumes: a text stream with `write()`/`flush()`, optional `isatty()`, and an injectable monotonic clock.

- [ ] **Step 1: Write failing renderer tests**

Create `subtitle_tool/tests/test_progress.py`:

```python
import io
import unittest
from pathlib import Path

from movsub_gen.progress import ProgressEvent, TerminalProgress, format_elapsed


class ProgressFormattingTests(unittest.TestCase):
    def test_formats_real_count_percentage_and_elapsed_time(self):
        stream = io.StringIO()
        renderer = TerminalProgress(stream=stream, interactive=True, clock=lambda: 84.0, started_at=0.0)
        renderer.update(ProgressEvent(Path("movie.mkv"), 2, 10, "translation", 48, 320))
        self.assertIn("视频 2/10 | 翻译 48/320 | 15% | 已用时 00:01:24", stream.getvalue())

    def test_interactive_renderer_refreshes_one_line_and_finish_adds_newline(self):
        stream = io.StringIO()
        renderer = TerminalProgress(stream=stream, interactive=True, clock=lambda: 1.0, started_at=0.0)
        renderer.update(ProgressEvent(Path("movie.mkv"), 1, 1, "asr", 1, 4))
        renderer.update(ProgressEvent(Path("movie.mkv"), 1, 1, "asr", 2, 4))
        renderer.finish()
        self.assertEqual(stream.getvalue().count("\r"), 2)
        self.assertTrue(stream.getvalue().endswith("\n"))

    def test_noninteractive_renderer_has_no_carriage_returns_and_deduplicates_stage(self):
        stream = io.StringIO()
        renderer = TerminalProgress(stream=stream, interactive=False, clock=lambda: 1.0, started_at=0.0)
        renderer.update(ProgressEvent(Path("movie.mkv"), 1, 1, "asr", 1, 4))
        renderer.update(ProgressEvent(Path("movie.mkv"), 1, 1, "asr", 2, 4))
        renderer.update(ProgressEvent(Path("movie.mkv"), 1, 1, "translation", 0, 2))
        self.assertNotIn("\r", stream.getvalue())
        self.assertEqual(len(stream.getvalue().splitlines()), 2)

    def test_disabled_renderer_writes_nothing(self):
        stream = io.StringIO()
        renderer = TerminalProgress(stream=stream, enabled=False)
        renderer.update(ProgressEvent(Path("movie.mkv"), 1, 1, "audio", 0, 1))
        renderer.finish()
        self.assertEqual(stream.getvalue(), "")

    def test_elapsed_time_supports_more_than_one_hour(self):
        self.assertEqual(format_elapsed(3661.9), "01:01:01")


if __name__ == "__main__":
    unittest.main()
```

- [ ] **Step 2: Run tests and verify RED**

Run:

```powershell
subtitle_tool\.venv\Scripts\python.exe -m unittest subtitle_tool.tests.test_progress -v
```

Expected: import error because `movsub_gen.progress` does not exist.

- [ ] **Step 3: Implement event formatting and rendering**

Create `subtitle_tool/src/movsub_gen/progress.py`:

```python
from __future__ import annotations

import sys
import time
from dataclasses import dataclass
from pathlib import Path
from typing import Callable, TextIO


STAGE_LABELS = {
    "preparing": "准备",
    "audio": "提取音频",
    "asr": "识别",
    "translation": "翻译",
    "writing": "写入字幕",
    "completed": "完成",
    "skipped": "跳过",
    "failed": "失败",
}


@dataclass(frozen=True, slots=True)
class ProgressEvent:
    source: Path
    video_index: int
    video_total: int
    stage: str
    current: int | None = None
    total: int | None = None
    message: str | None = None


def format_elapsed(seconds: float) -> str:
    value = max(0, int(seconds))
    hours, remainder = divmod(value, 3600)
    minutes, secs = divmod(remainder, 60)
    return f"{hours:02d}:{minutes:02d}:{secs:02d}"


class TerminalProgress:
    def __init__(
        self,
        *,
        stream: TextIO = sys.stderr,
        interactive: bool | None = None,
        enabled: bool = True,
        clock: Callable[[], float] = time.monotonic,
        started_at: float | None = None,
    ) -> None:
        self.stream = stream
        self.interactive = bool(stream.isatty()) if interactive is None else interactive
        self.enabled = enabled
        self.clock = clock
        self.started_at = clock() if started_at is None else started_at
        self._active_line = False
        self._last_log_key: tuple[str, str] | None = None

    def _format(self, event: ProgressEvent) -> str:
        stage = STAGE_LABELS.get(event.stage, event.stage)
        if event.current is not None and event.total is not None and event.total > 0:
            stage = f"{stage} {event.current}/{event.total}"
            percent = max(0, min(100, round(event.current * 100 / event.total)))
            progress = f" | {percent}%"
        else:
            progress = ""
        message = f" | {event.message}" if event.message else ""
        elapsed = format_elapsed(self.clock() - self.started_at)
        return f"视频 {event.video_index}/{event.video_total} | {stage}{progress} | 已用时 {elapsed}{message}"

    def update(self, event: ProgressEvent) -> None:
        if not self.enabled:
            return
        line = self._format(event)
        if self.interactive:
            self.stream.write(f"\r{line}\x1b[K")
            self.stream.flush()
            self._active_line = True
            return
        key = (str(event.source), event.stage)
        if key == self._last_log_key and event.stage not in {"completed", "skipped", "failed"}:
            return
        self._last_log_key = key
        self.stream.write(line + "\n")
        self.stream.flush()

    def finish(self) -> None:
        if self.enabled and self.interactive and self._active_line:
            self.stream.write("\n")
            self.stream.flush()
            self._active_line = False
```

- [ ] **Step 4: Run renderer tests and verify GREEN**

Run the command from Step 2.

Expected: 5 tests pass.

- [ ] **Step 5: Commit renderer**

```powershell
git add subtitle_tool/src/movsub_gen/progress.py subtitle_tool/tests/test_progress.py
git commit -m "feat: add terminal progress renderer"
```

---

### Task 2: Real ASR and Translation Counters

**Files:**
- Modify: `subtitle_tool/src/movsub_gen/asr.py`
- Modify: `subtitle_tool/src/movsub_gen/translation.py`
- Modify: `subtitle_tool/tests/test_backends.py`

**Interfaces:**
- Produces: optional `progress(current: int, total: int) -> None` parameter on `transcribe()` and `translate()`.
- Consumes: existing ASR region list and resilient translation batches.

- [ ] **Step 1: Write failing backend counter tests**

Add `from unittest.mock import patch` and these tests:

```python
def test_asr_reports_each_processed_region(self):
    updates = []
    recognizer = object.__new__(SenseVoiceRecognizer)
    recognizer.language = "en"
    recognizer.recognize = lambda samples, sample_rate: ("speech", "en")
    regions = [AudioRegion(0, 500), AudioRegion(1000, 1500)]
    with patch(
        "movsub_gen.asr.MediaTools.read_pcm16_wave",
        return_value=([1000] * 24000, 16000),
    ), patch("movsub_gen.asr.detect_speech_regions", return_value=regions):
        cues = recognizer.transcribe(
            Path("audio.wav"),
            "en",
            progress=lambda current, total: updates.append((current, total)),
        )
    self.assertEqual(updates[0], (0, 2))
    self.assertEqual(updates[-1], (2, 2))
    self.assertEqual(len(cues), 2)

def test_translation_reports_only_finalized_cues_during_recursive_retry(self):
    updates = []
    responses = iter([
        "not-json",
        '[{"id":1,"translation":"甲"},{"id":2,"translation":"乙"}]',
        '[{"id":1,"translation":"丙"},{"id":2,"translation":"丁"}]',
    ])
    translator = LlamaCliTranslator(invoke=lambda prompt: next(responses), batch_size=4)
    cues = [SubtitleCue(i * 1000, (i + 1) * 1000, str(i), language="ja") for i in range(4)]
    translator.translate(cues, "ja", progress=lambda current, total: updates.append((current, total)))
    self.assertEqual(updates, [(0, 4), (2, 4), (4, 4)])
```

- [ ] **Step 2: Run the two tests and verify RED**

Run:

```powershell
subtitle_tool\.venv\Scripts\python.exe -m unittest subtitle_tool.tests.test_backends -v
```

Expected: `TypeError` because `transcribe()` and `translate()` do not accept `progress`.

- [ ] **Step 3: Add ASR counter callback**

Change `_SherpaRecognizerBase.transcribe` to:

```python
def transcribe(self, audio_path: Path, language: str, progress=None) -> list[SubtitleCue]:
    samples, sample_rate = MediaTools.read_pcm16_wave(audio_path)
    regions = detect_speech_regions(samples, sample_rate=sample_rate)
    if progress is not None:
        progress(0, len(regions))
    cues: list[SubtitleCue] = []
    for index, region in enumerate(regions, start=1):
        start_sample = region.start_ms * sample_rate // 1000
        end_sample = region.end_ms * sample_rate // 1000
        text, detected = self.recognize(samples[start_sample:end_sample], sample_rate)
        if text:
            cues.append(SubtitleCue(region.start_ms, region.end_ms, text, language=detected))
        if progress is not None:
            progress(index, len(regions))
    return cues
```

- [ ] **Step 4: Add translation counter callback without double counting retries**

Extend `_translate_resilient` with `on_completed` and call it only after a successful batch or a final one-cue failure:

```python
def _translate_resilient(self, cues, language, on_completed=None):
    try:
        translated = self._translate_batch(cues, language)
        if on_completed is not None:
            on_completed(len(cues))
        return translated
    except (RuntimeError, TranslationProtocolError):
        if len(cues) == 1:
            if on_completed is not None:
                on_completed(1)
            return ["[翻译失败]"]
        midpoint = len(cues) // 2
        return self._translate_resilient(cues[:midpoint], language, on_completed) + self._translate_resilient(
            cues[midpoint:], language, on_completed
        )

def translate(self, cues, source_language, progress=None):
    total = len(cues)
    completed = 0
    if progress is not None:
        progress(0, total)

    def on_completed(count):
        nonlocal completed
        completed += count
        if progress is not None:
            progress(completed, total)

    result = []
    for offset in range(0, total, self.batch_size):
        batch = list(cues[offset : offset + self.batch_size])
        translations = self._translate_resilient(batch, source_language, on_completed)
        result.extend(replace(cue, translated_text=text) for cue, text in zip(batch, translations))
    return result
```

- [ ] **Step 5: Run backend and full tests**

```powershell
subtitle_tool\.venv\Scripts\python.exe -m unittest subtitle_tool.tests.test_backends -v
subtitle_tool\.venv\Scripts\python.exe -m unittest discover -s subtitle_tool/tests -v
```

Expected: all tests pass and counter sequences are monotonic.

- [ ] **Step 6: Commit backend counters**

```powershell
git add subtitle_tool/src/movsub_gen/asr.py subtitle_tool/src/movsub_gen/translation.py subtitle_tool/tests/test_backends.py
git commit -m "feat: report ASR and translation progress"
```

---

### Task 3: Pipeline Events and CLI Wiring

**Files:**
- Modify: `subtitle_tool/src/movsub_gen/pipeline.py`
- Modify: `subtitle_tool/src/movsub_gen/cli.py`
- Modify: `subtitle_tool/tests/test_pipeline.py`
- Modify: `subtitle_tool/tests/test_cli.py`

**Interfaces:**
- Consumes: `ProgressEvent` and `TerminalProgress` from Task 1; backend counter callbacks from Task 2.
- Produces: `GenerationPipeline.generate(..., progress=None, video_index=1, video_total=1)` and CLI flag `--no-progress`.

- [ ] **Step 1: Write failing pipeline event test**

Add a callback to the existing fake pipeline test:

```python
events = []
result = pipeline.generate(video, config, progress=events.append, video_index=2, video_total=3)
self.assertEqual(
    [event.stage for event in events],
    ["audio", "audio", "asr", "asr", "translation", "translation", "writing", "writing", "completed"],
)
self.assertTrue(all(event.video_index == 2 and event.video_total == 3 for event in events))
self.assertEqual(events[-1].current, 1)
self.assertEqual(events[-1].total, 1)
```

Update fake ASR/translator method signatures to accept a counter callback and report `(0, 1)` then `(1, 1)`.

Add a second test using `GenerationConfig(language="auto", force=True, cache_root=root / "cache")`: run once to populate cache, clear `events`, run again, and assert that audio, ASR, and translation events each contain `message="缓存命中"`.

- [ ] **Step 2: Write failing CLI flag and stdout isolation tests**

Add to `test_cli.py`:

```python
def test_generate_exposes_no_progress_flag(self):
    args = build_parser().parse_args(["generate", "movie.mp4", "--no-progress"])
    self.assertTrue(args.no_progress)

def test_progress_renderer_uses_stderr_not_stdout(self):
    stdout = io.StringIO()
    stderr = io.StringIO()
    renderer = TerminalProgress(stream=stderr, interactive=True, clock=lambda: 0.0, started_at=0.0)
    with redirect_stdout(stdout):
        renderer.update(ProgressEvent(Path("movie.mp4"), 1, 1, "translation", 1, 2))
        print(json.dumps({"ok": True}))
    self.assertEqual(json.loads(stdout.getvalue()), {"ok": True})
    self.assertIn("翻译 1/2", stderr.getvalue())
```

- [ ] **Step 3: Run pipeline and CLI tests and verify RED**

```powershell
subtitle_tool\.venv\Scripts\python.exe -m unittest subtitle_tool.tests.test_pipeline subtitle_tool.tests.test_cli -v
```

Expected: missing `progress` parameters and missing `--no-progress` flag.

- [ ] **Step 4: Emit pipeline events**

Import `ProgressEvent`, extend `generate`, and add a local emitter:

```python
def generate(self, source, config, *, progress=None, video_index=1, video_total=1):
    source = source.resolve()

    def emit(stage, current=None, total=None, message=None):
        if progress is not None:
            progress(ProgressEvent(source, video_index, video_total, stage, current, total, message))
```

Emit these events:

```python
emit("audio", 0, 1)
# extract or load cache
emit("audio", 1, 1, "缓存命中" if audio_meta is not None and audio_path.is_file() else None)

emit("asr", 0, None)
cues = self.asr.transcribe(
    audio_path,
    config.language,
    progress=lambda current, total: emit("asr", current, total),
)

translated = self.translator.translate(
    cues,
    detected_language,
    progress=lambda current, total: emit("translation", current, total),
)

emit("writing", 0, 1)
# atomic writes
emit("writing", 1, 1)
emit("completed", len(translated), len(translated))
```

For cache hits, emit a single completed stage event with `message="缓存命中"`. Before an early skipped return, emit `skipped` with the report cue count.

- [ ] **Step 5: Wire renderer into CLI and guarantee finish on exceptions**

Add parser flag:

```python
generate.add_argument("--no-progress", action="store_true", help="disable progress output")
```

Create one renderer after video discovery:

```python
progress = TerminalProgress(enabled=not args.no_progress)
try:
    for index, video in enumerate(videos, start=1):
        result = pipeline.generate(
            video,
            GenerationConfig(language=args.language, force=args.force, cache_root=args.cache_dir),
            progress=progress.update,
            video_index=index,
            video_total=len(videos),
        )
        # existing result collection
finally:
    progress.finish()
```

In the outer exception path, call `progress.update(ProgressEvent(..., stage="failed", message=str(error)))` only when a renderer and current source exist, then call `finish()`. Keep final JSON on stdout and all progress on stderr.

- [ ] **Step 6: Run focused and full tests**

```powershell
subtitle_tool\.venv\Scripts\python.exe -m unittest subtitle_tool.tests.test_pipeline subtitle_tool.tests.test_cli -v
subtitle_tool\.venv\Scripts\python.exe -m unittest discover -s subtitle_tool/tests -v
```

Expected: all tests pass; JSON isolation test parses stdout without trimming progress text.

- [ ] **Step 7: Commit integration**

```powershell
git add subtitle_tool/src/movsub_gen/pipeline.py subtitle_tool/src/movsub_gen/cli.py subtitle_tool/tests/test_pipeline.py subtitle_tool/tests/test_cli.py
git commit -m "feat: show generate progress in CLI"
```

---

### Task 4: Documentation and Real Runtime Verification

**Files:**
- Modify: `subtitle_tool/README.md`

**Interfaces:**
- Consumes: installed `movsub-gen`, existing `.test-output/e2e-en.mp4`, and current CUDA/SenseVoice paths.
- Produces: documented terminal behavior and verified real progress output.

- [ ] **Step 1: Update README with progress behavior**

Add a section containing:

```markdown
## 进度显示

`generate` 默认在终端同一行显示真实处理进度：

```text
视频 2/10 | 翻译 48/320 | 15% | 已用时 00:01:24
```

进度写入 stderr，因此 `--json` 的 stdout 仍是纯 JSON。重定向 stderr 时会自动改为阶段日志；脚本可使用 `--no-progress` 完全关闭进度。
```

- [ ] **Step 2: Run complete automated verification**

```powershell
subtitle_tool\.venv\Scripts\python.exe -m unittest discover -s subtitle_tool/tests -v
subtitle_tool\.venv\Scripts\python.exe -m compileall -q subtitle_tool/src
subtitle_tool\.venv\Scripts\python.exe -m pip check
```

Expected: every test passes, compileall exits 0, and pip reports `No broken requirements found.`

- [ ] **Step 3: Verify real interactive progress and artifacts**

Run in a PTY:

```powershell
subtitle_tool\.venv\Scripts\movsub-gen.exe generate subtitle_tool\.test-output\e2e-en.mp4 --language auto --force
```

Expected: the same terminal line advances through audio, recognition, translation, and writing; it ends with a newline and produces both `e2e-en.srt` and `e2e-en.ass`.

- [ ] **Step 4: Verify JSON stdout and separate stderr**

Run with stdout and stderr captured independently:

```powershell
subtitle_tool\.venv\Scripts\movsub-gen.exe --json generate subtitle_tool\.test-output\e2e-en.mp4 --language auto --force 1>subtitle_tool\.test-output\progress-result.json 2>subtitle_tool\.test-output\progress.log
subtitle_tool\.venv\Scripts\python.exe -c "import json; print(json.load(open(r'subtitle_tool\.test-output\progress-result.json', encoding='utf-8'))['ok'])"
```

Expected: Python prints `True`; `progress.log` contains stages and `progress-result.json` contains no progress text.

- [ ] **Step 5: Verify disabled mode**

```powershell
subtitle_tool\.venv\Scripts\movsub-gen.exe --json generate subtitle_tool\.test-output\e2e-en.mp4 --no-progress 1>subtitle_tool\.test-output\no-progress.json 2>subtitle_tool\.test-output\no-progress.log
```

Expected: command exits 0 and `no-progress.log` is empty.

- [ ] **Step 6: Commit docs and verification-facing changes**

```powershell
git add subtitle_tool/README.md
git commit -m "docs: explain subtitle generation progress"
```
