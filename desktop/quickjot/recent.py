"""Read Quickjot pages on demand. Only pending changes need a local copy."""

from dataclasses import dataclass
from datetime import datetime, timezone
import re
import urllib.parse
import urllib.request
import uuid

from .notion import NoRedirect, Problem

EPOCH = datetime(1970, 1, 1, tzinfo=timezone.utc)
IMAGE_LIMIT = 1536 * 1024


@dataclass(frozen=True)
class Entry:
    id: str
    body: str
    captured: datetime
    page: str = ""
    screenshot: bool = False
    done: bool = False
    syncing: bool = False

    @property
    def url(self):
        return "https://www.notion.so/" + uuid.UUID(self.page).hex if self.page else ""

    @property
    def timestamp(self):
        if self.captured == EPOCH:
            return ""
        when = self.captured.astimezone()
        today = datetime.now().date()
        day = "Today" if when.date() == today else when.strftime("%d %b" if when.year == today.year else "%d %b %Y")
        return day + when.strftime(" · %H:%M") + ("" if self.page and not self.syncing else "   ·   Pending")


@dataclass(frozen=True)
class Batch:
    items: list[Entry]
    cursor: str | None = None
    has_done: bool = True


def _time(*values):
    for value in values:
        if not value:
            continue
        try:
            stamp = datetime.fromisoformat(value.replace("Z", "+00:00"))
            if stamp.tzinfo:
                return stamp
        except (ValueError, AttributeError):
            pass
    return EPOCH


def _text(parts):
    return "".join(part.get("plain_text", "") or part.get("text", {}).get("content", "") for part in parts)


def _entry(row):
    props = row["properties"]
    page = str(uuid.UUID(row["id"]))
    identifier = _text(props["Capture ID"]["rich_text"]) or page
    title = _text(props["Idea"]["title"]) or "Untitled"
    stamp = _time(_text(props["Captured UTC"]["rich_text"]),
                  (props["Captured"]["date"] or {}).get("start"), row.get("created_time"))
    return Entry(identifier, title, stamp, page, (row.get("icon") or {}).get("emoji") == "📸",
                 props.get("Done", {}).get("checkbox", False))


def fetch(client, inbox, cursor=None, done=False):
    path = f"/data_sources/{inbox.source}"
    query = {
        "page_size": 30,
        "sorts": [{"property": name, "direction": "descending"} for name in ("Captured", "Captured UTC")],
        "filter": {"property": "Done", "checkbox": {"equals": done}},
    }
    if cursor:
        query["start_cursor"] = cursor
    has_done = True
    try:
        result = client.request(path + "/query", query)
    except Problem as error:
        # Done is optional in a Quickjot database. Only remove its filter after checking the schema.
        if error.status != 400 or "Done" in client.request(path)["properties"]:
            raise
        has_done = False
        if done:
            return Batch([], has_done=False)
        result = client.request(path + "/query", {k: v for k, v in query.items() if k != "filter"})
    items = [_entry(row) for row in result["results"]
             if not (row.get("archived") or row.get("in_trash"))
             and row["properties"].get("Done", {}).get("checkbox", False) == done]
    return Batch(items, result["next_cursor"] if result.get("has_more") else None, has_done)


def merge(local, remote, query="", screenshots=False, checks=(), done=False):
    # The queue and Notion can briefly contain the same capture during a retry.
    items = {entry.id: entry for entry in remote}
    for note in local:
        items.setdefault(note.id, Entry(note.id, note.body, _time(note.captured), screenshot=bool(note.screenshot)))
    for change in checks:
        items[change.id] = Entry(change.id, change.body, _time(change.captured), change.page,
                                 bool(change.screenshot), bool(change.done), True)
    needle = query.strip().casefold()
    matches = [item for item in items.values() if item.done == done and (not screenshots or item.screenshot)
               and needle in item.body.casefold()]
    return sorted(matches, key=lambda item: item.captured, reverse=True)


def trusted(url):
    parts = urllib.parse.urlsplit(url)
    host = parts.hostname or ""
    return (parts.scheme == "https" and parts.username is None and parts.port in (None, 443) and
            (host.endswith((".notion.so", ".notion.com", ".notion-static.com")) or
             bool(re.fullmatch(r"(?:[a-z0-9.-]+\.)?s3(?:[.-][a-z0-9-]+)?\.amazonaws\.com", host))))


def preview(client, entry):
    page = uuid.UUID(entry.page)
    blocks = client.request(f"/blocks/{page}/children?page_size=20")["results"]
    for block in blocks:
        image = block.get("image", {})
        if image.get("type") != "file":
            continue
        url = image["file"]["url"]
        if not trusted(url):
            break
        # Signed Notion assets use a separate request without the connection token.
        with urllib.request.build_opener(NoRedirect).open(url, timeout=12) as response:
            data = response.read(IMAGE_LIMIT + 1)
            if 0 < len(data) <= IMAGE_LIMIT:
                return data
        break
    raise Problem("Preview unavailable. Open the idea in Notion to see the attachment.")
