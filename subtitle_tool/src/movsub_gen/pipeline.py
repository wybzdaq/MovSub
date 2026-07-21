from __future__ import annotations

import hashlib
import json
import os
import shutil
import tempfile
import time
from collections import Counter
from collections.abc import Callable
from dataclasses import dataclass
from pathlib import Path
from typing import Any, Protocol, Sequence

from .cache import StageCache, build_fingerprint
from .models import SubtitleCue
from .mux import choose_output
from .progress import (
    NO_PROGRESS,
    CancellationToken,
    OperationCancelled,
    ProgressCallback,
    ProgressEvent,
)
from .settings import CollisionPolicy
from .subtitles import render_ass, render_srt


CountCallback = Callable[[int, int], None]


class MediaBackend(Protocol):
    def probe(self, source: Path) -> dict[str, object]: ...

    def extract_audio(
        self,
        source: Path,
        destination: Path,
        *,
        duration_ms: int,
        on_progress: CountCallback,
        token: CancellationToken,
    ) -> None: ...


class AsrBackend(Protocol):
    model_id: str

    def transcribe(
        self,
        audio_path: Path,
        language: str,
        *,
        on_progress: CountCallback,
        token: CancellationToken,
    ) -> list[SubtitleCue]: ...


class TranslationBackend(Protocol):
    model_id: str

    def translate(
        self,
        cues: Sequence[SubtitleCue],
        source_language: str,
        *,
        on_progress: CountCallback,
        token: CancellationToken,
    ) -> list[SubtitleCue]: ...


class MuxBackend(Protocol):
    def is_valid_embedded_output(
        self,
        path: Path,
        token: CancellationToken | None = None,
    ) -> bool: ...

    def mux(
        self,
        source: Path,
        ass_path: Path,
        destination: Path,
        language: str,
        *,
        duration_ms: int,
        on_progress: CountCallback,
        token: CancellationToken,
    ) -> Path: ...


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


def _copy_atomic(source: Path, destination: Path) -> None:
    destination.parent.mkdir(parents=True, exist_ok=True)
    handle, temp_name = tempfile.mkstemp(
        prefix=destination.name,
        suffix=".tmp",
        dir=destination.parent,
    )
    try:
        with os.fdopen(handle, "wb") as output:
            output.write(source.read_bytes())
            output.flush()
            os.fsync(output.fileno())
        os.replace(temp_name, destination)
    finally:
        if os.path.exists(temp_name):
            os.unlink(temp_name)


def ensure_output_space(
    source: Path,
    destination: Path,
    disk_usage: Callable[[Path], object] = shutil.disk_usage,
) -> None:
    required = source.stat().st_size + 1024**3
    free = int(getattr(disk_usage(destination.parent), "free"))
    if free < required:
        raise OSError(
            f"insufficient free disk space: need {required} bytes, have {free} bytes"
        )


