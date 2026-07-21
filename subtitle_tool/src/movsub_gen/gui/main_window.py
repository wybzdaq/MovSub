from __future__ import annotations

import os
from pathlib import Path

from PySide6.QtCore import QTimer, Signal, Qt
from PySide6.QtWidgets import (
    QFileDialog,
    QApplication,
    QFrame,
    QHBoxLayout,
    QLabel,
    QMainWindow,
    QMessageBox,
    QPushButton,
    QTableView,
    QVBoxLayout,
    QWidget,
)

from ..pipeline import GenerationConfig
from ..queue import QueueProgress, VideoQueue
from ..runtime import RuntimeFactory
from ..settings import SettingsStore
from .settings_dialog import SettingsDialog
from .runtime_worker import RuntimeCheckWorker
from .task_model import STAGE_LABELS, TaskTableModel, format_elapsed
from .worker import QueueWorker


class DropArea(QFrame):
    paths_dropped = Signal(list)

    def __init__(self, parent=None) -> None:
        super().__init__(parent)
        self.setAcceptDrops(True)
        self.setFrameShape(QFrame.Shape.StyledPanel)
        self.setMinimumHeight(110)
        layout = QVBoxLayout(self)
        label = QLabel("拖入视频或文件夹\n也可以使用上方按钮选择")
        label.setAlignment(Qt.AlignmentFlag.AlignCenter)
        layout.addWidget(label)

    @staticmethod
    def paths_from_mime(mime) -> list[Path]:
        return [Path(url.toLocalFile()) for url in mime.urls() if url.isLocalFile()]

    def dragEnterEvent(self, event) -> None:
        if self.paths_from_mime(event.mimeData()):
            event.acceptProposedAction()

    def dropEvent(self, event) -> None:
        paths = self.paths_from_mime(event.mimeData())
        if paths:
            self.paths_dropped.emit(paths)
            event.acceptProposedAction()


