from __future__ import annotations

import shutil
import subprocess
from dataclasses import dataclass
from pathlib import Path

from .asr import SenseVoiceRecognizer
from .media import MediaTools
from .mux import MkvMuxer
from .pipeline import GenerationPipeline
from .processes import ManagedProcessRunner
from .settings import AppSettings, portable_root
from .translation import LlamaCliTranslator


@dataclass(frozen=True, slots=True)
class RuntimePaths:
    root: Path
    ffmpeg: Path
    ffprobe: Path
    llama_cli: Path

    @classmethod
    def for_root(cls, root: Path) -> "RuntimePaths":
        root = root.resolve()
        return cls(
            root,
            root / "runtime" / "ffmpeg" / "ffmpeg.exe",
            root / "runtime" / "ffmpeg" / "ffprobe.exe",
            root / "runtime" / "llama" / "llama-cli.exe",
        )


@dataclass(frozen=True, slots=True)
class RuntimeCheck:
    key: str
    ok: bool
    detail: str


@dataclass(frozen=True, slots=True)
class RuntimeReport:
    checks: tuple[RuntimeCheck, ...]

    @property
    def ok(self) -> bool:
        return all(check.ok for check in self.checks)


class RuntimeFactory:
    def __init__(self, root: Path | None = None, command_runner=None) -> None:
        self.paths = RuntimePaths.for_root(root or portable_root())
        self.command_runner = command_runner or self._run_probe

    @staticmethod
    def _run_probe(command: list[str]) -> tuple[int, str]:
        try:
            completed = subprocess.run(
                command,
                capture_output=True,
                text=True,
                encoding="utf-8",
                errors="replace",
                timeout=15,
                check=False,
                creationflags=(
                    subprocess.CREATE_NO_WINDOW if hasattr(subprocess, "CREATE_NO_WINDOW") else 0
                ),
            )
            return completed.returncode, (
                completed.stdout + "\n" + completed.stderr
            ).strip()
        except (OSError, subprocess.SubprocessError) as error:
            return 1, str(error)

    def _executable_check(self, key: str, path: Path, args: list[str]) -> RuntimeCheck:
        if not path.is_file():
            return RuntimeCheck(key, False, f"missing: {path}")
        code, detail = self.command_runner([str(path), *args])
        return RuntimeCheck(key, code == 0, detail or str(path))

    def check(self, settings: AppSettings) -> RuntimeReport:
        data = self.paths.root / "data"
        probe = data / ".write-probe"
        writable = False
        data_detail = str(data)
        free_bytes = 0
        try:
            data.mkdir(parents=True, exist_ok=True)
            probe.write_text("ok", encoding="utf-8")
            writable = True
            free_bytes = shutil.disk_usage(data).free
        except OSError as error:
            data_detail = str(error)
        finally:
            probe.unlink(missing_ok=True)

        nvidia_code, nvidia_detail = self.command_runner(
            [
                "nvidia-smi",
                "--query-gpu=name,memory.free",
                "--format=csv,noheader,nounits",
            ]
        )
        llm_ok = settings.llm_model.is_file()
        if llm_ok:
            try:
                llm_ok = settings.llm_model.stat().st_size > 0
            except OSError:
                llm_ok = False
        checks = (
            self._executable_check("ffmpeg", self.paths.ffmpeg, ["-version"]),
            self._executable_check("ffprobe", self.paths.ffprobe, ["-version"]),
            self._executable_check("llama", self.paths.llama_cli, ["--version"]),
            RuntimeCheck("llm_model", llm_ok, str(settings.llm_model)),
            RuntimeCheck(
                "asr_model",
                not SenseVoiceRecognizer.validate_model_dir(settings.asr_model),
                str(settings.asr_model),
            ),
            RuntimeCheck(
                "nvidia",
                nvidia_code == 0,
                nvidia_detail or "nvidia-smi failed",
            ),
            RuntimeCheck("data_directory", writable, data_detail),
            RuntimeCheck(
                "disk_space",
                free_bytes >= 2 * 1024**3,
                f"{free_bytes // 1024**3} GiB free",
            ),
        )
        return RuntimeReport(checks)

    def build_pipeline(self, settings: AppSettings) -> GenerationPipeline:
        report = self.check(settings)
        if not report.ok:
            failures = "; ".join(
                check.detail for check in report.checks if not check.ok
            )
            raise RuntimeError(f"environment not ready: {failures}")
        process_runner = ManagedProcessRunner()
        media = MediaTools(
            ffmpeg=str(self.paths.ffmpeg),
            ffprobe=str(self.paths.ffprobe),
            process_runner=process_runner,
        )
        asr = SenseVoiceRecognizer(
            settings.asr_model,
            settings.language,
            provider="cpu",
        )
        translator = LlamaCliTranslator(
            executable=self.paths.llama_cli,
            model=settings.llm_model,
            batch_size=settings.batch_size,
            gpu_layers=settings.gpu_layers,
            process_runner=process_runner,
        )
        muxer = MkvMuxer(
            str(self.paths.ffmpeg),
            str(self.paths.ffprobe),
            process_runner,
        )
        return GenerationPipeline(media, asr, translator, muxer=muxer)
