# MovSub Portable Desktop Subtitle App Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build a no-install Windows desktop application that accepts dragged videos or folders, shows real local subtitle-generation progress, and writes a new MKV containing a selectable bilingual subtitle track.

**Architecture:** Keep the existing Python subtitle pipeline as a Qt-independent core, add explicit progress/cancellation contracts and an atomic MKV muxer, then place a sequential job queue and PySide6 GUI above it. Package the GUI, Python runtime, ffmpeg/ffprobe, CUDA llama.cpp, and native dependencies as a PyInstaller one-folder ZIP while keeping Qwen and SenseVoice model paths external.

**Tech Stack:** Python 3.10+, `unittest`, PySide6 6.x, PyInstaller 6.x, sherpa-onnx, NumPy, ffmpeg/ffprobe, CUDA llama.cpp, PowerShell.

## Global Constraints

- Target Windows 10/11 x64 on the current RTX 4060 Ti 16 GB machine.
- Run exactly one inference job at a time; never load competing Qwen jobs.
- Preserve the source video unconditionally; source and destination paths must never be equal.
- Default output is `<source_stem>_中字.mkv`; video/audio/existing streams are copied without re-encoding.
- The generated ASS track is default-enabled, uses language `chi`, and is titled `中日双语` or `中英双语` after language detection.
- Do not leave SRT, ASS, or report sidecars beside the source unless export is explicitly enabled.
- Use only real progress: media time for ffmpeg stages, region count for ASR, cue count for translation, and video index for the queue.
- Cancellation preserves valid stage caches and removes only temporary artifacts owned by the cancelled job.
- GUI modules may import core modules; core modules must not import PySide6.
- Keep the existing `movsub-gen` CLI and its JSON output functional.
- Do not modify the unrelated Android application under `app/`.
- Use TDD and make the focused commit listed at the end of every task.

---

## File Structure

### Core files

- Create `subtitle_tool/src/movsub_gen/progress.py`: immutable stage events, cancellation token, cancellation exception.
- Create `subtitle_tool/src/movsub_gen/processes.py`: owned child-process execution, streaming line callbacks, process-tree cancellation.
- Create `subtitle_tool/src/movsub_gen/settings.py`: portable path resolution, validated JSON settings, atomic persistence.
- Create `subtitle_tool/src/movsub_gen/mux.py`: output naming, collision policy, MKV mux command, ffprobe verification, atomic promotion.
- Create `subtitle_tool/src/movsub_gen/queue.py`: Qt-independent job data and sequential queue state machine.
- Create `subtitle_tool/src/movsub_gen/runtime.py`: dependency checks and construction of configured backends/pipeline.
- Modify `subtitle_tool/src/movsub_gen/media.py`: media metadata plus streamed ffmpeg progress and cancellation.
- Modify `subtitle_tool/src/movsub_gen/asr.py`: ASR region-count progress and cancellation.
- Modify `subtitle_tool/src/movsub_gen/translation.py`: cue-count progress and cancellable llama process ownership.
- Modify `subtitle_tool/src/movsub_gen/pipeline.py`: cached subtitle artifacts, embedded output, progress events, mux verification, optional sidecars.
- Modify `subtitle_tool/src/movsub_gen/cli.py`: adapt to the shared runtime and extended result without changing existing commands or exit codes.

### Desktop files

- Create `subtitle_tool/src/movsub_gen/desktop.py`: desktop process entry point and logging setup.
- Create `subtitle_tool/src/movsub_gen/gui/__init__.py`: GUI package marker.
- Create `subtitle_tool/src/movsub_gen/gui/worker.py`: QThread worker adapter around the queue/core.
- Create `subtitle_tool/src/movsub_gen/gui/task_model.py`: `QAbstractTableModel` adapter for queue rows.
- Create `subtitle_tool/src/movsub_gen/gui/settings_dialog.py`: model/runtime/output settings editor.
- Create `subtitle_tool/src/movsub_gen/gui/main_window.py`: drag-and-drop main window and user commands.

### Packaging and documentation

- Create `subtitle_tool/packaging/MovSub.spec`: one-folder PyInstaller definition and native collections.
- Create `subtitle_tool/packaging/desktop_entry.py`: stable absolute-import entry script for PyInstaller.
- Create `subtitle_tool/packaging/build-portable.ps1`: reproducible build, runtime copy, smoke test, and ZIP creation.
- Create `subtitle_tool/packaging/smoke-test.ps1`: extracted-artifact launch and diagnostic verification.
- Modify `subtitle_tool/pyproject.toml`: PySide6 dependency, desktop script, packaging extras.
- Modify `subtitle_tool/.gitignore`: build, dist, staging, and generated archives.
- Modify `subtitle_tool/README.md`: portable GUI usage, model setup, output, cancellation, and build instructions.

### Tests

- Create `subtitle_tool/tests/test_progress.py`.
- Create `subtitle_tool/tests/test_processes.py`.
- Create `subtitle_tool/tests/test_settings.py`.
- Create `subtitle_tool/tests/test_mux.py`.
- Create `subtitle_tool/tests/test_queue.py`.
- Create `subtitle_tool/tests/test_runtime.py`.
- Create `subtitle_tool/tests/test_gui.py`.
- Create `subtitle_tool/tests/test_mux_integration.py`.
- Modify `subtitle_tool/tests/test_backends.py`.
- Modify `subtitle_tool/tests/test_pipeline.py`.
- Modify `subtitle_tool/tests/test_cli.py`.

---

### Task 0: Record and Verify the CLI Baseline

**Files:**
- Verify: `subtitle_tool/src/movsub_gen/*.py`
- Verify: `subtitle_tool/tests/*.py`

**Interfaces:**
- Consumes: existing `movsub-gen doctor|inspect|generate` entry point.
- Produces: a recorded green baseline before changing shared core behavior.

- [ ] **Step 1: Run the existing unit suite**

Run:

```powershell
subtitle_tool\.venv\Scripts\python.exe -m unittest discover -s subtitle_tool\tests -v
```

Expected: all current tests pass. Record the exact count in the implementation notes for Task 0.

- [ ] **Step 2: Compile the existing package**

Run:

```powershell
subtitle_tool\.venv\Scripts\python.exe -m compileall -q subtitle_tool\src
```

Expected: exit code `0` and no output.

- [ ] **Step 3: Confirm unrelated Android changes stay out of scope**

Run:

```powershell
git status --short
```

Expected: pre-existing changes under `app/` may be present; no task in this plan stages them.

No commit is required for this verification-only task.

---

### Task 1: Progress and Cancellation Domain Contracts

**Files:**
- Create: `subtitle_tool/src/movsub_gen/progress.py`
- Create: `subtitle_tool/tests/test_progress.py`

**Interfaces:**
- Consumes: no project-specific dependency.
- Produces: `StageName`, `ProgressEvent`, `ProgressCallback`, `CancellationToken`, `OperationCancelled`, `GlobalRuntimeError`, and `NO_PROGRESS`.

- [ ] **Step 1: Write failing progress and cancellation tests**

Create `subtitle_tool/tests/test_progress.py`:

```python
import unittest
from pathlib import Path

from movsub_gen.progress import CancellationToken, OperationCancelled, ProgressEvent


class ProgressEventTests(unittest.TestCase):
    def test_rejects_invalid_counts(self):
        with self.assertRaisesRegex(ValueError, "current"):
            ProgressEvent(Path("movie.mkv"), "translation", current=2, total=1)

    def test_accepts_real_media_time(self):
        event = ProgressEvent(Path("movie.mkv"), "muxing", current=1250, total=5000)
        self.assertEqual(event.percent, 25)


class CancellationTokenTests(unittest.TestCase):
    def test_cancel_is_sticky_and_raises_domain_exception(self):
        token = CancellationToken()
        self.assertFalse(token.cancelled)
        token.cancel()
        self.assertTrue(token.cancelled)
        with self.assertRaises(OperationCancelled):
            token.raise_if_cancelled()


if __name__ == "__main__":
    unittest.main()
```

- [ ] **Step 2: Run the tests and verify RED**

Run:

```powershell
subtitle_tool\.venv\Scripts\python.exe -m unittest subtitle_tool.tests.test_progress -v
```

Expected: FAIL with `ModuleNotFoundError: No module named 'movsub_gen.progress'`.

- [ ] **Step 3: Implement the domain contracts**

Create `subtitle_tool/src/movsub_gen/progress.py`:

```python
from __future__ import annotations

import threading
from collections.abc import Callable
from dataclasses import dataclass
from pathlib import Path
from typing import Literal


StageName = Literal[
    "preparing",
    "audio",
    "asr",
    "translation",
    "muxing",
    "verifying",
    "completed",
    "skipped",
    "cancelled",
    "failed",
]


class OperationCancelled(RuntimeError):
    pass


class GlobalRuntimeError(RuntimeError):
    """A model/CUDA/runtime failure that will affect later queue items."""


class CancellationToken:
    def __init__(self) -> None:
        self._event = threading.Event()

    @property
    def cancelled(self) -> bool:
        return self._event.is_set()

    def cancel(self) -> None:
        self._event.set()

    def raise_if_cancelled(self) -> None:
        if self.cancelled:
            raise OperationCancelled("operation cancelled")


@dataclass(frozen=True, slots=True)
class ProgressEvent:
    source: Path
    stage: StageName
    current: int | None = None
    total: int | None = None
    message: str | None = None

    def __post_init__(self) -> None:
        if self.current is not None and self.current < 0:
            raise ValueError("current must be non-negative")
        if self.total is not None and self.total < 0:
            raise ValueError("total must be non-negative")
        if self.current is not None and self.total is not None and self.current > self.total:
            raise ValueError("current must not exceed total")

    @property
    def percent(self) -> int | None:
        if self.current is None or not self.total:
            return None
        return min(100, self.current * 100 // self.total)


ProgressCallback = Callable[[ProgressEvent], None]


def NO_PROGRESS(event: ProgressEvent) -> None:
    return None
```

- [ ] **Step 4: Run focused and full tests**

Run:

```powershell
subtitle_tool\.venv\Scripts\python.exe -m unittest subtitle_tool.tests.test_progress -v
subtitle_tool\.venv\Scripts\python.exe -m unittest discover -s subtitle_tool\tests -v
```

Expected: progress tests pass and the existing suite remains green.

- [ ] **Step 5: Commit**

```powershell
git add subtitle_tool/src/movsub_gen/progress.py subtitle_tool/tests/test_progress.py
git commit -m "feat: add progress and cancellation contracts"
```

---

### Task 2: Owned Child Processes and Process-Tree Cancellation

**Files:**
- Create: `subtitle_tool/src/movsub_gen/processes.py`
- Create: `subtitle_tool/tests/test_processes.py`

**Interfaces:**
- Consumes: `CancellationToken`, `OperationCancelled` from Task 1.
- Produces: `ProcessResult`, `ManagedProcessRunner.run(argv, *, token, on_stdout_line, on_stderr_line, cwd)`, and `ManagedProcessRunner.cancel_active()`.

- [ ] **Step 1: Write failing ownership and cancellation tests**

Create `subtitle_tool/tests/test_processes.py`:

```python
import sys
import threading
import time
import unittest

from movsub_gen.processes import ManagedProcessRunner
from movsub_gen.progress import CancellationToken, OperationCancelled


class ManagedProcessRunnerTests(unittest.TestCase):
    def test_streams_stdout_lines_and_returns_output(self):
        lines = []
        result = ManagedProcessRunner().run(
            [sys.executable, "-c", "print('one'); print('two')"],
            token=CancellationToken(),
            on_stdout_line=lines.append,
        )
        self.assertEqual(result.returncode, 0)
        self.assertEqual(lines, ["one", "two"])
        self.assertIn("one", result.stdout)

    def test_cancellation_terminates_owned_process(self):
        runner = ManagedProcessRunner()
        token = CancellationToken()
        errors = []

        def target():
            try:
                runner.run(
                    [sys.executable, "-c", "import time; time.sleep(30)"],
                    token=token,
                )
            except Exception as error:
                errors.append(error)

        thread = threading.Thread(target=target)
        thread.start()
        time.sleep(0.2)
        token.cancel()
        thread.join(5)
        self.assertFalse(thread.is_alive())
        self.assertIsInstance(errors[0], OperationCancelled)


if __name__ == "__main__":
    unittest.main()
```

- [ ] **Step 2: Run the tests and verify RED**

Run:

```powershell
subtitle_tool\.venv\Scripts\python.exe -m unittest subtitle_tool.tests.test_processes -v
```

Expected: FAIL because `movsub_gen.processes` does not exist.

- [ ] **Step 3: Implement streaming execution and Windows process-tree termination**

Create `subtitle_tool/src/movsub_gen/processes.py` with these public definitions and the shown cancellation loop:

```python
from __future__ import annotations

import os
import queue
import subprocess
import threading
from collections.abc import Callable, Sequence
from dataclasses import dataclass
from pathlib import Path

from .progress import CancellationToken, OperationCancelled


@dataclass(frozen=True, slots=True)
class ProcessResult:
    returncode: int
    stdout: str
    stderr: str


LineCallback = Callable[[str], None]


class ManagedProcessRunner:
    def __init__(self) -> None:
        self._lock = threading.Lock()
        self._active: subprocess.Popen[str] | None = None

    def cancel_active(self) -> None:
        with self._lock:
            process = self._active
        if process is None or process.poll() is not None:
            return
        if os.name == "nt":
            subprocess.run(
                ["taskkill", "/PID", str(process.pid), "/T", "/F"],
                capture_output=True,
                check=False,
            )
        else:
            process.terminate()

    def run(
        self,
        argv: Sequence[str],
        *,
        token: CancellationToken,
        on_stdout_line: LineCallback | None = None,
        on_stderr_line: LineCallback | None = None,
        cwd: Path | None = None,
    ) -> ProcessResult:
        creationflags = subprocess.CREATE_NEW_PROCESS_GROUP if os.name == "nt" else 0
        process = subprocess.Popen(
            list(argv),
            cwd=str(cwd) if cwd else None,
            stdin=subprocess.DEVNULL,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
            encoding="utf-8",
            errors="replace",
            creationflags=creationflags,
        )
        with self._lock:
            self._active = process
        messages: queue.Queue[tuple[str, str | None]] = queue.Queue()

        def read_stream(name: str, stream) -> None:
            try:
                for line in iter(stream.readline, ""):
                    messages.put((name, line.rstrip("\r\n")))
            finally:
                messages.put((name, None))

        threads = [
            threading.Thread(target=read_stream, args=("stdout", process.stdout), daemon=True),
            threading.Thread(target=read_stream, args=("stderr", process.stderr), daemon=True),
        ]
        for thread in threads:
            thread.start()
        output = {"stdout": [], "stderr": []}
        closed: set[str] = set()
        try:
            while len(closed) < 2 or process.poll() is None:
                if token.cancelled:
                    self.cancel_active()
                    process.wait(timeout=5)
                    raise OperationCancelled("operation cancelled")
                try:
                    name, line = messages.get(timeout=0.05)
                except queue.Empty:
                    continue
                if line is None:
                    closed.add(name)
                    continue
                output[name].append(line)
                callback = on_stdout_line if name == "stdout" else on_stderr_line
                if callback is not None:
                    callback(line)
            return ProcessResult(
                process.wait(),
                "\n".join(output["stdout"]),
                "\n".join(output["stderr"]),
            )
        finally:
            with self._lock:
                if self._active is process:
                    self._active = None
```

