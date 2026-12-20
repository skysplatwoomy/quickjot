import argparse
import getpass
import os
from pathlib import Path
import sqlite3
import sys

from .notion import Inbox, Problem
from .outbox import Outbox
from .vault import Vault, VaultError


def data_directory():
    if os.name == "nt":
        return Path(os.environ["LOCALAPPDATA"]) / "Quickjot" / "Data"
    return Path(os.environ.get("XDG_DATA_HOME") or Path.home() / ".local/share") / "quickjot"


def main():
    parser = argparse.ArgumentParser(description="Quickjot · send a thought to Notion")
    actions = parser.add_mutually_exclusive_group()
    for name in ("background", "settings", "quit", "status"):
        actions.add_argument("--" + name, action="store_true")
    actions.add_argument("--connect", action="store_true", help="read a connection token from stdin")
    parser.add_argument("--database", default="", help="optional Notion database link for --connect")
    options = parser.parse_args()
    if os.name == "posix":
        os.umask(0o077)
    directory = data_directory()
    if options.status or options.connect:
        from .sync import connect
        store = Outbox(directory)
        vault = Vault(directory)
        if options.status:
            inbox = Inbox.load(store)
            print("Local queue:", store.count())
            print("Inbox:", "configured" if inbox else "not set")
            print("Token:", "saved" if inbox and vault.token(inbox.source) else "not set")
            return 0
        value = getpass.getpass("Notion connection token: ") if sys.stdin.isatty() else sys.stdin.readline()
        try:
            connect(store, vault, value, options.database)
        except (Problem, VaultError, ValueError, OSError, sqlite3.Error, KeyError) as error:
            print(str(error) if isinstance(error, (Problem, VaultError)) else "Connection failed.", file=sys.stderr)
            return 1
        print("Quickjot connected.")
        return run_gui("reload", directory)
    return run_gui(next((key for key in ("background", "quit", "settings") if getattr(options, key)), "show"), directory)


def run_gui(action, directory):
    from PyQt5.QtCore import Qt, QLockFile, QObject, QStandardPaths, QTimer, pyqtSignal
    from PyQt5.QtGui import QFont, QPalette, QColor
    from PyQt5.QtNetwork import QLocalServer, QLocalSocket, QNetworkConfigurationManager
    from PyQt5.QtWidgets import QApplication, QMessageBox

    from .hotkeys import shortcut
    from .sync import Sync
    from .ui import Popup, Settings, STYLE, icon

    QApplication.setAttribute(Qt.AA_EnableHighDpiScaling)
    QApplication.setAttribute(Qt.AA_UseHighDpiPixmaps)
    app = QApplication(["quickjot"])
    app.setApplicationName("Quickjot")
    app.setDesktopFileName("dev.quickjot.Quickjot")
    app.setQuitOnLastWindowClosed(False)
    runtime = Path(QStandardPaths.writableLocation(QStandardPaths.RuntimeLocation))
    runtime.mkdir(mode=0o700, exist_ok=True)
    name = "Quickjot-" + str(os.getuid() if hasattr(os, "getuid") else getpass.getuser())
    endpoint = str(runtime / "quickjot.sock") if os.name != "nt" else name
    lock = QLockFile(str(runtime / (name + ".lock")))
    if not lock.tryLock(0):
        for _ in range(15):
            peer = QLocalSocket()
            peer.connectToServer(endpoint)
            if peer.waitForConnected(150):
                peer.write(action.encode() + b"\n")
                peer.waitForBytesWritten(500)
                peer.disconnectFromServer()
                return 0
            from time import sleep
            sleep(0.04)
        return 1
    if action in ("quit", "reload"):
        return 0
    server = QLocalServer()
    server.setSocketOptions(QLocalServer.UserAccessOption)
    QLocalServer.removeServer(endpoint)
    if not server.listen(endpoint):
        QMessageBox.warning(None, "Quickjot", "Could not start the local shortcut service.")
        return 1

    app.setStyle("Fusion")
    app.setFont(QFont("Segoe UI" if sys.platform == "win32" else "Noto Sans"))
    palette = app.palette()
    palette.setColor(QPalette.PlaceholderText, QColor("#909bad"))
    palette.setColor(QPalette.Window, QColor("#191e27"))
    palette.setColor(QPalette.Text, QColor("#edf1f7"))
    app.setPalette(palette)
    app.setStyleSheet(STYLE)
    app.setWindowIcon(icon("mark"))

    class Signals(QObject):
        show = pyqtSignal()
        state = pyqtSignal(str, object, bool, str)
        result = pyqtSignal(int, object, str)

    signals = Signals()
    try:
        store = Outbox(directory)
    except (OSError, sqlite3.Error):
        QMessageBox.critical(None, "Quickjot", "Could not open local storage. Check free space and permissions, then reopen Quickjot.")
        return 1
    popup = Popup(store)
    if sys.platform == "win32":
        # Allocate the hidden native window at startup, before the first Win+Space.
        popup.winId()
    keys = shortcut(signals.show.emit)
    settings = Settings(store, keys.name if keys else os.environ.get("QUICKJOT_HOTKEY", ""))
    sync = Sync(store, Vault(directory), signals.state.emit)
    manager = QNetworkConfigurationManager()
    manager.onlineStateChanged.connect(lambda online: sync.wake("online") if online else None)

    def refresh(state, inbox, connected, error):
        try:
            count = store.count()
        except (OSError, sqlite3.Error):
            error, count = "Can’t read the local queue. Check free space.", 0
        popup.refresh(inbox, connected, count, error)
        settings.refresh(state, inbox, connected, count, error)

    def dispatch(command):
        if command == "show":
            if settings.isVisible():
                settings.close()
            if popup.isVisible() and popup.isActiveWindow():
                popup.hide()
            else:
                popup.present()
        elif command == "settings":
            popup.hide()
            settings.present()
        elif command == "quit":
            app.quit()
        elif command == "reload":
            sync.wake("retry")

    def accept():
        while server.hasPendingConnections():
            peer = server.nextPendingConnection()

            def read(socket=peer):
                if socket.canReadLine():
                    dispatch(bytes(socket.readLine(40)).decode("ascii", "ignore").strip())
                    socket.disconnectFromServer()

            peer.readyRead.connect(read)
            peer.disconnected.connect(peer.deleteLater)
            read()

    server.newConnection.connect(accept)
    signals.state.connect(refresh)
    signals.result.connect(popup.received)
    popup.read.connect(lambda request, payload: sync.wake("read", request, payload, signals.result.emit))
    signals.show.connect(lambda: dispatch("show"), Qt.QueuedConnection)
    popup.saved.connect(lambda: sync.wake())
    popup.preferences.connect(settings.present)
    settings.command.connect(lambda cmd, args: sync.wake(cmd, *args))
    refresh("start", Inbox.load(store), False, "")
    sync.start()
    QTimer.singleShot(0, lambda: dispatch(action))
    result = app.exec_()
    sync.wake("stop")
    if keys:
        keys.close()
    server.close()
    lock.unlock()
    return result


if __name__ == "__main__":
    sys.exit(main())
