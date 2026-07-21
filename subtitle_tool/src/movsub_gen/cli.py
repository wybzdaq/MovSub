from __future__ import annotations

import argparse
import importlib.util
import json
import os
import shutil
import subprocess
import sys
from pathlib import Path
from typing import Callable, Sequence

from . import __version__
from .asr import FunAsrNanoRecognizer, SenseVoiceRecognizer
from .media import MediaTools
from .mux import MkvMuxer
from .pipeline import GenerationConfig, GenerationPipeline
from .processes import ManagedProcessRunner
from .translation import LlamaCliTranslator


VIDEO_EXTENSIONS = {".mp4", ".mkv", ".mov", ".avi", ".webm", ".m4v", ".ts", ".mts"}
DEFAULT_LLM_MODEL = Path(os.environ.get("MOVSUB_LLM_MODEL", r"D:\Code\Aitools\Qwen3-8B-Q4_K_M.gguf"))
DEFAULT_LLAMA_ROOT = Path(os.environ.get("MOVSUB_LLAMA_ROOT", r"D:\Code\Ai\github\llama.cpp"))
REPOSITORY_ROOT = Path(__file__).resolve().parents[3]
DEFAULT_ASR_MODEL = Path(
    os.environ.get(
        "MOVSUB_ASR_MODEL",
        str(
            REPOSITORY_ROOT
            / "models-local"
            / "sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17"
        ),
    )
)


def find_llama_cli(root: Path = DEFAULT_LLAMA_ROOT) -> Path:
    candidates = [
        root / "build-prebuilt-cuda" / "llama-cli.exe",
        root / "build-local-cpu" / "bin" / "llama.exe",
        root / "build" / "bin" / "Release" / "llama-cli.exe",
        root / "build" / "bin" / "llama-cli.exe",
        root / "build" / "Release" / "llama-cli.exe",
        root / "llama-cli.exe",
    ]
    return next((path for path in candidates if path.is_file()), candidates[0])


def probe_llama_runtime(
    executable: Path,
    *,
    runner: Callable[..., object] = subprocess.run,
) -> tuple[bool, str]:
    command = [str(executable), "version"] if executable.name.lower() == "llama.exe" else [str(executable), "--version"]
    try:
        completed = runner(
            command,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            check=False,
            timeout=15,
        )
    except (OSError, subprocess.SubprocessError) as error:
        return False, str(error)
    output = (str(getattr(completed, "stdout", "")) + "\n" + str(getattr(completed, "stderr", ""))).strip()
    return getattr(completed, "returncode", 1) == 0, output


def discover_videos(source: Path, recursive: bool) -> list[Path]:
    if source.is_file():
        if source.suffix.lower() not in VIDEO_EXTENSIONS:
            raise ValueError(f"unsupported video extension: {source.suffix}")
        return [source.resolve()]
    if not source.is_dir():
        raise FileNotFoundError(source)
    iterator = source.rglob("*") if recursive else source.glob("*")
    return sorted((path.resolve() for path in iterator if path.is_file() and path.suffix.lower() in VIDEO_EXTENSIONS), key=str)


def doctor_report(
    *,
    ffmpeg: str,
    llama_cli: Path,
    llm_model: Path,
    asr_model: Path,
    asr_engine: str = "sensevoice",
    which: Callable[[str], str | None] = shutil.which,
    module_available: Callable[[str], bool] = lambda name: importlib.util.find_spec(name) is not None,
    llama_runner: Callable[..., object] = subprocess.run,
) -> dict[str, object]:
    ffmpeg_path = str(Path(ffmpeg).resolve()) if Path(ffmpeg).is_file() else which(ffmpeg)
    recognizer_type = SenseVoiceRecognizer if asr_engine == "sensevoice" else FunAsrNanoRecognizer
    missing_asr = recognizer_type.validate_model_dir(asr_model)
    runtime_ok, runtime_detail = probe_llama_runtime(llama_cli, runner=llama_runner) if llama_cli.is_file() else (False, "executable not found")
    checks = {
        "ffmpeg": {"ok": bool(ffmpeg_path), "path": ffmpeg_path or ffmpeg},
        "llama_cli": {"ok": llama_cli.is_file(), "path": str(llama_cli)},
        "llama_runtime": {"ok": runtime_ok, "detail": runtime_detail},
        "llm_model": {"ok": llm_model.is_file() and llm_model.stat().st_size > 0, "path": str(llm_model)},
        "asr_model": {"ok": not missing_asr, "path": str(asr_model), "missing": missing_asr},
        "sherpa_onnx": {"ok": module_available("sherpa_onnx")},
    }
    return {"ok": all(bool(check["ok"]) for check in checks.values()), "checks": checks}


