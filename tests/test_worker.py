from contextlib import closing
from datetime import datetime, timedelta, timezone
import io
from http.server import ThreadingHTTPServer
import os
from pathlib import Path
import select
import subprocess
import sys
import tempfile
import threading
import time
import unittest
from unittest.mock import Mock, patch

import test_sync as fake
from quickjot.notion import Problem
from quickjot.outbox import Outbox
from quickjot.recent import Batch, Entry

try:
    from quickjot import worker
except ImportError:  # Windows has no fcntl and no native client.
    worker = None

DESKTOP = str(Path(__file__).resolve().parents[1] / "desktop")
RUN = """
import sys
sys.path[:0] = sys.argv[1:3]
from quickjot import notion, worker
from test_sync import FakeVault
notion.API = sys.argv[3]
worker.Vault = lambda directory: FakeVault()
worker.main()
"""


def frame(kind, *parts):
    data = kind + b"".join(worker.text(part) if isinstance(part, str) else part for part in parts)
    return len(data).to_bytes(4, "little") + data


def states(data):
    """The state, URL, connection and error of every state event."""
    source, found = io.BytesIO(data), []
    while size := source.read(4):
        fields = worker.Fields(source.read(int.from_bytes(size, "little")))
        if fields.take("c") == b"s":
            found.append((fields.text(), fields.text(), fields.take("?"), fields.text()))
    return found


