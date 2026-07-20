from __future__ import annotations

import hashlib
import json
import os
import tempfile
import time
from collections import Counter
from dataclasses import dataclass
from pathlib import Path
from typing import Any, Protocol, Sequence

from .cache import StageCache, build_fingerprint
from .models import SubtitleCue
from .subtitles import render_ass, render_srt


class MediaBackend(Protocol):
    def extract_audio(self, source: Path, destination: Path) -> None: ...


class AsrBackend(Protocol):
    model_id: str

    def transcribe(self, audio_path: Path, language: str) -> list[SubtitleCue]: ...


class TranslationBackend(Protocol):
    model_id: str

    def translate(self, cues: Sequence[SubtitleCue], source_language: str) -> list[SubtitleCue]: ...


@dataclass(frozen=True, slots=True)
class GenerationConfig:
    language: str = "auto"
    force: bool = False
    cache_root: Path | None = None


@dataclass(frozen=True, slots=True)
class GenerationResult:
    source: Path
    status: str
    srt: Path
    ass: Path
    report: Path
    cue_count: int = 0


def _write_atomic(path: Path, content: str, encoding: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    handle, temp_name = tempfile.mkstemp(prefix=path.name, suffix=".tmp", dir=path.parent)
    try:
        with os.fdopen(handle, "w", encoding=encoding, newline="\n") as output:
            output.write(content)
            output.flush()
            os.fsync(output.fileno())
        os.replace(temp_name, path)
    finally:
        if os.path.exists(temp_name):
            os.unlink(temp_name)


class GenerationPipeline:
    def __init__(self, media: MediaBackend, asr: AsrBackend, translator: TranslationBackend) -> None:
        self.media = media
        self.asr = asr
        self.translator = translator

    @staticmethod
    def _source_identity(source: Path) -> dict[str, Any]:
        stat = source.stat()
        return {"path": str(source.resolve()), "size": stat.st_size, "mtime_ns": stat.st_mtime_ns}

    @staticmethod
    def _cache_dir(source: Path, root: Path) -> Path:
        suffix = hashlib.sha256(str(source.resolve()).encode("utf-8")).hexdigest()[:12]
        return root / f"{source.stem}-{suffix}"

    def generate(self, source: Path, config: GenerationConfig) -> GenerationResult:
        source = source.resolve()
        if not source.is_file():
            raise FileNotFoundError(source)
        srt_path = source.with_suffix(".srt")
        ass_path = source.with_suffix(".ass")
        report_path = source.with_suffix(".movsub.json")
        if not config.force and srt_path.is_file() and ass_path.is_file() and report_path.is_file():
            try:
                existing_report = json.loads(report_path.read_text(encoding="utf-8"))
                cue_count = int(existing_report["cue_count"])
                return GenerationResult(source, "skipped", srt_path, ass_path, report_path, cue_count)
            except (OSError, ValueError, KeyError, TypeError, json.JSONDecodeError):
                pass

        started = time.perf_counter()
        cache_root = config.cache_root or source.parent / ".movsub-cache"
        cache = StageCache(self._cache_dir(source, cache_root))
        source_identity = self._source_identity(source)
        audio_fingerprint = build_fingerprint({"source": source_identity, "format": "pcm_s16le-16000-mono"})
        audio_path = cache.directory / "audio.wav"
        audio_meta = cache.load("audio", audio_fingerprint)
        if audio_meta is None or not audio_path.is_file():
            self.media.extract_audio(source, audio_path)
            cache.save("audio", audio_fingerprint, {"path": "audio.wav"})

        asr_fingerprint = build_fingerprint(
            {"audio": audio_fingerprint, "model": self.asr.model_id, "language": config.language}
        )
        cached_asr = cache.load("asr", asr_fingerprint)
        if cached_asr is None:
            cues = self.asr.transcribe(audio_path, config.language)
            cache.save("asr", asr_fingerprint, {"cues": [cue.to_dict() for cue in cues]})
        else:
            cues = [SubtitleCue.from_dict(item) for item in cached_asr["cues"]]
        if not cues:
            raise RuntimeError("ASR produced no speech cues")

        detected_language = config.language
        if detected_language == "auto":
            detected_language = Counter(cue.language for cue in cues if cue.language).most_common(1)[0][0]
        translation_fingerprint = build_fingerprint(
            {"asr": asr_fingerprint, "model": self.translator.model_id, "language": detected_language}
        )
        cached_translation = cache.load("translation", translation_fingerprint)
        if cached_translation is None:
            translated = self.translator.translate(cues, detected_language)
            cache.save("translation", translation_fingerprint, {"cues": [cue.to_dict() for cue in translated]})
        else:
            translated = [SubtitleCue.from_dict(item) for item in cached_translation["cues"]]

        _write_atomic(srt_path, render_srt(translated), "utf-8-sig")
        _write_atomic(ass_path, render_ass(translated), "utf-8-sig")
        failures = [index for index, cue in enumerate(translated, start=1) if cue.translated_text == "[翻译失败]"]
        report = {
            "source": str(source),
            "status": "completed",
            "language": detected_language,
            "cue_count": len(translated),
            "translation_failures": failures,
            "asr_model": self.asr.model_id,
            "translation_model": self.translator.model_id,
            "elapsed_seconds": round(time.perf_counter() - started, 3),
        }
        _write_atomic(report_path, json.dumps(report, ensure_ascii=False, indent=2), "utf-8")
        return GenerationResult(source, "completed", srt_path, ass_path, report_path, len(translated))
