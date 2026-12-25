from contextlib import closing
from datetime import datetime
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import socket
import sqlite3
import tempfile
import threading
import time
import unittest
from pathlib import Path
from unittest.mock import patch

from quickjot.notion import Inbox, Notion, Problem, database_id, deliver, exact_time, rich_text, CONFIRM
from quickjot.outbox import Outbox
from quickjot.recent import Entry, merge
from quickjot.sync import Sync, connect
from quickjot.vault import VaultError


PAGE = "196fcf7b-f8b4-4cc1-aba8-cc9c4b261070"
INBOX = Inbox("454fe084-3988-42e9-ac1a-434d11a9e76a", "9cb4d76f-e239-4044-bbce-8cfa6fcf5879")
SOURCE = {"id": INBOX.source, "parent": {"database_id": INBOX.database}, "properties": {
    "Idea": {"type": "title"}, "Capture ID": {"type": "rich_text"}, "Captured": {"type": "date"},
    "Captured UTC": {"type": "rich_text"}}}


class FakeVault:
    value = "local-test-value"

    def token(self, source, value=None):
        if value is not None:
            self.value = value
        return self.value


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def reply(self, data, code=200, **headers):
        self.send_response(code)
        for key, value in headers.items():
            self.send_header(key, value)
        self.end_headers()
        self.wfile.write(json.dumps(data).encode())

    def do_GET(self):
        if self.path == "/databases/" + INBOX.database:
            self.reply({"data_sources": [{"id": INBOX.source}]})
        elif self.path == "/data_sources/" + INBOX.source:
            self.reply(SOURCE)
        else:
            self.reply({}, 404)

    def do_PATCH(self):
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        if self.headers["Authorization"] != "Bearer local-test-value" or self.path != "/pages/" + PAGE:
            return self.reply({}, 401)
        if self.server.mode == "read_only":
            return self.reply({}, 403)
        done = body["properties"]["Done"]["checkbox"]
        if not isinstance(done, bool) or body != {"properties": {"Done": {"checkbox": done}}}:
            return self.reply({}, 400)
        self.server.patches.append(done)
        if self.server.mode == "lost_response":
            self.connection.shutdown(socket.SHUT_RDWR)
            return
        if self.server.mode == "slow":
            self.server.arrived.set()
            self.server.release.wait(6)
        self.reply({"object": "page", "id": PAGE, **body})

    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        server = self.server
        server.log.append((self.path, body))
        if self.headers["Authorization"] != "Bearer local-test-value":
            return self.reply({}, 401)
        if self.path == "/search":
            return self.reply({"results": server.sources, "has_more": False})
        if self.path == "/data_sources/" + INBOX.source + "/query":
            if server.mode == "query_failure":
                return self.reply({}, 503)
            if server.mode == "replica_lag":
                server.mode = ""
                return self.reply({"results": []})
            if server.mode == "malformed":
                return self.reply({"results": [None]})
            key = body["filter"]["rich_text"]["equals"]
            return self.reply({"results": [{"id": PAGE}] if key in server.pages else []})
        if self.path != "/pages":
            return self.reply({}, 404)
        if server.mode == "rate_limit":
            return self.reply({}, 429, **{"Retry-After": "61"})
        if server.mode == "saved_timeout":
            return self.reply({"additional_data": {"committed_resource_id": "committed"}}, 503)
        if server.mode == "redirect":
            return self.reply({}, 307, Location="/unexpected")
        key = body["properties"]["Capture ID"]["rich_text"][0]["text"]["content"]
        server.pages[key] = body
        if server.mode == "lost_response":
            self.connection.shutdown(socket.SHUT_RDWR)
            return
        if server.mode == "slow":
            server.arrived.set()
            server.release.wait(6)
        self.reply({"object": "page", "id": PAGE})


