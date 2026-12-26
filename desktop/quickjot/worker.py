"""Sync for the native Linux client. Commands arrive on stdin and events leave on stdout.

A frame is a little-endian u32 length, a kind byte and the fields. native/core/worker.blood is the other end.
"""

from contextlib import closing
from datetime import timedelta
import fcntl
import os
import socket
import sqlite3
import struct
import sys
from threading import Thread

from . import recent
from .__main__ import data_directory
from .outbox import Outbox
from .sync import Sync
from .vault import Vault

COMMANDS = {b"w": "wake", b"r": "retry", b"o": "online", b"d": "disconnect"}


def text(value):
    data = value.encode("utf-8", "replace")
    return struct.pack("<I", len(data)) + data


class Fields:
    def __init__(self, frame):
        self.frame, self.at = frame, 0

    def take(self, layout):
        value, = struct.unpack_from("<" + layout, self.frame, self.at)
        self.at += struct.calcsize("<" + layout)
        return value

    def text(self):
        size = self.take("I")
        self.at += size
        return self.frame[self.at - size:self.at].decode()


def read(source):
    """The next command as arguments for Sync.wake, or None at the end."""
    size = source.read(4)
    if len(size) < 4:
        return None
    fields = Fields(source.read(int.from_bytes(size, "little")))
    kind = fields.take("c")
    if kind == b"c":
        return "connect", fields.text(), fields.text()
    if kind in (b"l", b"p"):
        request, first = fields.take("I"), fields.text()
        payload = (first or None, fields.take("?")) if kind == b"l" else recent.Entry(first, "", recent.EPOCH, fields.text())
        return "read", request, payload
    return COMMANDS[kind],


class Worker(Sync):
    def __init__(self, store, vault, out):
        super().__init__(store, vault, self.state)
        self.out = out

    def send(self, *parts):
        frame = b"".join(parts)
        self.out.write(len(frame).to_bytes(4, "little") + frame)
        self.out.flush()

    def state(self, state, inbox, connected, error):
        self.send(b"s", text(state), text(inbox.url if inbox else ""), struct.pack("?", connected), text(error))

    def page(self, request, batch, error):
        batch = batch or recent.Batch([], has_done=False)
        self.send(b"l", struct.pack("<I", request), text(error), text(batch.cursor or ""), struct.pack("?", batch.has_done),
                  *(struct.pack("<qB", (item.captured - recent.EPOCH) // timedelta(milliseconds=1), item.screenshot | item.done << 1)
                    + text(item.id) + text(item.page) + text(item.body) for item in batch.items))

    def image(self, request, data, error):
        self.send(b"p", struct.pack("<I", request), text(error), data or b"")

    def step(self, command, args):
        if command == "read":
            args += self.image if isinstance(args[1], recent.Entry) else self.page,
        delay = None
        try:
            delay = super().step(command, args)
        finally:
            erased = self.erase()
        return delay if erased or delay == 0 else min(delay or 5, 5)

    def erase(self):
        # The native client keeps the database open, so nothing else empties the log. Until then it still
        # holds the text of ideas that were delivered and deleted.
        log = str(self.store.path) + "-wal"
        try:
            if not os.path.exists(log) or not os.path.getsize(log):
                return True
            with closing(self.store.connect()) as db:
                return not db.execute("PRAGMA wal_checkpoint(TRUNCATE)").fetchone()[0]
        except (OSError, sqlite3.Error):
            return False

    def run(self):
        try:
            super().run()
        finally:
            # The client is gone or this is a bug. In both cases the client starts a new worker if it needs one.
            os._exit(1)


def routed():
    """Whether the machine has a default route."""
    try:
        with open("/proc/net/route") as table:
            if any(row.split()[1] == row.split()[7] == "00000000" for row in table):
                return True
        with open("/proc/net/ipv6_route") as table:
            return any(row.startswith("0" * 32 + " 00 ") and row.split()[-1] != "lo" for row in table)
    except OSError:
        return True


def watch(online):
    """Calls `online` each time the network comes back."""
    changes = socket.socket(socket.AF_NETLINK, socket.SOCK_RAW, socket.NETLINK_ROUTE)
    # Links, then addresses and routes of IPv4 and IPv6. The kernel does not report routes that go with a link.
    changes.bind((0, 0x1 | 0x10 | 0x40 | 0x100 | 0x400))
    before = routed()
    while True:
        # Look at once, and again when the changes have settled.
        try:
            changes.recv(65536)
            changes.settimeout(0.2)
        except TimeoutError:
            changes.settimeout(None)
        except OSError:
            # The kernel dropped some notices because there were too many.
            changes.settimeout(0.2)
        now = routed()
        if now and not before:
            online()
        before = now


def main():
    directory = data_directory()
    store = Outbox(directory)
    # A worker whose client was killed may still be on its way out. Never let two deliver.
    lock = os.open(directory, os.O_RDONLY)
    fcntl.flock(lock, fcntl.LOCK_EX)
    worker = Worker(store, Vault(directory), sys.stdout.buffer)
    worker.start()
    Thread(target=watch, args=(lambda: worker.wake("online"),), daemon=True).start()
    while command := read(sys.stdin.buffer):
        worker.wake(*command)
    os._exit(0)