- [ ] **Step 4: Run focused tests twice to expose timing flakes**

Run:

```powershell
subtitle_tool\.venv\Scripts\python.exe -m unittest subtitle_tool.tests.test_processes -v
subtitle_tool\.venv\Scripts\python.exe -m unittest subtitle_tool.tests.test_processes -v
```

Expected: both runs pass and the sleeping child is gone before each test exits.

- [ ] **Step 5: Commit**

```powershell
git add subtitle_tool/src/movsub_gen/processes.py subtitle_tool/tests/test_processes.py
git commit -m "feat: own and cancel runtime processes"
```

---

### Task 3: Portable Paths and Persistent Settings

**Files:**
- Create: `subtitle_tool/src/movsub_gen/settings.py`
- Create: `subtitle_tool/tests/test_settings.py`

**Interfaces:**
- Consumes: `Path`, `sys.frozen`, and `sys.executable`.
- Produces: `portable_root()`, `AppSettings`, `SettingsStore.load()`, `SettingsStore.save(settings)`.

- [ ] **Step 1: Write failing portable settings tests**

Create `subtitle_tool/tests/test_settings.py`:

```python
import json
import tempfile
import unittest
from pathlib import Path

from movsub_gen.settings import AppSettings, SettingsStore


class SettingsStoreTests(unittest.TestCase):
    def test_round_trip_preserves_paths_and_options(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            store = SettingsStore(Path(temp_dir))
            expected = AppSettings(
                llm_model=Path("D:/Models/qwen.gguf"),
                asr_model=Path("D:/Models/sensevoice"),
                gpu_layers=99,
                recursive=True,
                export_srt=False,
                export_ass=False,
                collision_policy="skip",
            )
            store.save(expected)
            self.assertEqual(store.load(), expected)

    def test_invalid_json_is_quarantined_and_defaults_are_returned(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            (root / "data").mkdir()
            (root / "data" / "settings.json").write_text("not-json", encoding="utf-8")
            loaded = SettingsStore(root).load()
            self.assertEqual(loaded.collision_policy, "skip")
            self.assertTrue((root / "data" / "settings.invalid.json").is_file())

    def test_saved_json_uses_schema_version_one(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            store = SettingsStore(Path(temp_dir))
            store.save(AppSettings())
            payload = json.loads(store.path.read_text(encoding="utf-8"))
            self.assertEqual(payload["schema_version"], 1)


if __name__ == "__main__":
    unittest.main()
```

- [ ] **Step 2: Run the tests and verify RED**

Run:

```powershell
subtitle_tool\.venv\Scripts\python.exe -m unittest subtitle_tool.tests.test_settings -v
```

Expected: FAIL because `movsub_gen.settings` does not exist.

- [ ] **Step 3: Implement schema-versioned atomic settings**

Create `subtitle_tool/src/movsub_gen/settings.py` with the following public model and exact defaults:

```python
from __future__ import annotations

import json
import os
import sys
import tempfile
from dataclasses import asdict, dataclass, fields
from pathlib import Path
from typing import Literal


CollisionPolicy = Literal["skip", "overwrite", "auto-number"]


def portable_root() -> Path:
    if getattr(sys, "frozen", False):
        return Path(sys.executable).resolve().parent
    return Path(__file__).resolve().parents[2]


@dataclass(frozen=True, slots=True)
class AppSettings:
    llm_model: Path = Path(r"D:\Code\Aitools\Qwen3-8B-Q4_K_M.gguf")
    asr_model: Path = Path(
        r"D:\Code\AndroidWork\Movsubhelper\models-local\sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17"
    )
    language: str = "auto"
    gpu_layers: int = 99
    batch_size: int = 24
    recursive: bool = False
    export_srt: bool = False
    export_ass: bool = False
    collision_policy: CollisionPolicy = "skip"
    output_directory: Path | None = None


class SettingsStore:
    def __init__(self, root: Path | None = None) -> None:
        self.root = (root or portable_root()).resolve()
        self.path = self.root / "data" / "settings.json"

    def load(self) -> AppSettings:
        if not self.path.is_file():
            return AppSettings()
        try:
            payload = json.loads(self.path.read_text(encoding="utf-8"))
            if payload.get("schema_version") != 1:
                raise ValueError("unsupported settings schema")
            allowed = {field.name for field in fields(AppSettings)}
            values = {key: value for key, value in payload.items() if key in allowed}
            for name in ("llm_model", "asr_model", "output_directory"):
                if values.get(name) is not None:
                    values[name] = Path(values[name])
            return AppSettings(**values)
        except (OSError, ValueError, TypeError, json.JSONDecodeError):
            invalid = self.path.with_name("settings.invalid.json")
            os.replace(self.path, invalid)
            return AppSettings()

    def save(self, settings: AppSettings) -> None:
        self.path.parent.mkdir(parents=True, exist_ok=True)
        payload = asdict(settings)
        payload["schema_version"] = 1
        for name in ("llm_model", "asr_model", "output_directory"):
            if payload[name] is not None:
                payload[name] = str(payload[name])
        handle, temporary = tempfile.mkstemp(prefix="settings.", suffix=".json", dir=self.path.parent)
        try:
            with os.fdopen(handle, "w", encoding="utf-8", newline="\n") as stream:
                json.dump(payload, stream, ensure_ascii=False, indent=2, sort_keys=True)
                stream.flush()
                os.fsync(stream.fileno())
            os.replace(temporary, self.path)
        finally:
            if os.path.exists(temporary):
                os.unlink(temporary)
```

- [ ] **Step 4: Run focused and full tests**

Run:

```powershell
subtitle_tool\.venv\Scripts\python.exe -m unittest subtitle_tool.tests.test_settings -v
subtitle_tool\.venv\Scripts\python.exe -m unittest discover -s subtitle_tool\tests -v
```

Expected: all tests pass.

- [ ] **Step 5: Commit**

```powershell
git add subtitle_tool/src/movsub_gen/settings.py subtitle_tool/tests/test_settings.py
git commit -m "feat: persist portable desktop settings"
```

---

### Task 4: Real Progress and Cancellation in Media, ASR, and Translation Backends

**Files:**
- Modify: `subtitle_tool/src/movsub_gen/media.py`
- Modify: `subtitle_tool/src/movsub_gen/asr.py`
- Modify: `subtitle_tool/src/movsub_gen/translation.py`
- Modify: `subtitle_tool/tests/test_backends.py`

**Interfaces:**
- Consumes: `CancellationToken`, `ManagedProcessRunner`, and `ProcessResult` from Tasks 1-2.
- Produces: backend methods with keyword arguments `on_progress: Callable[[int, int], None]` and `token: CancellationToken`; `parse_ffmpeg_progress(line) -> int | None` returns processed milliseconds.

- [ ] **Step 1: Add failing media, ASR, translation progress, and cancellation tests**

Append these tests to `subtitle_tool/tests/test_backends.py` and add the required imports for `CancellationToken`, `GlobalRuntimeError`, `OperationCancelled`, and `ProcessResult`:

```python
class ProgressAwareBackendTests(unittest.TestCase):
    def test_ffmpeg_progress_uses_processed_media_milliseconds(self):
        from movsub_gen.media import parse_ffmpeg_progress

        self.assertEqual(parse_ffmpeg_progress("out_time_us=1250000"), 1250)
        self.assertIsNone(parse_ffmpeg_progress("progress=continue"))

    def test_asr_reports_each_completed_region(self):
        recognizer = object.__new__(SenseVoiceRecognizer)
        recognizer.model_id = "fake"
        recognizer.recognize = lambda samples, sample_rate: ("hello", "en")
        progress = []
        with tempfile.TemporaryDirectory() as temp_dir:
            audio = Path(temp_dir) / "audio.wav"
            with wave.open(str(audio), "wb") as output:
                output.setnchannels(1)
                output.setsampwidth(2)
                output.setframerate(16000)
                output.writeframes((b"\x10\x27\xf0\xd8" * 16000))
            cues = recognizer.transcribe(
                audio,
                "en",
                on_progress=lambda current, total: progress.append((current, total)),
                token=CancellationToken(),
            )
        self.assertTrue(cues)
        self.assertEqual(progress[-1][0], progress[-1][1])

    def test_translation_reports_completed_cues(self):
        translator = LlamaCliTranslator(
            invoke=lambda prompt: '[{"id":1,"translation":"甲"},{"id":2,"translation":"乙"}]',
            batch_size=2,
        )
        cues = [
            SubtitleCue(0, 1000, "a", language="en"),
            SubtitleCue(1000, 2000, "b", language="en"),
        ]
        progress = []
        translator.translate(
            cues,
            "en",
            on_progress=lambda current, total: progress.append((current, total)),
            token=CancellationToken(),
        )
        self.assertEqual(progress, [(2, 2)])

    def test_cancelled_translation_does_not_invoke_model(self):
        invoked = []
        translator = LlamaCliTranslator(invoke=lambda prompt: invoked.append(prompt) or "[]")
        token = CancellationToken()
        token.cancel()
        with self.assertRaises(OperationCancelled):
            translator.translate(
                [SubtitleCue(0, 1000, "a", language="en")],
                "en",
                token=token,
            )
        self.assertEqual(invoked, [])

    def test_cuda_out_of_memory_is_not_downgraded_to_translation_failure(self):
        runner = type(
            "Runner",
            (),
            {"run": lambda self, command, **kwargs: ProcessResult(1, "", "CUDA out of memory")},
        )()
        translator = LlamaCliTranslator(
            executable=Path("llama-cli.exe"),
            model=Path("qwen.gguf"),
            process_runner=runner,
        )
        with self.assertRaises(GlobalRuntimeError):
            translator.translate(
                [SubtitleCue(0, 1000, "a", language="en")],
                "en",
                token=CancellationToken(),
            )
```

- [ ] **Step 2: Run the backend suite and verify RED**

Run:

```powershell
subtitle_tool\.venv\Scripts\python.exe -m unittest subtitle_tool.tests.test_backends -v
```

Expected: FAIL because the progress parser and keyword arguments do not exist.

- [ ] **Step 3: Add streamed ffmpeg progress to `MediaTools.extract_audio`**

Add this parser and extend `MediaTools.__init__` with `process_runner: ManagedProcessRunner | None = None`; retain the existing injected `runner` for `probe()` compatibility:

```python
from collections.abc import Callable

from .processes import ManagedProcessRunner
from .progress import CancellationToken


CountCallback = Callable[[int, int], None]


def parse_ffmpeg_progress(line: str) -> int | None:
    key, separator, value = line.partition("=")
    if separator and key == "out_time_us" and value.isdigit():
        return int(value) // 1000
    return None
```

Set `self.process_runner = process_runner or ManagedProcessRunner()` in `__init__`. Replace `extract_audio` with:

```python
    def extract_audio(
        self,
        source: Path,
        destination: Path,
        *,
        duration_ms: int,
        on_progress: CountCallback = lambda current, total: None,
        token: CancellationToken | None = None,
    ) -> None:
        token = token or CancellationToken()
        destination.parent.mkdir(parents=True, exist_ok=True)
        command = [
            self.ffmpeg,
            "-nostdin",
            "-hide_banner",
            "-loglevel",
            "error",
            "-progress",
            "pipe:1",
            "-y",
            "-i",
            str(source),
            "-vn",
            "-ac",
            "1",
            "-ar",
            "16000",
            "-c:a",
            "pcm_s16le",
            str(destination),
        ]

        def receive(line: str) -> None:
            processed = parse_ffmpeg_progress(line)
            if processed is not None:
                on_progress(min(processed, duration_ms), duration_ms)

        result = self.process_runner.run(command, token=token, on_stdout_line=receive)
        if result.returncode != 0:
            raise RuntimeError(result.stderr.strip() or "ffmpeg audio extraction failed")
        on_progress(duration_ms, duration_ms)
```

Update the existing extraction test to inject a fake object whose `run()` returns `ProcessResult(0, "", "")` and capture its argv.

- [ ] **Step 4: Add ASR region progress and cancellation**

Change `_SherpaRecognizerBase.transcribe` to this signature and loop:

```python
    def transcribe(
        self,
        audio_path: Path,
        language: str,
        *,
        on_progress: CountCallback = lambda current, total: None,
        token: CancellationToken | None = None,
    ) -> list[SubtitleCue]:
        token = token or CancellationToken()
        samples, sample_rate = MediaTools.read_pcm16_wave(audio_path)
        regions = detect_speech_regions(samples, sample_rate=sample_rate)
        cues: list[SubtitleCue] = []
        total = len(regions)
        for index, region in enumerate(regions, start=1):
            token.raise_if_cancelled()
            start_sample = region.start_ms * sample_rate // 1000
            end_sample = region.end_ms * sample_rate // 1000
            text, detected = self.recognize(samples[start_sample:end_sample], sample_rate)
            if text:
                cues.append(SubtitleCue(region.start_ms, region.end_ms, text, language=detected))
            on_progress(index, total)
        return cues
```

Import `Callable` from `collections.abc`, plus `CancellationToken`, and define `CountCallback = Callable[[int, int], None]` in `asr.py`.

