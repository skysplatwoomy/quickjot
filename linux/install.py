#!/usr/bin/python3
"""Install for the current Mint user, with desktop-owned, reversible shortcuts."""

from pathlib import Path
import argparse
import os
import shlex
import shutil
import subprocess
import time

HOME = Path.home()
DATA = Path(os.environ.get("XDG_DATA_HOME") or HOME / ".local/share")
CONFIG = Path(os.environ.get("XDG_CONFIG_HOME") or HOME / ".config")
APP = DATA / "quickjot/app"
BIN = HOME / ".local/bin/quickjot"
DESKTOP = DATA / "applications/dev.quickjot.Quickjot.desktop"
STARTUP = CONFIG / "autostart/dev.quickjot.Quickjot.desktop"
ICON = DATA / "icons/hicolor/scalable/apps/dev.quickjot.Quickjot.svg"
COMMAND = shlex.quote(str(BIN))
SHORTCUTS = {"<Super>space": "Super + Space", "<Primary><Alt>space": "Ctrl + Alt + Space"}
CHANNEL = "xfce4-keyboard-shortcuts"
CINNAMON = "org.cinnamon.desktop.keybindings"
NATIVE = ("quickjot-launch", "quickjot-resident")


def xfce(remove):
    def query(*args):
        return subprocess.run(["xfconf-query", "-c", CHANNEL, *args], check=True,
                              capture_output=True, text=True).stdout
    entries = {}
    for line in query("-lv").splitlines():
        pair = line.split(maxsplit=1)
        if len(pair) == 2:
            entries[pair[0]] = pair[1]
    menu = "/commands/custom/Super_L"
    helper = shlex.quote(str(APP / "menu-tap"))
    original = "xfce4-popup-whiskermenu"
    if remove and entries.get(menu) == helper:
        query("-p", menu, "-s", original)

    def enable(key, label):
        if key == "<Super>space" and entries.get(menu) == original:
            query("-p", menu, "-s", helper)
        return label

    for key, label in SHORTCUTS.items():
        path = "/commands/custom/" + key
        if entries.get(path) == COMMAND:
            if remove:
                query("-p", path, "-r")
            else:
                return enable(key, label)
    if not remove:
        for key, label in SHORTCUTS.items():
            path = "/commands/custom/" + key
            if path not in entries and "/xfwm4/custom/" + key not in entries:
                query("-p", path, "-n", "-t", "string", "-s", COMMAND)
                return enable(key, label)
    return ""


def cinnamon(remove):
    from gi.repository import Gio

    def custom(key):
        return Gio.Settings.new_with_path(CINNAMON + ".custom-keybinding",
                                          f"/org/cinnamon/desktop/keybindings/custom-keybindings/{key}/")
    main = Gio.Settings.new(CINNAMON)
    names = list(main.get_strv("custom-list"))
    occupied = set()
    for name in names.copy():
        if not name or name == "__dummy__":
            continue
        item = custom(name)
        bindings = list(item.get_strv("binding"))
        if item.get_string("command") == COMMAND:
            if not remove:
                return SHORTCUTS.get(bindings[0], bindings[0]) if bindings else ""
            names.remove(name)
            for field in ("name", "command", "binding"):
                item.reset(field)
        occupied.update(bindings)
    if remove:
        main.set_strv("custom-list", names)
        Gio.Settings.sync()
        return ""
    for group in (CINNAMON, CINNAMON + ".wm", CINNAMON + ".media-keys"):
        settings = Gio.Settings.new(group)
        for field in settings.props.settings_schema.list_keys():
            value = settings.get_value(field)
            if value.get_type_string() == "as":
                occupied.update(value.unpack())
    for key, label in SHORTCUTS.items():
        if key in occupied:
            continue
        index = 0
        while f"custom{index}" in names:
            index += 1
        name = f"custom{index}"
        item = custom(name)
        item.set_string("name", "Quickjot")
        item.set_string("command", COMMAND)
        item.set_strv("binding", [key])
        main.set_strv("custom-list", names + [name])
        Gio.Settings.sync()
        return label
    return ""


def entry(file, name, params, extra):
    file.parent.mkdir(parents=True, exist_ok=True)
    executable = str(BIN).replace("\\", "\\\\\\\\").replace('"', '\\\\"').replace("%", "%%")
    file.write_text(f"""[Desktop Entry]
Version=1.0
Type=Application
Name={name}
Comment=Capture an idea for later in Notion
Exec="{executable}"{params}
Icon=dev.quickjot.Quickjot
Terminal=false
StartupNotify=false
Categories=Utility;
Keywords=Note;Idea;Notion;Capture;Quickjot;
{extra}""")


