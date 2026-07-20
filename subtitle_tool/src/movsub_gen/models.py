from __future__ import annotations

from dataclasses import asdict, dataclass
from typing import Any


@dataclass(frozen=True, slots=True)
class SubtitleCue:
    start_ms: int
    end_ms: int
    source_text: str
    translated_text: str = ""
    language: str = ""

    def __post_init__(self) -> None:
        if self.start_ms < 0:
            raise ValueError("start_ms must be non-negative")
        if self.end_ms <= self.start_ms:
            raise ValueError("end_ms must be greater than start_ms")
        if not self.source_text.strip():
            raise ValueError("source_text must not be empty")

    def to_dict(self) -> dict[str, Any]:
        return asdict(self)

    @classmethod
    def from_dict(cls, value: dict[str, Any]) -> "SubtitleCue":
        return cls(
            start_ms=int(value["start_ms"]),
            end_ms=int(value["end_ms"]),
            source_text=str(value["source_text"]),
            translated_text=str(value.get("translated_text", "")),
            language=str(value.get("language", "")),
        )

