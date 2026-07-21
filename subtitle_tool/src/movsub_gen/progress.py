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
    """A model, CUDA, or runtime failure that affects later queue items."""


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