- [ ] **Step 5: Make llama invocation owned, cancellable, and count-reporting**

Add `process_runner: ManagedProcessRunner | None = None` to `LlamaCliTranslator.__init__`, store `self.process_runner`, and pass a token through `_invoke`, `_translate_batch`, and `_translate_resilient`. The real invocation becomes:

```python
        result = self.process_runner.run(command, token=token)
        if result.returncode != 0:
            detail = result.stderr.strip() or "llama-cli failed"
            normalized = detail.lower()
            if any(marker in normalized for marker in ("out of memory", "failed to load model", "cuda error")):
                raise GlobalRuntimeError(detail)
            raise RuntimeError(detail)
        return result.stdout
```

Import `GlobalRuntimeError` and add `except GlobalRuntimeError: raise` before the recoverable `except (RuntimeError, TranslationProtocolError)` branch in `_translate_resilient` so batch splitting never hides a global runtime failure.

Replace `translate` with:

```python
    def translate(
        self,
        cues: Sequence[SubtitleCue],
        source_language: str,
        *,
        on_progress: Callable[[int, int], None] = lambda current, total: None,
        token: CancellationToken | None = None,
    ) -> list[SubtitleCue]:
        token = token or CancellationToken()
        result: list[SubtitleCue] = []
        total = len(cues)
        for offset in range(0, total, self.batch_size):
            token.raise_if_cancelled()
            batch = list(cues[offset : offset + self.batch_size])
            translations = self._translate_resilient(batch, source_language, token)
            result.extend(replace(cue, translated_text=text) for cue, text in zip(batch, translations))
            on_progress(len(result), total)
        return result
```

The custom `invoke` path must call `token.raise_if_cancelled()` immediately before invoking and immediately after it returns.

- [ ] **Step 6: Run backend, process, and full suites**

Run:

```powershell
subtitle_tool\.venv\Scripts\python.exe -m unittest subtitle_tool.tests.test_backends subtitle_tool.tests.test_processes -v
subtitle_tool\.venv\Scripts\python.exe -m unittest discover -s subtitle_tool\tests -v
```

Expected: all tests pass and no pre-existing backend behavior regresses.

- [ ] **Step 7: Commit**

```powershell
git add subtitle_tool/src/movsub_gen/media.py subtitle_tool/src/movsub_gen/asr.py subtitle_tool/src/movsub_gen/translation.py subtitle_tool/tests/test_backends.py
git commit -m "feat: report backend progress and support cancellation"
```

---

### Task 5: Atomic MKV Muxing and Verification

**Files:**
- Create: `subtitle_tool/src/movsub_gen/mux.py`
- Create: `subtitle_tool/tests/test_mux.py`

**Interfaces:**
- Consumes: `ManagedProcessRunner`, `CancellationToken`, and real media duration.
- Produces: `MuxError`, `OutputDecision`, `choose_output(source, output_directory, policy)`, `MkvMuxer.is_valid_embedded_output(path, token)`, and `MkvMuxer.mux(source, ass_path, destination, language, duration_ms, on_progress, token)`.

- [ ] **Step 1: Write failing naming, command, verification, and safety tests**

Create `subtitle_tool/tests/test_mux.py`:

```python
import tempfile
import unittest
from pathlib import Path

from movsub_gen.mux import MkvMuxer, MuxError, choose_output
from movsub_gen.processes import ProcessResult
from movsub_gen.progress import CancellationToken


class FakeRunner:
    def __init__(self, results):
        self.results = iter(results)
        self.commands = []

    def run(self, command, **kwargs):
        self.commands.append(command)
        if command[0] == "ffmpeg" and str(command[-1]).endswith(".tmp.mkv"):
            Path(command[-1]).write_bytes(b"muxed")
        return next(self.results)


class OutputNamingTests(unittest.TestCase):
    def test_default_output_is_sibling_chinese_mkv(self):
        decision = choose_output(Path("D:/Videos/movie.mp4"), None, "skip")
        self.assertEqual(decision.path, Path("D:/Videos/movie_中字.mkv"))
        self.assertFalse(decision.skip)

    def test_auto_number_never_selects_existing_path(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            source = root / "movie.mp4"
            source.write_bytes(b"source")
            (root / "movie_中字.mkv").write_bytes(b"old")
            decision = choose_output(source, None, "auto-number")
            self.assertEqual(decision.path.name, "movie_中字 (2).mkv")


class MuxerTests(unittest.TestCase):
    def test_existing_output_is_valid_only_with_video_and_default_bilingual_ass(self):
        report = ProcessResult(
            0,
            '{"streams":[{"codec_type":"video","codec_name":"h264"},{"codec_type":"subtitle","codec_name":"ass","tags":{"language":"chi","title":"中英双语"},"disposition":{"default":1}}]}',
            "",
        )
        runner = FakeRunner([report])
        with tempfile.TemporaryDirectory() as temp_dir:
            output = Path(temp_dir) / "movie_中字.mkv"
            output.write_bytes(b"mkv")
            self.assertTrue(MkvMuxer("ffmpeg", "ffprobe", runner).is_valid_embedded_output(output))

    def test_mux_maps_all_source_streams_and_marks_new_ass_default(self):
        probe_source = ProcessResult(
            0,
            '{"streams":[{"codec_type":"video","codec_name":"h264"},{"codec_type":"audio","codec_name":"aac"}]}',
            "",
        )
        probe_output = ProcessResult(
            0,
            '{"streams":[{"codec_type":"video","codec_name":"h264"},{"codec_type":"audio","codec_name":"aac"},{"codec_type":"subtitle","codec_name":"ass","tags":{"language":"chi","title":"中英双语"},"disposition":{"default":1}}]}',
            "",
        )
        runner = FakeRunner([probe_source, ProcessResult(0, "progress=end", ""), probe_output])
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            source = root / "movie.mp4"
            ass = root / "subtitle.ass"
            destination = root / "movie_中字.mkv"
            source.write_bytes(b"source")
            ass.write_text("[Script Info]", encoding="utf-8")
            result = MkvMuxer("ffmpeg", "ffprobe", runner).mux(
                source,
                ass,
                destination,
                "en",
                duration_ms=1000,
                token=CancellationToken(),
            )
            self.assertEqual(result, destination)
            self.assertTrue(destination.is_file())
        mux_command = runner.commands[1]
        self.assertIn("-map", mux_command)
        self.assertIn("0", mux_command)
        self.assertIn("1:0", mux_command)
        self.assertIn("-c", mux_command)
        self.assertIn("copy", mux_command)
        self.assertIn("title=中英双语", mux_command)

    def test_failed_verification_never_replaces_existing_destination(self):
        source_probe = ProcessResult(0, '{"streams":[{"codec_type":"video","codec_name":"h264"}]}', "")
        bad_probe = ProcessResult(0, '{"streams":[]}', "")
        runner = FakeRunner([source_probe, ProcessResult(0, "", ""), bad_probe])
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            source = root / "movie.mp4"
            ass = root / "subtitle.ass"
            destination = root / "movie_中字.mkv"
            source.write_bytes(b"source")
            ass.write_text("[Script Info]", encoding="utf-8")
            destination.write_bytes(b"valid-old")
            with self.assertRaises(MuxError):
                MkvMuxer("ffmpeg", "ffprobe", runner).mux(
                    source,
                    ass,
                    destination,
                    "en",
                    duration_ms=1000,
                    token=CancellationToken(),
                )
            self.assertEqual(destination.read_bytes(), b"valid-old")


if __name__ == "__main__":
    unittest.main()
```

- [ ] **Step 2: Run the tests and verify RED**

Run:

```powershell
subtitle_tool\.venv\Scripts\python.exe -m unittest subtitle_tool.tests.test_mux -v
```

Expected: FAIL because `movsub_gen.mux` does not exist.

- [ ] **Step 3: Implement collision decisions and source-safe path rules**

Create these definitions in `subtitle_tool/src/movsub_gen/mux.py`:

```python
from __future__ import annotations

import json
import os
import uuid
from collections.abc import Callable
from dataclasses import dataclass
from pathlib import Path

from .media import parse_ffmpeg_progress
from .processes import ManagedProcessRunner
from .progress import CancellationToken
from .settings import CollisionPolicy


class MuxError(RuntimeError):
    pass


@dataclass(frozen=True, slots=True)
class OutputDecision:
    path: Path
    skip: bool


def choose_output(
    source: Path,
    output_directory: Path | None,
    policy: CollisionPolicy,
) -> OutputDecision:
    directory = output_directory.resolve() if output_directory else source.resolve().parent
    candidate = directory / f"{source.stem}_中字.mkv"
    if candidate.resolve() == source.resolve():
        raise MuxError("source and destination must differ")
    if not candidate.exists():
        return OutputDecision(candidate, False)
    if policy == "skip":
        return OutputDecision(candidate, True)
    if policy == "overwrite":
        return OutputDecision(candidate, False)
    index = 2
    while True:
        numbered = directory / f"{source.stem}_中字 ({index}).mkv"
        if not numbered.exists():
            return OutputDecision(numbered, False)
        index += 1
```

- [ ] **Step 4: Implement muxing, metadata, stream comparison, and atomic promotion**

Add `MkvMuxer` with these exact public methods:

```python
class MkvMuxer:
    def __init__(
        self,
        ffmpeg: str,
        ffprobe: str,
        runner: ManagedProcessRunner | None = None,
    ) -> None:
        self.ffmpeg = ffmpeg
        self.ffprobe = ffprobe
        self.runner = runner or ManagedProcessRunner()

    def _probe(self, path: Path, token: CancellationToken) -> list[dict[str, object]]:
        result = self.runner.run(
            [self.ffprobe, "-v", "error", "-show_streams", "-of", "json", str(path)],
            token=token,
        )
        if result.returncode != 0:
            raise MuxError(result.stderr.strip() or "ffprobe failed")
        payload = json.loads(result.stdout)
        return list(payload.get("streams", []))

    def is_valid_embedded_output(self, path: Path, token: CancellationToken | None = None) -> bool:
        if not path.is_file():
            return False
        try:
            streams = self._probe(path, token or CancellationToken())
        except (MuxError, OSError, ValueError, json.JSONDecodeError):
            return False
        has_video = any(item.get("codec_type") == "video" for item in streams)
        has_bilingual = any(
            item.get("codec_type") == "subtitle"
            and item.get("codec_name") == "ass"
            and item.get("tags", {}).get("language") == "chi"
            and item.get("tags", {}).get("title") in {"中日双语", "中英双语"}
            and item.get("disposition", {}).get("default") == 1
            for item in streams
        )
        return has_video and has_bilingual

    @staticmethod
    def _verify(
        source_streams: list[dict[str, object]],
        output_streams: list[dict[str, object]],
        title: str,
    ) -> None:
        source_signatures = [(item.get("codec_type"), item.get("codec_name")) for item in source_streams]
        output_signatures = [(item.get("codec_type"), item.get("codec_name")) for item in output_streams]
        if output_signatures[: len(source_signatures)] != source_signatures:
            raise MuxError("output does not preserve source streams")
        matching = [
            item
            for item in output_streams[len(source_signatures) :]
            if item.get("codec_type") == "subtitle"
            and item.get("codec_name") == "ass"
            and item.get("tags", {}).get("language") == "chi"
            and item.get("tags", {}).get("title") == title
            and item.get("disposition", {}).get("default") == 1
        ]
        if len(matching) != 1:
            raise MuxError("verified bilingual ASS track not found")

    def mux(
        self,
        source: Path,
        ass_path: Path,
        destination: Path,
        language: str,
        *,
        duration_ms: int,
        on_progress: Callable[[int, int], None] = lambda current, total: None,
        token: CancellationToken | None = None,
    ) -> Path:
        token = token or CancellationToken()
        destination.parent.mkdir(parents=True, exist_ok=True)
        source_streams = self._probe(source, token)
        subtitle_ordinal = sum(item.get("codec_type") == "subtitle" for item in source_streams)
        title = "中日双语" if language == "ja" else "中英双语"
        temporary = destination.parent / f".{destination.name}.{uuid.uuid4().hex}.tmp.mkv"
        command = [
            self.ffmpeg,
            "-nostdin",
            "-hide_banner",
            "-loglevel",
            "error",
            "-progress",
            "pipe:1",
            "-y",
            "-i",
            str(source),
            "-i",
            str(ass_path),
            "-map",
            "0",
            "-map",
            "1:0",
            "-c",
            "copy",
            f"-metadata:s:s:{subtitle_ordinal}",
            "language=chi",
            f"-metadata:s:s:{subtitle_ordinal}",
            f"title={title}",
            f"-disposition:s:{subtitle_ordinal}",
            "default",
            str(temporary),
        ]

        def receive(line: str) -> None:
            processed = parse_ffmpeg_progress(line)
            if processed is not None:
                on_progress(min(processed, duration_ms), duration_ms)

        try:
            result = self.runner.run(command, token=token, on_stdout_line=receive)
            if result.returncode != 0:
                raise MuxError(result.stderr.strip() or "ffmpeg mux failed")
            output_streams = self._probe(temporary, token)
            self._verify(source_streams, output_streams, title)
            os.replace(temporary, destination)
            on_progress(duration_ms, duration_ms)
            return destination
        finally:
            temporary.unlink(missing_ok=True)
```

The fake runner in the unit test must create the path represented by the last mux argv item before returning the mux result; this models ffmpeg's successful file creation without weakening production checks.

- [ ] **Step 5: Run focused and full tests**

Run:

```powershell
subtitle_tool\.venv\Scripts\python.exe -m unittest subtitle_tool.tests.test_mux -v
subtitle_tool\.venv\Scripts\python.exe -m unittest discover -s subtitle_tool\tests -v
```

Expected: all tests pass.

- [ ] **Step 6: Commit**

```powershell
git add subtitle_tool/src/movsub_gen/mux.py subtitle_tool/tests/test_mux.py
git commit -m "feat: mux bilingual subtitles into verified mkv"
```

---

### Task 6: Embedded-Output Pipeline with Cache Reuse and CLI Compatibility

**Files:**
- Modify: `subtitle_tool/src/movsub_gen/pipeline.py`
- Modify: `subtitle_tool/src/movsub_gen/cli.py`
- Modify: `subtitle_tool/tests/test_pipeline.py`
- Modify: `subtitle_tool/tests/test_cli.py`

