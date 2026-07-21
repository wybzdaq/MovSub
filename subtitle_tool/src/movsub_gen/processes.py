from __future__ import annotations

import os
import queue
import subprocess
import threading
from collections.abc import Callable, Sequence
from dataclasses import dataclass
from pathlib import Path
from typing import TextIO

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
                creationflags=subprocess.CREATE_NO_WINDOW,
            )
        else:
            process.terminate()
        if process.poll() is None:
            process.kill()

    def run(
        self,
        argv: Sequence[str],
        *,
        token: CancellationToken,
        on_stdout_line: LineCallback | None = None,
        on_stderr_line: LineCallback | None = None,
        cwd: Path | None = None,
    ) -> ProcessResult:
        token.raise_if_cancelled()
        creationflags = 0
        if os.name == "nt":
            creationflags = subprocess.CREATE_NEW_PROCESS_GROUP | subprocess.CREATE_NO_WINDOW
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

        def read_stream(name: str, stream: TextIO) -> None:
            try:
                for line in iter(stream.readline, ""):
                    messages.put((name, line.rstrip("\r\n")))
            finally:
                stream.close()
                messages.put((name, None))

        assert process.stdout is not None
        assert process.stderr is not None
        threads = [
            threading.Thread(target=read_stream, args=("stdout", process.stdout), daemon=True),
            threading.Thread(target=read_stream, args=("stderr", process.stderr), daemon=True),
        ]
        for thread in threads:
            thread.start()
        output: dict[str, list[str]] = {"stdout": [], "stderr": []}
        closed: set[str] = set()
        try:
            while len(closed) < 2 or process.poll() is None:
                if token.cancelled:
                    self.cancel_active()
                    try:
                        process.wait(timeout=5)
                    except subprocess.TimeoutExpired:
                        process.kill()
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
        except BaseException:
            self.cancel_active()
            try:
                process.wait(timeout=5)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait(timeout=5)
            raise
        finally:
            with self._lock:
                if self._active is process:
                    self._active = None
