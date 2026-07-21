from __future__ import annotations

from PySide6.QtCore import QThread, Signal

from ..runtime import RuntimeFactory
from ..settings import AppSettings


class RuntimeCheckWorker(QThread):
    report_ready = Signal(object)
    check_failed = Signal(str)

    def __init__(
        self,
        runtime_factory: RuntimeFactory,
        settings: AppSettings,
        parent=None,
    ) -> None:
        super().__init__(parent)
        self.runtime_factory = runtime_factory
        self.settings = settings

    def run(self) -> None:
        try:
            self.report_ready.emit(self.runtime_factory.check(self.settings))
        except Exception as error:
            self.check_failed.emit(f"{type(error).__name__}: {error}")
