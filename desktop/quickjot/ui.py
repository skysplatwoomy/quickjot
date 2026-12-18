"""Quick capture stays separate from connection and queue management."""

from datetime import datetime
from pathlib import Path
import sqlite3
import sys

from PyQt5.QtCore import QEvent, QSize, Qt, QUrl, pyqtSignal
from PyQt5.QtGui import QColor, QCursor, QDesktopServices, QIcon, QKeySequence
from PyQt5.QtWidgets import (
    QApplication, QFrame, QGraphicsDropShadowEffect, QHBoxLayout, QLabel, QLineEdit,
    QListWidget, QListWidgetItem, QPushButton, QShortcut, QVBoxLayout, QWidget,
)

from .notion import PORTAL

ART = Path(__file__).with_name("art")
STYLE = """
QWidget { font-size: 14px; color: #edf1f7; }
QWidget#settings { background: #161b23; }
QFrame#card { background: #191e27; border: 1px solid #404751; border-radius: 19px; }
QFrame#line { background: #303742; max-height: 1px; min-height: 1px; }
QLabel#title { font-size: 22px; font-weight: 600; }
QLabel#heading { font-weight: 600; }
QLabel#hint { font-size: 13px; color: #aeb9c7; }
QLabel#warning { font-size: 13px; color: #ffbe9f; }
QLineEdit, QListWidget {
  padding: 9px; border: 1px solid #3b4552; border-radius: 8px;
  background: #11161e; selection-background-color: #336b60; selection-color: white;
}
QLineEdit:focus, QListWidget:focus { border-color: #75cfaf; }
QListWidget::item { padding: 7px 3px; }
QLineEdit#idea {
  background: transparent; font-size: 20px; border: 0; padding: 0;
}
QPushButton {
  background: #2a323e; border: 1px solid transparent; border-radius: 8px;
  padding: 7px 12px; color: #e0e6ee;
}
QPushButton:hover { background: #36404d; }
QPushButton:focus { border-color: #82cfb5; }
QPushButton:pressed { background: #1e2835; }
QPushButton:disabled { color: #959ca6; }
QPushButton#primary { color: #122d24; background: #87e4c2; font-weight: 600; }
QPushButton#primary:hover { background: #a3f3d6; }
QPushButton#primary:pressed { background: #60c8a2; }
QPushButton#primary:disabled { background: #558b79; }
QPushButton#flat, QPushButton#status, QPushButton#open {
  background: transparent; color: #b7c0cf; padding: 6px 8px; font-size: 13px;
}
QPushButton#open { text-align: left; padding: 0; }
QPushButton#status { font-size: 12px; color: #ffda97; }
QPushButton#flat:hover, QPushButton#status:hover, QPushButton#open:hover { background: #2b333f; }
"""


def icon(name):
    return QIcon(str(ART / (name + ".svg")))


def button(text, action, style="", glyph=None, tip=None):
    widget = QPushButton(text)
    widget.setObjectName(style)
    widget.setCursor(Qt.PointingHandCursor)
    if glyph:
        widget.setIcon(icon(glyph))
        widget.setIconSize(QSize(18, 18))
    if tip:
        widget.setToolTip(tip)
        widget.setAccessibleName(tip)
    widget.clicked.connect(action)
    return widget


def label(text, style="", wrap=False):
    widget = QLabel(text)
    widget.setTextFormat(Qt.PlainText)
    widget.setObjectName(style)
    widget.setWordWrap(wrap)
    return widget


def line():
    frame = QFrame()
    frame.setObjectName("line")
    return frame


def open_link(url):
    return QDesktopServices.openUrl(QUrl(url))


