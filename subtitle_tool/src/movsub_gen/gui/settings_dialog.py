from __future__ import annotations

from dataclasses import replace
from pathlib import Path

from PySide6.QtWidgets import (
    QApplication,
    QCheckBox,
    QComboBox,
    QDialog,
    QDialogButtonBox,
    QFileDialog,
    QFormLayout,
    QHBoxLayout,
    QLabel,
    QLineEdit,
    QPushButton,
    QSpinBox,
    QWidget,
)

from ..runtime import RuntimeFactory
from ..settings import AppSettings
from .runtime_worker import RuntimeCheckWorker


class SettingsDialog(QDialog):
    def __init__(
        self,
        current: AppSettings,
        runtime_factory: RuntimeFactory,
        parent=None,
    ) -> None:
        super().__init__(parent)
        self.setWindowTitle("MovSub 设置")
        self.current = current
        self.runtime_factory = runtime_factory
        self._runtime_worker: RuntimeCheckWorker | None = None
        self._runtime_refresh_pending = False

        self.llm_model_edit = QLineEdit(str(current.llm_model))
        self.asr_model_edit = QLineEdit(str(current.asr_model))
        self.output_edit = QLineEdit(str(current.output_directory or ""))

        self.gpu_layers_spin = QSpinBox()
        self.gpu_layers_spin.setRange(0, 999)
        self.gpu_layers_spin.setValue(current.gpu_layers)
        self.batch_size_spin = QSpinBox()
        self.batch_size_spin.setRange(1, 128)
        self.batch_size_spin.setValue(current.batch_size)

        self.language_combo = QComboBox()
        self.language_combo.addItem("自动识别", "auto")
        self.language_combo.addItem("日语", "ja")
        self.language_combo.addItem("英语", "en")
        self.language_combo.setCurrentIndex(
            max(0, self.language_combo.findData(current.language))
        )
        self.collision_combo = QComboBox()
        self.collision_combo.addItem("跳过", "skip")
        self.collision_combo.addItem("覆盖", "overwrite")
        self.collision_combo.addItem("自动编号", "auto-number")
        self.collision_combo.setCurrentIndex(
            max(0, self.collision_combo.findData(current.collision_policy))
        )

        self.recursive_check = QCheckBox("递归扫描文件夹")
        self.recursive_check.setChecked(current.recursive)
        self.export_srt_check = QCheckBox("同时导出 SRT")
        self.export_srt_check.setChecked(current.export_srt)
        self.export_ass_check = QCheckBox("同时导出 ASS")
        self.export_ass_check.setChecked(current.export_ass)
        self.runtime_status = QLabel()
        self.runtime_status.setWordWrap(True)

        form = QFormLayout(self)
        form.addRow("Qwen GGUF", self._path_row(self.llm_model_edit, self._browse_llm))
        form.addRow("SenseVoice", self._path_row(self.asr_model_edit, self._browse_asr))
        form.addRow("统一输出目录", self._path_row(self.output_edit, self._browse_output))
        form.addRow("语言", self.language_combo)
        form.addRow("GPU 层数", self.gpu_layers_spin)
        form.addRow("翻译批大小", self.batch_size_spin)
        form.addRow("同名输出", self.collision_combo)
        form.addRow(self.recursive_check)
        form.addRow(self.export_srt_check)
        form.addRow(self.export_ass_check)
        form.addRow("运行环境", self.runtime_status)

        buttons = QDialogButtonBox(
            QDialogButtonBox.StandardButton.Save
            | QDialogButtonBox.StandardButton.Cancel
        )
        buttons.accepted.connect(self.accept)
        buttons.rejected.connect(self.reject)
        form.addRow(buttons)
        self.refresh_runtime_status()

    @staticmethod
    def _path_row(edit: QLineEdit, callback) -> QWidget:
        widget = QWidget()
        layout = QHBoxLayout(widget)
        layout.setContentsMargins(0, 0, 0, 0)
        button = QPushButton("浏览…")
        button.clicked.connect(callback)
        layout.addWidget(edit, 1)
        layout.addWidget(button)
        return widget

    def _browse_llm(self) -> None:
        path, _ = QFileDialog.getOpenFileName(
            self,
            "选择 Qwen GGUF 模型",
            self.llm_model_edit.text(),
            "GGUF (*.gguf)",
        )
        if path:
            self.llm_model_edit.setText(path)
            self.refresh_runtime_status()

    def _browse_asr(self) -> None:
        path = QFileDialog.getExistingDirectory(
            self,
            "选择 SenseVoice 模型目录",
            self.asr_model_edit.text(),
        )
        if path:
            self.asr_model_edit.setText(path)
            self.refresh_runtime_status()

    def _browse_output(self) -> None:
        path = QFileDialog.getExistingDirectory(
            self,
            "选择统一输出目录",
            self.output_edit.text(),
        )
        if path:
            self.output_edit.setText(path)

    def settings(self) -> AppSettings:
        output_text = self.output_edit.text().strip()
        return replace(
            self.current,
            llm_model=Path(self.llm_model_edit.text().strip()),
            asr_model=Path(self.asr_model_edit.text().strip()),
            output_directory=Path(output_text) if output_text else None,
            language=str(self.language_combo.currentData()),
            gpu_layers=self.gpu_layers_spin.value(),
            batch_size=self.batch_size_spin.value(),
            collision_policy=str(self.collision_combo.currentData()),
            recursive=self.recursive_check.isChecked(),
            export_srt=self.export_srt_check.isChecked(),
            export_ass=self.export_ass_check.isChecked(),
        )

    def refresh_runtime_status(self) -> None:
        if self._runtime_worker is not None and self._runtime_worker.isRunning():
            self._runtime_refresh_pending = True
            return
        self.runtime_status.setText("正在检查运行环境…")
        worker = RuntimeCheckWorker(
            self.runtime_factory,
            self.settings(),
            QApplication.instance(),
        )
        self._runtime_worker = worker
        worker.report_ready.connect(self._apply_runtime_report)
        worker.check_failed.connect(
            lambda message: self.runtime_status.setText(f"✗ runtime: {message}")
        )
        worker.finished.connect(lambda: self._runtime_check_finished(worker))
        worker.finished.connect(worker.deleteLater)
        worker.start()

    def _apply_runtime_report(self, report) -> None:
        details = [
            f"{'✓' if check.ok else '✗'} {check.key}: {check.detail}"
            for check in report.checks
        ]
        self.runtime_status.setText("\n".join(details))

    def _runtime_check_finished(self, worker: RuntimeCheckWorker) -> None:
        if self._runtime_worker is worker:
            self._runtime_worker = None
        if self._runtime_refresh_pending:
            self._runtime_refresh_pending = False
            self.refresh_runtime_status()