class GenerationPipeline:
    def __init__(
        self,
        media: MediaBackend,
        asr: AsrBackend,
        translator: TranslationBackend,
        *,
        muxer: MuxBackend | None = None,
    ) -> None:
        self.media = media
        self.asr = asr
        self.translator = translator
        self.muxer = muxer

    @staticmethod
    def _source_identity(source: Path) -> dict[str, Any]:
        stat = source.stat()
        return {"path": str(source.resolve()), "size": stat.st_size, "mtime_ns": stat.st_mtime_ns}

    @staticmethod
    def _cache_dir(source: Path, root: Path) -> Path:
        suffix = hashlib.sha256(str(source.resolve()).encode("utf-8")).hexdigest()[:12]
        return root / f"{source.stem}-{suffix}"

    def generate(
        self,
        source: Path,
        config: GenerationConfig,
        *,
        on_progress: ProgressCallback = NO_PROGRESS,
        token: CancellationToken | None = None,
    ) -> GenerationResult:
        token = token or CancellationToken()
        source = source.resolve()
        if not source.is_file():
            raise FileNotFoundError(source)

        cache_root = config.cache_root or source.parent / ".movsub-cache"
        cache = StageCache(self._cache_dir(source, cache_root))
        cached_srt = cache.directory / "subtitles.srt"
        cached_ass = cache.directory / "subtitles.ass"
        cached_report = cache.directory / "report.json"
        output_video: Path | None = None

        try:
            token.raise_if_cancelled()
            on_progress(ProgressEvent(source, "preparing"))

            output_decision = None
            if config.embedded:
                if self.muxer is None:
                    raise RuntimeError("embedded output requires an MKV muxer")
                output_decision = choose_output(
                    source,
                    config.output_directory,
                    config.collision_policy,
                )
                output_video = output_decision.path
                if (
                    output_decision.skip
                    and not config.force
                    and self.muxer.is_valid_embedded_output(output_video, token)
                ):
                    on_progress(ProgressEvent(source, "skipped"))
                    return GenerationResult(
                        source,
                        "skipped",
                        cached_srt,
                        cached_ass,
                        cached_report,
                        output_video=output_video,
                    )

            sidecar_base = source
            if config.output_directory is not None:
                sidecar_base = config.output_directory.resolve() / source.name
            if output_video is not None:
                sidecar_base = output_video
            srt_path = sidecar_base.with_suffix(".srt") if config.export_srt else None
            ass_path = sidecar_base.with_suffix(".ass") if config.export_ass else None
            report_path = (
                sidecar_base.with_suffix(".movsub.json") if config.export_report else None
            )

            required_sidecars = [
                path for path in (srt_path, ass_path, report_path) if path is not None
            ]
            if (
                not config.embedded
                and not config.force
                and required_sidecars
                and all(path.is_file() for path in required_sidecars)
            ):
                cue_count = 0
                if report_path is not None:
                    try:
                        cue_count = int(
                            json.loads(report_path.read_text(encoding="utf-8"))["cue_count"]
                        )
                    except (OSError, ValueError, KeyError, TypeError, json.JSONDecodeError):
                        cue_count = 0
                if cue_count:
                    on_progress(ProgressEvent(source, "skipped"))
                    return GenerationResult(
                        source,
                        "skipped",
                        cached_srt,
                        cached_ass,
                        cached_report,
                        srt_path,
                        ass_path,
                        report_path,
                        cue_count=cue_count,
                    )

            media_info = self.media.probe(source)
            duration_ms = max(1, int(float(media_info.get("duration_seconds", 0.0)) * 1000))
            started = time.perf_counter()
            source_identity = self._source_identity(source)

            audio_fingerprint = build_fingerprint(
                {"source": source_identity, "format": "pcm_s16le-16000-mono"}
            )
            audio_path = cache.directory / "audio.wav"
            audio_meta = cache.load("audio", audio_fingerprint)
            if audio_meta is None or not audio_path.is_file():
                self.media.extract_audio(
                    source,
                    audio_path,
                    duration_ms=duration_ms,
                    on_progress=lambda current, total: on_progress(
                        ProgressEvent(source, "audio", current, total)
                    ),
                    token=token,
                )
                cache.save("audio", audio_fingerprint, {"path": "audio.wav"})
            else:
                on_progress(ProgressEvent(source, "audio", duration_ms, duration_ms))
            token.raise_if_cancelled()

            asr_fingerprint = build_fingerprint(
                {"audio": audio_fingerprint, "model": self.asr.model_id, "language": config.language}
            )
            cached_asr = cache.load("asr", asr_fingerprint)
            if cached_asr is None:
                cues = self.asr.transcribe(
                    audio_path,
                    config.language,
                    on_progress=lambda current, total: on_progress(
                        ProgressEvent(source, "asr", current, total)
                    ),
                    token=token,
                )
                cache.save("asr", asr_fingerprint, {"cues": [cue.to_dict() for cue in cues]})
            else:
                cues = [SubtitleCue.from_dict(item) for item in cached_asr["cues"]]
                on_progress(ProgressEvent(source, "asr", len(cues), len(cues)))
            if not cues:
                raise RuntimeError("ASR produced no speech cues")
            token.raise_if_cancelled()

            detected_language = config.language
            if detected_language == "auto":
                languages = Counter(cue.language for cue in cues if cue.language)
                detected_language = languages.most_common(1)[0][0] if languages else "ja"
            translation_fingerprint = build_fingerprint(
                {"asr": asr_fingerprint, "model": self.translator.model_id, "language": detected_language}
            )
            cached_translation = cache.load("translation", translation_fingerprint)
            if cached_translation is None:
                translated = self.translator.translate(
                    cues,
                    detected_language,
                    on_progress=lambda current, total: on_progress(
                        ProgressEvent(source, "translation", current, total)
                    ),
                    token=token,
                )
                cache.save(
                    "translation",
                    translation_fingerprint,
                    {"cues": [cue.to_dict() for cue in translated]},
                )
            else:
                translated = [
                    SubtitleCue.from_dict(item) for item in cached_translation["cues"]
                ]
                on_progress(
                    ProgressEvent(source, "translation", len(translated), len(translated))
                )
            token.raise_if_cancelled()

            _write_atomic(cached_srt, render_srt(translated), "utf-8-sig")
            _write_atomic(cached_ass, render_ass(translated), "utf-8-sig")
            failures = [
                index
                for index, cue in enumerate(translated, start=1)
                if cue.translated_text == "[翻译失败]"
            ]
            report_payload = {
                "source": str(source),
                "status": "completed",
                "language": detected_language,
                "cue_count": len(translated),
                "translation_failures": failures,
                "asr_model": self.asr.model_id,
                "translation_model": self.translator.model_id,
                "elapsed_seconds": round(time.perf_counter() - started, 3),
            }
            _write_atomic(
                cached_report,
                json.dumps(report_payload, ensure_ascii=False, indent=2),
                "utf-8",
            )

            if output_video is not None:
                output_video.parent.mkdir(parents=True, exist_ok=True)
                ensure_output_space(source, output_video)
                on_progress(ProgressEvent(source, "muxing", 0, duration_ms))
                assert self.muxer is not None
                self.muxer.mux(
                    source,
                    cached_ass,
                    output_video,
                    detected_language,
                    duration_ms=duration_ms,
                    on_progress=lambda current, total: on_progress(
                        ProgressEvent(source, "muxing", current, total)
                    ),
                    token=token,
                )
                on_progress(ProgressEvent(source, "verifying", 1, 1))

            if srt_path is not None:
                _copy_atomic(cached_srt, srt_path)
            if ass_path is not None:
                _copy_atomic(cached_ass, ass_path)
            if report_path is not None:
                _copy_atomic(cached_report, report_path)

            on_progress(ProgressEvent(source, "completed"))
            return GenerationResult(
                source,
                "completed",
                cached_srt,
                cached_ass,
                cached_report,
                srt_path,
                ass_path,
                report_path,
                output_video,
                len(translated),
            )
        except OperationCancelled:
            on_progress(ProgressEvent(source, "cancelled"))
            raise
        except Exception:
            on_progress(ProgressEvent(source, "failed"))
            raise
