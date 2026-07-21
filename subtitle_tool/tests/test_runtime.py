import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from movsub_gen.runtime import RuntimeFactory, RuntimePaths, RuntimeReport
from movsub_gen.settings import AppSettings


class RuntimeFactoryTests(unittest.TestCase):
    def test_portable_paths_point_inside_release_root(self):
        root = Path("D:/MovSub")
        paths = RuntimePaths.for_root(root)
        self.assertEqual(paths.ffmpeg, root / "runtime" / "ffmpeg" / "ffmpeg.exe")
        self.assertEqual(paths.ffprobe, root / "runtime" / "ffmpeg" / "ffprobe.exe")
        self.assertEqual(paths.llama_cli, root / "runtime" / "llama" / "llama-cli.exe")

    def test_missing_components_are_reported_by_stable_key(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            report = RuntimeFactory(
                root=root,
                command_runner=lambda command: (1, "missing"),
            ).check(
                AppSettings(
                    llm_model=root / "missing.gguf",
                    asr_model=root / "missing-asr",
                )
            )
            self.assertFalse(report.ok)
            self.assertEqual(
                {check.key for check in report.checks},
                {
                    "ffmpeg",
                    "ffprobe",
                    "llama",
                    "llm_model",
                    "asr_model",
                    "nvidia",
                    "data_directory",
                    "disk_space",
                },
            )

    def test_data_directory_check_performs_real_write_probe(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            factory = RuntimeFactory(root=root, command_runner=lambda command: (0, "ok"))
            check = next(
                item
                for item in factory.check(AppSettings()).checks
                if item.key == "data_directory"
            )
            self.assertTrue(check.ok)
            self.assertFalse((root / "data" / ".write-probe").exists())

    def test_pipeline_factory_uses_one_process_owner_for_media_translation_and_mux(self):
        settings = AppSettings()
        factory = RuntimeFactory(root=Path("D:/MovSub"))
        factory.check = lambda value: RuntimeReport(())
        fake_asr = object()
        fake_translator = object()
        fake_muxer = object()
        with (
            patch("movsub_gen.runtime.SenseVoiceRecognizer", return_value=fake_asr),
            patch("movsub_gen.runtime.LlamaCliTranslator", return_value=fake_translator) as translator_type,
            patch("movsub_gen.runtime.MkvMuxer", return_value=fake_muxer) as muxer_type,
        ):
            pipeline = factory.build_pipeline(settings)
        process_runner = pipeline.media.process_runner
        self.assertIs(pipeline.asr, fake_asr)
        self.assertIs(pipeline.translator, fake_translator)
        self.assertIs(pipeline.muxer, fake_muxer)
        self.assertIs(translator_type.call_args.kwargs["process_runner"], process_runner)
        self.assertIs(muxer_type.call_args.args[2], process_runner)


if __name__ == "__main__":
    unittest.main()