**Interfaces:**
- Consumes: progress/cancellation contracts, progress-aware backends, `MkvMuxer`, and `choose_output`.
- Produces: extended `GenerationConfig`, `GenerationResult`, `GenerationPipeline.generate(..., on_progress, token)`, and unchanged CLI commands/exit-code meanings.

- [ ] **Step 1: Replace the pipeline tests with explicit CLI-compatible and embedded-output cases**

Keep the existing VAD/FunASR tests, update fake backend signatures to accept keyword progress/token arguments, and add:

```python
class FakeMuxer:
    def __init__(self):
        self.calls = []

    def mux(self, source, ass_path, destination, language, **kwargs):
        self.calls.append((source, ass_path, destination, language))
        destination.write_bytes(b"mkv")
        return destination

    def is_valid_embedded_output(self, path, token=None):
        return path.is_file()


class EmbeddedPipelineTests(unittest.TestCase):
    def test_embedded_mode_leaves_only_mkv_beside_source(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            video = root / "movie.mp4"
            video.write_bytes(b"video")
            muxer = FakeMuxer()
            pipeline = GenerationPipeline(FakeMedia(), FakeAsr(), FakeTranslator(), muxer=muxer)
            result = pipeline.generate(
                video,
                GenerationConfig(
                    language="auto",
                    cache_root=root / "cache",
                    embedded=True,
                    export_srt=False,
                    export_ass=False,
                    export_report=False,
                ),
            )
            self.assertEqual(result.output_video, root / "movie_中字.mkv")
            self.assertTrue(result.output_video.is_file())
            self.assertFalse(video.with_suffix(".srt").exists())
            self.assertFalse(video.with_suffix(".ass").exists())
            self.assertTrue(result.cached_ass.is_file())

    def test_rejects_output_directory_without_source_size_plus_one_gibibyte(self):
        from movsub_gen.pipeline import ensure_output_space

        usage = type("Usage", (), {"free": 1024})()
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            source = root / "movie.mp4"
            source.write_bytes(b"video")
            with self.assertRaisesRegex(OSError, "free disk space"):
                ensure_output_space(source, root / "movie_中字.mkv", disk_usage=lambda path: usage)

    def test_emits_real_pipeline_stages_and_preserves_cached_asr(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            video = root / "movie.mp4"
            video.write_bytes(b"video")
            events = []
            asr = CountingAsr()
            pipeline = GenerationPipeline(FakeMedia(), asr, FakeTranslator(), muxer=FakeMuxer())
            config = GenerationConfig(cache_root=root / "cache", embedded=True, collision_policy="overwrite")
            pipeline.generate(video, config, on_progress=events.append)
            pipeline.generate(video, config, on_progress=events.append)
            self.assertEqual(asr.calls, 1)
            self.assertIn("translation", [event.stage for event in events])
            self.assertIn("muxing", [event.stage for event in events])
            self.assertEqual(events[-1].stage, "completed")
```

- [ ] **Step 2: Run pipeline and CLI tests and verify RED**

Run:

```powershell
subtitle_tool\.venv\Scripts\python.exe -m unittest subtitle_tool.tests.test_pipeline subtitle_tool.tests.test_cli -v
```

Expected: FAIL because embedded configuration, muxer injection, and cached artifact fields do not exist.

- [ ] **Step 3: Extend the pipeline protocols and data contracts**

Use these dataclasses in `pipeline.py`:

```python
@dataclass(frozen=True, slots=True)
class GenerationConfig:
    language: str = "auto"
    force: bool = False
    cache_root: Path | None = None
    embedded: bool = False
    output_directory: Path | None = None
    collision_policy: CollisionPolicy = "skip"
    export_srt: bool = True
    export_ass: bool = True
    export_report: bool = True


@dataclass(frozen=True, slots=True)
class GenerationResult:
    source: Path
    status: str
    cached_srt: Path
    cached_ass: Path
    cached_report: Path
    srt: Path | None = None
    ass: Path | None = None
    report: Path | None = None
    output_video: Path | None = None
    cue_count: int = 0
```

Add progress/token keyword arguments to `MediaBackend`, `AsrBackend`, and `TranslationBackend` protocols. Add a `MuxBackend` protocol matching Task 5. Change `GenerationPipeline.__init__` to accept `muxer: MuxBackend | None = None`.

Add this pre-mux free-space guard:

```python
def ensure_output_space(source: Path, destination: Path, disk_usage=shutil.disk_usage) -> None:
    required = source.stat().st_size + 1024**3
    free = disk_usage(destination.parent).free
    if free < required:
        raise OSError(
            f"insufficient free disk space: need {required} bytes, have {free} bytes"
        )
```

Import `shutil` and call `ensure_output_space(source, decision.path)` immediately before muxing.

- [ ] **Step 4: Refactor generation around cache artifacts and optional exports**

Change `generate` to:

```python
    def generate(
        self,
        source: Path,
        config: GenerationConfig,
        *,
        on_progress: ProgressCallback = NO_PROGRESS,
        token: CancellationToken | None = None,
    ) -> GenerationResult:
```

Implement these exact stage rules inside the method:

1. Resolve source, reject missing files, emit `preparing`, and probe once for `duration_seconds`; convert it to `duration_ms`.
2. If `embedded`, call `choose_output` before model work. For `skip`, return `skipped` only when `self.muxer.is_valid_embedded_output(decision.path, token)` is true; otherwise continue and replace it through a temporary file.
3. Put `audio.wav`, `subtitles.srt`, `subtitles.ass`, and `report.json` under the hashed `StageCache.directory`.
4. Wrap backend count callbacks as `ProgressEvent(source, stage, current, total)` and pass the same cancellation token through every backend.
5. Reuse the existing audio/ASR/translation fingerprints. Check `token.raise_if_cancelled()` before and after every cached or live stage.
6. Render cached SRT/ASS/report atomically after translation.
7. If embedded, emit `muxing`, call `self.muxer.mux`, emit `verifying` during the post-mux probe, and set `output_video`.
8. Copy cached sidecars atomically only for enabled export flags. CLI defaults therefore remain SRT+ASS+report, while the GUI passes all three as false.
9. Emit `completed` and return every cached/final path explicitly.
10. Catch `OperationCancelled`, emit `cancelled`, and re-raise it without deleting cached artifacts.

Use `shutil.copyfile` to a same-directory temporary file followed by `os.replace` for optional sidecars; never copy directly onto a final path.

- [ ] **Step 5: Preserve CLI output and add explicit embedded CLI options**

Keep the current command names and defaults. Add to `generate`:

```python
    generate.add_argument("--embed", action="store_true", help="mux bilingual ASS into a new MKV")
    generate.add_argument("--output-dir", type=Path)
    generate.add_argument("--collision", choices=["skip", "overwrite", "auto-number"], default="skip")
    generate.add_argument("--no-sidecars", action="store_true")
```

Build `GenerationConfig` so existing invocation still exports SRT, ASS, and report, while `--embed --no-sidecars` produces only the MKV beside the source. Extend JSON result objects with `output_video` while retaining `srt`, `ass`, and `report` keys with `null` values when not exported.

Add a CLI test that parses `generate movie.mp4 --embed --no-sidecars` and asserts `embedded is True` after extracting config construction into `generation_config_from_args(args)`.

- [ ] **Step 6: Run focused, full, and compile checks**

Run:

```powershell
subtitle_tool\.venv\Scripts\python.exe -m unittest subtitle_tool.tests.test_pipeline subtitle_tool.tests.test_cli -v
subtitle_tool\.venv\Scripts\python.exe -m unittest discover -s subtitle_tool\tests -v
subtitle_tool\.venv\Scripts\python.exe -m compileall -q subtitle_tool\src
```

Expected: all tests pass, CLI default behavior is unchanged, and compileall is silent.

- [ ] **Step 7: Commit**

```powershell
git add subtitle_tool/src/movsub_gen/pipeline.py subtitle_tool/src/movsub_gen/cli.py subtitle_tool/tests/test_pipeline.py subtitle_tool/tests/test_cli.py
git commit -m "feat: generate embedded subtitle videos"
```

---

### Task 7: Portable Runtime Validation and Pipeline Factory

**Files:**
- Create: `subtitle_tool/src/movsub_gen/runtime.py`
- Create: `subtitle_tool/tests/test_runtime.py`
- Modify: `subtitle_tool/src/movsub_gen/cli.py`

**Interfaces:**
- Consumes: `AppSettings`, `portable_root`, `MediaTools`, `SenseVoiceRecognizer`, `LlamaCliTranslator`, `MkvMuxer`, and `GenerationPipeline`.
- Produces: `RuntimeCheck`, `RuntimeReport`, `RuntimePaths`, `RuntimeFactory.check(settings)`, and `RuntimeFactory.build_pipeline(settings)`.

- [ ] **Step 1: Write failing runtime path and validation tests**

Create `subtitle_tool/tests/test_runtime.py`:

```python
import tempfile
import unittest
from pathlib import Path

from movsub_gen.runtime import RuntimeFactory, RuntimePaths
from movsub_gen.settings import AppSettings


class RuntimeFactoryTests(unittest.TestCase):
    def test_portable_paths_point_inside_release_root(self):
        root = Path("D:/MovSub")
        paths = RuntimePaths.for_root(root)
        self.assertEqual(paths.ffmpeg, root / "runtime" / "ffmpeg" / "ffmpeg.exe")
        self.assertEqual(paths.ffprobe, root / "runtime" / "ffmpeg" / "ffprobe.exe")
        self.assertEqual(paths.llama_cli, root / "runtime" / "llama" / "llama-cli.exe")

    def test_missing_components_are_reported_by_stable_key(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            report = RuntimeFactory(root=root, command_runner=lambda command: (1, "missing")).check(
                AppSettings(llm_model=root / "missing.gguf", asr_model=root / "missing-asr")
            )
            self.assertFalse(report.ok)
            self.assertEqual(
                {check.key for check in report.checks},
                {"ffmpeg", "ffprobe", "llama", "llm_model", "asr_model", "nvidia", "data_directory", "disk_space"},
            )

    def test_data_directory_check_performs_real_write_probe(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            factory = RuntimeFactory(root=root, command_runner=lambda command: (0, "ok"))
            check = next(item for item in factory.check(AppSettings()).checks if item.key == "data_directory")
            self.assertTrue(check.ok)
            self.assertFalse((root / "data" / ".write-probe").exists())


if __name__ == "__main__":
    unittest.main()
```

- [ ] **Step 2: Run runtime tests and verify RED**

Run:

```powershell
subtitle_tool\.venv\Scripts\python.exe -m unittest subtitle_tool.tests.test_runtime -v
```

Expected: FAIL because `movsub_gen.runtime` does not exist.

- [ ] **Step 3: Implement stable runtime paths and checks**

Create `subtitle_tool/src/movsub_gen/runtime.py` with these data contracts:

```python
from __future__ import annotations

import shutil
import subprocess
from dataclasses import dataclass
from pathlib import Path

from .asr import SenseVoiceRecognizer
from .media import MediaTools
from .mux import MkvMuxer
from .pipeline import GenerationPipeline
from .processes import ManagedProcessRunner
from .settings import AppSettings, portable_root
from .translation import LlamaCliTranslator


@dataclass(frozen=True, slots=True)
class RuntimePaths:
    root: Path
    ffmpeg: Path
    ffprobe: Path
    llama_cli: Path

    @classmethod
    def for_root(cls, root: Path) -> "RuntimePaths":
        root = root.resolve()
        return cls(
            root,
            root / "runtime" / "ffmpeg" / "ffmpeg.exe",
            root / "runtime" / "ffmpeg" / "ffprobe.exe",
            root / "runtime" / "llama" / "llama-cli.exe",
        )


@dataclass(frozen=True, slots=True)
class RuntimeCheck:
    key: str
    ok: bool
    detail: str


@dataclass(frozen=True, slots=True)
class RuntimeReport:
    checks: tuple[RuntimeCheck, ...]

    @property
    def ok(self) -> bool:
        return all(check.ok for check in self.checks)


class RuntimeFactory:
    def __init__(self, root: Path | None = None, command_runner=None) -> None:
        self.paths = RuntimePaths.for_root(root or portable_root())
        self.command_runner = command_runner or self._run_probe

    @staticmethod
    def _run_probe(command: list[str]) -> tuple[int, str]:
        try:
            completed = subprocess.run(
                command,
                capture_output=True,
                text=True,
                encoding="utf-8",
                errors="replace",
                timeout=15,
                check=False,
            )
            return completed.returncode, (completed.stdout + "\n" + completed.stderr).strip()
        except (OSError, subprocess.SubprocessError) as error:
            return 1, str(error)

    def _executable_check(self, key: str, path: Path, args: list[str]) -> RuntimeCheck:
        if not path.is_file():
            return RuntimeCheck(key, False, f"missing: {path}")
        code, detail = self.command_runner([str(path), *args])
        return RuntimeCheck(key, code == 0, detail or str(path))

    def check(self, settings: AppSettings) -> RuntimeReport:
        data = self.paths.root / "data"
        data.mkdir(parents=True, exist_ok=True)
        probe = data / ".write-probe"
        try:
            probe.write_text("ok", encoding="utf-8")
            writable = True
            detail = str(data)
        except OSError as error:
            writable = False
            detail = str(error)
        finally:
            probe.unlink(missing_ok=True)
        nvidia_code, nvidia_detail = self.command_runner(
            ["nvidia-smi", "--query-gpu=name,memory.free", "--format=csv,noheader,nounits"]
        )
        free_bytes = shutil.disk_usage(data).free
        checks = (
            self._executable_check("ffmpeg", self.paths.ffmpeg, ["-version"]),
            self._executable_check("ffprobe", self.paths.ffprobe, ["-version"]),
            self._executable_check("llama", self.paths.llama_cli, ["--version"]),
            RuntimeCheck("llm_model", settings.llm_model.is_file() and settings.llm_model.stat().st_size > 0 if settings.llm_model.is_file() else False, str(settings.llm_model)),
            RuntimeCheck("asr_model", not SenseVoiceRecognizer.validate_model_dir(settings.asr_model), str(settings.asr_model)),
            RuntimeCheck("nvidia", nvidia_code == 0, nvidia_detail or "nvidia-smi failed"),
            RuntimeCheck("data_directory", writable, detail),
            RuntimeCheck("disk_space", free_bytes >= 2 * 1024**3, f"{free_bytes // 1024**3} GiB free"),
        )
        return RuntimeReport(checks)
```

