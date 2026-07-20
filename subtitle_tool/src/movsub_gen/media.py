from __future__ import annotations

import json
import shutil
import subprocess
import wave
from array import array
from pathlib import Path
from typing import Callable


class MediaTools:
    def __init__(
        self,
        ffmpeg: str = "ffmpeg",
        ffprobe: str = "ffprobe",
        runner: Callable[..., object] = subprocess.run,
    ) -> None:
        self.ffmpeg = ffmpeg
        self.ffprobe = ffprobe
        self.runner = runner

    def available(self) -> bool:
        return bool(Path(self.ffmpeg).is_file() or shutil.which(self.ffmpeg))

    def extract_audio(self, source: Path, destination: Path) -> None:
        destination.parent.mkdir(parents=True, exist_ok=True)
        command = [
            self.ffmpeg,
            "-nostdin",
            "-hide_banner",
            "-loglevel",
            "error",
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
        result = self.runner(command, capture_output=True, text=True, check=False)
        if getattr(result, "returncode", 1) != 0:
            error = getattr(result, "stderr", "") or "ffmpeg audio extraction failed"
            raise RuntimeError(error.strip())

    def probe(self, source: Path) -> dict[str, object]:
        command = [
            self.ffprobe,
            "-v",
            "error",
            "-show_entries",
            "format=duration,format_name:stream=index,codec_type,codec_name,sample_rate,channels",
            "-of",
            "json",
            str(source),
        ]
        result = self.runner(command, capture_output=True, text=True, check=False)
        if getattr(result, "returncode", 1) != 0:
            raise RuntimeError((getattr(result, "stderr", "") or "ffprobe failed").strip())
        payload = json.loads(getattr(result, "stdout", "{}"))
        streams = payload.get("streams", [])
        return {
            "source": str(source.resolve()),
            "duration_seconds": float(payload.get("format", {}).get("duration", 0.0)),
            "format": payload.get("format", {}).get("format_name", ""),
            "audio_streams": [stream for stream in streams if stream.get("codec_type") == "audio"],
        }

    @staticmethod
    def read_pcm16_wave(path: Path) -> tuple[array, int]:
        with wave.open(str(path), "rb") as source:
            if source.getnchannels() != 1 or source.getsampwidth() != 2 or source.getframerate() != 16000:
                raise ValueError("audio must be mono 16-bit PCM at 16000 Hz")
            samples = array("h")
            samples.frombytes(source.readframes(source.getnframes()))
        return samples, 16000
