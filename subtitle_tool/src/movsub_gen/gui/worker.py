from __future__ import annotations

from PySide6.QtCore import QThread, Signal

from ..pipeline import GenerationConfig
from ..queue import VideoQueue
from ..runtime import RuntimeFactory
from ..settings import AppSettings


class QueueWorker(QThread):
    updated = Signal(object)
    completed = Signal()
    fatal_error = Signal(str)

    def __init__(
        self,
        queue: VideoQueue,
        settings: AppSettings,
        config: GenerationConfig,
        runtime_factory: RuntimeFactory,
        parent=None,
    ) -> None:
        super().__init__(parent)
        self.video_queue = queue
        self.settings = settings
        self.config = config
        self.runtime_factory = runtime_factory

    def run(self) -> None:
        try:
            pipeline = self.runtime_factory.build_pipeline(self.settings)

            def process(source, config, on_progress, token):
                return pipeline.generate(
                    source,
                    config,
                    on_progress=on_progress,
                    token=token,
                )

            self.video_queue.run(process, self.config, self.updated.emit)
        except Exception as error:
            self.fatal_error.emit(f"{type(error).__name__}: {error}")
        finally:
            self.completed.emit()

    def cancel(self) -> None:
        self.video_queue.cancel_current()
