"""Notion REST transport. Only fixed API paths and validated UUIDs leave this module."""

from dataclasses import dataclass
from datetime import datetime, timezone
import http.client
import json
import random
import re
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid

from .outbox import Note, Outbox

PORTAL = "https://app.notion.com/developers/connections"
API = "https://api.notion.com/v1"
VERSION = "2026-03-11"
SCHEMA = {"Idea": "title", "Captured": "date", "Captured UTC": "rich_text", "Capture ID": "rich_text"}
OFFLINE = "Can’t reach Notion. Quickjot will try again automatically."
CONFIRM = "Notion saved the idea. Waiting for it to appear."


class Problem(Exception):
    def __init__(self, message, *, pause=False, retry_after=0, committed=False, status=None):
        super().__init__(message)
        self.pause = pause
        self.retry_after = retry_after
        self.committed = committed
        self.status = status


def database_id(link):
    # Ignore the view ID after ?v= and any row ID in the fragment.
    path = urllib.parse.urlsplit(link.strip()).path.rstrip("/")
    match = re.search(r"([0-9a-fA-F]{8}-?(?:[0-9a-fA-F]{4}-?){3}[0-9a-fA-F]{12})$", path)
    if not match:
        raise Problem("Paste a Notion database link or database ID.", pause=True)
    return str(uuid.UUID(match[1]))


@dataclass(frozen=True)
class Inbox:
    database: str
    source: str

    @property
    def url(self):
        return "https://www.notion.so/" + self.database.replace("-", "")

    @classmethod
    def load(cls, outbox):
        value = outbox.setting("inbox")
        if value:
            data = json.loads(value)
            return cls(str(uuid.UUID(data["database"])), str(uuid.UUID(data["source"])))

    def save(self, outbox):
        outbox.set_setting("inbox", json.dumps({"database": self.database, "source": self.source}))


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None


def api_error(status, payload, retry_after):
    if status == 503:
        info = payload.get("additional_data")
        if not isinstance(info, dict):
            info = {}
        if info.get("committed_resource_id") or "Do not repeat the write." in (info.get("retry_guidance") or []):
            return Problem(CONFIRM, committed=True)
    if status in (401, 403, 404):
        return Problem({
            401: "The token was rejected. Check the connection token.",
            403: "Give the connection permission to read and insert content.",
            404: "Share the inbox database with the connection, then try again.",
        }[status], pause=True, status=status)
    if status in (429, 529) and payload.get("code") != "public_api_request_blocked":
        return Problem("Notion is busy. Quickjot will retry.", retry_after=retry_after)
    if status in (408, 409) or status >= 500:
        return Problem(OFFLINE, retry_after=retry_after)
    return Problem(f"Notion returned {status}. Check the inbox fields and permissions.", pause=True, status=status)


def rich_text(body):
    # 1,000 Unicode scalars also fit the 2,000 UTF-16 unit limit for emoji.
    return [{"type": "text", "text": {"content": body[i:i + 1000]}} for i in range(0, len(body), 1000)]


def exact_time(captured):
    # Notion rounds date properties to the minute. Keep exact chronological order too.
    stamp = datetime.fromisoformat(captured).astimezone(timezone.utc)
    return stamp.isoformat(timespec="milliseconds").replace("+00:00", "Z")


