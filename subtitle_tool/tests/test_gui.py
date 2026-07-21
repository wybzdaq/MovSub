import os
import io
import json
import tempfile
import time
import unittest
from contextlib import redirect_stdout
from pathlib import Path
from unittest.mock import MagicMock, patch

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")

from PySide6.QtCore import QMimeData, QThread, Qt, QUrl
from PySide6.QtWidgets import QApplication, QMessageBox

from movsub_gen.desktop import main as desktop_main
from movsub_gen.gui.main_window import DropArea, MainWindow
from movsub_gen.gui.task_model import TaskTableModel
from movsub_gen.gui.settings_dialog import SettingsDialog
from movsub_gen.queue import VideoJob
from movsub_gen.runtime import RuntimeCheck, RuntimeFactory, RuntimeReport
from movsub_gen.settings import AppSettings, SettingsStore


class TaskTableModelTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.app = QApplication.instance() or QApplication([])

    def test_displays_file_stage_real_progress_and_output(self):
        job = VideoJob(
            Path("D:/Videos/movie.mp4"),
            status="running",
            stage="translation",
            current=48,
            total=320,
            elapsed_seconds=84,
            output=Path("D:/Videos/movie_中字.mkv"),
        )
        model = TaskTableModel([job])

        self.assertEqual(model.data(model.index(0, 0), Qt.DisplayRole), "movie.mp4")
        self.assertEqual(model.data(model.index(0, 2), Qt.DisplayRole), "翻译")
        self.assertEqual(model.data(model.index(0, 3), Qt.DisplayRole), "48/320 · 15%")
        self.assertEqual(model.data(model.index(0, 4), Qt.DisplayRole), "00:01:24")


class FakeRuntimeFactory:
    def check(self, settings):
        return RuntimeReport(
            (RuntimeCheck("nvidia", True, "RTX 4060 Ti, 12000 MiB free"),)
        )


class ThreadRecordingRuntimeFactory(FakeRuntimeFactory):
    def __init__(self):
        self.check_thread = None

    def check(self, settings):
        self.check_thread = QThread.currentThread()
        return super().check(settings)


def wait_for(predicate, timeout=2.0):
    deadline = time.monotonic() + timeout
    while not predicate() and time.monotonic() < deadline:
        QApplication.processEvents()
        time.sleep(0.01)
    return predicate()


class SettingsDialogTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.app = QApplication.instance() or QApplication([])

    def test_edits_models_gpu_layers_and_export_defaults(self):
        original = AppSettings()
        factory = ThreadRecordingRuntimeFactory()
        dialog = SettingsDialog(original, factory)
        self.assertTrue(wait_for(lambda: "RTX 4060 Ti" in dialog.runtime_status.text()))
        dialog.llm_model_edit.setText("D:/Models/qwen.gguf")
        dialog.asr_model_edit.setText("D:/Models/sensevoice")
        dialog.gpu_layers_spin.setValue(88)
        dialog.export_srt_check.setChecked(True)

        updated = dialog.settings()

        self.assertEqual(updated.llm_model, Path("D:/Models/qwen.gguf"))
        self.assertEqual(updated.asr_model, Path("D:/Models/sensevoice"))
        self.assertEqual(updated.gpu_layers, 88)
        self.assertTrue(updated.export_srt)
        self.assertIn("RTX 4060 Ti", dialog.runtime_status.text())
        self.assertIsNot(factory.check_thread, QApplication.instance().thread())


class DropAreaTests(unittest.TestCase):
    def test_extracts_local_files_and_directories_from_mime(self):
        mime = QMimeData()
        mime.setUrls(
            [
                QUrl.fromLocalFile("D:/Videos/movie.mp4"),
                QUrl("https://example.com/no"),
            ]
        )

        self.assertEqual(
            DropArea.paths_from_mime(mime),
            [Path("D:/Videos/movie.mp4")],
        )


class MainWindowTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.app = QApplication.instance() or QApplication([])

    def test_start_disabled_when_queue_empty(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            factory = ThreadRecordingRuntimeFactory()
            window = MainWindow(
                settings_store=SettingsStore(Path(temp_dir)),
                runtime_factory=factory,
            )
            self.assertTrue(wait_for(lambda: factory.check_thread is not None))

            self.assertFalse(window.start_button.isEnabled())
            self.assertEqual(window.table_model.rowCount(), 0)
            self.assertIsNot(factory.check_thread, QApplication.instance().thread())

    def test_close_stays_open_when_worker_has_not_stopped(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            window = MainWindow(
                settings_store=SettingsStore(Path(temp_dir)),
                runtime_factory=FakeRuntimeFactory(),
            )
            worker = MagicMock()
            worker.isRunning.return_value = True
            worker.wait.return_value = False
            window.worker = worker
            event = MagicMock()

            with patch.object(
                QMessageBox,
                "question",
                return_value=QMessageBox.StandardButton.Yes,
            ):
                window.closeEvent(event)

            worker.cancel.assert_called_once_with()
            worker.wait.assert_called_once_with(5000)
            event.ignore.assert_called_once_with()
            event.accept.assert_not_called()
            self.assertTrue(window._close_when_done)


class DesktopDiagnosticTests(unittest.TestCase):
    def test_diagnose_emits_json_and_exit_two_when_runtime_is_invalid(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            output = io.StringIO()
            with redirect_stdout(output):
                code = desktop_main(
                    ["--diagnose", "--portable-root", temp_dir],
                    runtime_factory_type=lambda root: RuntimeFactory(
                        root=root,
                        command_runner=lambda command: (1, "missing"),
                    ),
                )

            payload = json.loads(output.getvalue())
            self.assertEqual(code, 2)
            self.assertFalse(payload["ok"])

    def test_diagnose_file_contains_all_stable_runtime_keys(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            report_path = Path(temp_dir) / "report.json"
            code = desktop_main(
                [
                    "--diagnose",
                    "--diagnose-file",
                    str(report_path),
                    "--portable-root",
                    temp_dir,
                ],
                runtime_factory_type=lambda root: RuntimeFactory(
                    root=root,
                    command_runner=lambda command: (1, "missing"),
                ),
            )

            payload = json.loads(report_path.read_text(encoding="utf-8"))
            self.assertEqual(code, 2)
            self.assertEqual(
                {check["key"] for check in payload["checks"]},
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


if __name__ == "__main__":
    unittest.main()
