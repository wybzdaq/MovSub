import json
import tempfile
import unittest
from pathlib import Path

from movsub_gen.settings import AppSettings, SettingsStore


class SettingsStoreTests(unittest.TestCase):
    def test_round_trip_preserves_paths_and_options(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            store = SettingsStore(Path(temp_dir))
            expected = AppSettings(
                llm_model=Path("D:/Models/qwen.gguf"),
                asr_model=Path("D:/Models/sensevoice"),
                gpu_layers=99,
                recursive=True,
                export_srt=False,
                export_ass=False,
                collision_policy="skip",
            )
            store.save(expected)
            self.assertEqual(store.load(), expected)

    def test_invalid_json_is_quarantined_and_defaults_are_returned(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            (root / "data").mkdir()
            (root / "data" / "settings.json").write_text("not-json", encoding="utf-8")
            loaded = SettingsStore(root).load()
            self.assertEqual(loaded.collision_policy, "skip")
            self.assertTrue((root / "data" / "settings.invalid.json").is_file())

    def test_invalid_option_is_quarantined_instead_of_entering_application(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            (root / "data").mkdir()
            (root / "data" / "settings.json").write_text(
                json.dumps({"schema_version": 1, "collision_policy": "delete-source"}),
                encoding="utf-8",
            )
            loaded = SettingsStore(root).load()
            self.assertEqual(loaded.collision_policy, "skip")
            self.assertTrue((root / "data" / "settings.invalid.json").is_file())

    def test_saved_json_uses_schema_version_one_and_portable_strings(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            store = SettingsStore(Path(temp_dir))
            store.save(AppSettings(output_directory=Path("D:/Output")))
            payload = json.loads(store.path.read_text(encoding="utf-8"))
            self.assertEqual(payload["schema_version"], 1)
            self.assertEqual(payload["output_directory"], "D:\\Output")

    def test_save_rejects_invalid_runtime_limits(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            store = SettingsStore(Path(temp_dir))
            with self.assertRaisesRegex(ValueError, "batch_size"):
                store.save(AppSettings(batch_size=0))


if __name__ == "__main__":
    unittest.main()