class Popup(QWidget):
    preferences = pyqtSignal()
    saved = pyqtSignal()

    def __init__(self, store):
        super().__init__(None, Qt.Tool | Qt.FramelessWindowHint | Qt.WindowStaysOnTopHint)
        self.store = store
        self.inbox = None
        self.setWindowTitle("Quickjot")
        self.setAttribute(Qt.WA_TranslucentBackground)
        self.setObjectName("popup")
        frame = QVBoxLayout(self)
        frame.setContentsMargins(24, 16, 24, 32)
        card = QFrame()
        card.setObjectName("card")
        shadow = QGraphicsDropShadowEffect(card)
        shadow.setOffset(0, 8)
        shadow.setBlurRadius(23)
        shadow.setColor(QColor(0, 0, 0, 100))
        card.setGraphicsEffect(shadow)
        frame.addWidget(card)
        content = QVBoxLayout(card)
        content.setContentsMargins(12, 10, 12, 7)
        content.setSpacing(5)

        top = QHBoxLayout()
        top.setContentsMargins(7, 3, 4, 5)
        top.setSpacing(14)
        mark = QLabel()
        mark.setPixmap(icon("mark").pixmap(29, 29))
        top.addWidget(mark)
        self.field = QLineEdit()
        self.field.setObjectName("idea")
        self.field.setAccessibleName("Idea")
        self.field.setPlaceholderText("What’s on your mind?")
        self.field.setMaxLength(2_147_483_647)
        self.field.setMinimumHeight(39)
        self.field.returnPressed.connect(self.submit)
        self.field.textEdited.connect(self.clear_error)
        top.addWidget(self.field, 1)
        self.send = button("", self.submit, "primary", "enter", "Save idea (Enter)")
        self.send.setFixedSize(42, 34)
        self.send.setIconSize(QSize(21, 21))
        top.addWidget(self.send)
        content.addLayout(top)
        self.warning = label("", "warning", True)
        self.warning.setContentsMargins(8, 0, 8, 5)
        self.warning.hide()
        content.addWidget(self.warning)
        content.addWidget(line())

        bottom = QHBoxLayout()
        bottom.setSpacing(2)
        self.open = button("", self.open_notion, "open", tip="Open in Notion (Ctrl+O)")
        links = QHBoxLayout(self.open)
        links.setContentsMargins(8, 0, 9, 0)
        links.setSpacing(7)
        for image, size in (("inbox", 17), ("external", 13)):
            glyph = QLabel()
            glyph.setPixmap(icon(image).pixmap(size, size))
            glyph.setAttribute(Qt.WA_TransparentForMouseEvents)
            links.addWidget(glyph)
            if image == "inbox":
                title = label("Open in Notion", "hint")
                title.setAttribute(Qt.WA_TransparentForMouseEvents)
                links.addWidget(title)
        self.open.setFixedSize(links.sizeHint().width() + 4, 34)
        bottom.addWidget(self.open)
        bottom.addStretch()
        self.status = button("Connect Notion", self.settings, "status")
        bottom.addWidget(self.status)
        self.options = button("", self.settings, "flat", "settings", "Settings and pending ideas (Ctrl+,)")
        self.options.setFixedSize(35, 34)
        bottom.addWidget(self.options)
        content.addLayout(bottom)
        self.shortcuts = [QShortcut(QKeySequence(key), self, activated=slot) for key, slot in
                          (("Escape", self.cancel), ("Ctrl+,", self.settings), ("Ctrl+O", self.open_notion))]
        self.setFocusProxy(self.field)
        self.was_active = False

    def present(self):
        screen = QApplication.screenAt(QCursor.pos()) or QApplication.primaryScreen()
        area = screen.availableGeometry()
        self.setFixedWidth(min(640, area.width() - 12))
        self.adjustSize()
        self.move(area.center().x() - self.width() // 2, area.top() + max(10, int(area.height() * 0.105)) - 16)
        self.was_active = False
        self.show()
        self.raise_()
        self.activateWindow()
        if sys.platform == "win32":
            import ctypes
            ctypes.windll.user32.SetForegroundWindow(ctypes.c_void_p(int(self.winId())))
        self.field.setFocus(Qt.OtherFocusReason)
        self.field.deselect()
        self.field.setCursorPosition(len(self.field.text().encode("utf-16-le")) // 2)
        self.was_active = self.isActiveWindow()

    def changeEvent(self, event):
        super().changeEvent(event)
        if event.type() == QEvent.ActivationChange:
            if self.isActiveWindow():
                self.was_active = True
            elif self.was_active and self.isVisible():
                self.hide()  # Outside clicks keep the draft for next time.

    def cancel(self):
        self.field.clear()
        self.clear_error()
        self.hide()

    def clear_error(self):
        if self.warning.isVisible():
            self.warning.hide()
            self.adjustSize()

    def show_error(self, text):
        self.warning.setText(text)
        self.warning.show()
        self.adjustSize()
        self.field.setFocus()

    def submit(self):
        body = self.field.text()
        if not body.strip():
            self.field.setFocus()
            return
        try:
            self.store.save(body)
        except ValueError as error:
            self.show_error(str(error))
            return
        except (OSError, sqlite3.Error):
            self.show_error("Couldn’t save locally. Check free space and folder permissions, then press Enter again.")
            return
        self.hide()
        self.field.clear()
        self.warning.hide()
        self.saved.emit()

    def settings(self):
        self.hide()
        self.preferences.emit()

    def open_notion(self):
        if not self.inbox:
            self.settings()
            return
        self.hide()
        if not open_link(self.inbox.url):
            self.present()
            self.show_error("Couldn’t open the inbox. Check your default browser.")

    def refresh(self, inbox, connected, count, error):
        self.inbox = inbox
        if not connected:
            text = f"{count} local · Connect" if count else "Connect Notion"
        elif error:
            text = f"{count} pending" if count else "Check sync"
        else:
            text = f"{count} pending" if count else ""
        self.status.setText(text)
        self.status.setToolTip(error or "Connection and pending ideas")
        self.status.setVisible(bool(text))


class Settings(QWidget):
    command = pyqtSignal(str, tuple)

    def __init__(self, store, hotkey):
        super().__init__()
        self.store = store
        self.setObjectName("settings")
        self.setWindowTitle("Quickjot settings")
        self.setMinimumWidth(430)
        self.resize(490, 480)
        layout = QVBoxLayout(self)
        layout.setContentsMargins(24, 22, 24, 22)
        layout.setSpacing(11)
        header = QHBoxLayout()
        mark = QLabel()
        mark.setPixmap(icon("mark").pixmap(30, 30))
        header.addWidget(mark)
        header.addWidget(label("Quickjot", "title"))
        header.addStretch()
        header.addWidget(label(hotkey or "Set a shortcut for quickjot", "hint"))
        layout.addLayout(header)
        layout.addWidget(line())
        row = QHBoxLayout()
        self.heading = label("Connect Notion", "heading")
        row.addWidget(self.heading)
        row.addStretch()
        self.open = button("Open inbox ↗", lambda: open_link(self.inbox.url), "flat")
        row.addWidget(self.open)
        layout.addLayout(row)
        self.description = label("Create an internal connection with read and insert access. "
                                 "Share just your idea inbox with it.", "hint", True)
        layout.addWidget(self.description)
        self.token = QLineEdit()
        self.token.setPlaceholderText("Internal connection token")
        self.token.setAccessibleName("Internal connection token")
        self.token.setEchoMode(QLineEdit.Password)
        self.token.returnPressed.connect(self.connect)
        self.link = QLineEdit()
        self.link.setPlaceholderText("Database link  ·  optional for a single inbox")
        self.link.setAccessibleName("Notion database link")
        self.link.returnPressed.connect(self.connect)
        layout.addWidget(self.token)
        layout.addWidget(self.link)
        controls = QHBoxLayout()
        self.portal = button("Notion developer portal ↗", lambda: open_link(PORTAL), "flat")
        controls.addWidget(self.portal)
        self.disconnect = button("Disconnect", lambda: self.command.emit("disconnect", ()), "flat")
        controls.addWidget(self.disconnect)
        controls.addStretch()
        self.connect_button = button("Connect", self.connect, "primary")
        controls.addWidget(self.connect_button)
        layout.addLayout(controls)
        self.problem = label("", "warning", True)
        self.problem.hide()
        layout.addWidget(self.problem)
        layout.addWidget(line())
        pending = QHBoxLayout()
        self.count = label("On this device", "heading")
        pending.addWidget(self.count)
        pending.addStretch()
        self.retry = button("Retry now", lambda: self.command.emit("retry", ()), "flat")
        pending.addWidget(self.retry)
        layout.addLayout(pending)
        self.list = QListWidget()
        self.list.setWordWrap(True)
        self.list.setAccessibleName("Pending ideas")
        self.list.setMinimumHeight(88)
        layout.addWidget(self.list, 1)
        self.empty = label("No ideas waiting to sync.", "hint", True)
        layout.addWidget(self.empty)
        layout.addStretch()
        footer = QHBoxLayout()
        footer.addWidget(button("Quit Quickjot", QApplication.quit, "flat"))
        footer.addStretch()
        self.copy = button("Copy idea", self.copy_row, "flat")
        footer.addWidget(self.copy)
        footer.addWidget(button("Done", self.close))
        layout.addLayout(footer)
        self.esc = QShortcut(QKeySequence("Escape"), self, activated=self.close)
        self.copy_key = QShortcut(QKeySequence.Copy, self.list, activated=self.copy_row, context=Qt.WidgetShortcut)
        self.inbox = None
        self.busy = False
        self.connected = False
        self.last_items = None
        self.error = ""

    def copy_row(self):
        item = self.list.currentItem()
        if item:
            QApplication.clipboard().setText(item.data(Qt.UserRole))

    def closeEvent(self, event):
        self.token.clear()
        super().closeEvent(event)

    def connect(self):
        if self.busy:
            return
        if not self.token.text().strip():
            self.token.setFocus()
            self.problem.setText("Paste the connection token first.")
            self.problem.show()
            return
        self.busy = True
        self.connect_button.setDisabled(True)
        self.connect_button.setText("Checking…")
        self.command.emit("connect", (self.token.text(), self.link.text()))

    def refresh(self, state, inbox, connected, count, error):
        self.inbox = inbox
        self.connected = connected
        if state in ("connected", "failed"):
            self.busy = False
            self.connect_button.setEnabled(True)
            self.connect_button.setText("Connect")
            if state == "connected":
                self.token.clear()
        if inbox and (state == "connected" or not self.link.isModified()):
            self.link.setText(inbox.url)
        self.heading.setText("Notion connected" if connected else "Connect Notion")
        self.open.setVisible(bool(inbox))
        for widget in (self.token, self.link, self.portal, self.connect_button):
            widget.setVisible(not connected)
        self.disconnect.setVisible(connected)
        self.description.setText("New ideas go to your inbox as soon as you’re online."
                                 if connected else "Give a Notion internal connection read and insert access to just your "
                                 "inbox. Ideas stay on this device until you connect.")
        if state == "failed" or error:
            self.error = error
        elif state in ("connected", "ready", "syncing") and (connected or not self.token.text()):
            self.error = ""
        self.problem.setText(self.error)
        self.problem.setVisible(bool(self.error))
        self.count.setText(f"On this device  ·  {count} pending" if count else "On this device")
        self.retry.setVisible(bool(count or self.error))
        self.list.setVisible(bool(count))
        self.copy.setVisible(bool(count))
        self.empty.setVisible(not count)
        if self.isVisible():
            self.refresh_rows()

    def refresh_rows(self):
        try:
            items = self.store.pending(-1)
        except (OSError, sqlite3.Error):
            self.problem.setText("Couldn’t open the local queue.")
            self.problem.show()
            return
        if self.last_items == items:
            return
        self.last_items = items
        self.list.clear()
        for note in items:
            stamp = datetime.fromisoformat(note.captured).strftime("%d %b · %H:%M")
            row = QListWidgetItem(stamp + "    " + note.body)
            row.setData(Qt.UserRole, note.body)
            self.list.addItem(row)
        self.list.setCurrentRow(0)

    def present(self):
        self.refresh_rows()
        self.showNormal()
        self.raise_()
        self.activateWindow()
        if not self.connected:
            self.token.setFocus()
