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


def validate_settings(settings: AppSettings) -> None:
    if settings.language not in {"auto", "ja", "en"}:
        raise ValueError("language must be auto, ja, or en")
    if settings.gpu_layers < 0:
        raise ValueError("gpu_layers must be non-negative")
    if settings.batch_size < 1:
        raise ValueError("batch_size must be positive")
    if settings.collision_policy not in {"skip", "overwrite", "auto-number"}:
        raise ValueError("collision_policy is invalid")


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
            settings = AppSettings(**values)
            validate_settings(settings)
            return settings
        except (OSError, ValueError, TypeError, json.JSONDecodeError):
            invalid = self.path.with_name("settings.invalid.json")
            os.replace(self.path, invalid)
            return AppSettings()

    def save(self, settings: AppSettings) -> None:
        validate_settings(settings)
        self.path.parent.mkdir(parents=True, exist_ok=True)
        payload = asdict(settings)
        payload["schema_version"] = 1
        for name in ("llm_model", "asr_model", "output_directory"):
            if payload[name] is not None:
                payload[name] = str(payload[name])
        handle, temporary = tempfile.mkstemp(
            prefix="settings.",
            suffix=".json",
            dir=self.path.parent,
        )
        try:
            with os.fdopen(handle, "w", encoding="utf-8", newline="\n") as stream:
                json.dump(payload, stream, ensure_ascii=False, indent=2, sort_keys=True)
                stream.flush()
                os.fsync(stream.fileno())
            os.replace(temporary, self.path)
        finally:
            if os.path.exists(temporary):
                os.unlink(temporary)
