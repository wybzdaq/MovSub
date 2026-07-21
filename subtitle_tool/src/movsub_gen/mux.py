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
    source = source.resolve()
    directory = output_directory.resolve() if output_directory else source.parent
    candidate = directory / f"{source.stem}_中字.mkv"
    if candidate.resolve() == source:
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
        try:
            payload = json.loads(result.stdout)
            streams = payload.get("streams", [])
        except (AttributeError, json.JSONDecodeError) as error:
            raise MuxError(f"invalid ffprobe output: {error}") from error
        if not isinstance(streams, list):
            raise MuxError("invalid ffprobe stream list")
        return list(streams)

    def is_valid_embedded_output(
        self,
        path: Path,
        token: CancellationToken | None = None,
    ) -> bool:
        if not path.is_file():
            return False
        try:
            streams = self._probe(path, token or CancellationToken())
        except (MuxError, OSError, ValueError):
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
        source_signatures = [
            (item.get("codec_type"), item.get("codec_name")) for item in source_streams
        ]
        output_signatures = [
            (item.get("codec_type"), item.get("codec_name")) for item in output_streams
        ]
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
        source = source.resolve()
        destination = destination.resolve()
        if source == destination:
            raise MuxError("source and destination must differ")
        destination.parent.mkdir(parents=True, exist_ok=True)
        source_streams = self._probe(source, token)
        subtitle_ordinal = sum(
            item.get("codec_type") == "subtitle" for item in source_streams
        )
        title = "中日双语" if language == "ja" else "中英双语"
        temporary = destination.parent / (
            f".{destination.name}.{uuid.uuid4().hex}.tmp.mkv"
        )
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
