"""A single worker owns the Notion client. The popup never waits for the worker."""

from queue import Empty, Queue
import http.client
import sqlite3
from threading import Thread
import time

from . import recent
from .notion import Inbox, Notion, OFFLINE, Problem, deliver
from .vault import VaultError


def connect(store, vault, token, link):
    client = Notion(token)
    inbox = client.resolve(link)
    previous = Inbox.load(store)
    if previous and inbox != previous and store.count():
        raise Problem("Sync the pending ideas to their original inbox first.", pause=True)
    vault.token(inbox.source, client.token)
    inbox.save(store)
    if previous and inbox != previous:
        vault.token(previous.source, "")
    return inbox, client


class Sync(Thread):
    def __init__(self, store, vault, update):
        super().__init__(name="Quickjot sync", daemon=True)
        self.store = store
        self.vault = vault
        self.update = update
        self.commands = Queue()
        self.client = None
        self.inbox = None
        self.paused = ""
        self.load_failed = False

    def wake(self, command="wake", *args):
        self.commands.put((command, args))

    def reload(self):
        self.client = None
        self.load_failed = True
        self.inbox = Inbox.load(self.store)
        if self.inbox:
            token = self.vault.token(self.inbox.source)
            if token:
                self.client = Notion(token)
        self.paused = ""
        self.load_failed = False

    def read(self, request, payload, reply):
        # Browsing shares the worker's request pacing. A failed read must never pause delivery.
        preview = isinstance(payload, recent.Entry)
        try:
            if not self.client or not self.inbox:
                raise Problem("Connect Notion to browse synced ideas.")
            if float(self.store.setting("rate_limit", "0")) > time.time():
                raise Problem("Notion is busy. Try refreshing in a moment.")
            result = (recent.preview(self.client, payload) if preview
                      else recent.fetch(self.client, self.inbox, *payload))
        except Problem as error:
            if error.retry_after:
                self.store.set_setting("rate_limit", str(time.time() + error.retry_after))
            message = "Can’t reach Notion. Try Refresh." if str(error) == OFFLINE else str(error)
            reply(request, None, "Preview unavailable. Open the idea in Notion." if preview else message)
        except (OSError, ValueError, TypeError, AttributeError, KeyError, http.client.HTTPException, sqlite3.Error):
            reply(request, None, "Preview unavailable." if preview else "Couldn’t load ideas. Try Refresh.")
        else:
            reply(request, result, "")

    def sync_checks(self):
        changes = self.store.checks()
        if not changes:
            self.update("ready", self.inbox, True, "")
            return None
        change = changes[0]
        if change.due < 0:
            self.update("error", self.inbox, True, change.error)
            return None
        delay = max(change.due, float(self.store.setting("rate_limit", "0"))) - time.time()
        if delay > 0:
            self.update("waiting", self.inbox, True, change.error)
            return min(delay, 300)
        try:
            self.client.set_done(self.inbox, change)
        except Problem as error:
            # Missing Update content must never stop the capture queue.
            if error.retry_after:
                self.store.set_setting("rate_limit", str(time.time() + error.retry_after))
            delay = max(error.retry_after, min(300, 5 * 2 ** min(change.attempts, 6)))
            self.store.defer_check(change, str(error), -1 if error.pause else time.time() + delay)
            self.update("error", self.inbox, True, str(error))
        else:
            self.store.checked(change)
        return 0

    def step(self, command, args):
        if command == "read":
            self.read(*args)
        elif command == "connect":
            self.inbox, self.client = connect(self.store, self.vault, *args)
            self.paused = ""
            self.load_failed = False
            self.update("connected", self.inbox, True, "")
        elif command == "disconnect":
            if self.inbox:
                self.vault.token(self.inbox.source, "")
            self.client = None
            self.paused = ""
            self.load_failed = False
        elif command in ("start", "retry") or self.load_failed:
            self.reload()
        if not self.client:
            self.update("ready", self.inbox, False, "")
            return None
        if self.paused:
            # Refresh the pending count when a user keeps capturing after an auth error.
            self.update("error", self.inbox, True, self.paused)
            return None
        if command in ("connect", "retry", "online"):
            self.store.retry_checks()
        queue = self.store.pending(1)
        if not queue:
            return self.sync_checks()
        note = queue[0]
        limit = float(self.store.setting("rate_limit", "0"))
        if command in ("retry", "online", "connect") and note.error:
            when = limit
        else:
            when = max(limit, note.due)
        delay = when - time.time()
        if delay > 0:
            self.update("waiting", self.inbox, True, note.error)
            return min(delay, 300)
        self.update("syncing", self.inbox, True, "")
        deliver(self.store, self.client, self.inbox, note)
        return 0

    def run(self):
        self.wake("start")
        delay = None
        while True:
            try:
                command, args = self.commands.get(timeout=delay)
            except Empty:
                command, args = "wake", ()
            if command == "stop":
                return
            try:
                delay = self.step(command, args)
            except (Problem, VaultError, sqlite3.Error, OSError, KeyError, TypeError, ValueError) as error:
                message = str(error) if isinstance(error, (Problem, VaultError)) else "Check local storage and the Notion inbox."
                if command == "connect":
                    self.update("failed", self.inbox, bool(self.client), message)
                    delay = 1 if self.client else None
                else:
                    self.paused = message if isinstance(error, Problem) and error.pause else ""
                    self.update("error", self.inbox, bool(self.client), message)
                    delay = None if self.paused or not self.client else 5
            finally:
                del args