- [ ] **Step 4: Implement one shared process owner and pipeline construction**

Add to `RuntimeFactory`:

```python
    def build_pipeline(self, settings: AppSettings) -> GenerationPipeline:
        report = self.check(settings)
        if not report.ok:
            failures = "; ".join(check.detail for check in report.checks if not check.ok)
            raise RuntimeError(f"environment not ready: {failures}")
        process_runner = ManagedProcessRunner()
        media = MediaTools(
            ffmpeg=str(self.paths.ffmpeg),
            ffprobe=str(self.paths.ffprobe),
            process_runner=process_runner,
        )
        asr = SenseVoiceRecognizer(settings.asr_model, settings.language, provider="cpu")
        translator = LlamaCliTranslator(
            executable=self.paths.llama_cli,
            model=settings.llm_model,
            batch_size=settings.batch_size,
            gpu_layers=settings.gpu_layers,
            process_runner=process_runner,
        )
        muxer = MkvMuxer(
            str(self.paths.ffmpeg),
            str(self.paths.ffprobe),
            process_runner,
        )
        return GenerationPipeline(media, asr, translator, muxer=muxer)
```

Remove duplicated GUI-oriented runtime discovery from `cli.py`; the CLI may keep environment-variable overrides and `doctor_report`, but the desktop must use `RuntimeFactory` exclusively.

- [ ] **Step 5: Run focused and full tests**

Run:

```powershell
subtitle_tool\.venv\Scripts\python.exe -m unittest subtitle_tool.tests.test_runtime subtitle_tool.tests.test_cli -v
subtitle_tool\.venv\Scripts\python.exe -m unittest discover -s subtitle_tool\tests -v
```

Expected: all tests pass.

- [ ] **Step 6: Commit**

```powershell
git add subtitle_tool/src/movsub_gen/runtime.py subtitle_tool/src/movsub_gen/cli.py subtitle_tool/tests/test_runtime.py
git commit -m "feat: validate portable gpu runtime"
```

---

### Task 8: Qt-Independent Sequential Video Queue

**Files:**
- Create: `subtitle_tool/src/movsub_gen/queue.py`
- Create: `subtitle_tool/tests/test_queue.py`

**Interfaces:**
- Consumes: `discover_videos`, `GenerationConfig`, `GenerationPipeline.generate`, `ProgressEvent`, and `CancellationToken`.
- Produces: `JobStatus`, `VideoJob`, `QueueProgress`, and `VideoQueue.add_sources`, `VideoQueue.run`, `VideoQueue.cancel_current`, `VideoQueue.clear`.

- [ ] **Step 1: Write failing discovery, ordering, continuation, and cancellation tests**

Create `subtitle_tool/tests/test_queue.py`:

```python
import tempfile
import unittest
from pathlib import Path

from movsub_gen.pipeline import GenerationConfig
from movsub_gen.progress import OperationCancelled, ProgressEvent
from movsub_gen.queue import VideoQueue


class VideoQueueTests(unittest.TestCase):
    def test_add_sources_deduplicates_files_and_expands_folder(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            first = root / "a.mp4"
            second = root / "b.mkv"
            first.write_bytes(b"")
            second.write_bytes(b"")
            queue = VideoQueue()
            queue.add_sources([root, first], recursive=False)
            self.assertEqual([job.source.name for job in queue.jobs], ["a.mp4", "b.mkv"])

    def test_file_failure_continues_to_next_job(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            first = root / "a.mp4"
            second = root / "b.mp4"
            first.write_bytes(b"")
            second.write_bytes(b"")
            queue = VideoQueue()
            queue.add_sources([first, second], recursive=False)
            calls = []

            def process(source, config, on_progress, token):
                calls.append(source.name)
                if source == first:
                    raise ValueError("bad input")
                on_progress(ProgressEvent(source, "completed"))
                return object()

            queue.run(process, GenerationConfig(embedded=True))
            self.assertEqual(calls, ["a.mp4", "b.mp4"])
            self.assertEqual([job.status for job in queue.jobs], ["failed", "completed"])

    def test_cancellation_stops_before_next_job(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            paths = [root / "a.mp4", root / "b.mp4"]
            for path in paths:
                path.write_bytes(b"")
            queue = VideoQueue()
            queue.add_sources(paths, recursive=False)

            def process(source, config, on_progress, token):
                queue.cancel_current()
                token.raise_if_cancelled()

            queue.run(process, GenerationConfig(embedded=True))
            self.assertEqual(queue.jobs[0].status, "cancelled")
            self.assertEqual(queue.jobs[1].status, "waiting")

    def test_global_runtime_failure_pauses_before_next_job(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            paths = [root / "a.mp4", root / "b.mp4"]
            for path in paths:
                path.write_bytes(b"")
            queue = VideoQueue()
            queue.add_sources(paths, recursive=False)

            def process(source, config, on_progress, token):
                raise GlobalRuntimeError("CUDA out of memory")

            queue.run(process, GenerationConfig(embedded=True))
            self.assertEqual(queue.jobs[0].status, "failed")
            self.assertEqual(queue.jobs[1].status, "waiting")


if __name__ == "__main__":
    unittest.main()
```

- [ ] **Step 2: Run queue tests and verify RED**

Run:

```powershell
subtitle_tool\.venv\Scripts\python.exe -m unittest subtitle_tool.tests.test_queue -v
```

Expected: FAIL because `movsub_gen.queue` does not exist.

- [ ] **Step 3: Implement queue data and normalized discovery**

Create `subtitle_tool/src/movsub_gen/queue.py`:

```python
from __future__ import annotations

import time
from collections.abc import Callable, Iterable
from dataclasses import dataclass, field
from pathlib import Path
from typing import Literal

from .cli import discover_videos
from .pipeline import GenerationConfig, GenerationResult
from .progress import CancellationToken, GlobalRuntimeError, OperationCancelled, ProgressEvent


JobStatus = Literal["waiting", "running", "completed", "skipped", "cancelled", "failed"]


@dataclass(slots=True)
class VideoJob:
    source: Path
    status: JobStatus = "waiting"
    stage: str = "waiting"
    current: int | None = None
    total: int | None = None
    elapsed_seconds: float = 0.0
    output: Path | None = None
    error: str | None = None


@dataclass(frozen=True, slots=True)
class QueueProgress:
    job_index: int
    job_total: int
    job: VideoJob


ProcessJob = Callable[
    [Path, GenerationConfig, Callable[[ProgressEvent], None], CancellationToken],
    GenerationResult,
]
QueueCallback = Callable[[QueueProgress], None]


class VideoQueue:
    def __init__(self) -> None:
        self.jobs: list[VideoJob] = []
        self._token: CancellationToken | None = None

    def add_sources(self, sources: Iterable[Path], recursive: bool) -> None:
        existing = {job.source.resolve() for job in self.jobs}
        discovered: set[Path] = set()
        for source in sources:
            for video in discover_videos(source, recursive):
                resolved = video.resolve()
                if resolved not in existing:
                    discovered.add(resolved)
        self.jobs.extend(VideoJob(path) for path in sorted(discovered, key=str))

    def clear(self) -> None:
        if any(job.status == "running" for job in self.jobs):
            raise RuntimeError("cannot clear a running queue")
        self.jobs.clear()

    def cancel_current(self) -> None:
        if self._token is not None:
            self._token.cancel()
```

- [ ] **Step 4: Implement sequential execution and status publication**

Add this method to `VideoQueue`:

```python
    def run(
        self,
        process: ProcessJob,
        config: GenerationConfig,
        on_update: QueueCallback = lambda update: None,
        clock: Callable[[], float] = time.monotonic,
    ) -> None:
        total = len(self.jobs)
        for index, job in enumerate(self.jobs, start=1):
            if job.status not in {"waiting", "failed", "cancelled"}:
                continue
            token = CancellationToken()
            self._token = token
            started = clock()
            job.status = "running"
            job.stage = "preparing"

            def receive(event: ProgressEvent) -> None:
                job.stage = event.stage
                job.current = event.current
                job.total = event.total
                job.elapsed_seconds = max(0.0, clock() - started)
                on_update(QueueProgress(index, total, job))

            try:
                result = process(job.source, config, receive, token)
                job.status = "skipped" if result.status == "skipped" else "completed"
                job.stage = job.status
                job.output = result.output_video or result.srt or result.ass
            except OperationCancelled:
                job.status = "cancelled"
                job.stage = "cancelled"
                on_update(QueueProgress(index, total, job))
                break
            except GlobalRuntimeError as error:
                job.status = "failed"
                job.stage = "failed"
                job.error = f"{type(error).__name__}: {error}"
                on_update(QueueProgress(index, total, job))
                break
            except Exception as error:
                job.status = "failed"
                job.stage = "failed"
                job.error = f"{type(error).__name__}: {error}"
            finally:
                job.elapsed_seconds = max(0.0, clock() - started)
                on_update(QueueProgress(index, total, job))
                self._token = None
```

The GUI worker's process adapter calls `pipeline.generate(source, config, on_progress=callback, token=token)` so the core signature remains keyword-only.

- [ ] **Step 5: Run focused and full suites**

Run:

```powershell
subtitle_tool\.venv\Scripts\python.exe -m unittest subtitle_tool.tests.test_queue -v
subtitle_tool\.venv\Scripts\python.exe -m unittest discover -s subtitle_tool\tests -v
```

Expected: all tests pass.

- [ ] **Step 6: Commit**

```powershell
git add subtitle_tool/src/movsub_gen/queue.py subtitle_tool/tests/test_queue.py
git commit -m "feat: add sequential desktop video queue"
```

---

### Task 9: PySide6 Queue Adapters and Task Table Model

**Files:**
- Modify: `subtitle_tool/pyproject.toml`
- Create: `subtitle_tool/src/movsub_gen/gui/__init__.py`
- Create: `subtitle_tool/src/movsub_gen/gui/worker.py`
- Create: `subtitle_tool/src/movsub_gen/gui/task_model.py`
- Create: `subtitle_tool/tests/test_gui.py`

**Interfaces:**
- Consumes: `VideoQueue`, `QueueProgress`, `GenerationConfig`, `RuntimeFactory`, and `AppSettings`.
- Produces: `QueueWorker(QThread)` signals `updated`, `completed`, `fatal_error`; `TaskTableModel(QAbstractTableModel)`.

- [ ] **Step 1: Declare desktop and build dependency groups**

Add to `subtitle_tool/pyproject.toml`:

```toml
[project.optional-dependencies]
desktop = ["PySide6>=6.7,<7"]
build = ["PyInstaller>=6.11,<7"]

[project.scripts]
movsub-gen = "movsub_gen.cli:main"
movsub-desktop = "movsub_gen.desktop:main"
```

Replace the existing single `[project.scripts]` table rather than defining it twice.

Install the editable desktop environment:

```powershell
subtitle_tool\.venv\Scripts\python.exe -m pip install --no-build-isolation --editable "subtitle_tool[desktop,build]"
```

Expected: exit code `0`; `python -c "import PySide6; print(PySide6.__version__)"` prints a 6.x version.

- [ ] **Step 2: Write failing offscreen Qt adapter tests**

Create `subtitle_tool/tests/test_gui.py`:

```python
import os
import unittest
from pathlib import Path

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")

from PySide6.QtCore import Qt
from PySide6.QtWidgets import QApplication

from movsub_gen.gui.task_model import TaskTableModel
from movsub_gen.queue import VideoJob


class TaskTableModelTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.app = QApplication.instance() or QApplication([])

    def test_displays_file_stage_real_progress_and_output(self):
        job = VideoJob(
            Path("D:/Videos/movie.mp4"),
            status="running",
            stage="translation",
            current=48,
            total=320,
            elapsed_seconds=84,
            output=Path("D:/Videos/movie_中字.mkv"),
        )
        model = TaskTableModel([job])
        self.assertEqual(model.data(model.index(0, 0), Qt.DisplayRole), "movie.mp4")
        self.assertEqual(model.data(model.index(0, 2), Qt.DisplayRole), "翻译")
        self.assertEqual(model.data(model.index(0, 3), Qt.DisplayRole), "48/320 · 15%")
        self.assertEqual(model.data(model.index(0, 4), Qt.DisplayRole), "00:01:24")
```

- [ ] **Step 3: Run the GUI test and verify RED**

Run:

```powershell
$env:QT_QPA_PLATFORM = "offscreen"
subtitle_tool\.venv\Scripts\python.exe -m unittest subtitle_tool.tests.test_gui -v
```

Expected: FAIL because the GUI package and task model do not exist.

- [ ] **Step 4: Implement the table model**

Create an empty `subtitle_tool/src/movsub_gen/gui/__init__.py`. Create `task_model.py` with:

```python
from __future__ import annotations

from PySide6.QtCore import QAbstractTableModel, QModelIndex, Qt

from ..queue import VideoJob


STAGE_LABELS = {
    "waiting": "等待",
    "preparing": "准备",
    "audio": "提取音频",
    "asr": "语音识别",
    "translation": "翻译",
    "muxing": "封装字幕",
    "verifying": "验证输出",
    "completed": "完成",
    "skipped": "跳过",
    "cancelled": "已取消",
    "failed": "失败",
}


def format_elapsed(seconds: float) -> str:
    value = max(0, int(seconds))
    hours, remainder = divmod(value, 3600)
    minutes, secs = divmod(remainder, 60)
    return f"{hours:02d}:{minutes:02d}:{secs:02d}"


class TaskTableModel(QAbstractTableModel):
    HEADERS = ("文件", "状态", "阶段", "进度", "已用时", "输出")

    def __init__(self, jobs: list[VideoJob], parent=None) -> None:
        super().__init__(parent)
        self.jobs = jobs

    def rowCount(self, parent=QModelIndex()) -> int:
        return 0 if parent.isValid() else len(self.jobs)

    def columnCount(self, parent=QModelIndex()) -> int:
        return 0 if parent.isValid() else len(self.HEADERS)

    def headerData(self, section, orientation, role=Qt.DisplayRole):
        if role == Qt.DisplayRole and orientation == Qt.Horizontal:
            return self.HEADERS[section]
        return None

    def data(self, index, role=Qt.DisplayRole):
        if not index.isValid() or role != Qt.DisplayRole:
            return None
        job = self.jobs[index.row()]
        progress = "—"
        if job.current is not None and job.total is not None:
            percent = 0 if job.total == 0 else job.current * 100 // job.total
            progress = f"{job.current}/{job.total} · {percent}%"
        values = (
            job.source.name,
            STAGE_LABELS.get(job.status, job.status),
            STAGE_LABELS.get(job.stage, job.stage),
            progress,
            format_elapsed(job.elapsed_seconds),
            str(job.output) if job.output else "",
        )
        return values[index.column()]

    def refresh(self) -> None:
        if self.jobs:
            self.dataChanged.emit(self.index(0, 0), self.index(len(self.jobs) - 1, len(self.HEADERS) - 1))
        self.layoutChanged.emit()
```