def _add_runtime_arguments(parser: argparse.ArgumentParser) -> None:
    parser.add_argument("--ffmpeg", default=os.environ.get("MOVSUB_FFMPEG", "ffmpeg"))
    parser.add_argument("--ffprobe", default=os.environ.get("MOVSUB_FFPROBE", "ffprobe"))
    parser.add_argument("--llama-cli", type=Path, default=find_llama_cli())
    parser.add_argument("--model", type=Path, default=DEFAULT_LLM_MODEL)
    parser.add_argument("--asr-model", type=Path, default=DEFAULT_ASR_MODEL)
    parser.add_argument("--asr-engine", choices=["sensevoice", "funasr-nano"], default="sensevoice")


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(prog="movsub-gen", description="Offline bilingual subtitle generator")
    parser.add_argument("--version", action="version", version=f"%(prog)s {__version__}")
    parser.add_argument("--json", action="store_true", help="emit stable JSON output")
    commands = parser.add_subparsers(dest="command", required=True)

    doctor = commands.add_parser("doctor", help="check runtime and model installation")
    _add_runtime_arguments(doctor)

    inspect = commands.add_parser("inspect", help="show video/audio metadata")
    inspect.add_argument("source", type=Path)
    inspect.add_argument("--ffmpeg", default=os.environ.get("MOVSUB_FFMPEG", "ffmpeg"))
    inspect.add_argument("--ffprobe", default=os.environ.get("MOVSUB_FFPROBE", "ffprobe"))

    generate = commands.add_parser("generate", help="generate SRT and ASS subtitles")
    generate.add_argument("source", type=Path)
    generate.add_argument("--language", choices=["auto", "ja", "en"], default="auto")
    generate.add_argument("--recursive", action="store_true")
    generate.add_argument("--force", action="store_true", help="overwrite final outputs while retaining valid cache")
    generate.add_argument("--cache-dir", type=Path)
    generate.add_argument("--batch-size", type=int, default=24)
    generate.add_argument("--gpu-layers", type=int, default=99, help="layers offloaded to GPU; use 0 for CPU")
    generate.add_argument("--asr-provider", choices=["cpu", "cuda"], default="cpu")
    generate.add_argument("--embed", action="store_true", help="mux bilingual ASS into a new MKV")
    generate.add_argument("--output-dir", type=Path)
    generate.add_argument(
        "--collision",
        choices=["skip", "overwrite", "auto-number"],
        default="skip",
    )
    generate.add_argument("--no-sidecars", action="store_true")
    _add_runtime_arguments(generate)
    return parser


def generation_config_from_args(args: argparse.Namespace) -> GenerationConfig:
    export_sidecars = not args.no_sidecars
    return GenerationConfig(
        language=args.language,
        force=args.force,
        cache_root=args.cache_dir,
        embedded=args.embed,
        output_directory=args.output_dir,
        collision_policy=args.collision,
        export_srt=export_sidecars,
        export_ass=export_sidecars,
        export_report=export_sidecars,
    )


def _emit(payload: object, as_json: bool) -> None:
    if as_json:
        print(json.dumps(payload, ensure_ascii=False))
    elif isinstance(payload, str):
        print(payload)
    else:
        print(json.dumps(payload, ensure_ascii=False, indent=2))


def main(argv: Sequence[str] | None = None) -> int:
    args = build_parser().parse_args(argv)
    try:
        if args.command == "doctor":
            report = doctor_report(
                ffmpeg=args.ffmpeg,
                llama_cli=args.llama_cli,
                llm_model=args.model,
                asr_model=args.asr_model,
                asr_engine=args.asr_engine,
            )
            _emit(report, args.json)
            return 0 if report["ok"] else 2

        process_runner = ManagedProcessRunner()
        media = MediaTools(
            ffmpeg=args.ffmpeg,
            ffprobe=args.ffprobe,
            process_runner=process_runner,
        )
        if args.command == "inspect":
            _emit(media.probe(args.source), args.json)
            return 0

        report = doctor_report(
            ffmpeg=args.ffmpeg,
            llama_cli=args.llama_cli,
            llm_model=args.model,
            asr_model=args.asr_model,
            asr_engine=args.asr_engine,
        )
        if not report["ok"]:
            _emit({"error": "environment_not_ready", **report}, args.json)
            return 2
        videos = discover_videos(args.source, args.recursive)
        if not videos:
            raise RuntimeError("no supported videos found")
        recognizer_type = SenseVoiceRecognizer if args.asr_engine == "sensevoice" else FunAsrNanoRecognizer
        asr = recognizer_type(args.asr_model, args.language, provider=args.asr_provider)
        translator = LlamaCliTranslator(
            executable=args.llama_cli,
            model=args.model,
            batch_size=args.batch_size,
            gpu_layers=args.gpu_layers,
            process_runner=process_runner,
        )
        muxer = (
            MkvMuxer(args.ffmpeg, args.ffprobe, process_runner)
            if args.embed
            else None
        )
        pipeline = GenerationPipeline(media, asr, translator, muxer=muxer)
        results = []
        for video in videos:
            result = pipeline.generate(
                video,
                generation_config_from_args(args),
            )
            results.append(
                {
                    "source": str(result.source),
                    "status": result.status,
                    "srt": str(result.srt) if result.srt else None,
                    "ass": str(result.ass) if result.ass else None,
                    "report": str(result.report) if result.report else None,
                    "output_video": str(result.output_video) if result.output_video else None,
                    "cue_count": result.cue_count,
                }
            )
            if not args.json:
                print(f"[{result.status}] {video}")
        if args.json:
            _emit({"ok": True, "results": results}, True)
        return 0
    except Exception as error:
        _emit({"ok": False, "error": type(error).__name__, "message": str(error)}, args.json)
        return 1


if __name__ == "__main__":
    sys.exit(main())
