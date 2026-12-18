import os
from pathlib import Path
import sqlite3
import tempfile
import unittest
from unittest.mock import patch

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
from PyQt5.QtCore import Qt
from PyQt5.QtTest import QTest
from PyQt5.QtWidgets import QApplication
from quickjot.notion import Inbox
from quickjot.outbox import Outbox
from quickjot.ui import Popup, Settings, STYLE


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
            self.popup.open.click()
            browser.assert_called_once_with("https://www.notion.so/" + "1" * 32)
        self.assertFalse(self.popup.isVisible())
        self.assertEqual(self.store.count(), 0)
        self.popup.present()
        self.assertEqual(self.popup.field.text(), "Draft")
        QTest.keyClick(self.popup.field, Qt.Key_Escape)
        self.assertFalse(self.popup.isVisible())
        self.assertEqual(self.popup.field.text(), "")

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