- [ ] **Step 5: Implement the QThread worker without moving domain logic into Qt**

Create `subtitle_tool/src/movsub_gen/gui/worker.py`:

```python
from __future__ import annotations

from PySide6.QtCore import QThread, Signal

from ..pipeline import GenerationConfig
from ..queue import QueueProgress, VideoQueue
from ..runtime import RuntimeFactory
from ..settings import AppSettings


class QueueWorker(QThread):
    updated = Signal(object)
    completed = Signal()
    fatal_error = Signal(str)

    def __init__(
        self,
        queue: VideoQueue,
        settings: AppSettings,
        config: GenerationConfig,
        runtime_factory: RuntimeFactory,
        parent=None,
    ) -> None:
        super().__init__(parent)
        self.video_queue = queue
        self.settings = settings
        self.config = config
        self.runtime_factory = runtime_factory

    def run(self) -> None:
        try:
            pipeline = self.runtime_factory.build_pipeline(self.settings)

            def process(source, config, on_progress, token):
                return pipeline.generate(
                    source,
                    config,
                    on_progress=on_progress,
                    token=token,
                )

            self.video_queue.run(process, self.config, self.updated.emit)
        except Exception as error:
            self.fatal_error.emit(f"{type(error).__name__}: {error}")
        finally:
            self.completed.emit()

    def cancel(self) -> None:
        self.video_queue.cancel_current()
```

- [ ] **Step 6: Run GUI, queue, and full tests**

Run:

```powershell
$env:QT_QPA_PLATFORM = "offscreen"
subtitle_tool\.venv\Scripts\python.exe -m unittest subtitle_tool.tests.test_gui subtitle_tool.tests.test_queue -v
subtitle_tool\.venv\Scripts\python.exe -m unittest discover -s subtitle_tool\tests -v
```

Expected: all tests pass.

- [ ] **Step 7: Commit**

```powershell
git add subtitle_tool/pyproject.toml subtitle_tool/src/movsub_gen/gui subtitle_tool/tests/test_gui.py
git commit -m "feat: adapt desktop queue to pyside"
```

---

### Task 10: Settings Dialog and Portable Configuration UX

**Files:**
- Create: `subtitle_tool/src/movsub_gen/gui/settings_dialog.py`
- Modify: `subtitle_tool/tests/test_gui.py`

**Interfaces:**
- Consumes: `AppSettings`, `SettingsStore`, and `RuntimeFactory.check`.
- Produces: `SettingsDialog.settings() -> AppSettings`, browse controls for both models/output, and a visible runtime report.

- [ ] **Step 1: Add a failing settings-dialog round-trip test**

Append to `subtitle_tool/tests/test_gui.py`:

```python
from movsub_gen.gui.settings_dialog import SettingsDialog
from movsub_gen.runtime import RuntimeCheck, RuntimeReport
from movsub_gen.settings import AppSettings


class FakeRuntimeFactory:
    def check(self, settings):
        return RuntimeReport((RuntimeCheck("nvidia", True, "RTX 4060 Ti, 12000 MiB free"),))


class SettingsDialogTests(unittest.TestCase):
    def test_edits_models_gpu_layers_and_export_defaults(self):
        original = AppSettings()
        dialog = SettingsDialog(original, FakeRuntimeFactory())
        dialog.llm_model_edit.setText("D:/Models/qwen.gguf")
        dialog.asr_model_edit.setText("D:/Models/sensevoice")
        dialog.gpu_layers_spin.setValue(88)
        dialog.export_srt_check.setChecked(True)
        updated = dialog.settings()
        self.assertEqual(updated.llm_model, Path("D:/Models/qwen.gguf"))
        self.assertEqual(updated.asr_model, Path("D:/Models/sensevoice"))
        self.assertEqual(updated.gpu_layers, 88)
        self.assertTrue(updated.export_srt)
        self.assertIn("RTX 4060 Ti", dialog.runtime_status.text())
```

- [ ] **Step 2: Run the GUI test and verify RED**

Run:

```powershell
$env:QT_QPA_PLATFORM = "offscreen"
subtitle_tool\.venv\Scripts\python.exe -m unittest subtitle_tool.tests.test_gui.SettingsDialogTests -v
```

Expected: FAIL because `settings_dialog.py` does not exist.

- [ ] **Step 3: Implement the settings dialog controls and conversion**

Create `subtitle_tool/src/movsub_gen/gui/settings_dialog.py`. The constructor must create these public controls so both tests and `MainWindow` use stable names:

```python
from __future__ import annotations

from dataclasses import replace
from pathlib import Path

from PySide6.QtWidgets import (
    QCheckBox,
    QComboBox,
    QDialog,
    QDialogButtonBox,
    QFileDialog,
    QFormLayout,
    QHBoxLayout,
    QLabel,
    QLineEdit,
    QPushButton,
    QSpinBox,
    QWidget,
)

from ..runtime import RuntimeFactory
from ..settings import AppSettings


class SettingsDialog(QDialog):
    def __init__(self, current: AppSettings, runtime_factory: RuntimeFactory, parent=None) -> None:
        super().__init__(parent)
        self.setWindowTitle("MovSub 设置")
        self.current = current
        self.runtime_factory = runtime_factory
        self.llm_model_edit = QLineEdit(str(current.llm_model))
        self.asr_model_edit = QLineEdit(str(current.asr_model))
        self.output_edit = QLineEdit(str(current.output_directory or ""))
        self.gpu_layers_spin = QSpinBox()
        self.gpu_layers_spin.setRange(0, 999)
        self.gpu_layers_spin.setValue(current.gpu_layers)
        self.batch_size_spin = QSpinBox()
        self.batch_size_spin.setRange(1, 128)
        self.batch_size_spin.setValue(current.batch_size)
        self.language_combo = QComboBox()
        self.language_combo.addItem("自动识别", "auto")
        self.language_combo.addItem("日语", "ja")
        self.language_combo.addItem("英语", "en")
        self.language_combo.setCurrentIndex(max(0, self.language_combo.findData(current.language)))
        self.collision_combo = QComboBox()
        self.collision_combo.addItem("跳过", "skip")
        self.collision_combo.addItem("覆盖", "overwrite")
        self.collision_combo.addItem("自动编号", "auto-number")
        self.collision_combo.setCurrentIndex(max(0, self.collision_combo.findData(current.collision_policy)))
        self.recursive_check = QCheckBox("递归扫描文件夹")
        self.recursive_check.setChecked(current.recursive)
        self.export_srt_check = QCheckBox("同时导出 SRT")
        self.export_srt_check.setChecked(current.export_srt)
        self.export_ass_check = QCheckBox("同时导出 ASS")
        self.export_ass_check.setChecked(current.export_ass)
        self.runtime_status = QLabel()

        form = QFormLayout(self)
        form.addRow("Qwen GGUF", self._path_row(self.llm_model_edit, self._browse_llm))
        form.addRow("SenseVoice", self._path_row(self.asr_model_edit, self._browse_asr))
        form.addRow("统一输出目录", self._path_row(self.output_edit, self._browse_output))
        form.addRow("语言", self.language_combo)
        form.addRow("GPU 层数", self.gpu_layers_spin)
        form.addRow("翻译批大小", self.batch_size_spin)
        form.addRow("同名输出", self.collision_combo)
        form.addRow(self.recursive_check)
        form.addRow(self.export_srt_check)
        form.addRow(self.export_ass_check)
        form.addRow("运行环境", self.runtime_status)
        buttons = QDialogButtonBox(QDialogButtonBox.Save | QDialogButtonBox.Cancel)
        buttons.accepted.connect(self.accept)
        buttons.rejected.connect(self.reject)
        form.addRow(buttons)
        self.refresh_runtime_status()

    @staticmethod
    def _path_row(edit: QLineEdit, callback) -> QWidget:
        widget = QWidget()
        layout = QHBoxLayout(widget)
        layout.setContentsMargins(0, 0, 0, 0)
        button = QPushButton("浏览…")
        button.clicked.connect(callback)
        layout.addWidget(edit, 1)
        layout.addWidget(button)
        return widget
```

Implement `_browse_llm` with `QFileDialog.getOpenFileName(..., "GGUF (*.gguf)")`, `_browse_asr` and `_browse_output` with `QFileDialog.getExistingDirectory`, plus:

```python
    def settings(self) -> AppSettings:
        output_text = self.output_edit.text().strip()
        return replace(
            self.current,
            llm_model=Path(self.llm_model_edit.text().strip()),
            asr_model=Path(self.asr_model_edit.text().strip()),
            output_directory=Path(output_text) if output_text else None,
            language=str(self.language_combo.currentData()),
            gpu_layers=self.gpu_layers_spin.value(),
            batch_size=self.batch_size_spin.value(),
            collision_policy=str(self.collision_combo.currentData()),
            recursive=self.recursive_check.isChecked(),
            export_srt=self.export_srt_check.isChecked(),
            export_ass=self.export_ass_check.isChecked(),
        )

    def refresh_runtime_status(self) -> None:
        report = self.runtime_factory.check(self.settings())
        details = [f"{'✓' if check.ok else '✗'} {check.key}: {check.detail}" for check in report.checks]
        self.runtime_status.setText("\n".join(details))
```

- [ ] **Step 4: Run GUI tests**

Run:

```powershell
$env:QT_QPA_PLATFORM = "offscreen"
subtitle_tool\.venv\Scripts\python.exe -m unittest subtitle_tool.tests.test_gui -v
```

Expected: all GUI tests pass.

- [ ] **Step 5: Commit**

```powershell
git add subtitle_tool/src/movsub_gen/gui/settings_dialog.py subtitle_tool/tests/test_gui.py
git commit -m "feat: configure portable runtime from gui"
```

---

### Task 11: Drag-and-Drop Main Window and Desktop Entry Point

**Files:**
- Create: `subtitle_tool/src/movsub_gen/gui/main_window.py`
- Create: `subtitle_tool/src/movsub_gen/desktop.py`
- Modify: `subtitle_tool/tests/test_gui.py`

**Interfaces:**
- Consumes: `VideoQueue`, `TaskTableModel`, `QueueWorker`, `SettingsDialog`, `SettingsStore`, and `RuntimeFactory`.
- Produces: `DropArea.paths_dropped`, `MainWindow`, `configure_logging(root)`, and `desktop.main(argv) -> int` with `--diagnose`.

- [ ] **Step 1: Add failing drop, start-state, and diagnostic tests**

Append to `subtitle_tool/tests/test_gui.py`:

```python
import io
import json
import tempfile
from contextlib import redirect_stdout

from PySide6.QtCore import QMimeData, QUrl

from movsub_gen.desktop import main as desktop_main
from movsub_gen.gui.main_window import DropArea, MainWindow
from movsub_gen.settings import SettingsStore


class DropAreaTests(unittest.TestCase):
    def test_extracts_local_files_and_directories_from_mime(self):
        mime = QMimeData()
        mime.setUrls([QUrl.fromLocalFile("D:/Videos/movie.mp4"), QUrl("https://example.com/no")])
        self.assertEqual(DropArea.paths_from_mime(mime), [Path("D:/Videos/movie.mp4")])


class MainWindowTests(unittest.TestCase):
    def test_start_disabled_when_queue_empty(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            window = MainWindow(settings_store=SettingsStore(Path(temp_dir)), runtime_factory=FakeRuntimeFactory())
            self.assertFalse(window.start_button.isEnabled())
            self.assertEqual(window.table_model.rowCount(), 0)


class DesktopDiagnosticTests(unittest.TestCase):
    def test_diagnose_emits_json_and_exit_two_when_runtime_is_invalid(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            output = io.StringIO()
            with redirect_stdout(output):
                code = desktop_main(
                    ["--diagnose", "--portable-root", temp_dir],
                    runtime_factory_type=lambda root: RuntimeFactory(root=root, command_runner=lambda command: (1, "missing")),
                )
            payload = json.loads(output.getvalue())
            self.assertEqual(code, 2)
            self.assertFalse(payload["ok"])
```

- [ ] **Step 2: Run GUI tests and verify RED**

Run:

```powershell
$env:QT_QPA_PLATFORM = "offscreen"
subtitle_tool\.venv\Scripts\python.exe -m unittest subtitle_tool.tests.test_gui -v
```

Expected: FAIL because `main_window.py` and `desktop.py` do not exist.

- [ ] **Step 3: Implement the drop area and main-window layout**

Create `subtitle_tool/src/movsub_gen/gui/main_window.py`. `DropArea` must accept local URLs only and emit resolved `Path` values:

```python
class DropArea(QFrame):
    paths_dropped = Signal(list)

    def __init__(self, parent=None) -> None:
        super().__init__(parent)
        self.setAcceptDrops(True)
        self.setFrameShape(QFrame.StyledPanel)
        layout = QVBoxLayout(self)
        label = QLabel("拖入视频或文件夹\n也可以使用上方按钮选择")
        label.setAlignment(Qt.AlignCenter)
        layout.addWidget(label)

    @staticmethod
    def paths_from_mime(mime) -> list[Path]:
        return [Path(url.toLocalFile()) for url in mime.urls() if url.isLocalFile()]

    def dragEnterEvent(self, event) -> None:
        if self.paths_from_mime(event.mimeData()):
            event.acceptProposedAction()

    def dropEvent(self, event) -> None:
        paths = self.paths_from_mime(event.mimeData())
        if paths:
            self.paths_dropped.emit(paths)
            event.acceptProposedAction()
```

