from __future__ import annotations

from PySide6.QtCore import QAbstractTableModel, QModelIndex, Qt

from ..queue import VideoJob


STAGE_LABELS = {
    "waiting": "等待",
    "running": "处理中",
    "preparing": "准备",
    "audio": "提取音频",
    "asr": "语音识别",
    "translation": "翻译",
    "muxing": "封装字幕",
    "verifying": "验证输出",
    "completed": "完成",
    "skipped": "跳过",
    "cancelled": "已取消",
    "failed": "失败",
}


def format_elapsed(seconds: float) -> str:
    value = max(0, int(seconds))
    hours, remainder = divmod(value, 3600)
    minutes, secs = divmod(remainder, 60)
    return f"{hours:02d}:{minutes:02d}:{secs:02d}"


class TaskTableModel(QAbstractTableModel):
    HEADERS = ("文件", "状态", "阶段", "进度", "已用时", "输出")

    def __init__(self, jobs: list[VideoJob], parent=None) -> None:
        super().__init__(parent)
        self.jobs = jobs

    def rowCount(self, parent=QModelIndex()) -> int:
        return 0 if parent.isValid() else len(self.jobs)

    def columnCount(self, parent=QModelIndex()) -> int:
        return 0 if parent.isValid() else len(self.HEADERS)

    def headerData(self, section, orientation, role=Qt.DisplayRole):
        if role == Qt.DisplayRole and orientation == Qt.Horizontal:
            return self.HEADERS[section]
        return None

    def data(self, index, role=Qt.DisplayRole):
        if not index.isValid() or role != Qt.DisplayRole:
            return None
        job = self.jobs[index.row()]
        progress = "—"
        if job.current is not None and job.total is not None:
            percent = 0 if job.total == 0 else job.current * 100 // job.total
            progress = f"{job.current}/{job.total} · {percent}%"
        values = (
            job.source.name,
            STAGE_LABELS.get(job.status, job.status),
            STAGE_LABELS.get(job.stage, job.stage),
            progress,
            format_elapsed(job.elapsed_seconds),
            str(job.output) if job.output else "",
        )
        return values[index.column()]

    def refresh(self) -> None:
        if self.jobs:
            self.dataChanged.emit(
                self.index(0, 0),
                self.index(len(self.jobs) - 1, len(self.HEADERS) - 1),
            )
        self.layoutChanged.emit()