class SyncTests(unittest.TestCase):
    def test_resume_screenshot_after_lost_upload_reply(self):
        note = self.store.save("Caption", b"image-data")
        client = Notion("test")
        slot = {"id": INBOX.source, "status": "uploaded"}
        with patch.object(client, "request", side_effect=[
            {"id": INBOX.source}, Problem("Lost reply"), {"results": []}, {"results": []},
            slot, {"object": "page", "id": PAGE}
        ]) as request:
            with self.assertRaises(Problem):
                deliver(self.store, client, INBOX, note)
            reopened = Outbox(self.root)
            self.assertEqual(reopened.attachment(note.id), (b"image-data", INBOX.source))
            self.assertIn(b"image-data", request.call_args.args[1])
            deliver(reopened, client, INBOX, reopened.pending()[0])
            self.assertEqual(request.call_args_list[-2].args, ("/file_uploads/" + INBOX.source,))
            page = request.call_args.args[1]
            self.assertEqual(page["icon"]["emoji"], "📸")
            self.assertEqual(page["children"][0]["image"]["file_upload"]["id"], INBOX.source)
            self.assertIsNone(reopened.attachment(note.id))


    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.store = Outbox(self.root)
        INBOX.save(self.store)
        self.vault = FakeVault()
        self.client = Notion(self.vault.value)
        self.server = server = ThreadingHTTPServer(("127.0.0.1", 0), Handler, bind_and_activate=False)
        server.server_bind()  # Refuse connections until the test explicitly enables the network.
        self.addCleanup(server.server_close)
        server.patches = []
        server.pages, server.log, server.sources, server.mode = {}, [], [SOURCE], ""
        server.arrived, server.release = threading.Event(), threading.Event()
        url = "http://127.0.0.1:" + str(server.server_address[1])
        api = patch("quickjot.notion.API", url)
        api.start()
        self.addCleanup(api.stop)
        self.worker = None
        self.addCleanup(self.stop)

    def online(self):
        self.server.server_activate()
        thread = threading.Thread(target=self.server.serve_forever, args=(0.03,), daemon=True)
        thread.start()
        self.addCleanup(self.server.shutdown)

    def start(self):
        self.worker = Sync(Outbox(self.root), self.vault, lambda *_: None)
        self.worker.start()

    def stop(self):
        self.server.release.set()
        if self.worker:
            self.worker.wake("stop")
            self.worker.join(3)
            self.assertFalse(self.worker.is_alive())
            self.worker = None

    def until(self, test, seconds=9):
        deadline = time.monotonic() + seconds
        while not test():
            if time.monotonic() > deadline:
                self.fail("Timed out awaiting background sync")
            time.sleep(.025)

    def test_offline_capture_ticked_before_create_survives_restart(self):
        original = self.store.save("Borrow binoculars")
        self.store.check(merge([original], [])[0], True)
        self.assertEqual(self.store.count(), 1)
        self.start()
        self.until(lambda: self.store.pending()[0].error)
        self.stop()
        restored = Outbox(self.root)
        self.assertEqual(merge(restored.recent(), [], checks=restored.checks()), [])
        self.assertEqual(merge(restored.recent(), [], checks=restored.checks(), done=True)[0].body, original.body)
        self.online()
        self.start()
        self.worker.wake("online")
        self.until(lambda: not self.store.count())
        self.assertEqual(len(self.server.pages), 1)
        self.assertEqual(self.server.patches, [True])
        self.assertEqual(self.server.pages[original.id]["properties"]["Captured"]["date"]["start"], original.captured)

    def test_checkbox_drop_reply_and_restart_assigns_same_value(self):
        self.online()
        self.server.mode = "lost_response"
        self.store.check(Entry("idea", "Night sky", datetime.now().astimezone(), PAGE), True)
        self.start()
        self.until(lambda: self.store.checks()[0].attempts)
        self.stop()
        self.server.mode = ""
        self.start()
        self.worker.wake("online")
        self.until(lambda: self.store.count() == 0)
        self.assertEqual(self.server.patches, [True, True])
        self.assertFalse(self.server.pages)

    def test_tap_while_update_is_in_flight_keeps_latest_choice(self):
        self.online()
        entry = Entry("idea", "Night sky", datetime.now().astimezone(), PAGE)
        self.store.check(entry, True)
        self.server.mode = "slow"
        self.start()
        self.assertTrue(self.server.arrived.wait(3))
        first = self.store.checks()[0]
        self.store.check(entry, False)
        self.store.defer_check(first, "stale response", -1)
        self.assertFalse(self.store.checks()[0].error)
        self.server.release.set()
        self.until(lambda: self.store.count() == 0)
        self.assertEqual(self.server.patches, [True, False])

    def test_rejected_tick_does_not_prevent_captures_and_retry_resumes(self):
        self.online()
        self.server.mode = "read_only"
        self.store.check(Entry("idea", "Night sky", datetime.now().astimezone(), PAGE), True)
        self.start()
        self.until(lambda: self.store.checks()[0].due < 0)
        self.assertIn("Update content", self.store.checks()[0].error)
        note = self.store.save("Send me next")
        self.worker.wake()
        self.until(lambda: not self.store.pending())
        self.assertIn(note.id, self.server.pages)
        self.assertEqual(self.store.count(), 1)
        self.server.mode = ""
        self.worker.wake("retry")
        self.until(lambda: self.store.count() == 0)
        self.assertEqual(self.server.patches, [True])

    def test_offline_read_does_not_pause_capture_or_reveal_secret(self):
        worker = Sync(self.store, self.vault, lambda *_: None)
        worker.reload()
        answers = []
        worker.step("read", (11, (None, False), lambda *args: answers.append(args)))
        self.assertEqual(answers[0][:2], (11, None))
        self.assertNotIn(self.vault.value, answers[0][2])
        self.assertFalse(worker.paused)
        self.online()
        note = self.store.save("Still working")
        worker.step("wake", ())
        self.assertIn(note.id, self.server.pages)

    def test_offline_restart_auto_reconnect_preserves_timestamp(self):
        note = self.store.save("Idea → make a pocket herb garden 🌿")
        self.assertIsNotNone(datetime.fromisoformat(note.captured).utcoffset())
        self.start()
        self.until(lambda: self.store.pending()[0].error)
        self.stop()
        self.assertEqual(Outbox(self.root).pending()[0].body, note.body)
        self.online()
        self.start()  # No retry button and no simulated online signal.
        self.until(lambda: self.store.count() == 0)
        self.assertEqual(len(self.server.pages), 1)
        page = self.server.pages[note.id]
        self.assertEqual(page["parent"]["data_source_id"], INBOX.source)
        self.assertEqual(page["properties"]["Captured"]["date"]["start"], note.captured)
        self.assertEqual(page["properties"]["Captured UTC"]["rich_text"][0]["text"]["content"],
                         exact_time(note.captured))
        self.assertEqual(page["properties"]["Idea"]["title"][0]["text"]["content"], note.body)

    def test_server_saves_but_response_is_lost(self):
        self.online()
        self.server.mode = "lost_response"
        note = self.store.save("A response might never arrive")
        with self.assertRaises(Problem):
            deliver(self.store, self.client, INBOX, note)
        self.assertIn(note.id, self.server.pages)
        self.server.mode = ""
        restarted = Outbox(self.root)
        deliver(restarted, self.client, INBOX, restarted.pending()[0])
        self.assertEqual(restarted.count(), 0)
        self.assertEqual([p for p, _ in self.server.log].count("/pages"), 1)

    def test_crash_after_commit_before_local_ack(self):
        self.online()
        note = self.store.save("One")
        self.store.begin_attempt(note)
        self.client.create(INBOX, note)
        restarted = Outbox(self.root)
        deliver(restarted, self.client, INBOX, restarted.pending()[0])
        self.assertEqual([p for p, _ in self.server.log].count("/pages"), 1)
        self.assertFalse(restarted.pending())

    def test_ambiguous_write_with_initially_stale_query(self):
        self.online()
        self.server.mode = "lost_response"
        note = self.store.save("Read replica lag")
        with self.assertRaises(Problem):
            deliver(self.store, self.client, INBOX, note)
        self.server.mode = "replica_lag"
        deliver(self.store, self.client, INBOX, self.store.pending()[0])
        self.assertEqual(self.store.count(), 0)
        self.assertEqual([p for p, _ in self.server.log].count("/pages"), 1)

    def test_malformed_query_never_creates_page(self):
        self.online()
        self.server.mode = "malformed"
        self.store.begin_attempt(self.store.save("Uncertain"))
        with self.assertRaises(Problem):
            deliver(self.store, self.client, INBOX, self.store.pending()[0])
        self.assertFalse(self.server.pages)
        self.assertEqual(self.store.count(), 1)

    def test_never_post_when_retry_query_failed(self):
        self.online()
        self.server.mode = "query_failure"
        note = self.store.save("Uncertain")
        self.store.begin_attempt(note)
        with self.assertRaises(Problem):
            deliver(self.store, self.client, INBOX, self.store.pending()[0])
        self.assertFalse(self.server.pages)
        self.assertEqual(self.store.count(), 1)

    def test_saved_503_cannot_repost_even_before_indexed(self):
        self.online()
        self.server.mode = "saved_timeout"
        note = self.store.save("Eventually consistent")
        for _ in range(2):
            with self.assertRaises(Problem):
                deliver(self.store, self.client, INBOX, self.store.pending()[0])
            self.assertEqual(self.store.pending()[0].error, CONFIRM)
        self.server.pages[note.id] = {}
        deliver(self.store, self.client, INBOX, self.store.pending()[0])
        self.assertEqual(self.store.count(), 0)
        self.assertEqual([p for p, _ in self.server.log].count("/pages"), 1)

    def test_rate_limit_survives_restart_and_manual_retry(self):
        self.online()
        self.server.mode = "rate_limit"
        self.store.save("Retry later")
        worker = Sync(self.store, self.vault, lambda *_: None)
        with self.assertRaises(Problem):
            worker.step("start", ())
        restarted = Sync(Outbox(self.root), self.vault, lambda *_: None)
        self.assertGreater(restarted.step("retry", ()), 59)
        self.assertEqual(len(self.server.log), 1)

    def test_invalid_token_pauses_and_reconnect_resumes(self):
        self.online()
        self.vault.value = "wrong-token"
        self.store.save("Should stay on disk")
        self.start()
        self.until(lambda: self.worker.paused)
        self.assertEqual(self.store.count(), 1)
        self.worker.wake("connect", "local-test-value", INBOX.url)
        self.until(lambda: self.store.count() == 0)
        self.assertEqual(len(self.server.pages), 1)

    def test_locked_keyring_reloads_on_next_wake(self):
        self.online()
        self.store.save("Captured at login")
        worker = Sync(self.store, self.vault, lambda *_: None)
        with patch.object(self.vault, "token", side_effect=VaultError("Locked")):
            with self.assertRaises(VaultError):
                worker.step("start", ())
        self.assertEqual(self.store.count(), 1)
        worker.step("online", ())
        self.assertEqual(len(self.server.pages), 1)
        self.assertEqual(self.store.count(), 0)

    def test_paused_worker_updates_the_queue_without_uploading(self):
        states = []
        worker = Sync(self.store, self.vault, lambda *args: states.append(args))
        worker.reload()
        worker.paused = "Access revoked"
        self.store.save("Capture while paused")
        self.assertIsNone(worker.step("wake", ()))
        self.assertEqual(states[-1], ("error", INBOX, True, "Access revoked"))
        self.assertEqual(self.store.pending(1)[0].attempts, 0)

    def test_ui_writes_independent_of_hung_request_and_identical_ideas(self):
        self.online()
        self.server.mode = "slow"
        a = self.store.save("Same idea")
        self.start()
        self.assertTrue(self.server.arrived.wait(3))
        b = self.store.save("Same idea")
        self.assertEqual(self.store.count(), 2)
        self.assertNotEqual(a.id, b.id)
        self.server.release.set()
        self.until(lambda: self.store.count() == 0)
        self.assertEqual(set(self.server.pages), {a.id, b.id})

    def test_discovery_rejects_ambiguous_database_and_unexpected_schema(self):
        self.online()
        self.assertEqual(connect(self.store, self.vault, self.vault.value, "")[0], INBOX)
        self.server.sources = [SOURCE, SOURCE]
        with self.assertRaises(Problem):
            self.client.resolve("")
        self.server.sources = [{"properties": {}}]
        with self.assertRaises(Problem):
            self.client.resolve("")

    def test_redirect_is_never_followed(self):
        self.online()
        self.server.mode = "redirect"
        note = self.store.save("Private")
        with self.assertRaises(Problem):
            deliver(self.store, self.client, INBOX, note)
        self.assertEqual(len(self.server.log), 1)
        self.assertEqual(self.store.count(), 1)

    def test_data_validation(self):
        self.assertEqual(exact_time("2026-03-12T00:01:09.000+01:00"), "2026-03-11T23:01:09.000Z")
        self.assertEqual(exact_time("2026-03-12T00:01:09.007-04:00"), "2026-03-12T04:01:09.007Z")
        self.assertEqual(database_id(INBOX.url + "?v=" + INBOX.source), INBOX.database)
        self.assertEqual(database_id("https://app.notion.com/p/" + INBOX.database), INBOX.database)
        for body in ("", "   \t\n", "x" * 20001):
            with self.assertRaises(ValueError):
                self.store.save(body)
        text = "🌿" * 1999 + "中"
        pieces = [obj["text"]["content"] for obj in rich_text(text)]
        self.assertEqual("".join(pieces), text)
        self.assertTrue(all(len(piece.encode("utf-16-le")) <= 4000 for piece in pieces))

    def test_wal_commit_survives_immediate_process_exit(self):
        import subprocess
        import sys
        subprocess.run([sys.executable, "-c", "from quickjot.outbox import Outbox; import sys, os; "
                        "from pathlib import Path; Outbox(Path(sys.argv[1])).save('persist'); os._exit(0)",
                        str(self.root)], check=True)
        self.assertEqual(Outbox(self.root).pending()[0].body, "persist")
        with closing(sqlite3.connect(self.store.path)) as db:
            self.assertEqual(db.execute("PRAGMA integrity_check").fetchone()[0], "ok")


if __name__ == "__main__":
    unittest.main()
