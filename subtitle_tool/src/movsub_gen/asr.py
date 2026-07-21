from __future__ import annotations

import importlib
import math
import os
from array import array
from dataclasses import dataclass
from pathlib import Path
from typing import Any, Callable, Sequence

from .media import MediaTools
from .models import SubtitleCue
from .progress import CancellationToken


CountCallback = Callable[[int, int], None]


@dataclass(frozen=True, slots=True)
class AudioRegion:
    start_ms: int
    end_ms: int


def infer_text_language(text: str, fallback: str = "ja") -> str:
    latin_letters = sum(character.isascii() and character.isalpha() for character in text)
    kana = sum("\u3040" <= character <= "\u30ff" for character in text)
    if latin_letters >= 3 and latin_letters > kana:
        return "en"
    return fallback if fallback in {"ja", "en"} else "ja"


def plan_regions_from_activity(
    activity: Sequence[bool],
    *,
    frame_ms: int,
    min_speech_ms: int,
    max_window_ms: int,
    padding_ms: int,
    bridge_silence_ms: int = 300,
) -> list[AudioRegion]:
    flags = list(activity)
    bridge_frames = bridge_silence_ms // frame_ms
    index = 0
    while index < len(flags):
        if flags[index]:
            index += 1
            continue
        start = index
        while index < len(flags) and not flags[index]:
            index += 1
        if start > 0 and index < len(flags) and index - start <= bridge_frames:
            flags[start:index] = [True] * (index - start)

    regions: list[AudioRegion] = []
    index = 0
    while index < len(flags):
        if not flags[index]:
            index += 1
            continue
        start_frame = index
        while index < len(flags) and flags[index]:
            index += 1
        end_frame = index
        start_ms = max(0, start_frame * frame_ms - padding_ms)
        end_ms = min(len(flags) * frame_ms, end_frame * frame_ms + padding_ms)
        if end_ms - start_ms < min_speech_ms:
            continue
        cursor = start_ms
        while end_ms - cursor > max_window_ms:
            regions.append(AudioRegion(cursor, cursor + max_window_ms))
            cursor += max_window_ms
        if end_ms > cursor:
            regions.append(AudioRegion(cursor, end_ms))
    return regions


def detect_speech_regions(
    samples: Sequence[int],
    *,
    sample_rate: int = 16000,
    frame_ms: int = 30,
    min_speech_ms: int = 300,
    max_window_ms: int = 5000,
    padding_ms: int = 120,
) -> list[AudioRegion]:
    frame_size = max(1, sample_rate * frame_ms // 1000)
    levels: list[float] = []
    for offset in range(0, len(samples), frame_size):
        frame = samples[offset : offset + frame_size]
        if not frame:
            continue
        levels.append(math.sqrt(sum(float(value) ** 2 for value in frame) / len(frame)))
    if not levels:
        return []
    ordered = sorted(levels)
    noise_floor = ordered[min(len(ordered) - 1, int(len(ordered) * 0.2))]
    threshold = max(120.0, noise_floor * 2.5)
    return plan_regions_from_activity(
        [level > threshold for level in levels],
        frame_ms=frame_ms,
        min_speech_ms=min_speech_ms,
        max_window_ms=max_window_ms,
        padding_ms=padding_ms,
    )


class _SherpaRecognizerBase:
    language: str
    recognizer: Any

    def recognize(self, samples: Sequence[int], sample_rate: int) -> tuple[str, str]:
        try:
            import numpy as np

            normalized = np.asarray(samples, dtype=np.float32) / 32768.0
        except ImportError:
            normalized = [value / 32768.0 for value in samples]
        stream = self.recognizer.create_stream()
        stream.accept_waveform(sample_rate, normalized)
        self.recognizer.decode_stream(stream)
        result = stream.result
        text = str(result.text).strip()
        detected = str(getattr(result, "lang", "") or "").lower()
        if detected not in {"ja", "en"}:
            detected = infer_text_language(text, self.language)
        return text, detected

    def transcribe(
        self,
        audio_path: Path,
        language: str,
        *,
        on_progress: CountCallback = lambda current, total: None,
        token: CancellationToken | None = None,
    ) -> list[SubtitleCue]:
        token = token or CancellationToken()
        samples, sample_rate = MediaTools.read_pcm16_wave(audio_path)
        regions = detect_speech_regions(samples, sample_rate=sample_rate)
        cues: list[SubtitleCue] = []
        total = len(regions)
        for index, region in enumerate(regions, start=1):
            token.raise_if_cancelled()
            start_sample = region.start_ms * sample_rate // 1000
            end_sample = region.end_ms * sample_rate // 1000
            text, detected = self.recognize(samples[start_sample:end_sample], sample_rate)
            if text:
                cues.append(SubtitleCue(region.start_ms, region.end_ms, text, language=detected))
            on_progress(index, total)
        return cues


class SenseVoiceRecognizer(_SherpaRecognizerBase):
    def __init__(
        self,
        model_dir: Path,
        language: str = "auto",
        *,
        provider: str = "cpu",
        num_threads: int | None = None,
        sherpa_module: Any | None = None,
    ) -> None:
        self.model_dir = model_dir.resolve()
        self.language = language
        self.provider = provider
        self.model_id = f"sensevoice-int8:{self.model_dir}:{provider}"
        module = sherpa_module or importlib.import_module("sherpa_onnx")
        language_hint = "" if language == "auto" else language
        self.recognizer = module.OfflineRecognizer.from_sense_voice(
            model=str(self.model_dir / "model.int8.onnx"),
            tokens=str(self.model_dir / "tokens.txt"),
            num_threads=num_threads or min(8, max(2, os.cpu_count() or 2)),
            provider=provider,
            language=language_hint,
            use_itn=True,
        )

    @staticmethod
    def validate_model_dir(model_dir: Path) -> list[str]:
        required = ["model.int8.onnx", "tokens.txt"]
        return [name for name in required if not (model_dir / name).is_file()]


class FunAsrNanoRecognizer(_SherpaRecognizerBase):
    def __init__(
        self,
        model_dir: Path,
        language: str = "auto",
        *,
        provider: str = "cpu",
        num_threads: int | None = None,
        sherpa_module: Any | None = None,
    ) -> None:
        self.model_dir = model_dir.resolve()
        self.language = language
        self.provider = provider
        self.model_id = f"funasr-nano:{self.model_dir}:{provider}"
        module = sherpa_module or importlib.import_module("sherpa_onnx")
        language_hint = "" if language == "auto" else language
        self.recognizer = module.OfflineRecognizer.from_funasr_nano(
            encoder_adaptor=str(self.model_dir / "encoder_adaptor.int8.onnx"),
            llm=str(self.model_dir / "llm.int8.onnx"),
            embedding=str(self.model_dir / "embedding.int8.onnx"),
            tokenizer=str(self.model_dir / "Qwen3-0.6B"),
            num_threads=num_threads or min(8, max(2, os.cpu_count() or 2)),
            provider=provider,
            language=language_hint,
            itn=True,
            max_new_tokens=512,
        )

    @staticmethod
    def validate_model_dir(model_dir: Path) -> list[str]:
        required = [
            "encoder_adaptor.int8.onnx",
            "llm.int8.onnx",
            "embedding.int8.onnx",
            "Qwen3-0.6B/tokenizer.json",
            "Qwen3-0.6B/vocab.json",
            "Qwen3-0.6B/merges.txt",
        ]
        return [name for name in required if not (model_dir / name).is_file()]