def ours():
    return BIN.is_symlink() and BIN.resolve() in (APP / "launch", APP / NATIVE[0])


def native(source):
    """Installs the native client if there is one that runs here. The Python client stays for when it cannot."""
    try:
        for name in NATIVE:
            # A program that is running can be replaced but not written to.
            shutil.copy2(source / "native/build" / name, APP / (name + ".new"))
            (APP / (name + ".new")).chmod(0o755)
            os.replace(APP / (name + ".new"), APP / name)
        if not subprocess.run([APP / NATIVE[1], "--check"], capture_output=True, timeout=10).returncode:
            return True
    except (OSError, subprocess.SubprocessError):
        pass
    for name in NATIVE:
        (APP / name).unlink(missing_ok=True)
    return False


def stop():
    if ours() and BIN.exists():
        subprocess.run([BIN, "--quit"], check=False)
        if os.environ.get("XDG_RUNTIME_DIR"):
            path = Path(os.environ["XDG_RUNTIME_DIR"]) / "quickjot.sock"
            for _ in range(40):
                if not path.exists():
                    break
                time.sleep(0.05)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--uninstall", action="store_true")
    parser.add_argument("--no-start", action="store_true")
    args = parser.parse_args()
    desktop = os.environ.get("XDG_CURRENT_DESKTOP", "").lower()
    if args.uninstall or Path(__file__).name == "uninstall.py":
        stop()
        for name, action in (("xfce", xfce), ("cinnamon", cinnamon)):
            if (APP / (name + ".shortcut")).exists():
                action(True)
        if ours():
            BIN.unlink()
        for file in (DESKTOP, STARTUP, ICON):
            file.unlink(missing_ok=True)
        if (APP / "quickjot/__main__.py").exists():
            shutil.rmtree(APP)
        print("Removed Quickjot. Kept your local queue and keyring entry.")
        return
    source = Path(__file__).resolve().parents[1]
    try:
        import gi
        gi.require_version("Secret", "1")
        from gi.repository import Gio  # noqa: F401 - verify the settings API
        from PyQt5 import QtCore, QtWidgets, QtNetwork  # noqa: F401 - verify required modules
        from PyQt5.QtGui import QImageReader
        if b"svg" not in QImageReader.supportedImageFormats():
            raise ImportError()
    except (ImportError, ValueError):
        raise SystemExit("Install python3-pyqt5, libqt5svg5, python3-gi and gir1.2-secret-1, then run again.")
    if (BIN.exists() or BIN.is_symlink()) and not ours():
        raise SystemExit(f"Already in use: {BIN}")
    stop()
    (DATA / "quickjot").mkdir(mode=0o700, parents=True, exist_ok=True)
    APP.mkdir(mode=0o700, exist_ok=True)
    shutil.copytree(source / "desktop/quickjot", APP / "quickjot", dirs_exist_ok=True,
                    ignore=shutil.ignore_patterns("__pycache__", "*.pyc"))
    for filename in ("launch", "menu-tap"):
        shutil.copy2(source / "linux" / filename, APP / filename)
        (APP / filename).chmod(0o755)
    shutil.copy2(source / "linux/install.py", APP / "uninstall.py")
    BIN.parent.mkdir(parents=True, exist_ok=True)
    target = APP / (NATIVE[0] if native(source) else "launch")
    if not BIN.is_symlink() or BIN.resolve() != target:
        BIN.unlink(missing_ok=True)
        BIN.symlink_to(target)
    ICON.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(source / "assets/icon.svg", ICON)
    entry(DESKTOP, "Quickjot", "", f"""Actions=Settings;

[Desktop Action Settings]
Name=Settings and pending ideas
Exec="{BIN}" --settings
""")
    entry(STARTUP, "Quickjot", " --background", "X-GNOME-Autostart-enabled=true\n")
    name = "cinnamon" if "cinnamon" in desktop else "xfce" if "xfce" in desktop else ""
    binding = ""
    if name:
        binding = (cinnamon if name == "cinnamon" else xfce)(False)
        (APP / (name + ".shortcut")).write_text(binding)
    print("Installed Quickjot.", binding or f"Bind your preferred shortcut to {BIN}.")
    if not args.no_start:
        subprocess.Popen([BIN, "--background"], start_new_session=True,
                         stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)


if __name__ == "__main__":
    main()