class Notion:
    def __init__(self, token):
        token = token.strip()
        if not token or not token.isascii() or not token.isprintable() or " " in token:
            raise Problem("Enter the internal connection token.", pause=True)
        self.token = token
        self.opener = urllib.request.build_opener(NoRedirect)
        self.next_request = 0

    def request(self, path, body=None, *, method=None, content_type="application/json"):
        # Keep well below Notion’s per-connection limit during a flush.
        delay = self.next_request - time.monotonic()
        if delay > 0:
            time.sleep(delay)
        self.next_request = time.monotonic() + 0.4
        req = urllib.request.Request(API + path, method=method,
            data=body if isinstance(body, bytes) else json.dumps(body, ensure_ascii=False).encode() if body is not None else None,
            headers={"Authorization": "Bearer " + self.token, "Notion-Version": VERSION,
                     "Content-Type": content_type, "User-Agent": "Quickjot/1.1"})
        try:
            with self.opener.open(req, timeout=15) as response:
                result = json.load(response)
                if not isinstance(result, dict):
                    raise Problem(OFFLINE)
                return result
        except urllib.error.HTTPError as exc:
            with exc:
                try:
                    data = json.load(exc)
                except (ValueError, OSError, http.client.HTTPException):
                    data = {}
                wait = exc.headers.get("Retry-After", "")
                raise api_error(exc.code, data if isinstance(data, dict) else {},
                                int(wait) if wait.isdigit() else 0) from None
        except (ValueError, OSError, http.client.HTTPException):
            raise Problem(OFFLINE) from None

    def resolve(self, link):
        if link.strip():
            database = database_id(link)
            data = self.request(f"/databases/{database}")
            sources = [self.request("/data_sources/" + str(uuid.UUID(s["id"])))
                       for s in data["data_sources"]]
        else:
            data = self.request("/search", {"filter": {"property": "object", "value": "data_source"},
                                            "page_size": 100})
            sources = data["results"]
            if data.get("has_more"):
                raise Problem("Paste the inbox link to choose a database.", pause=True)
        matches = []
        for source in sources:
            props = source.get("properties") if isinstance(source, dict) else None
            if isinstance(props, dict) and all(isinstance(props.get(k), dict) and
                                                props[k].get("type") == v for k, v in SCHEMA.items()):
                matches.append(Inbox(str(uuid.UUID(source["parent"]["database_id"])),
                                     str(uuid.UUID(source["id"]))))
        if not matches:
            raise Problem("Share a database with Idea (title), Captured (date), Captured UTC and Capture ID (text). "
                          "If you just shared it, paste its link.", pause=True)
        if len(matches) != 1:
            raise Problem("More than one inbox matches. Paste a link to a database with one inbox.", pause=True)
        return matches[0]

    def find_page(self, inbox, identifier):
        response = self.request(f"/data_sources/{inbox.source}/query",
                                {"filter": {"property": "Capture ID", "rich_text": {"equals": identifier}},
                                 "page_size": 1})
        results = response.get("results")
        if not isinstance(results, list) or (results and (not isinstance(results[0], dict)
                                                         or not results[0].get("id"))):
            raise Problem(OFFLINE)
        return results[0]["id"] if results else ""

    def set_done(self, inbox, change):
        # For an idea ticked offline, wait for its own page to become visible first.
        page = change.page or self.find_page(inbox, change.id)
        if not page:
            raise Problem("Waiting for the idea to appear in Notion.")
        page = str(uuid.UUID(page))
        try:
            result = self.request("/pages/" + page, {"properties": {"Done": {"checkbox": bool(change.done)}}},
                                  method="PATCH")
        except Problem as error:
            if error.status == 403:
                raise Problem("Ticks saved locally. Enable Update content in Notion, then choose Retry now.", pause=True)
            if error.status == 400:
                raise Problem("Add a Done checkbox to the Notion inbox, then choose Retry now.", pause=True)
            raise
        if (result.get("object") != "page" or result.get("id") != page or
                result.get("properties", {}).get("Done", {}).get("checkbox") is not bool(change.done)):
            raise Problem(OFFLINE)

    def upload(self, outbox, note):
        image, identifier = outbox.attachment(note.id)
        if identifier:
            try:
                slot = self.request("/file_uploads/" + identifier)
            except Problem as error:
                if error.status != 404:
                    raise
                identifier = None
            else:
                if slot.get("id") != identifier:
                    raise Problem(OFFLINE)
                status = slot.get("status")
                if status == "uploaded":
                    return identifier
                if status in ("expired", "failed"):
                    identifier = None
                elif status != "pending":
                    raise Problem(OFFLINE)
        if not identifier:
            slot = self.request("/file_uploads", {"mode": "single_part", "filename": "Quickjot.jpg",
                                                  "content_type": "image/jpeg"})
            try:
                identifier = str(uuid.UUID(str(slot.get("id"))))
            except ValueError:
                raise Problem(OFFLINE) from None
            outbox.write("UPDATE notes SET upload=? WHERE id=?", identifier, note.id)
        boundary = uuid.uuid4().hex
        header = (f'--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="Quickjot.jpg"\r\n'
                  'Content-Type: image/jpeg\r\n\r\n')
        data = header.encode() + image + f"\r\n--{boundary}--\r\n".encode()
        sent = self.request(f"/file_uploads/{identifier}/send", data,
                            content_type="multipart/form-data; boundary=" + boundary)
        if sent.get("id") != identifier or sent.get("status") != "uploaded":
            raise Problem(OFFLINE)
        return identifier

    def create(self, inbox, note, attachment=None):
        body = {
            "parent": {"type": "data_source_id", "data_source_id": inbox.source},
            "properties": {
                "Idea": {"title": rich_text(note.body)},
                "Captured": {"date": {"start": note.captured}},
                "Captured UTC": {"rich_text": rich_text(exact_time(note.captured))},
                "Capture ID": {"rich_text": rich_text(note.id)},
            },
        }
        if attachment:
            body["icon"] = {"type": "emoji", "emoji": "📸"}
            body["children"] = [{"object": "block", "type": "image",
                                 "image": {"type": "file_upload", "file_upload": {"id": attachment}}}]
        result = self.request("/pages", body)
        if result.get("object") != "page" or not result.get("id"):
            raise Problem(OFFLINE)
        return result["id"]


def deliver(outbox: Outbox, client: Notion, inbox: Inbox, note: Note):
    """Run on one background worker. Never discard an uncertain write."""
    outbox.begin_attempt(note)
    try:
        page = client.find_page(inbox, note.id) if note.attempts else None
        if not page and note.error == CONFIRM:
            raise Problem(CONFIRM, committed=True)
        # A read replica can briefly lag after an ambiguous POST. Require two
        # spaced empty reads before sending another create request.
        if not page and note.attempts:
            page = client.find_page(inbox, note.id)
        if not page:
            if note.screenshot:
                try:
                    attachment = client.upload(outbox, note)
                except Problem as error:
                    # A committed file upload is not a committed page.
                    if error.committed:
                        raise Problem(OFFLINE) from None
                    raise
                page = client.create(inbox, note, attachment)
            else:
                page = client.create(inbox, note)
    except Problem as e:
        message = CONFIRM if e.committed or note.error == CONFIRM else str(e)
        delay = max(e.retry_after, min(300, 5 * 2 ** min(note.attempts, 6))) + random.random()
        if e.retry_after:
            outbox.set_setting("rate_limit", str(time.time() + e.retry_after))
        outbox.defer(note, message, time.time() + delay)
        raise
    else:
        outbox.delivered(note, page)
