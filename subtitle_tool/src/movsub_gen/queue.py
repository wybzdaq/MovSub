from __future__ import annotations

import time
from collections.abc import Callable, Iterable
from dataclasses import dataclass, replace
from pathlib import Path
from typing import Literal

from .cli import discover_videos
from .pipeline import GenerationConfig, GenerationResult
from .progress import (
    CancellationToken,
    GlobalRuntimeError,
    OperationCancelled,
    ProgressEvent,
)


JobStatus = Literal[
    "waiting",
    "running",
    "completed",
    "skipped",
    "cancelled",
    "failed",
]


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
            try:
                videos = discover_videos(source, recursive)
            except ValueError:
                continue
            for video in videos:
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
            job.current = None
            job.total = None
            job.output = None
            job.error = None

            def publish() -> None:
                on_update(QueueProgress(index, total, replace(job)))

            def receive(event: ProgressEvent) -> None:
                job.stage = event.stage
                job.current = event.current
                job.total = event.total
                job.elapsed_seconds = max(0.0, clock() - started)
                publish()

            try:
                result = process(job.source, config, receive, token)
                job.status = "skipped" if result.status == "skipped" else "completed"
                job.stage = job.status
                job.output = result.output_video or result.srt or result.ass
            except OperationCancelled:
                job.status = "cancelled"
                job.stage = "cancelled"
                publish()
                break
            except GlobalRuntimeError as error:
                job.status = "failed"
                job.stage = "failed"
                job.error = f"{type(error).__name__}: {error}"
                publish()
                break
            except Exception as error:
                job.status = "failed"
                job.stage = "failed"
                job.error = f"{type(error).__name__}: {error}"
            finally:
                job.elapsed_seconds = max(0.0, clock() - started)
                publish()
                self._token = None
