from __future__ import annotations

import json
import subprocess
import tempfile
from collections.abc import Callable, Sequence
from dataclasses import replace
from pathlib import Path

from .models import SubtitleCue


class TranslationProtocolError(RuntimeError):
    pass


def parse_numbered_translations(output: str, expected_count: int) -> list[str]:
    decoder = json.JSONDecoder()
    candidates: list[object] = []
    for index, character in enumerate(output):
        if character != "[":
            continue
        try:
            value, _ = decoder.raw_decode(output[index:])
        except json.JSONDecodeError:
            continue
        candidates.append(value)
    for value in reversed(candidates):
        if not isinstance(value, list) or len(value) != expected_count:
            continue
        translations: list[str] = []
        valid = True
        for expected_id, item in enumerate(value, start=1):
            if not isinstance(item, dict) or item.get("id") != expected_id:
                valid = False
                break
            translation = item.get("translation")
            if not isinstance(translation, str) or not translation.strip():
                valid = False
                break
            translations.append(translation.strip())
        if valid:
            return translations
    raise TranslationProtocolError("llama output did not contain the expected numbered JSON array")


def build_translation_prompt(cues: Sequence[SubtitleCue], source_language: str) -> str:
    language_name = "Japanese" if source_language == "ja" else "English"
    items = [{"id": index, "source": cue.source_text} for index, cue in enumerate(cues, start=1)]
    return (
        f"Translate these {language_name} subtitle cues into natural Simplified Chinese. "
        "Use surrounding cues as context. Preserve names, meaning, tone, and cue boundaries. "
        "Return ONLY a JSON array with exactly the same integer id values. Every output object must use "
        'exactly the keys id and translation, for example: [{"id": 1, "translation": "中文翻译"}]. '
        "Never copy the input key named source into the output. Do not add markdown or explanations. Input:\n"
        + json.dumps(items, ensure_ascii=False)
    )


def build_llama_command(
    executable: Path,
    model: Path,
    prompt_path: Path,
    *,
    context_size: int,
    gpu_layers: int,
) -> list[str]:
    """Build argv for both the classic llama-cli and the unified llama app."""
    command = [str(executable)]
    unified_app = executable.name.lower() == "llama.exe"
    if unified_app:
        command.append("cli")
    command.extend(
        [
            "-m",
            str(model),
            "-ngl",
            str(gpu_layers),
            "-c",
            str(context_size),
            "-n",
            "4096",
            "--temp",
            "0",
            "--no-display-prompt",
            "-f",
            str(prompt_path),
        ]
    )
    command.extend(["--reasoning", "off", "--single-turn", "--simple-io", "--no-show-timings"])
    return command


class LlamaCliTranslator:
    def __init__(
        self,
        *,
        invoke: Callable[[str], str] | None = None,
        executable: Path | None = None,
        model: Path | None = None,
        batch_size: int = 24,
        context_size: int = 8192,
        gpu_layers: int = 99,
    ) -> None:
        if invoke is None and (executable is None or model is None):
            raise ValueError("executable and model are required when invoke is not supplied")
        self._custom_invoke = invoke
        self.executable = executable
        self.model = model
        self.model_id = f"qwen3-8b-q4:{model.resolve() if model else 'custom'}"
        self.batch_size = max(1, batch_size)
        self.context_size = context_size
        self.gpu_layers = gpu_layers

    def _invoke(self, prompt: str) -> str:
        if self._custom_invoke is not None:
            return self._custom_invoke(prompt)
        assert self.executable is not None and self.model is not None
        with tempfile.NamedTemporaryFile("w", suffix=".txt", encoding="utf-8", delete=False) as prompt_file:
            prompt_file.write(prompt)
            prompt_path = Path(prompt_file.name)
        command = build_llama_command(
            self.executable,
            self.model,
            prompt_path,
            context_size=self.context_size,
            gpu_layers=self.gpu_layers,
        )
        try:
            completed = subprocess.run(command, capture_output=True, text=True, encoding="utf-8", errors="replace", check=False)
        finally:
            prompt_path.unlink(missing_ok=True)
        if completed.returncode != 0:
            raise RuntimeError(completed.stderr.strip() or "llama-cli failed")
        return completed.stdout

    def _translate_batch(self, cues: Sequence[SubtitleCue], language: str) -> list[str]:
        return parse_numbered_translations(self._invoke(build_translation_prompt(cues, language)), len(cues))

    def _translate_resilient(self, cues: Sequence[SubtitleCue], language: str) -> list[str]:
        try:
            return self._translate_batch(cues, language)
        except (RuntimeError, TranslationProtocolError):
            if len(cues) == 1:
                return ["[翻译失败]"]
            midpoint = len(cues) // 2
            return self._translate_resilient(cues[:midpoint], language) + self._translate_resilient(
                cues[midpoint:], language
            )

    def translate(self, cues: Sequence[SubtitleCue], source_language: str) -> list[SubtitleCue]:
        result: list[SubtitleCue] = []
        for offset in range(0, len(cues), self.batch_size):
            batch = list(cues[offset : offset + self.batch_size])
            translations = self._translate_resilient(batch, source_language)
            result.extend(replace(cue, translated_text=text) for cue, text in zip(batch, translations))
        return result
