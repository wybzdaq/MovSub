from __future__ import annotations

import argparse
import json
import logging
import os
import sys
import tempfile
from dataclasses import asdict
from datetime import datetime
from pathlib import Path

from .runtime import RuntimeFactory
from .settings import SettingsStore, portable_root


def _write_text_atomic(path: Path, content: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    handle, temporary = tempfile.mkstemp(
        prefix=f"{path.name}.",
        suffix=".tmp",
        dir=path.parent,
    )
    try:
        with os.fdopen(handle, "w", encoding="utf-8", newline="\n") as stream:
            stream.write(content)
            stream.flush()
            os.fsync(stream.fileno())
        os.replace(temporary, path)
    finally:
        if os.path.exists(temporary):
            os.unlink(temporary)


def configure_logging(root: Path) -> Path:
    directory = root / "data" / "logs"
    directory.mkdir(parents=True, exist_ok=True)
    path = directory / f"movsub-{datetime.now():%Y%m%d-%H%M%S}.log"
    logging.basicConfig(
        filename=path,
        level=logging.INFO,
        encoding="utf-8",
        format="%(asctime)s %(levelname)s %(name)s %(message)s",
        force=True,
    )
    old = sorted(
        directory.glob("movsub-*.log"),
        key=lambda item: item.stat().st_mtime,
        reverse=True,
    )
    for stale in old[10:]:
        stale.unlink(missing_ok=True)
    return path


def main(argv=None, runtime_factory_type=RuntimeFactory) -> int:
    parser = argparse.ArgumentParser(prog="MovSub")
    parser.add_argument("--diagnose", action="store_true")
    parser.add_argument("--diagnose-file", type=Path)
    parser.add_argument("--portable-root", type=Path)
    args = parser.parse_args(argv)
    root = (args.portable_root or portable_root()).resolve()
    configure_logging(root)
    store = SettingsStore(root)
    factory = runtime_factory_type(root)

    if args.diagnose:
        report = factory.check(store.load())
        payload = json.dumps(
            {
                "ok": report.ok,
                "checks": [asdict(check) for check in report.checks],
            },
            ensure_ascii=False,
            indent=2,
        )
        if args.diagnose_file:
            _write_text_atomic(args.diagnose_file, payload)
        else:
            print(payload)
        logging.shutdown()
        return 0 if report.ok else 2

    from PySide6.QtWidgets import QApplication

    from .gui.main_window import MainWindow

    application = QApplication.instance() or QApplication(sys.argv[:1])
    application.setApplicationName("MovSub")
    window = MainWindow(settings_store=store, runtime_factory=factory)
    window.resize(1100, 720)
    window.show()
    return application.exec()


if __name__ == "__main__":
    raise SystemExit(main())
