import os
from datetime import datetime
from pathlib import Path
import sqlite3
import tempfile
import unittest
from unittest.mock import patch

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
from PyQt5.QtCore import QBuffer, QIODevice, QPoint, Qt
from PyQt5.QtGui import QImage
from PyQt5.QtTest import QTest
from PyQt5.QtWidgets import QApplication
from quickjot.notion import Inbox
from quickjot.outbox import Outbox
from quickjot.recent import Batch, Entry
from quickjot.ui import Popup, Settings, STYLE


PAGE = "9c9374fd-a294-41d7-bc18-1f848b84c82e"


class PopupTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.app = QApplication.instance() or QApplication(["test"])
        cls.app.setStyleSheet(STYLE)

    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.store = Outbox(Path(temp.name))
        self.popup = Popup(self.store)
        self.addCleanup(self.popup.close)
        self.popup.present()
        QApplication.processEvents()

    def test_paste_screenshot(self):
        image = QImage(4000, 800, QImage.Format_RGB32)
        image.fill(Qt.blue)
        QApplication.clipboard().setImage(image)
        QTest.keyClick(self.popup.field, Qt.Key_V, Qt.ControlModifier)
        self.assertTrue(self.popup.attachment.isVisible())
        self.assertFalse(self.store.count())
        self.popup.remove.click()
        self.assertIsNone(self.popup.image)
        QTest.keyClick(self.popup.field, Qt.Key_V, Qt.ControlModifier)
        QTest.keyClick(self.popup.field, Qt.Key_Return)
        self.assertIsNone(self.popup.image)
        note, = self.store.recent()
        self.assertTrue(note.screenshot)
        self.assertEqual(note.body, "Screenshot")
        data, upload = self.store.attachment(note.id)
        self.assertEqual(QImage.fromData(data).width(), 3072)
        self.assertIsNone(upload)

    def test_text_paste_and_cancel_image(self):
        QApplication.clipboard().setText("Caption")
        QTest.keyClick(self.popup.field, Qt.Key_V, Qt.ControlModifier)
        image = QImage(100, 100, QImage.Format_RGB32)
        image.fill(Qt.red)
        QApplication.clipboard().setImage(image)
        QTest.keyClick(self.popup.field, Qt.Key_V, Qt.ControlModifier)
        self.assertEqual(self.popup.field.text(), "Caption")
        self.popup.cancel()
        self.assertIsNone(self.popup.image)
        self.assertFalse(self.store.count())

    def test_capture_and_empty(self):
        self.assertTrue(self.popup.field.hasFocus())
        QTest.keyClick(self.popup.field, Qt.Key_Return)
        self.assertTrue(self.popup.isVisible())
        self.popup.field.setText("Blossom calendar")
        QTest.keyClick(self.popup.field, Qt.Key_Return)
        self.assertFalse(self.popup.isVisible())
        self.assertEqual(self.store.pending()[0].body, "Blossom calendar")
        self.assertEqual(self.popup.field.text(), "")

    def test_local_write_failure_preserves_text_and_allows_retry(self):
        self.popup.field.setText("This text should survive")
        with patch.object(self.store, "save", side_effect=sqlite3.OperationalError("disk full")):
            QTest.keyClick(self.popup.field, Qt.Key_Return)
        self.assertTrue(self.popup.isVisible())
        self.assertTrue(self.popup.warning.isVisible())
        self.assertEqual(self.popup.field.text(), "This text should survive")
        self.assertEqual(self.store.count(), 0)
        self.popup.send.click()
        self.assertFalse(self.popup.isVisible())
        self.assertEqual(self.store.count(), 1)

    def test_open_hides_first_and_preserves_draft(self):
        self.popup.inbox = Inbox("1" * 32, "2" * 32)
        self.popup.field.setText("Draft")
        with patch("quickjot.ui.open_link", side_effect=lambda url: not self.popup.isVisible()) as browser:
            QTest.keyClick(self.popup.field, Qt.Key_O, Qt.ControlModifier)
            browser.assert_called_once_with("https://www.notion.so/" + "1" * 32)
        self.assertFalse(self.popup.isVisible())
        self.assertEqual(self.store.count(), 0)
        self.popup.present()
        self.assertEqual(self.popup.field.text(), "Draft")
        QTest.keyClick(self.popup.field, Qt.Key_Escape)
        self.assertFalse(self.popup.isVisible())
        self.assertEqual(self.popup.field.text(), "")

    def test_browser_opens_only_on_request_and_keeps_draft(self):
        requests = []
        self.popup.read.connect(lambda *args: requests.append(args))
        self.popup.refresh(Inbox("1" * 32, "2" * 32), True, 0, "")
        original = self.popup.height()
        self.popup.field.setText("Finish this thought")
        self.assertEqual(requests, [])
        QTest.keyClick(self.popup.field, Qt.Key_I, Qt.ControlModifier)
        panel = self.popup.history
        self.assertEqual(requests[-1][1], (None, False))
        self.assertTrue(panel.search.hasFocus())
        item = Entry("id", "The <sky> & sea", datetime.now().astimezone(), PAGE)
        self.popup.received(requests[-1][0], Batch([item], "next"), "")
        panel.more.click()
        self.assertEqual(requests[-1][1], ("next", False))
        self.popup.received(requests[-1][0], Batch([item]), "")
        self.assertEqual(panel.rows.count(), 1)
        panel.search.setText("SKY")
        QTest.keyClick(panel.search, Qt.Key_Return)
        self.assertTrue(panel.detail_open())
        self.assertEqual(panel.body.toPlainText(), item.body)
        panel.copy.click()
        self.assertEqual(self.app.clipboard().text(), item.body)
        QTest.keyClick(panel.detail, Qt.Key_Escape)
        self.assertFalse(panel.detail_open())
        self.assertEqual(panel.search.text(), "SKY")
        QTest.keyClick(panel.rows, Qt.Key_Escape)
        QApplication.processEvents()
        self.assertEqual(self.popup.height(), original)
        self.assertTrue(self.popup.field.hasFocus())
        self.assertEqual(self.popup.field.text(), "Finish this thought")
        QTest.keyClicks(self.popup.field, " later")
        self.assertEqual(self.popup.field.text(), "Finish this thought later")
        self.assertEqual(self.store.count(), 0)

    def test_full_length_unbroken_idea_wraps_inside_details(self):
        body = "x" * 20_000
        self.store.save(body)
        self.popup.open.click()
        panel = self.popup.history
        panel.show_current()
        QApplication.processEvents()
        self.assertEqual(panel.body.toPlainText(), body)
        self.assertLessEqual(panel.detail.widget().width(), panel.detail.viewport().width())

    def test_checkbox_and_space_reopen_without_changing_the_draft(self):
        self.store.save("Recall the stars")
        self.popup.field.setText("Keep typing")
        self.popup.open.click()
        panel = self.popup.history
        QApplication.processEvents()
        self.assertEqual(panel.rows.count(), 1)
        QTest.mouseClick(panel.rows.viewport(), Qt.LeftButton, pos=QPoint(18, 28))
        self.assertFalse(panel.detail_open())
        self.assertEqual(panel.rows.count(), 0)
        self.assertTrue(self.store.checks()[0].done)
        panel.done.click()
        self.assertEqual(panel.rows.count(), 1)
        panel.rows.setFocus()
        QTest.keyClick(panel.rows, Qt.Key_Space)
        self.assertEqual(panel.rows.count(), 0)
        panel.active.click()
        self.assertEqual(panel.rows.count(), 1)
        self.assertEqual(self.popup.field.text(), "Keep typing")
        with patch.object(self.store, "check", side_effect=sqlite3.OperationalError("disk full")):
            QTest.keyClick(panel.rows, Qt.Key_Space)
        self.assertEqual(panel.rows.count(), 1)
        self.assertIn("save the change", panel.notice.text())
        panel.done.click()
        self.popup.hide()
        self.popup.present()
        self.popup.open.click()
        self.assertFalse(panel.done.isChecked())
        self.assertEqual(panel.rows.count(), 1)

    def test_ignore_old_results_and_expire_previews_on_close(self):
        requests = []
        self.popup.read.connect(lambda *args: requests.append(args))
        self.popup.refresh(Inbox("1" * 32, "2" * 32), True, 0, "")
        self.popup.open.click()
        panel = self.popup.history
        first = requests[-1][0]
        panel.done.click()
        self.assertEqual(requests[-1][1], (None, True))
        panel.active.click()
        item = Entry("id", "The sky", datetime.now().astimezone(), PAGE, True)
        self.popup.received(first, Batch([item]), "")
        self.assertEqual(panel.rows.count(), 0)
        self.popup.received(requests[-1][0], Batch([item]), "")
        panel.filter.click()
        panel.show_current()
        self.assertEqual(requests[-1][1], item)
        data = QBuffer()
        data.open(QIODevice.WriteOnly)
        photo = QImage(430, 915, QImage.Format_RGB32)
        photo.fill(Qt.green)
        self.assertTrue(photo.save(data, "JPEG"))
        self.popup.received(requests[-1][0], bytes(data.data()), "")
        QApplication.processEvents()
        self.assertFalse(panel.photo.pixmap().isNull())
        self.assertGreater(panel.photo.height(), 400)
        panel.back()
        panel.show_current()
        late = requests[-1][0]
        self.popup.hide()
        self.popup.present()
        self.popup.open.click()
        self.popup.received(late, bytes(data.data()), "")
        self.assertFalse(panel.detail_open())
        self.assertIsNone(panel.photo.pixmap())
        self.assertEqual(panel.rows.count(), 0)
        self.assertFalse(panel.filter.isChecked())

    def test_mark_done_in_detail_and_visit_selected_page(self):
        received = []
        self.popup.read.connect(lambda *args: received.append(args))
        self.popup.refresh(Inbox("1" * 32, "2" * 32), True, 0, "")
        self.popup.field.setText("Unfinished")
        self.popup.open.click()
        panel = self.popup.history
        item = Entry("id", "The sky", datetime.now().astimezone(), PAGE)
        self.popup.received(received[-1][0], Batch([item]), "")
        panel.show_current()
        panel.mark.click()
        self.assertFalse(panel.detail_open())
        self.assertEqual(panel.rows.count(), 0)
        panel.done.click()
        panel.show_current()
        with patch("quickjot.ui.open_link", side_effect=lambda url: not self.popup.isVisible()) as browser:
            panel.visit.click()
            browser.assert_called_once_with(item.url)
        self.assertFalse(self.popup.isVisible())
        self.assertEqual(self.popup.field.text(), "Unfinished")

    def test_connection_failure_keeps_the_edited_link(self):
        settings = Settings(self.store, "Super + Space")
        self.addCleanup(settings.close)
        inbox = Inbox("1" * 32, "2" * 32)
        settings.refresh("ready", inbox, False, 0, "")
        settings.link.selectAll()
        QTest.keyClicks(settings.link, "replacement")
        settings.refresh("failed", inbox, False, 0, "Check network")
        self.assertEqual(settings.link.text(), "replacement")
        settings.refresh("connected", inbox, True, 0, "")
        self.assertEqual(settings.link.text(), inbox.url)