class MainWindow(QMainWindow):
    def __init__(
        self,
        *,
        settings_store: SettingsStore,
        runtime_factory: RuntimeFactory,
        parent=None,
    ) -> None:
        super().__init__(parent)
        self.setWindowTitle("MovSub 本地视频字幕工具")
        self.settings_store = settings_store
        self.runtime_factory = runtime_factory
        self.settings = settings_store.load()
        self.video_queue = VideoQueue()
        self.table_model = TaskTableModel(self.video_queue.jobs, self)
        self.worker: QueueWorker | None = None
        self._runtime_ok = False
        self._close_when_done = False
        self._close_when_runtime_done = False
        self._runtime_worker: RuntimeCheckWorker | None = None
        self._runtime_refresh_pending = False

        central = QWidget(self)
        self.setCentralWidget(central)
        root_layout = QVBoxLayout(central)

        self.environment_label = QLabel()
        self.environment_label.setWordWrap(True)
        root_layout.addWidget(self.environment_label)

        toolbar = QHBoxLayout()
        self.add_video_button = QPushButton("添加视频")
        self.add_folder_button = QPushButton("添加文件夹")
        self.clear_button = QPushButton("清空列表")
        self.settings_button = QPushButton("设置")
        for button in (
            self.add_video_button,
            self.add_folder_button,
            self.clear_button,
            self.settings_button,
        ):
            toolbar.addWidget(button)
        toolbar.addStretch(1)
        root_layout.addLayout(toolbar)

        self.drop_area = DropArea()
        root_layout.addWidget(self.drop_area)
        self.table_view = QTableView()
        self.table_view.setModel(self.table_model)
        self.table_view.setAlternatingRowColors(True)
        self.table_view.horizontalHeader().setStretchLastSection(True)
        root_layout.addWidget(self.table_view, 1)

        self.summary_label = QLabel("尚未添加任务")
        root_layout.addWidget(self.summary_label)
        actions = QHBoxLayout()
        self.start_button = QPushButton("开始生成")
        self.cancel_button = QPushButton("取消当前任务")
        self.open_output_button = QPushButton("打开输出目录")
        actions.addStretch(1)
        actions.addWidget(self.start_button)
        actions.addWidget(self.cancel_button)
        actions.addWidget(self.open_output_button)
        root_layout.addLayout(actions)

        self.drop_area.paths_dropped.connect(self.add_paths)
        self.add_video_button.clicked.connect(self._choose_videos)
        self.add_folder_button.clicked.connect(self._choose_folder)
        self.clear_button.clicked.connect(self._clear_queue)
        self.settings_button.clicked.connect(self._edit_settings)
        self.start_button.clicked.connect(self._start)
        self.cancel_button.clicked.connect(self._cancel)
        self.open_output_button.clicked.connect(self._open_output)

        self.cancel_button.setEnabled(False)
        self.open_output_button.setEnabled(False)
        self._refresh_environment()
        self._update_controls()

    def _refresh_environment(self) -> None:
        if self._runtime_worker is not None and self._runtime_worker.isRunning():
            self._runtime_refresh_pending = True
            return
        self._runtime_ok = False
        self.environment_label.setText("正在检查运行环境…")
        worker = RuntimeCheckWorker(
            self.runtime_factory,
            self.settings,
            QApplication.instance(),
        )
        self._runtime_worker = worker
        worker.report_ready.connect(self._apply_runtime_report)
        worker.check_failed.connect(self._runtime_check_failed)
        worker.finished.connect(lambda: self._runtime_check_finished(worker))
        worker.finished.connect(worker.deleteLater)
        worker.start()

    def _apply_runtime_report(self, report) -> None:
        self._runtime_ok = report.ok
        summary = " | ".join(
            f"{'✓' if item.ok else '✗'} {item.key}" for item in report.checks
        )
        self.environment_label.setText(summary)
        self.environment_label.setToolTip("\n".join(item.detail for item in report.checks))
        self._update_controls()

    def _runtime_check_failed(self, message: str) -> None:
        self._runtime_ok = False
        self.environment_label.setText(f"✗ runtime: {message}")
        self._update_controls()

    def _runtime_check_finished(self, worker: RuntimeCheckWorker) -> None:
        if self._runtime_worker is worker:
            self._runtime_worker = None
        if self._runtime_refresh_pending:
            self._runtime_refresh_pending = False
            self._refresh_environment()
            return
        if self._close_when_runtime_done:
            self._close_when_runtime_done = False
            QTimer.singleShot(0, self.close)

    def _update_controls(self) -> None:
        running = self.worker is not None and self.worker.isRunning()
        retryable = any(
            job.status in {"waiting", "failed", "cancelled"}
            for job in self.video_queue.jobs
        )
        self.start_button.setEnabled(not running and retryable and self._runtime_ok)
        self.clear_button.setEnabled(not running and bool(self.video_queue.jobs))
        self.add_video_button.setEnabled(not running)
        self.add_folder_button.setEnabled(not running)
        self.settings_button.setEnabled(not running)
        self.cancel_button.setEnabled(running)
        self.open_output_button.setEnabled(
            not running
            and any(job.output is not None for job in self.video_queue.jobs)
        )

    def add_paths(self, paths: list[Path]) -> None:
        self.video_queue.add_sources(paths, self.settings.recursive)
        self.table_model.refresh()
        self.summary_label.setText(f"共 {len(self.video_queue.jobs)} 个视频")
        self._update_controls()

    def _choose_videos(self) -> None:
        paths, _ = QFileDialog.getOpenFileNames(
            self,
            "选择视频",
            "",
            "视频 (*.mp4 *.mkv *.mov *.avi *.webm *.m4v *.ts)",
        )
        if paths:
            self.add_paths([Path(path) for path in paths])

    def _choose_folder(self) -> None:
        path = QFileDialog.getExistingDirectory(self, "选择视频文件夹")
        if path:
            self.add_paths([Path(path)])

    def _clear_queue(self) -> None:
        self.video_queue.clear()
        self.table_model.refresh()
        self.summary_label.setText("尚未添加任务")
        self._update_controls()

    def _edit_settings(self) -> None:
        dialog = SettingsDialog(self.settings, self.runtime_factory, self)
        if dialog.exec() == SettingsDialog.DialogCode.Accepted:
            updated = dialog.settings()
            self.settings_store.save(updated)
            self.settings = updated
            self._refresh_environment()
            self._update_controls()

    def _start(self) -> None:
        if self.worker is not None:
            return
        config = GenerationConfig(
            embedded=True,
            export_srt=self.settings.export_srt,
            export_ass=self.settings.export_ass,
            export_report=False,
            output_directory=self.settings.output_directory,
            collision_policy=self.settings.collision_policy,
            language=self.settings.language,
        )
        self.worker = QueueWorker(
            self.video_queue,
            self.settings,
            config,
            self.runtime_factory,
            self,
        )
        self.worker.updated.connect(self._on_update)
        self.worker.fatal_error.connect(self._on_fatal_error)
        self.worker.completed.connect(self._on_completed)
        self.cancel_button.setText("取消当前任务")
        self.worker.start()
        self._update_controls()

    def _on_update(self, update: QueueProgress) -> None:
        self.table_model.refresh()
        job = update.job
        parts = [
            f"视频 {update.job_index}/{update.job_total}",
            STAGE_LABELS.get(job.stage, job.stage),
        ]
        if job.current is not None and job.total is not None:
            parts[-1] += f" {job.current}/{job.total}"
        parts.append(f"已用时 {format_elapsed(job.elapsed_seconds)}")
        self.summary_label.setText(" | ".join(parts))

    def _on_fatal_error(self, message: str) -> None:
        QMessageBox.critical(self, "运行环境错误", message)

    def _on_completed(self) -> None:
        completed_worker = self.worker
        self.worker = None
        self.cancel_button.setText("取消当前任务")
        self.table_model.refresh()
        self._update_controls()
        if completed_worker is not None:
            completed_worker.deleteLater()
        if self._close_when_done:
            self._close_when_done = False
            QTimer.singleShot(0, self.close)

    def _cancel(self) -> None:
        if self.worker is not None and self.cancel_button.isEnabled():
            self.worker.cancel()
            self.cancel_button.setText("正在取消…")
            self.cancel_button.setEnabled(False)

    def _open_output(self) -> None:
        outputs = [job.output for job in self.video_queue.jobs if job.output]
        directory = self.settings.output_directory
        if directory is None and outputs:
            directory = outputs[-1].parent
        if directory is not None:
            os.startfile(str(directory))

    def closeEvent(self, event) -> None:
        if (
            self.worker is None
            and self._runtime_worker is not None
            and self._runtime_worker.isRunning()
        ):
            self._close_when_runtime_done = True
            event.ignore()
            return
        if self.worker is None or not self.worker.isRunning():
            event.accept()
            return
        answer = QMessageBox.question(
            self,
            "任务仍在运行",
            "关闭窗口将取消当前任务。确定关闭吗？",
            QMessageBox.StandardButton.Yes | QMessageBox.StandardButton.No,
            QMessageBox.StandardButton.No,
        )
        if answer == QMessageBox.StandardButton.Yes:
            self.worker.cancel()
            self._close_when_done = True
            if self.worker.wait(5000):
                self._close_when_done = False
                event.accept()
            else:
                event.ignore()
        else:
            event.ignore()
