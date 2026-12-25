"""The UI and the single uploader use independent, short SQLite transactions."""

from contextlib import closing
from dataclasses import dataclass
from datetime import datetime
from pathlib import Path
import sqlite3
import time
import uuid


@dataclass(frozen=True)
class Note:
    id: str
    body: str
    captured: str
    attempts: int = 0
    due: float = 0
    error: str = ""
    screenshot: bool = False


@dataclass(frozen=True)
class Check:
    id: str
    page: str
    body: str
    captured: str
    screenshot: bool
    done: bool
    revision: str
    attempts: int
    due: float
    error: str


class Outbox:
    def __init__(self, directory: Path):
        directory.mkdir(mode=0o700, parents=True, exist_ok=True)
        self.path = directory / "outbox.sqlite3"
        with closing(self.connect()) as db:
            db.executescript("""
                PRAGMA journal_mode = WAL;
                CREATE TABLE IF NOT EXISTS notes (
                    id TEXT PRIMARY KEY, body TEXT NOT NULL, captured TEXT NOT NULL,
                    attempts INTEGER NOT NULL DEFAULT 0,
                    due REAL NOT NULL DEFAULT 0, error TEXT NOT NULL DEFAULT ''
                );
                CREATE TABLE IF NOT EXISTS settings (key TEXT PRIMARY KEY, value TEXT NOT NULL);
                CREATE TABLE IF NOT EXISTS checks (
                    id TEXT PRIMARY KEY, page TEXT NOT NULL, body TEXT NOT NULL, captured TEXT NOT NULL,
                    screenshot INTEGER NOT NULL, done INTEGER NOT NULL, revision TEXT NOT NULL,
                    attempts INTEGER NOT NULL DEFAULT 0, due REAL NOT NULL DEFAULT 0,
                    error TEXT NOT NULL DEFAULT ''
                );
            """)

            columns = {row[1] for row in db.execute("PRAGMA table_info(notes)")}
            if "image" not in columns:
                db.execute("ALTER TABLE notes ADD COLUMN image BLOB")
            if "upload" not in columns:
                db.execute("ALTER TABLE notes ADD COLUMN upload TEXT")

    def attachment(self, identifier):
        with closing(self.connect()) as db:
            return db.execute("SELECT image, upload FROM notes WHERE id=?", (identifier,)).fetchone()

    def connect(self):
        db = sqlite3.connect(self.path, timeout=0.4)
        db.execute("PRAGMA synchronous = FULL")
        db.execute("PRAGMA secure_delete = ON")
        return db

    def write(self, query, *args):
        with closing(self.connect()) as db, db:
            db.execute(query, args)

    def save(self, body: str, image=None) -> Note:
        body = body.strip() or ("Screenshot" if image else "")
        if not body:
            raise ValueError("Type an idea first.")
        if len(body) > 20000:
            raise ValueError("Split this into ideas of up to 20,000 characters.")
        note = Note(str(uuid.uuid4()), body, datetime.now().astimezone().isoformat(timespec="milliseconds"),
                    screenshot=bool(image))
        self.write("INSERT INTO notes (id, body, captured, image) VALUES (?, ?, ?, ?)",
                   note.id, note.body, note.captured, image)
        return note

    def pending(self, limit=50):
        with closing(self.connect()) as db:
            return [Note(*row) for row in db.execute(
                "SELECT id, body, captured, attempts, due, error, image IS NOT NULL FROM notes ORDER BY rowid LIMIT ?", (limit,)
            )]

    def recent(self, limit=200):
        with closing(self.connect()) as db:
            return [Note(*row) for row in db.execute(
                "SELECT id, body, captured, attempts, due, error, image IS NOT NULL FROM notes ORDER BY rowid DESC LIMIT ?", (limit,)
            )]

    def count(self):
        with closing(self.connect()) as db:
            return db.execute("SELECT count(*) FROM (SELECT id FROM notes UNION SELECT id FROM checks)").fetchone()[0]

    def check(self, entry, done):
        # Each tap replaces the desired state. An earlier PATCH may still be in flight.
        self.write("""INSERT OR REPLACE INTO checks (id, page, body, captured, screenshot, done, revision)
                      VALUES (?, ?, ?, ?, ?, ?, ?)""",
                   entry.id, entry.page, entry.body, entry.captured.isoformat(), entry.screenshot, done, str(uuid.uuid4()))

    def checks(self):
        with closing(self.connect()) as db:
            return [Check(*row) for row in db.execute(
                """SELECT id, page, body, captured, screenshot, done, revision, attempts, due, error
                   FROM checks ORDER BY due < 0, due, rowid"""
            )]

    def checked(self, change):
        self.write("DELETE FROM checks WHERE id=? AND revision=?", change.id, change.revision)

    def defer_check(self, change, error, until):
        self.write("UPDATE checks SET error=?, due=?, attempts=attempts+1 WHERE id=? AND revision=?",
                   error, until, change.id, change.revision)

    def retry_checks(self):
        self.write("UPDATE checks SET due=0 WHERE due<>0")

    def begin_attempt(self, note):
        # Commit before the POST. If the app dies now, the next run checks Notion first.
        self.write("UPDATE notes SET attempts = attempts + 1, due = ? WHERE id = ?", time.time() + 60, note.id)

    def defer(self, note, error, until):
        self.write("UPDATE notes SET error = ?, due = ? WHERE id = ?", error, until, note.id)

    def delivered(self, note, page):
        # An offline tick may be waiting for this very page. Link and acknowledge atomically.
        with closing(self.connect()) as db, db:
            db.execute("UPDATE checks SET page=? WHERE id=?", (page, note.id))
            db.execute("DELETE FROM notes WHERE id=?", (note.id,))

    def setting(self, name, default=""):
        with closing(self.connect()) as db:
            row = db.execute("SELECT value FROM settings WHERE key = ?", (name,)).fetchone()
            return row[0] if row else default

    def set_setting(self, name, value):
        self.write("INSERT OR REPLACE INTO settings VALUES (?, ?)", name, value)
