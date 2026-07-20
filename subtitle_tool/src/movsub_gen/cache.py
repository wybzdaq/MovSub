from __future__ import annotations

import hashlib
import json
import os
import tempfile
from pathlib import Path
from typing import Any


def build_fingerprint(value: Any) -> str:
    encoded = json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":")).encode("utf-8")
    return hashlib.sha256(encoded).hexdigest()


class StageCache:
    def __init__(self, directory: Path):
        self.directory = directory

    def _path(self, stage: str) -> Path:
        if not stage.replace("_", "").isalnum():
            raise ValueError("invalid cache stage")
        return self.directory / f"{stage}.json"

    def load(self, stage: str, fingerprint: str) -> Any | None:
        path = self._path(stage)
        if not path.is_file():
            return None
        try:
            envelope = json.loads(path.read_text(encoding="utf-8"))
        except (OSError, json.JSONDecodeError):
            return None
        if envelope.get("fingerprint") != fingerprint:
            return None
        return envelope.get("data")

    def save(self, stage: str, fingerprint: str, data: Any) -> None:
        self.directory.mkdir(parents=True, exist_ok=True)
        target = self._path(stage)
        payload = json.dumps(
            {"fingerprint": fingerprint, "data": data},
            ensure_ascii=False,
            indent=2,
            sort_keys=True,
        )
        handle, temp_name = tempfile.mkstemp(prefix=target.name, suffix=".tmp", dir=self.directory)
        try:
            with os.fdopen(handle, "w", encoding="utf-8", newline="\n") as stream:
                stream.write(payload)
                stream.flush()
                os.fsync(stream.fileno())
            os.replace(temp_name, target)
        finally:
            if os.path.exists(temp_name):
                os.unlink(temp_name)
