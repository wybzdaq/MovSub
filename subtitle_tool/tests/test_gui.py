import os
import unittest
from pathlib import Path

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")

from PySide6.QtCore import Qt
from PySide6.QtWidgets import QApplication

from movsub_gen.gui.task_model import TaskTableModel
from movsub_gen.queue import VideoJob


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


if __name__ == "__main__":
    unittest.main()