Build `MainWindow` with a top environment label, toolbar buttons `添加视频`, `添加文件夹`, `清空列表`, `设置`, a `DropArea`, `QTableView`, queue summary label, `开始生成`, `取消当前任务`, and `打开输出目录`. Expose `start_button`, `cancel_button`, `open_output_button`, `table_model`, and `video_queue` as attributes.

Implement these action rules exactly:

- `add_paths(paths)` calls `video_queue.add_sources(paths, self.settings.recursive)`, refreshes the model, and enables Start iff at least one job is waiting/failed/cancelled and runtime checks pass.
- Start constructs `GenerationConfig(embedded=True, export_srt=settings.export_srt, export_ass=settings.export_ass, export_report=False, output_directory=settings.output_directory, collision_policy=settings.collision_policy, language=settings.language)`, creates one `QueueWorker`, disables add/clear/settings/start, and enables Cancel.
- Each `updated` signal refreshes the model and writes `视频 {index}/{total} | {stage} {current}/{total} | 已用时 HH:MM:SS` without inventing missing counts.
- Completion re-enables controls, disables Cancel, enables Open Output when any completed job has an output, and releases the worker reference with `deleteLater()`.
- `fatal_error` shows a critical message and retains the queue.
- `cancel_button` calls `worker.cancel()` once and changes its caption to `正在取消…`.
- `open_output_button` uses `os.startfile(str(directory))` only in response to this user click.
- Closing while the worker runs presents a Yes/No confirmation; Yes cancels and waits up to five seconds before accepting the close.

- [ ] **Step 4: Connect settings persistence and environment strip**

At construction, load `self.settings = settings_store.load()`. The Settings action opens `SettingsDialog`; on Accepted, save `dialog.settings()`, update `self.settings`, and rerun checks. Render the environment strip as:

```python
report = self.runtime_factory.check(self.settings)
summary = " | ".join(f"{'✓' if item.ok else '✗'} {item.key}" for item in report.checks)
self.environment_label.setText(summary)
self.environment_label.setToolTip("\n".join(item.detail for item in report.checks))
```

- [ ] **Step 5: Implement desktop logging, diagnostics, and QApplication startup**

Create `subtitle_tool/src/movsub_gen/desktop.py` with:

```python
from __future__ import annotations

import argparse
import json
import logging
import sys
from dataclasses import asdict
from datetime import datetime
from pathlib import Path

from .runtime import RuntimeFactory
from .settings import SettingsStore, portable_root


def configure_logging(root: Path) -> Path:
    directory = root / "data" / "logs"
    directory.mkdir(parents=True, exist_ok=True)
    path = directory / f"movsub-{datetime.now():%Y%m%d-%H%M%S}.log"
    logging.basicConfig(
        filename=path,
        level=logging.INFO,
        encoding="utf-8",
        format="%(asctime)s %(levelname)s %(name)s %(message)s",
    )
    old = sorted(directory.glob("movsub-*.log"), key=lambda item: item.stat().st_mtime, reverse=True)
    for stale in old[10:]:
        stale.unlink(missing_ok=True)
    return path


def main(argv=None, runtime_factory_type=RuntimeFactory) -> int:
    parser = argparse.ArgumentParser(prog="MovSub")
    parser.add_argument("--diagnose", action="store_true")
    parser.add_argument("--portable-root", type=Path)
    args = parser.parse_args(argv)
    root = (args.portable_root or portable_root()).resolve()
    configure_logging(root)
    store = SettingsStore(root)
    factory = runtime_factory_type(root)
    if args.diagnose:
        report = factory.check(store.load())
        print(json.dumps({"ok": report.ok, "checks": [asdict(check) for check in report.checks]}, ensure_ascii=False))
        return 0 if report.ok else 2
    from PySide6.QtWidgets import QApplication
    from .gui.main_window import MainWindow

    application = QApplication(sys.argv[:1])
    application.setApplicationName("MovSub")
    window = MainWindow(settings_store=store, runtime_factory=factory)
    window.resize(1100, 720)
    window.show()
    return application.exec()


if __name__ == "__main__":
    raise SystemExit(main())
```

Log only stage names, source/output paths, child-process exit codes, exception types, and exception messages. Do not log `SubtitleCue.source_text`, `SubtitleCue.translated_text`, translation prompts, llama stdout, or full subtitle-rendering output.

- [ ] **Step 6: Run GUI, diagnostic, full, and compile checks**

Run:

```powershell
$env:QT_QPA_PLATFORM = "offscreen"
subtitle_tool\.venv\Scripts\python.exe -m unittest subtitle_tool.tests.test_gui -v
subtitle_tool\.venv\Scripts\python.exe -m unittest discover -s subtitle_tool\tests -v
subtitle_tool\.venv\Scripts\python.exe -m compileall -q subtitle_tool\src
```

Expected: all tests pass and compileall is silent.

- [ ] **Step 7: Manually launch the source GUI**

Run:

```powershell
subtitle_tool\.venv\Scripts\python.exe -m movsub_gen.desktop
```

Expected: the window opens, accepts file/folder drops, and remains responsive. Close it without starting a model job.

- [ ] **Step 8: Commit**

```powershell
git add subtitle_tool/src/movsub_gen/desktop.py subtitle_tool/src/movsub_gen/gui/main_window.py subtitle_tool/tests/test_gui.py
git commit -m "feat: add drag and drop subtitle desktop ui"
```

---

### Task 12: Real ffmpeg Mux Integration Test

**Files:**
- Create: `subtitle_tool/tests/test_mux_integration.py`

**Interfaces:**
- Consumes: `MkvMuxer` and locally available ffmpeg/ffprobe.
- Produces: executable evidence that source streams are copied, ASS metadata exists, and source bytes remain unchanged.

- [ ] **Step 1: Write the real integration test**

Create `subtitle_tool/tests/test_mux_integration.py`:

```python
import hashlib
import json
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

from movsub_gen.models import SubtitleCue
from movsub_gen.mux import MkvMuxer
from movsub_gen.progress import CancellationToken
from movsub_gen.subtitles import render_ass


class MuxIntegrationTests(unittest.TestCase):
    def test_real_mux_copies_source_and_adds_default_ass(self):
        ffmpeg = shutil.which("ffmpeg")
        ffprobe = shutil.which("ffprobe")
        if not ffmpeg or not ffprobe:
            self.skipTest("ffmpeg and ffprobe are required")
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            source = root / "source.mp4"
            ass = root / "subtitle.ass"
            output = root / "source_中字.mkv"
            subprocess.run(
                [
                    ffmpeg,
                    "-hide_banner",
                    "-loglevel",
                    "error",
                    "-f",
                    "lavfi",
                    "-i",
                    "color=c=black:s=320x180:d=2",
                    "-f",
                    "lavfi",
                    "-i",
                    "sine=frequency=440:duration=2",
                    "-c:v",
                    "libx264",
                    "-c:a",
                    "aac",
                    "-shortest",
                    str(source),
                ],
                check=True,
            )
            source_hash = hashlib.sha256(source.read_bytes()).hexdigest()
            ass.write_text(
                render_ass([SubtitleCue(0, 1500, "Hello", "你好", "en")]),
                encoding="utf-8-sig",
            )
            MkvMuxer(ffmpeg, ffprobe).mux(
                source,
                ass,
                output,
                "en",
                duration_ms=2000,
                token=CancellationToken(),
            )
            self.assertEqual(hashlib.sha256(source.read_bytes()).hexdigest(), source_hash)
            self.assertTrue(output.is_file())
            self.assertFalse((root / "source.srt").exists())
            payload = json.loads(
                subprocess.run(
                    [ffprobe, "-v", "error", "-show_streams", "-of", "json", str(output)],
                    capture_output=True,
                    text=True,
                    encoding="utf-8",
                    check=True,
                ).stdout
            )
            streams = payload["streams"]
            self.assertEqual([item["codec_name"] for item in streams[:2]], ["h264", "aac"])
            subtitle = streams[-1]
            self.assertEqual(subtitle["codec_name"], "ass")
            self.assertEqual(subtitle["tags"]["language"], "chi")
            self.assertEqual(subtitle["tags"]["title"], "中英双语")
            self.assertEqual(subtitle["disposition"]["default"], 1)


if __name__ == "__main__":
    unittest.main()
```

- [ ] **Step 2: Run the integration test**

Run:

```powershell
subtitle_tool\.venv\Scripts\python.exe -m unittest subtitle_tool.tests.test_mux_integration -v
```

Expected: PASS when ffmpeg/ffprobe are on PATH; otherwise one explicit skip.

- [ ] **Step 3: Run mux unit/integration and full suites**

Run:

```powershell
subtitle_tool\.venv\Scripts\python.exe -m unittest subtitle_tool.tests.test_mux subtitle_tool.tests.test_mux_integration -v
subtitle_tool\.venv\Scripts\python.exe -m unittest discover -s subtitle_tool\tests -v
```

Expected: unit and real integration tests pass; the full suite remains green.

- [ ] **Step 4: Commit**

```powershell
git add subtitle_tool/tests/test_mux_integration.py
git commit -m "test: verify real embedded subtitle mux"
```

---

### Task 13: Reproducible PyInstaller One-Folder Release

**Files:**
- Create: `subtitle_tool/packaging/desktop_entry.py`
- Create: `subtitle_tool/packaging/MovSub.spec`
- Create: `subtitle_tool/packaging/build-portable.ps1`
- Create: `subtitle_tool/packaging/smoke-test.ps1`
- Modify: `subtitle_tool/src/movsub_gen/desktop.py`
- Modify: `subtitle_tool/.gitignore`
- Modify: `subtitle_tool/README.md`

**Interfaces:**
- Consumes: desktop entry point, current ffmpeg directory, current CUDA llama.cpp directory, PyInstaller build extra.
- Produces: `subtitle_tool/release/MovSub/MovSub.exe` and `subtitle_tool/release/MovSub-portable-win-x64.zip`.

- [ ] **Step 1: Add file-based diagnostic output for a windowed executable**

Extend the desktop parser with:

```python
    parser.add_argument("--diagnose-file", type=Path)
```

Serialize diagnostics once and either print or write them atomically:

```python
        payload = json.dumps(
            {"ok": report.ok, "checks": [asdict(check) for check in report.checks]},
            ensure_ascii=False,
            indent=2,
        )
        if args.diagnose_file:
            args.diagnose_file.parent.mkdir(parents=True, exist_ok=True)
            args.diagnose_file.write_text(payload, encoding="utf-8")
        else:
            print(payload)
        return 0 if report.ok else 2
```

Import `asdict` from `dataclasses`. Add a GUI test invoking `--diagnose --diagnose-file` with `Path(temp_dir) / "report.json"` and assert the file contains all eight stable runtime keys.

- [ ] **Step 2: Create the stable PyInstaller entry script**

Create `subtitle_tool/packaging/desktop_entry.py`:

```python
from movsub_gen.desktop import main


if __name__ == "__main__":
    raise SystemExit(main())
```

- [ ] **Step 3: Create the PyInstaller spec**

Create `subtitle_tool/packaging/MovSub.spec`:

```python
import os
from pathlib import Path

from PyInstaller.utils.hooks import collect_all


spec_root = Path(SPECPATH)
tool_root = spec_root.parent
runtime_root = Path(os.environ["MOVSUB_BUILD_RUNTIME"]).resolve()

sherpa_datas, sherpa_binaries, sherpa_hidden = collect_all("sherpa_onnx")
runtime_binaries = []
for directory_name in ("ffmpeg", "llama"):
    directory = runtime_root / directory_name
    for path in directory.rglob("*"):
        if path.is_file():
            relative_parent = path.parent.relative_to(directory)
            destination = Path("runtime") / directory_name / relative_parent
            runtime_binaries.append((str(path), str(destination)))

analysis = Analysis(
    [str(spec_root / "desktop_entry.py")],
    pathex=[str(tool_root / "src")],
    binaries=sherpa_binaries + runtime_binaries,
    datas=sherpa_datas,
    hiddenimports=sherpa_hidden,
    hookspath=[],
    runtime_hooks=[],
    excludes=[],
    noarchive=False,
)
pyz = PYZ(analysis.pure)
exe = EXE(
    pyz,
    analysis.scripts,
    [],
    exclude_binaries=True,
    name="MovSub",
    debug=False,
    bootloader_ignore_signals=False,
    strip=False,
    upx=False,
    console=False,
    contents_directory=".",
)
collection = COLLECT(
    exe,
    analysis.binaries,
    analysis.datas,
    strip=False,
    upx=False,
    name="MovSub",
)
```

- [ ] **Step 4: Create a safe reproducible PowerShell build**

Create `subtitle_tool/packaging/build-portable.ps1`:

