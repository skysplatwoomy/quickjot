"""Quick capture stays separate from connection and queue management."""

from dataclasses import replace
from datetime import datetime
from pathlib import Path
import sqlite3
import sys

from PyQt5.QtCore import QBuffer, QEvent, QIODevice, QSize, Qt, QTimer, QUrl, pyqtSignal
from PyQt5.QtGui import QColor, QCursor, QDesktopServices, QIcon, QImageReader, QKeySequence, QPainter, QPen, QPixmap
from PyQt5.QtWidgets import (
    QApplication, QButtonGroup, QFrame, QGraphicsDropShadowEffect, QHBoxLayout, QLabel, QLineEdit,
    QListWidget, QListWidgetItem, QPushButton, QScrollArea, QShortcut, QStackedWidget,
    QStyle, QStyledItemDelegate, QTextEdit, QVBoxLayout, QWidget,
)

from . import recent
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
QPushButton#open { text-align: left; padding: 6px 9px; }
QPushButton#open:checked, QPushButton#flat:checked { color: #85e5c1; background: #213b38; }
QListWidget#history, QScrollArea#detail, QWidget#detailBody, QTextEdit#detailText {
  background: #191e27; border: none; padding: 0;
}
QScrollBar:vertical { background: transparent; width: 8px; }
QScrollBar::handle:vertical { background: #485463; min-height: 30px; border-radius: 4px; }
QScrollBar::add-line:vertical, QScrollBar::sub-line:vertical { height: 0; }
QScrollBar::add-page:vertical, QScrollBar::sub-page:vertical { background: transparent; }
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
    read = pyqtSignal(int, object)

    def __init__(self, store):
        super().__init__(None, Qt.Tool | Qt.FramelessWindowHint | Qt.WindowStaysOnTopHint)
        self.store = store
        self.inbox = None
        self.connected = False
        self.history = None
        self.count = 0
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
        self.content = content
        content.setContentsMargins(12, 10, 12, 7)
        content.setSpacing(5)

        top = QHBoxLayout()
        top.setContentsMargins(7, 3, 4, 5)
        top.setSpacing(14)
        mark = QLabel()
        mark.setPixmap(icon("mark").pixmap(29, 29))
        top.addWidget(mark)
        self.field = QLineEdit()
        self.field.installEventFilter(self)
        self.field.setObjectName("idea")
        self.field.setAccessibleName("Idea")
        self.field.setPlaceholderText("Type an idea or paste a screenshot")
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
        self.image = None
        self.attachment = QWidget()
        row = QHBoxLayout(self.attachment)
        row.setContentsMargins(8, 0, 4, 4)
        self.thumbnail = QLabel()
        row.addWidget(self.thumbnail)
        row.addStretch()
        self.remove = button("Remove screenshot", self.remove_image, "flat")
        row.addWidget(self.remove)
        self.attachment.hide()
        content.addWidget(self.attachment)
        self.warning = label("", "warning", True)
        self.warning.setContentsMargins(8, 0, 8, 5)
        self.warning.hide()
        content.addWidget(self.warning)
        content.addWidget(line())

        bottom = QHBoxLayout()
        bottom.setSpacing(2)
        self.open = button(" Inbox", self.toggle_inbox, "open", "inbox", "Browse inbox (Ctrl+I)")
        self.open.setCheckable(True)
        self.open.setFixedHeight(34)
        bottom.addWidget(self.open)
        bottom.addStretch()
        self.status = button("Connect Notion", self.settings, "status")
        bottom.addWidget(self.status)
        self.options = button("", self.settings, "flat", "settings", "Settings and pending ideas (Ctrl+,)")
        self.options.setFixedSize(35, 34)
        bottom.addWidget(self.options)
        content.addLayout(bottom)
        self.shortcuts = [QShortcut(QKeySequence(key), self, activated=slot) for key, slot in
                          (("Escape", self.cancel), ("Ctrl+,", self.settings), ("Ctrl+O", self.open_notion),
                           ("Ctrl+I", self.open.click))]
        self.setFocusProxy(self.field)
        self.was_active = False

    def fit(self):
        # Flush nested layouts before shrinking a frameless popup after browsing.
        self.content.activate()
        self.layout().activate()
        self.resize(self.width(), self.sizeHint().height())

    def present(self):
        screen = QApplication.screenAt(QCursor.pos()) or QApplication.primaryScreen()
        area = screen.availableGeometry()
        self.setFixedWidth(min(640, area.width() - 12))
        self.fit()
        self.move(area.center().x() - self.width() // 2, area.top() + max(10, int(area.height() * 0.105)) - 16)
        self.was_active = False
        self.show()
        self.raise_()
        self.activateWindow()
        if sys.platform == "win32":
            import ctypes
            ctypes.windll.user32.SetForegroundWindow(ctypes.c_void_p(int(self.winId())))
        self.focus_draft()
        self.was_active = self.isActiveWindow()

    def focus_draft(self):
        self.field.setFocus(Qt.OtherFocusReason)
        self.field.end(False)

    def changeEvent(self, event):
        super().changeEvent(event)
        if event.type() == QEvent.ActivationChange:
            if self.isActiveWindow():
                self.was_active = True
            elif self.was_active and self.isVisible():
                self.hide()  # Outside clicks keep the draft for next time.

    def eventFilter(self, obj, event):
        if event.type() == QEvent.KeyPress and event.matches(QKeySequence.Paste):
            clipboard = QApplication.clipboard()
            mime = clipboard.mimeData()
            if mime and mime.hasImage():
                self.attach(clipboard.image())
                return True
        return super().eventFilter(obj, event)

    def attach(self, image):
        if image.isNull():
            self.show_error("Couldn’t read the clipboard image.")
            return
        if max(image.width(), image.height()) > 3072:
            image = image.scaled(3072, 3072, Qt.KeepAspectRatio, Qt.SmoothTransformation)
        for quality in (94, 86, 80, 76):
            buf = QBuffer()
            buf.open(QIODevice.WriteOnly)
            if image.save(buf, "JPEG", quality) and buf.size() <= recent.IMAGE_LIMIT:
                self.image = bytes(buf.data())
                preview = image.scaled(310, 100, Qt.KeepAspectRatio, Qt.SmoothTransformation)
                self.thumbnail.setPixmap(QPixmap.fromImage(preview))
                self.attachment.show()
                self.clear_error()
                self.fit()
                return
            image = image.scaled(image.size() * 0.8, Qt.KeepAspectRatio, Qt.SmoothTransformation)
        self.show_error("Couldn’t attach this image. Try a smaller screenshot.")

    def remove_image(self):
        self.image = None
        self.thumbnail.clear()
        self.attachment.hide()
        self.fit()
        self.field.setFocus()

    def cancel(self):
        if self.open.isChecked():
            if self.history.detail_open():
                self.history.back()
            else:
                self.open.click()
            return
        self.field.clear()
        self.remove_image()
        self.clear_error()
        self.hide()

    def clear_error(self):
        if self.warning.isVisible():
            self.warning.hide()
            self.fit()

    def show_error(self, text):
        self.warning.setText(text)
        self.warning.show()
        self.fit()
        self.field.setFocus()

    def submit(self):
        body = self.field.text()
        if not body.strip() and not self.image:
            self.field.setFocus()
            return
        try:
            self.store.save(body, self.image)
        except ValueError as error:
            self.show_error(str(error))
            return
        except (OSError, sqlite3.Error):
            self.show_error("Couldn’t save locally. Check free space and folder permissions, then press Enter again.")
            return
        self.hide()
        self.field.clear()
        self.remove_image()
        self.warning.hide()
        self.saved.emit()

    def settings(self):
        self.hide()
        self.preferences.emit()

    def toggle_inbox(self, checked):
        if checked:
            if self.history is None:
                self.history = InboxPanel(self)
                self.content.addWidget(self.history)
            screen = self.screen().availableGeometry()
            room = screen.bottom() - self.y() - self.height() - 12
            self.history.setFixedHeight(max(165, min(452, room)))
            self.history.show()
            self.history.load()
            self.history.search.setFocus()
        else:
            self.history.clear()
            self.history.hide()
            self.focus_draft()
        self.fit()

    def received(self, request, result, error):
        if self.history is not None and self.open.isChecked():
            self.history.received(request, result, error)

    def hideEvent(self, event):
        if self.open.isChecked():
            self.open.setChecked(False)
            self.history.clear()
            self.history.hide()
            self.fit()
        super().hideEvent(event)

    def open_notion(self):
        if not self.inbox:
            self.settings()
            return
        self.visit(self.inbox.url)

    def visit(self, url):
        self.hide()
        if not open_link(url):
            self.present()
            self.show_error("Couldn’t open the inbox. Check your default browser.")

    def refresh(self, inbox, connected, count, error):
        changed = (self.inbox, self.connected, self.count) != (inbox, connected, count)
        self.inbox = inbox
        self.connected = connected
        self.count = count
        if changed and self.open.isChecked():
            self.history.reload.start()
        if not connected:
            text = f"{count} local · Connect" if count else "Connect Notion"
        elif error:
            text = f"{count} pending" if count else "Check sync"
        else:
            text = f"{count} pending" if count else ""
        self.status.setText(text)
        self.status.setToolTip(error or "Connection and pending ideas")
        self.status.setVisible(bool(text))


class IdeaList(QListWidget):
    """Keep the checkbox independent of row activation and text selection."""
    tick = pyqtSignal(object)

    def __init__(self):
        super().__init__()
        self.pressed_item = None

    def mousePressEvent(self, event):
        self.pressed_item = None
        item = self.itemAt(event.pos())
        if event.button() == Qt.LeftButton and item and event.x() < 40:
            self.pressed_item = item.data(Qt.UserRole)
            return
        super().mousePressEvent(event)

    def mouseReleaseEvent(self, event):
        if self.pressed_item:
            entry, self.pressed_item = self.pressed_item, None
            item = self.itemAt(event.pos())
            if item and event.x() < 40 and item.data(Qt.UserRole) == entry:
                self.tick.emit(entry)
            return
        super().mouseReleaseEvent(event)

    def keyPressEvent(self, event):
        if event.key() == Qt.Key_Space and self.currentItem():
            if not event.isAutoRepeat():
                self.tick.emit(self.currentItem().data(Qt.UserRole))
            return
        super().keyPressEvent(event)


class IdeaRow(QStyledItemDelegate):
    """Draw the two-line rows without creating a widget for every idea."""

    def __init__(self, parent):
        super().__init__(parent)
        self.photo = icon("screenshot")

    def sizeHint(self, option, index):
        return QSize(160, 58)

    def paint(self, painter, option, index):
        item = index.data(Qt.UserRole)
        rect = option.rect
        painter.save()
        if option.state & QStyle.State_Selected:
            painter.fillRect(rect, QColor("#233b39"))
        elif option.state & QStyle.State_MouseOver:
            painter.fillRect(rect, QColor("#252e39"))
        painter.setPen(QColor("#303742"))
        painter.drawLine(rect.bottomLeft(), rect.bottomRight())
        painter.setRenderHint(QPainter.Antialiasing)
        x, y = rect.left() + 10, rect.center().y() - 8
        mint = QColor("#85e5c1")
        painter.setPen(QPen(mint if item.done else QColor("#8996a6"), 1.5))
        if item.done:
            painter.setBrush(mint)
        painter.drawRoundedRect(x, y, 17, 17, 4, 4)
        if item.done:
            painter.setPen(QPen(QColor("#152b24"), 2))
            painter.drawLine(x + 4, y + 9, x + 7, y + 12)
            painter.drawLine(x + 7, y + 12, x + 13, y + 5)
        painter.setPen(QColor("#edf1f7"))
        title = rect.adjusted(40, 6, -9, -31)
        if item.screenshot:
            self.photo.paint(painter, title.left(), title.top() + 2, 17, 17)
            title.adjust(25, 0, 0, 0)
        text = " ".join(item.body.split())
        painter.drawText(title, Qt.AlignVCenter, painter.fontMetrics().elidedText(text, Qt.ElideRight, title.width()))
        font = painter.font()
        font.setPixelSize(12)
        painter.setFont(font)
        painter.setPen(QColor("#aeb9c7" if item.page and not item.syncing else "#ffda97"))
        painter.drawText(rect.adjusted(40, 30, -9, -6), Qt.AlignVCenter, item.timestamp)
        painter.restore()


class InboxPanel(QStackedWidget):
    def __init__(self, popup):
        super().__init__(popup)
        self.popup = popup
        self.serial = 0
        self.reading = self.previewing = None
        self.remote = []
        self.pending = []
        self.checks = []
        self.has_done = True
        self.cursor = self.selected = None
        self.reload = QTimer(self, singleShot=True, interval=450)
        self.reload.timeout.connect(self.load)

        page = QWidget()
        self.addWidget(page)
        content = QVBoxLayout(page)
        content.setContentsMargins(4, 0, 4, 0)
        content.setSpacing(6)
        tools = QHBoxLayout()
        self.search = QLineEdit()
        self.search.setPlaceholderText("Search loaded ideas")
        self.search.setAccessibleName("Search loaded ideas")
        self.search.textChanged.connect(self.filter_changed)
        self.search.returnPressed.connect(self.show_current)
        tools.addWidget(self.search, 1)
        self.views = QButtonGroup(self)
        self.active = button("Open", self.switch_view, "flat", tip="View open ideas")
        self.done = button("Done", self.switch_view, "flat", tip="View completed ideas")
        for view in (self.active, self.done):
            view.setCheckable(True)
            self.views.addButton(view)
            tools.addWidget(view)
        self.active.setChecked(True)
        self.filter = button(" Screenshots", self.filter_changed, "flat", "screenshot", "Show screenshots only")
        self.filter.setCheckable(True)
        tools.addWidget(self.filter)
        self.refresh = button("Refresh", lambda: self.load(), "flat")
        tools.addWidget(self.refresh)
        content.addLayout(tools)

        self.rows = IdeaList()
        self.rows.tick.connect(self.toggle_done)
        self.rows.setObjectName("history")
        self.rows.setAccessibleName("Inbox")
        self.rows.setUniformItemSizes(True)
        self.rows.setItemDelegate(IdeaRow(self.rows))
        self.rows.setMouseTracking(True)
        self.rows.setCursor(Qt.PointingHandCursor)
        self.rows.setHorizontalScrollBarPolicy(Qt.ScrollBarAlwaysOff)
        self.rows.setVerticalScrollMode(QListWidget.ScrollPerPixel)
        self.rows.itemClicked.connect(self.show_current)
        self.rows.itemActivated.connect(self.show_current)
        content.addWidget(self.rows, 1)
        self.down = QShortcut(QKeySequence(Qt.Key_Down), self.search, activated=self.rows.setFocus,
                              context=Qt.WidgetShortcut)
        self.empty = label("", "hint", True)
        self.empty.setAlignment(Qt.AlignCenter)
        content.addWidget(self.empty, 1)
        content.addWidget(line())
        footer = QHBoxLayout()
        self.notice = label("", "hint", True)
        self.notice.setContentsMargins(8, 0, 2, 0)
        footer.addWidget(self.notice, 1)
        self.more = button("Load more", lambda: self.load(True), "flat")
        footer.addWidget(self.more)
        self.external = button(" Open in Notion", popup.open_notion, "flat", "external", "Open in Notion (Ctrl+O)")
        footer.addWidget(self.external)
        content.addLayout(footer)

        details = QWidget()
        self.addWidget(details)
        stack = QVBoxLayout(details)
        stack.setContentsMargins(4, 0, 4, 0)
        stack.setSpacing(6)
        stack.addWidget(line())
        actions = QHBoxLayout()
        actions.addWidget(button("‹ Inbox", self.back, "flat", tip="Return to inbox (Esc)"))
        actions.addStretch()
        self.mark = button("Mark done", lambda: self.toggle_done(self.selected), "flat")
        actions.addWidget(self.mark)
        self.copy = button("Copy", self.copy_text, "flat")
        actions.addWidget(self.copy)
        self.visit = button(" Open in Notion", lambda: popup.visit(self.selected.url), "flat", "external")
        actions.addWidget(self.visit)
        stack.addLayout(actions)
        self.detail = QScrollArea()
        self.detail.setObjectName("detail")
        self.detail.setWidgetResizable(True)
        self.detail.setHorizontalScrollBarPolicy(Qt.ScrollBarAlwaysOff)
        body = QWidget()
        body.setObjectName("detailBody")
        self.detail.setWidget(body)
        layout = QVBoxLayout(body)
        layout.setContentsMargins(9, 3, 9, 6)
        layout.setSpacing(10)
        self.when = label("", "hint")
        layout.addWidget(self.when)
        self.body = QTextEdit()
        self.body.setObjectName("detailText")
        self.body.setReadOnly(True)
        self.body.setHorizontalScrollBarPolicy(Qt.ScrollBarAlwaysOff)
        self.body.setVerticalScrollBarPolicy(Qt.ScrollBarAlwaysOff)
        self.body.document().setDocumentMargin(0)
        self.body.document().documentLayout().documentSizeChanged.connect(
            lambda size: self.body.setFixedHeight(int(size.height()) + 3))
        layout.addWidget(self.body)
        self.photo = label("", "hint", True)
        self.photo.setAlignment(Qt.AlignCenter)
        layout.addWidget(self.photo)
        layout.addStretch()
        stack.addWidget(self.detail, 1)

    def clear(self):
        self.reading = self.previewing = self.cursor = self.selected = None
        self.reload.stop()
        self.pending.clear()
        self.checks.clear()
        self.remote.clear()
        self.has_done = True
        self.active.setChecked(True)
        self.rows.pressed_item = None
        self.rows.clear()
        self.search.clear()
        self.filter.setChecked(False)
        self.body.clear()
        self.photo.clear()
        self.when.clear()
        self.setCurrentIndex(0)

    def switch_view(self):
        self.cursor = None
        self.rows.setCurrentRow(0)
        self.rows.scrollToTop()
        self.load()

    def filter_changed(self):
        self.render()
        self.rows.setCurrentRow(0)
        self.rows.scrollToTop()

    def toggle_done(self, item):
        if not self.has_done and not item.syncing:
            self.notice.setText("Add a Done checkbox in Notion first.")
            return
        try:
            self.popup.store.check(item, not item.done)
        except (OSError, sqlite3.Error):
            self.notice.setText("Couldn’t save the change. Try again.")
            if self.detail_open():
                self.when.setText(self.notice.text())
            return
        if self.detail_open():
            self.back()
        self.remote = [entry for entry in self.remote if entry.id != item.id]
        self.remote.append(replace(item, done=not item.done, syncing=True))
        self.popup.saved.emit()
        self.load_local()
        self.render()

    def load_local(self):
        try:
            self.pending = self.popup.store.recent()
            self.checks = self.popup.store.checks()
            return True
        except (OSError, sqlite3.Error):
            self.notice.setText("Couldn’t read the local queue.")
            return False

    def load(self, append=False):
        self.reload.stop()
        linked = self.popup.connected
        self.refresh.setVisible(linked)
        self.external.setText(" Open in Notion" if self.popup.inbox else "Connect Notion")
        if not self.load_local():
            return
        if not linked:
            self.remote.clear()
            self.cursor = self.reading = None
            self.notice.setText("On this device")
        else:
            self.append = append
            self.serial += 1
            self.reading = self.serial
            self.notice.setText("Checking Notion…")
            self.popup.read.emit(self.reading, (self.cursor if append else None, self.done.isChecked()))
        self.render()

    def received(self, request, result, error):
        if request == self.previewing:
            self.previewing = None
            self.show_image(result, error)
        elif request == self.reading:
            self.reading = None
            if result is not None:
                self.has_done = result.has_done
                view = self.done.isChecked()
                if not self.append:
                    self.remote = [item for item in self.remote if item.done != view]
                self.remote.extend(result.items)
                self.cursor = result.cursor
            self.notice.setText(error or ("Newest first" if self.has_done else "Add a Done checkbox in Notion to tick ideas."))
            if self.load_local():
                blocked = next((c.error for c in self.checks if c.due < 0), None)
                if blocked:
                    self.notice.setText(blocked)
            self.render()

    def render(self):
        query = self.search.text()
        shots = self.filter.isChecked()
        done = self.done.isChecked()
        items = recent.merge(self.pending, self.remote, query, shots, self.checks, done)
        current = self.rows.currentRow()
        scroll = self.rows.verticalScrollBar().value()
        self.rows.setUpdatesEnabled(False)
        self.rows.clear()
        for entry in items:
            row = QListWidgetItem()
            row.setData(Qt.UserRole, entry)
            row.setData(Qt.CheckStateRole, Qt.Checked if entry.done else Qt.Unchecked)
            row.setData(Qt.AccessibleTextRole, entry.body + " " + entry.timestamp)
            row.setToolTip("Space to reopen" if entry.done else "Space to mark done")
            self.rows.addItem(row)
        self.rows.setCurrentRow(min(max(current, 0), len(items) - 1))
        self.rows.verticalScrollBar().setValue(scroll)
        self.rows.setUpdatesEnabled(True)
        self.rows.setVisible(bool(items))
        self.empty.setVisible(not items)
        self.empty.setText("" if self.reading else "No matching ideas" if query.strip()
                           else "No screenshots here yet" if shots else "No completed ideas yet" if done
                           else "No ideas here yet")
        self.more.setVisible(bool(self.cursor))
        self.more.setEnabled(self.reading is None)
        self.refresh.setEnabled(self.reading is None)

    def detail_open(self):
        return self.currentIndex() == 1

    def show_current(self):
        row = self.rows.currentItem()
        if row is None or self.detail_open():
            return
        self.selected = item = row.data(Qt.UserRole)
        self.copy.setText("Copy")
        self.mark.setText("Reopen" if item.done else "Mark done")
        self.visit.setVisible(bool(item.page))
        self.when.setText(item.timestamp)
        self.body.setPlainText(item.body)
        self.photo.clear()
        self.photo.setFixedHeight(40)
        self.photo.setVisible(item.screenshot)
        self.setCurrentIndex(1)
        self.detail.verticalScrollBar().setValue(0)
        self.detail.setFocus()
        if item.screenshot:
            self.photo.setText("Loading screenshot…")
            self.serial += 1
            self.previewing = self.serial
            if item.page:
                self.popup.read.emit(self.previewing, item)
            else:
                try:
                    local = self.popup.store.attachment(item.id)
                except (OSError, sqlite3.Error):
                    local = None
                self.show_image(local[0] if local else None, "Refresh the inbox to reload this screenshot.")

    def show_image(self, data, error):
        if data:
            buf = QBuffer()
            buf.setData(data)
            buf.open(QIODevice.ReadOnly)
            reader = QImageReader(buf, b"jpeg")
            size = reader.size()
            if 0 < size.width() <= 3072 and 0 < size.height() <= 3072:
                size.scale(min(size.width(), self.width() - 56), 1090, Qt.KeepAspectRatio)
                reader.setScaledSize(size)
                image = reader.read()
                if not image.isNull():
                    self.photo.setFixedHeight(image.height())
                    self.photo.setPixmap(QPixmap.fromImage(image))
                    return
        self.photo.setText(error or "Preview unavailable. Open the idea in Notion.")

    def copy_text(self):
        QApplication.clipboard().setText(self.selected.body)
        self.copy.setText("Copied")

    def back(self):
        self.previewing = self.selected = None
        self.photo.clear()
        self.body.clear()
        self.setCurrentIndex(0)
        self.rows.setFocus()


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
        self.description = label("Create an connection with read, insert and update access. "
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
                                 if connected else "Give a Notion connection read, insert and update access to your "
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
            ids = {note.id for note in items}
            items.extend(change for change in self.store.checks() if change.id not in ids)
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
            action = ("Mark done" if note.done else "Reopen") if hasattr(note, "done") else stamp
            row = QListWidgetItem(action + "    " + note.body)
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