@unittest.skipUnless(worker, "Linux only")
class WorkerTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name) / "quickjot"
        self.store = Outbox(self.root)
        fake.INBOX.save(self.store)
        self.server = server = ThreadingHTTPServer(("127.0.0.1", 0), fake.Handler)
        server.pages, server.log, server.patches, server.sources, server.mode = {}, [], [], [fake.SOURCE], ""
        server.arrived, server.release = threading.Event(), threading.Event()
        threading.Thread(target=server.serve_forever, args=(0.03,), daemon=True).start()
        self.addCleanup(server.server_close)
        self.addCleanup(server.shutdown)
        self.addCleanup(server.release.set)

    def start(self):
        process = subprocess.Popen(
            [sys.executable, "-c", RUN, DESKTOP, str(Path(__file__).parent), "http://127.0.0.1:%d" % self.server.server_address[1]],
            stdin=subprocess.PIPE, stdout=subprocess.PIPE, bufsize=0, env={**os.environ, "XDG_DATA_HOME": str(self.root.parent)})
        self.addCleanup(process.stdout.close)
        self.addCleanup(process.wait)
        self.addCleanup(process.kill)
        self.addCleanup(process.stdin.close)
        return process

    def until(self, test, seconds=9):
        deadline = time.monotonic() + seconds
        while not test():
            self.assertLess(time.monotonic(), deadline, "Timed out")
            time.sleep(.02)

    def on_disk(self, text):
        # In a process of its own: closing the files here would drop the locks SQLite holds on them.
        return subprocess.run(["grep", "-rl", text, "."], cwd=self.root, capture_output=True, text=True).stdout.split()

    def test_delivered_text_leaves_the_disk_while_the_client_stays_open(self):
        with closing(self.store.connect()) as client:
            client.execute("SELECT count(*) FROM notes").fetchone()
            note = self.store.save("Plant the marigolds")
            self.store.check(Entry("other", "Water the ferns", datetime.now().astimezone(), fake.PAGE), True)
            self.assertIn("./outbox.sqlite3-wal", self.on_disk("marigolds"))
            process = self.start()
            self.until(lambda: not self.store.count())
            self.assertIn(note.id, self.server.pages)
            self.until(lambda: not self.on_disk("marigolds") and not self.on_disk("ferns"))
            self.store.save("Prune the roses")
            process.stdin.write(frame(b"w"))
            self.until(lambda: not self.store.count() and not self.on_disk("roses"))

    def test_a_reader_only_delays_the_erasure(self):
        with closing(self.store.connect()) as client:
            self.store.save("Plant the marigolds")
            client.execute("BEGIN")
            client.execute("SELECT count(*) FROM notes").fetchone()
            self.start()
            self.until(lambda: not self.store.count())
            self.assertTrue(self.on_disk("marigolds"))
            client.execute("COMMIT")
            self.until(lambda: not self.on_disk("marigolds"))

    def test_exits_with_its_client_even_during_a_delivery(self):
        self.server.mode = "slow"
        self.store.save("Halfway there")
        process = self.start()
        self.assertTrue(self.server.arrived.wait(5))
        process.stdin.close()
        self.assertEqual(process.wait(2), 0)
        # The attempt was recorded, so the next worker asks Notion before it creates anything.
        self.assertEqual(self.store.pending()[0].attempts, 1)

    def test_only_one_worker_delivers(self):
        self.server.mode = "slow"
        self.store.save("Just once")
        first = self.start()
        self.assertTrue(self.server.arrived.wait(5))
        second = self.start()
        self.assertFalse(select.select([second.stdout], [], [], 1)[0])
        first.stdin.close()
        self.assertTrue(select.select([second.stdout], [], [], 5)[0])
        self.assertEqual([path for path, _ in self.server.log], ["/pages"])

    def test_the_token_only_travels_over_the_pipe(self):
        process = self.start()
        process.stdin.write(frame(b"d") + frame(b"c", "local-test-value", ""))
        output = b""
        while not any(state[0] == "connected" for state in states(output)):
            output += self.whole(process.stdout)
        self.assertIn(("connected", fake.INBOX.url, True, ""), states(output))
        self.assertNotIn(b"local-test-value", output + Path(f"/proc/{process.pid}/cmdline").read_bytes())
        self.assertFalse(self.on_disk("local-test-value"))

    def whole(self, source):
        size = source.read(4)
        data = b""
        while len(data) < int.from_bytes(size, "little"):
            data += source.read(int.from_bytes(size, "little") - len(data))
        return size + data

    def test_commands_and_replies_round_trip(self):
        source = io.BytesIO(frame(b"r") + frame(b"l", b"\7\0\0\0", "", b"\1") + frame(b"l", b"\x08\0\0\0", "next", b"\0") +
                            frame(b"p", b"\x09\0\0\0", "idea", fake.PAGE) + frame(b"c", "té", "link"))
        commands = []
        while command := worker.read(source):
            commands.append(command)
        self.assertEqual(commands[:3], [("retry",), ("read", 7, (None, True)), ("read", 8, ("next", False))])
        self.assertEqual((commands[3][1], commands[3][2].page), (9, fake.PAGE))
        self.assertEqual(commands[4], ("connect", "té", "link"))
        out = io.BytesIO()
        subject = worker.Worker(self.store, fake.FakeVault(), out)
        subject.reload()
        when = datetime(2026, 12, 24, 9, 10, 11, 123999, timezone(timedelta(hours=5)))
        with patch("quickjot.recent.fetch", return_value=Batch([Entry("a", "Lone \ud800 é", when, fake.PAGE, True, True)], "next")):
            subject.step(*[commands[1][0], commands[1][1:]])
        with patch("quickjot.recent.preview", return_value=b"jpeg"):
            subject.step(*[commands[3][0], commands[3][1:]])
        with patch("quickjot.recent.fetch", side_effect=Problem("Busy")):
            subject.step(*[commands[2][0], commands[2][1:]])
        source = io.BytesIO(out.getvalue())
        pages = []
        while size := source.read(4):
            data = source.read(int.from_bytes(size, "little"))
            if data[:1] != b"s":
                pages.append(data)
        fields = worker.Fields(pages[0])
        self.assertEqual((fields.take("c"), fields.take("I"), fields.text(), fields.text(), fields.take("?")), (b"l", 7, "", "next", True))
        self.assertEqual((fields.take("q"), fields.take("B")), (int(when.timestamp()) * 1000 + 123, 3))
        self.assertEqual((fields.text(), fields.text(), fields.text(), fields.at), ("a", fake.PAGE, "Lone ? é", len(pages[0])))
        self.assertEqual(pages[1], b"p\x09\0\0\0\0\0\0\0jpeg")
        self.assertEqual(pages[2][:5] + pages[2][9:13], b"l\x08\0\0\0Busy")

    def test_a_returning_network_is_reported_once(self):
        class Done(Exception):
            pass

        online = Mock()
        changes = Mock(recv=Mock(side_effect=[b"", TimeoutError, b"", b"", b"", TimeoutError, OSError, Done]))
        with patch("socket.socket", return_value=changes), \
                patch.object(worker, "routed", side_effect=[True, True, False, False, True, True, True, True]):
            with self.assertRaises(Done):
                worker.watch(online)
        online.assert_called_once_with()


if __name__ == "__main__":
    unittest.main()
