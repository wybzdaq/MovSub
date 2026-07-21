import os
from pathlib import Path

from PyInstaller.utils.hooks import collect_all


spec_root = Path(SPECPATH)
tool_root = spec_root.parent
runtime_root = Path(os.environ["MOVSUB_BUILD_RUNTIME"]).resolve()

sherpa_datas, sherpa_binaries, sherpa_hidden = collect_all("sherpa_onnx")
runtime_binaries = []
for directory_name in ("ffmpeg", "llama"):
    directory = runtime_root / directory_name
    for path in directory.rglob("*"):
        if path.is_file():
            relative_parent = path.parent.relative_to(directory)
            destination = Path("runtime") / directory_name / relative_parent
            runtime_binaries.append((str(path), str(destination)))

analysis = Analysis(
    [str(spec_root / "desktop_entry.py")],
    pathex=[str(tool_root / "src")],
    binaries=sherpa_binaries + runtime_binaries,
    datas=sherpa_datas,
    hiddenimports=sherpa_hidden,
    hookspath=[],
    runtime_hooks=[],
    excludes=[],
    noarchive=False,
)
pyz = PYZ(analysis.pure)
exe = EXE(
    pyz,
    analysis.scripts,
    [],
    exclude_binaries=True,
    name="MovSub",
    debug=False,
    bootloader_ignore_signals=False,
    strip=False,
    upx=False,
    console=False,
    contents_directory=".",
)
collection = COLLECT(
    exe,
    analysis.binaries,
    analysis.datas,
    strip=False,
    upx=False,
    name="MovSub",
)
