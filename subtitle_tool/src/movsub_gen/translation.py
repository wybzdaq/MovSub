from __future__ import annotations

import json
import tempfile
from collections.abc import Callable, Sequence
from dataclasses import replace
from pathlib import Path

from .models import SubtitleCue
from .processes import ManagedProcessRunner
from .progress import CancellationToken, GlobalRuntimeError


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
        process_runner: ManagedProcessRunner | None = None,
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
        self.process_runner = process_runner or ManagedProcessRunner()

    def _invoke(self, prompt: str, token: CancellationToken) -> str:
        token.raise_if_cancelled()
        if self._custom_invoke is not None:
            output = self._custom_invoke(prompt)
            token.raise_if_cancelled()
            return output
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
            result = self.process_runner.run(command, token=token)
        finally:
            prompt_path.unlink(missing_ok=True)
        if result.returncode != 0:
            detail = result.stderr.strip() or "llama-cli failed"
            normalized = detail.lower()
            if any(
                marker in normalized
                for marker in ("out of memory", "failed to load model", "cuda error")
            ):
                raise GlobalRuntimeError(detail)
            raise RuntimeError(detail)
        return result.stdout

    def _translate_batch(
        self,
        cues: Sequence[SubtitleCue],
        language: str,
        token: CancellationToken,
    ) -> list[str]:
        output = self._invoke(build_translation_prompt(cues, language), token)
        return parse_numbered_translations(output, len(cues))

    def _translate_resilient(
        self,
        cues: Sequence[SubtitleCue],
        language: str,
        token: CancellationToken,
    ) -> list[str]:
        try:
            return self._translate_batch(cues, language, token)
        except GlobalRuntimeError:
            raise
        except (RuntimeError, TranslationProtocolError):
            if len(cues) == 1:
                return ["[翻译失败]"]
            midpoint = len(cues) // 2
            return self._translate_resilient(
                cues[:midpoint], language, token
            ) + self._translate_resilient(
                cues[midpoint:], language, token
            )

    def translate(
        self,
        cues: Sequence[SubtitleCue],
        source_language: str,
        *,
        on_progress: Callable[[int, int], None] = lambda current, total: None,
        token: CancellationToken | None = None,
    ) -> list[SubtitleCue]:
        token = token or CancellationToken()
        result: list[SubtitleCue] = []
        total = len(cues)
        for offset in range(0, total, self.batch_size):
            token.raise_if_cancelled()
            batch = list(cues[offset : offset + self.batch_size])
            translations = self._translate_resilient(batch, source_language, token)
            result.extend(replace(cue, translated_text=text) for cue, text in zip(batch, translations))
            on_progress(len(result), total)
        return result
