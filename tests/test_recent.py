from datetime import datetime
import io
import unittest
from unittest.mock import Mock, patch

from quickjot import recent
from quickjot.notion import Inbox, Problem, rich_text
from quickjot.outbox import Note

INBOX = Inbox("1" * 32, "2" * 32)
PAGE = "97bdb722-2d8e-4a7b-b811-ca8e0fbd6b7c"
STAMP = "2026-12-20T11:02:45.132+00:00"


def page(done=False, **fields):
    return {
        "id": PAGE,
        "properties": {
            "Idea": {"title": [{"plain_text": "Night "}, *rich_text("sky")]},
            "Captured": {"date": {"start": "2026-12-20T11:02:00Z"}},
            "Captured UTC": {"rich_text": rich_text(STAMP)},
            "Capture ID": {"rich_text": rich_text("idea-1")},
            "Done": {"checkbox": done},
        },
        "icon": {"emoji": "📸"},
        **fields,
    }


class RecentTests(unittest.TestCase):
    def test_views_filter_at_source_then_check_rows_and_preserve_exact_time(self):
        client = Mock()
        client.request.return_value = {"results": [page(), page(True), page(archived=True), page(in_trash=True)],
                                       "has_more": True, "next_cursor": "older"}
        batch = recent.fetch(client, INBOX)
        path, body = client.request.call_args.args
        self.assertEqual(path, f"/data_sources/{INBOX.source}/query")
        self.assertEqual(body["page_size"], 30)
        self.assertEqual(body["filter"], {"property": "Done", "checkbox": {"equals": False}})
        self.assertEqual(body["sorts"], [{"property": field, "direction": "descending"}
                                         for field in ("Captured", "Captured UTC")])
        self.assertNotIn("start_cursor", body)
        self.assertEqual(batch.items, [recent.Entry("idea-1", "Night sky", datetime.fromisoformat(STAMP), PAGE, True)])
        self.assertEqual(batch.items[0].url, "https://www.notion.so/" + PAGE.replace("-", ""))
        done = recent.fetch(client, INBOX, batch.cursor, True)
        self.assertEqual([item.done for item in done.items], [True])
        body = client.request.call_args.args[1]
        self.assertTrue(body["filter"]["checkbox"]["equals"])
        self.assertEqual(body["start_cursor"], "older")

    def test_older_schema_without_done_can_still_browse(self):
        client = Mock()
        row = page()
        del row["properties"]["Done"]
        client.request.side_effect = [Problem("Invalid filter", status=400), {"properties": row["properties"]},
                                      {"results": [row]}]
        batch = recent.fetch(client, INBOX)
        self.assertFalse(batch.has_done)
        self.assertEqual(len(batch.items), 1)
        self.assertNotIn("filter", client.request.call_args.args[1])
        client.request.side_effect = [Problem("No access", status=403)]
        with self.assertRaises(Problem):
            recent.fetch(client, INBOX)

    def test_filter_merge_and_capability_url(self):
        remote = recent._entry(page())
        local = [Note("idea-1", "Different local title", STAMP), Note("idea-2", "Night sky", STAMP)]
        self.assertEqual(len(recent.merge(local, [remote, remote])), 2)
        self.assertEqual(recent.merge(local, [remote], " NiGht ", True), [remote])
        self.assertEqual(recent.merge(local, [remote], "ocean"), [])
        self.assertEqual(recent.merge(local, [remote], done=True), [])
        for url in ("https://file.notion.so/key", "https://prod-files-secure.s3.us-west-2.amazonaws.com/image"):
            self.assertTrue(recent.trusted(url))
        for url in ("http://files.notion.so/key", "https://file.notion.so.evil.example/",
                    "https://user@file.notion.so/file", "https://localhost/", "https://file.notion.so:8443/file"):
            self.assertFalse(recent.trusted(url))

    @patch("quickjot.recent.urllib.request.build_opener")
    def test_previews_cannot_send_auth_or_fetch_external_or_oversized_images(self, build_opener):
        client = Mock()
        url = "https://file.notion.so/temporary"
        photo = {"type": "external", "file": {"url": url}}
        client.request.return_value = {"results": [{"image": photo}]}
        item = recent._entry(page())
        with self.assertRaises(Problem):
            recent.preview(client, item)
        build_opener.assert_not_called()
        photo["type"] = "file"
        opener = build_opener.return_value
        opener.open.return_value = io.BytesIO(b"photo")
        self.assertEqual(recent.preview(client, item), b"photo")
        opener.open.assert_called_once_with(url, timeout=12)
        opener.open.return_value = io.BytesIO(b"*" * (recent.IMAGE_LIMIT + 1))
        with self.assertRaises(Problem):
            recent.preview(client, item)
