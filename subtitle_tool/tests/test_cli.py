import io
import json
import tempfile
import unittest
from contextlib import redirect_stdout
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import MagicMock, patch

from movsub_gen.cli import (
    build_parser,
    discover_videos,
    doctor_report,
    find_llama_cli,
    generation_config_from_args,
    main,
    probe_llama_runtime,
)


class CliTests(unittest.TestCase):
    def test_probes_unified_and_legacy_llama_versions(self):
        calls = []

        def runner(command, **kwargs):
            calls.append(command)
            return type("Result", (), {"returncode": 0, "stdout": "version 1", "stderr": ""})()

        self.assertTrue(probe_llama_runtime(Path("llama.exe"), runner=runner)[0])
        self.assertTrue(probe_llama_runtime(Path("llama-cli.exe"), runner=runner)[0])
        self.assertEqual(calls, [["llama.exe", "version"], ["llama-cli.exe", "--version"]])

    def test_prefers_cuda_llama_over_local_cpu_build(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            expected = root / "build-local-cpu" / "bin" / "llama.exe"
            expected.parent.mkdir(parents=True)
            expected.write_bytes(b"exe")
            prebuilt = root / "build-prebuilt-cuda" / "llama-cli.exe"
            prebuilt.parent.mkdir(parents=True)
            prebuilt.write_bytes(b"exe")
            self.assertEqual(find_llama_cli(root), prebuilt)

    def test_finds_prebuilt_cuda_llama_cli(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            expected = root / "build-prebuilt-cuda" / "llama-cli.exe"
            expected.parent.mkdir()
            expected.write_bytes(b"exe")
            self.assertEqual(find_llama_cli(root), expected)

    def test_help_exposes_major_commands(self):
        help_text = build_parser().format_help()
        self.assertIn("doctor", help_text)
        self.assertIn("generate", help_text)
        self.assertIn("inspect", help_text)

    def test_directory_discovery_is_sorted_and_non_recursive_by_default(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            (root / "b.mkv").write_bytes(b"")
            (root / "a.mp4").write_bytes(b"")
            (root / "note.txt").write_text("x")
            (root / "nested").mkdir()
            (root / "nested" / "c.mov").write_bytes(b"")
            self.assertEqual([path.name for path in discover_videos(root, False)], ["a.mp4", "b.mkv"])
            self.assertEqual(len(discover_videos(root, True)), 3)

    def test_doctor_reports_every_required_component(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            model = root / "qwen.gguf"
            llama = root / "llama-cli.exe"
            asr = root / "asr"
            model.write_bytes(b"model")
            llama.write_bytes(b"exe")
            for relative in [
                "model.int8.onnx",
                "tokens.txt",
            ]:
                path = asr / relative
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes(b"x")
            report = doctor_report(
                ffmpeg="ffmpeg",
                llama_cli=llama,
                llm_model=model,
                asr_model=asr,
                which=lambda name: "ffmpeg.exe" if name == "ffmpeg" else None,
                module_available=lambda name: name == "sherpa_onnx",
                llama_runner=lambda command, **kwargs: type(
                    "Result", (), {"returncode": 0, "stdout": "version", "stderr": ""}
                )(),
            )
            self.assertTrue(report["ok"])
            self.assertEqual(
                set(report["checks"]),
                {"ffmpeg", "llama_cli", "llama_runtime", "llm_model", "asr_model", "sherpa_onnx"},
            )

    def test_generate_defaults_to_sensevoice(self):
        args = build_parser().parse_args(["generate", "movie.mp4"])
        self.assertEqual(args.asr_engine, "sensevoice")
        self.assertEqual(args.batch_size, 24)

    def test_embed_without_sidecars_builds_desktop_style_config(self):
        args = build_parser().parse_args(
            [
                "generate",
                "movie.mp4",
                "--embed",
                "--no-sidecars",
                "--output-dir",
                "D:/Output",
                "--collision",
                "auto-number",
            ]
        )
        config = generation_config_from_args(args)
        self.assertTrue(config.embedded)
        self.assertFalse(config.export_srt)
        self.assertFalse(config.export_ass)
        self.assertFalse(config.export_report)
        self.assertEqual(config.output_directory, Path("D:/Output"))
        self.assertEqual(config.collision_policy, "auto-number")

    def test_existing_cli_defaults_still_export_three_sidecars(self):
        args = build_parser().parse_args(["generate", "movie.mp4"])
        config = generation_config_from_args(args)
        self.assertFalse(config.embedded)
        self.assertTrue(config.export_srt)
        self.assertTrue(config.export_ass)
        self.assertTrue(config.export_report)

    def test_embed_main_wires_shared_runner_and_mkv_muxer(self):
        pipeline = MagicMock()
        pipeline.generate.return_value = SimpleNamespace(
            source=Path("movie.mp4"),
            status="generated",
            srt=None,
            ass=None,
            report=None,
            output_video=Path("movie_中字.mkv"),
            cue_count=1,
        )
        with (
            patch("movsub_gen.cli.doctor_report", return_value={"ok": True}),
            patch("movsub_gen.cli.discover_videos", return_value=[Path("movie.mp4")]),
            patch("movsub_gen.cli.ManagedProcessRunner") as runner_type,
            patch("movsub_gen.cli.MediaTools") as media_type,
            patch("movsub_gen.cli.SenseVoiceRecognizer"),
            patch("movsub_gen.cli.LlamaCliTranslator") as translator_type,
            patch("movsub_gen.cli.MkvMuxer") as muxer_type,
            patch("movsub_gen.cli.GenerationPipeline", return_value=pipeline) as pipeline_type,
        ):
            code = main(["generate", "movie.mp4", "--embed", "--no-sidecars"])

        self.assertEqual(code, 0)
        runner = runner_type.return_value
        self.assertIs(media_type.call_args.kwargs["process_runner"], runner)
        self.assertIs(translator_type.call_args.kwargs["process_runner"], runner)
        self.assertIs(muxer_type.call_args.args[2], runner)
        self.assertIs(pipeline_type.call_args.kwargs["muxer"], muxer_type.return_value)

    def test_json_doctor_returns_nonzero_when_dependencies_are_missing(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            output = io.StringIO()
            with redirect_stdout(output):
                code = main(
                    [
                        "--json",
                        "doctor",
                        "--ffmpeg",
                        "missing-ffmpeg",
                        "--llama-cli",
                        str(Path(temp_dir) / "missing.exe"),
                        "--model",
                        str(Path(temp_dir) / "missing.gguf"),
                        "--asr-model",
                        str(Path(temp_dir) / "missing-asr"),
                    ]
                )
            payload = json.loads(output.getvalue())
            self.assertEqual(code, 2)
            self.assertFalse(payload["ok"])


if __name__ == "__main__":
    unittest.main()
