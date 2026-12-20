#!/usr/bin/python3
"""Build the per-user Windows installer from hash-locked upstream binaries on Linux."""

from hashlib import sha256
from io import BytesIO
from pathlib import Path
import shutil
import subprocess
import tempfile
from urllib.request import urlopen
from zipfile import ZipFile

from PIL import Image
from PyQt5.QtCore import QSize
from PyQt5.QtGui import QImageReader

ROOT = Path(__file__).resolve().parents[1]
CACHE = ROOT / ".work/windows"
DIST = ROOT / "dist"
VERSION = (ROOT / "VERSION").read_text().strip()
MODULES = {"QtCore", "QtGui", "QtWidgets", "QtNetwork"}
RUNTIME = {"Qt5Core", "Qt5Gui", "Qt5Widgets", "Qt5Network", "Qt5Svg", "msvcp140", "msvcp140_1",
           "msvcp140_2"}
PLUGINS = {"platforms/qwindows.dll", "iconengines/qsvgicon.dll", "imageformats/qsvg.dll",
           "imageformats/qico.dll", "imageformats/qjpeg.dll", "bearer/qgenericbearer.dll",
           "styles/qwindowsvistastyle.dll"}


def download(url, expected):
    path = CACHE / url.split("/")[-1]
    data = path.read_bytes() if path.exists() else urlopen(url, timeout=90).read()
    if sha256(data).hexdigest() != expected:
        raise SystemExit(f"Checksum mismatch for {path.name}")
    if not path.exists():
        path.write_bytes(data)
    return ZipFile(BytesIO(data))


def wanted(path):
    if path.name in ("python.cat", "python313._pth"):
        return False
    if path.parent == Path("."):
        return True
    if path.parent == Path("PyQt5"):
        return path.name == "__init__.py" or (path.suffix == ".pyd" and (
            path.stem in MODULES or path.name.startswith("sip.")))
    if path.parent == Path("PyQt5/Qt5/bin"):
        return path.stem in RUNTIME and path.suffix == ".dll"
    if path.is_relative_to("PyQt5/Qt5/plugins"):
        return str(path.relative_to("PyQt5/Qt5/plugins")) in PLUGINS
    return ".dist-info" in str(path) and path.name in ("METADATA", "LICENSE")


def build(app):
    for line in (ROOT / "windows/downloads.txt").read_text().splitlines():
        checksum, url = line.split()
        with download(url, checksum) as package:
            for item in package.infolist():
                if not item.is_dir() and wanted(Path(item.filename)):
                    package.extract(item, app)
    (app / "python313._pth").write_text("python313.zip\n.\n", encoding="ascii")
    shutil.copytree(ROOT / "desktop/quickjot", app / "quickjot",
                    ignore=shutil.ignore_patterns("__pycache__", "*.pyc"))
    shutil.copy("/usr/share/common-licenses/GPL-3", app / "PyQt5-GPL-3.txt")
    shutil.copy(ROOT / "windows/downloads.txt", app / "upstream.txt")
    svg = QImageReader(str(ROOT / "assets/icon.svg"))
    svg.setScaledSize(QSize(256, 256))
    image = svg.read()
    if image.isNull():
        raise RuntimeError("Install the Qt SVG plugin")
    png = app.parent / "icon.png"
    if not image.save(str(png)):
        raise RuntimeError("Failed to write icon")
    with Image.open(png) as bitmap:
        bitmap.save(app / "Quickjot.ico", sizes=[(n, n) for n in (16, 24, 32, 48, 64, 128, 256)])
    output = DIST / f"Quickjot-{VERSION}-Windows-x64.exe"
    subprocess.run(["makensis", "-V2", f"-DAPP={app}", f"-DOUTPUT={output}",
                    f"-DVERSION={VERSION}", str(ROOT / "windows/installer.nsi")], check=True)
    print(output)


if __name__ == "__main__":
    CACHE.mkdir(parents=True, exist_ok=True)
    DIST.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=CACHE) as tmp:
        build(Path(tmp) / "app")