```powershell
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string]$FfmpegDirectory,
    [Parameter(Mandatory = $true)]
    [string]$LlamaDirectory
)

$ErrorActionPreference = "Stop"
$PackagingRoot = Split-Path -Parent $MyInvocation.MyCommand.Path
$ToolRoot = Split-Path -Parent $PackagingRoot
$BuildRuntime = Join-Path $ToolRoot ".build-runtime"
$WorkPath = Join-Path $ToolRoot ".pyinstaller-build"
$DistPath = Join-Path $ToolRoot ".pyinstaller-dist"
$ReleasePath = Join-Path $ToolRoot "release"
$VenvPython = Join-Path $ToolRoot ".venv\Scripts\python.exe"

function Assert-ChildPath([string]$Candidate) {
    $RootFull = [IO.Path]::GetFullPath($ToolRoot).TrimEnd('\') + '\'
    $CandidateFull = [IO.Path]::GetFullPath($Candidate)
    if (-not $CandidateFull.StartsWith($RootFull, [StringComparison]::OrdinalIgnoreCase)) {
        throw "Refusing to clean path outside tool root: $CandidateFull"
    }
}

foreach ($Path in @($BuildRuntime, $WorkPath, $DistPath, $ReleasePath)) {
    Assert-ChildPath $Path
    if (Test-Path -LiteralPath $Path) {
        Remove-Item -LiteralPath $Path -Recurse -Force
    }
}

$FfmpegSource = (Resolve-Path -LiteralPath $FfmpegDirectory).Path
$LlamaSource = (Resolve-Path -LiteralPath $LlamaDirectory).Path
foreach ($Required in @(
    (Join-Path $FfmpegSource "ffmpeg.exe"),
    (Join-Path $FfmpegSource "ffprobe.exe"),
    (Join-Path $LlamaSource "llama-cli.exe")
)) {
    if (-not (Test-Path -LiteralPath $Required -PathType Leaf)) {
        throw "Required runtime file is missing: $Required"
    }
}

New-Item -ItemType Directory -Path (Join-Path $BuildRuntime "ffmpeg") -Force | Out-Null
New-Item -ItemType Directory -Path (Join-Path $BuildRuntime "llama") -Force | Out-Null
Copy-Item -LiteralPath (Join-Path $FfmpegSource "ffmpeg.exe") -Destination (Join-Path $BuildRuntime "ffmpeg")
Copy-Item -LiteralPath (Join-Path $FfmpegSource "ffprobe.exe") -Destination (Join-Path $BuildRuntime "ffmpeg")
$LlamaPatterns = @(
    "llama-cli.exe",
    "llama-cli-impl.dll",
    "llama-common.dll",
    "llama.dll",
    "ggml*.dll",
    "cublas*.dll",
    "cudart64_*.dll",
    "concrt140.dll",
    "libomp140.x86_64.dll",
    "msvcp140*.dll",
    "vccorlib140.dll",
    "vcruntime140*.dll"
)
foreach ($Pattern in $LlamaPatterns) {
    Get-ChildItem -LiteralPath $LlamaSource -Filter $Pattern -File |
        Copy-Item -Destination (Join-Path $BuildRuntime "llama")
}

& $VenvPython -m pip install --no-build-isolation --editable "$ToolRoot[desktop,build]"
if ($LASTEXITCODE -ne 0) { throw "Install build dependencies failed" }
$env:MOVSUB_BUILD_RUNTIME = $BuildRuntime
& $VenvPython -m PyInstaller `
    --noconfirm `
    --clean `
    --workpath $WorkPath `
    --distpath $DistPath `
    (Join-Path $PackagingRoot "MovSub.spec")
if ($LASTEXITCODE -ne 0) { throw "PyInstaller failed" }

New-Item -ItemType Directory -Path $ReleasePath -Force | Out-Null
Copy-Item -LiteralPath (Join-Path $DistPath "MovSub") -Destination (Join-Path $ReleasePath "MovSub") -Recurse
New-Item -ItemType Directory -Path (Join-Path $ReleasePath "MovSub\data") -Force | Out-Null
& (Join-Path $PackagingRoot "smoke-test.ps1") -ReleaseDirectory (Join-Path $ReleasePath "MovSub")
Compress-Archive `
    -LiteralPath (Join-Path $ReleasePath "MovSub") `
    -DestinationPath (Join-Path $ReleasePath "MovSub-portable-win-x64.zip") `
    -CompressionLevel Optimal
Write-Host (Join-Path $ReleasePath "MovSub-portable-win-x64.zip")
```

- [ ] **Step 5: Create an extracted-artifact smoke test**

Create `subtitle_tool/packaging/smoke-test.ps1`:

```powershell
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string]$ReleaseDirectory
)

$ErrorActionPreference = "Stop"
$Root = (Resolve-Path -LiteralPath $ReleaseDirectory).Path
$Executable = Join-Path $Root "MovSub.exe"
$Report = Join-Path $Root "data\diagnose.json"
if (-not (Test-Path -LiteralPath $Executable -PathType Leaf)) {
    throw "MovSub.exe is missing"
}
$Process = Start-Process `
    -FilePath $Executable `
    -ArgumentList @("--diagnose", "--diagnose-file", $Report) `
    -WorkingDirectory $Root `
    -WindowStyle Hidden `
    -Wait `
    -PassThru
if ($Process.ExitCode -notin @(0, 2)) {
    throw "Diagnostic process failed with exit code $($Process.ExitCode)"
}
if (-not (Test-Path -LiteralPath $Report -PathType Leaf)) {
    throw "Diagnostic report was not created"
}
$Payload = Get-Content -Raw -Encoding UTF8 -LiteralPath $Report | ConvertFrom-Json
$Keys = @($Payload.checks | ForEach-Object { $_.key })
foreach ($Required in @("ffmpeg", "ffprobe", "llama", "llm_model", "asr_model", "nvidia", "data_directory", "disk_space")) {
    if ($Required -notin $Keys) {
        throw "Diagnostic report is missing check: $Required"
    }
}
foreach ($Bundled in @("ffmpeg", "ffprobe", "llama")) {
    $Check = $Payload.checks | Where-Object { $_.key -eq $Bundled }
    if (-not $Check.ok) {
        throw "Bundled runtime check failed: $Bundled - $($Check.detail)"
    }
}
```

- [ ] **Step 6: Ignore only generated packaging outputs**

Append to `subtitle_tool/.gitignore`:

```gitignore
.build-runtime/
.pyinstaller-build/
.pyinstaller-dist/
release/
```

- [ ] **Step 7: Document the desktop workflow and build command**

Add this desktop section to `subtitle_tool/README.md`:

````markdown
## 免安装桌面版

解压 `MovSub-portable-win-x64.zip`，双击 `MovSub.exe`。不需要安装 Python。

首次启动进入“设置”，选择已有模型：

- Qwen GGUF：`D:\Code\Aitools\Qwen3-8B-Q4_K_M.gguf`
- SenseVoice：`D:\Code\AndroidWork\Movsubhelper\models-local\sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17`

把视频或文件夹拖入窗口，也可以使用“添加视频”和“添加文件夹”。应用按队列逐个处理，显示提取音频、语音识别、翻译、封装字幕和验证输出的真实进度。

默认输出 `<原文件名>_中字.mkv`。新文件保留原视频、音频和已有轨道，并增加可开关、默认启用的中日或中英双语字幕。原视频不会修改。独立 SRT/ASS 默认不导出，可在设置中启用。

同名输出可选择跳过、覆盖或自动编号。取消任务会保留已经完成的缓存；再次开始可继续使用有效缓存。

## 构建桌面便携包

```powershell
subtitle_tool\packaging\build-portable.ps1 `
  -FfmpegDirectory "D:\Evem\ffmpeg\ffmpeg-7.0.2-essentials_build\bin" `
  -LlamaDirectory "D:\Code\Ai\github\llama.cpp\build-prebuilt-cuda"
```

输出：`subtitle_tool\release\MovSub-portable-win-x64.zip`。
````

- [ ] **Step 8: Run source tests and build the portable ZIP**

Run:

```powershell
$env:QT_QPA_PLATFORM = "offscreen"
subtitle_tool\.venv\Scripts\python.exe -m unittest discover -s subtitle_tool\tests -v
subtitle_tool\packaging\build-portable.ps1 `
  -FfmpegDirectory "D:\Evem\ffmpeg\ffmpeg-7.0.2-essentials_build\bin" `
  -LlamaDirectory "D:\Code\Ai\github\llama.cpp\build-prebuilt-cuda"
```

Expected: tests pass; the script prints the absolute ZIP path; smoke testing proves bundled ffmpeg, ffprobe, and llama executables run.

- [ ] **Step 9: Commit packaging and user documentation**

```powershell
git add subtitle_tool/packaging subtitle_tool/src/movsub_gen/desktop.py subtitle_tool/.gitignore subtitle_tool/README.md subtitle_tool/tests/test_gui.py
git commit -m "build: package portable movsub desktop app"
```

---

### Task 14: Current-Machine End-to-End Acceptance

**Files:**
- Verify: `subtitle_tool/release/MovSub-portable-win-x64.zip`
- Verify: generated test video and output under `subtitle_tool/.test-output/desktop-acceptance/`
- Modify: `subtitle_tool/README.md` only if an observed user instruction is inaccurate.

**Interfaces:**
- Consumes: final portable ZIP, current Qwen/SenseVoice models, current RTX 4060 Ti runtime.
- Produces: requirement-by-requirement acceptance evidence for double-click startup, drag/folder input, real progress, embedded subtitle playback, cancellation/retry, settings persistence, and source safety.

- [ ] **Step 1: Create a deterministic spoken test video outside release artifacts**

Run in Windows PowerShell:

```powershell
$AcceptanceRoot = "D:\Code\AndroidWork\Movsubhelper\subtitle_tool\.test-output\desktop-acceptance"
New-Item -ItemType Directory -Path $AcceptanceRoot -Force | Out-Null
Add-Type -AssemblyName System.Speech
$Synth = New-Object System.Speech.Synthesis.SpeechSynthesizer
$WavePath = Join-Path $AcceptanceRoot "speech.wav"
$Synth.SetOutputToWaveFile($WavePath)
$Synth.Speak("This is a short subtitle generation test for the portable desktop application.")
$Synth.Dispose()
& ffmpeg -hide_banner -loglevel error -y `
  -f lavfi -i "color=c=black:s=1280x720:d=10" `
  -i $WavePath -c:v libx264 -c:a aac -shortest `
  (Join-Path $AcceptanceRoot "desktop-test.mp4")
```

Expected: `desktop-test.mp4` contains an H.264 video stream and AAC audio with English speech.

- [ ] **Step 2: Extract the ZIP to a clean directory**

Run:

```powershell
$Zip = "D:\Code\AndroidWork\Movsubhelper\subtitle_tool\release\MovSub-portable-win-x64.zip"
$Extracted = "D:\Code\AndroidWork\Movsubhelper\subtitle_tool\.test-output\desktop-acceptance\extracted"
if (Test-Path -LiteralPath $Extracted) {
    $Resolved = [IO.Path]::GetFullPath($Extracted)
    $Allowed = [IO.Path]::GetFullPath("D:\Code\AndroidWork\Movsubhelper\subtitle_tool\.test-output\desktop-acceptance\")
    if (-not $Resolved.StartsWith($Allowed, [StringComparison]::OrdinalIgnoreCase)) { throw "Unsafe extraction cleanup path" }
    Remove-Item -LiteralPath $Resolved -Recurse -Force
}
Expand-Archive -LiteralPath $Zip -DestinationPath $Extracted
```

Expected: `$Extracted\MovSub\MovSub.exe` exists.

- [ ] **Step 3: Double-click-equivalent launch and configure models**

Open `$Extracted\MovSub\MovSub.exe` from Explorer. In Settings, select:

- Qwen: `D:\Code\Aitools\Qwen3-8B-Q4_K_M.gguf`;
- SenseVoice: `D:\Code\AndroidWork\Movsubhelper\models-local\sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17`;
- GPU layers: `99`;
- language: English for this deterministic sample;
- independent SRT/ASS export: both off.

Expected: environment strip shows all eight checks as successful and Start remains disabled until a video is queued.

- [ ] **Step 4: Verify drag, real progress, embedded output, and source preservation**

Record the source SHA-256:

```powershell
$AcceptanceRoot = "D:\Code\AndroidWork\Movsubhelper\subtitle_tool\.test-output\desktop-acceptance"
$Extracted = Join-Path $AcceptanceRoot "extracted"
Get-FileHash -Algorithm SHA256 "$AcceptanceRoot\desktop-test.mp4"
```

Drag `desktop-test.mp4` into the window and click `开始生成`. Observe `提取音频`, `语音识别`, `翻译`, `封装字幕`, and `验证输出`; each count must move from actual backend data. After completion, verify:

```powershell
Get-FileHash -Algorithm SHA256 "$AcceptanceRoot\desktop-test.mp4"
& "$Extracted\MovSub\runtime\ffmpeg\ffprobe.exe" `
  -v error -show_streams -of json `
  "$AcceptanceRoot\desktop-test_中字.mkv"
Get-ChildItem -LiteralPath $AcceptanceRoot -File | Select-Object Name
```

Expected: source hash is unchanged; output has H.264, AAC, and a default ASS stream tagged `chi`/`中英双语`; no `desktop-test.srt`, `desktop-test.ass`, or `desktop-test.movsub.json` exists.

- [ ] **Step 5: Verify folder input, cancellation, retry, and persistence**

Copy the source to `desktop-test-2.mp4`, add the acceptance directory with recursive mode off, start the queue, cancel during ASR or translation, then start again. Expected:

- the current row becomes cancelled and the next row stays waiting;
- retry reuses completed cache stages and completes both files sequentially;
- the UI remains responsive throughout;
- closing and reopening `MovSub.exe` retains model paths and options in `data/settings.json`.

- [ ] **Step 6: Play the output and verify subtitle switching**

Open `desktop-test_中字.mkv` in the installed local video player. Expected: `中英双语` can be turned on and off, is enabled by default, shows original English above simplified Chinese, and audio/video play normally.

- [ ] **Step 7: Run the final automated audit**

Run:

```powershell
$env:QT_QPA_PLATFORM = "offscreen"
subtitle_tool\.venv\Scripts\python.exe -m unittest discover -s subtitle_tool\tests -v
subtitle_tool\.venv\Scripts\python.exe -m compileall -q subtitle_tool\src
git status --short
```

Expected: every test passes, compileall is silent, generated release/test outputs are ignored, and only the user's pre-existing unrelated Android changes remain unstaged.

- [ ] **Step 8: Commit a documentation correction only if acceptance found one**

If every documented instruction was accurate, make no commit. If acceptance proved a README command or path inaccurate, change only that observed line, rerun its exact command, then commit:

```powershell
git add subtitle_tool/README.md
git commit -m "docs: correct portable acceptance instructions"
```

---

## Completion Evidence

Before declaring the feature complete, collect all of the following in the final handoff:

- Exact full-suite test count and command.
- Real mux integration test result.
- PyInstaller build and smoke-test result.
- Portable ZIP absolute path and size.
- Diagnostic report showing bundled runtime and NVIDIA checks.
- ffprobe evidence for the generated default ASS track and copied source codecs.
- Before/after SHA-256 proving the source is unchanged.
- Manual confirmation that the extracted EXE launches, drag/folder input works, progress is real, cancellation/retry works, settings persist, and subtitles can be toggled in a player.
- `git status --short` proving Android changes were not staged or committed.
