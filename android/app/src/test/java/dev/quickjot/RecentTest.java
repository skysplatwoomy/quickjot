package dev.quickjot;

import static org.junit.Assert.*;

import android.content.Context;
import android.content.Intent;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.ListView;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

import java.io.IOException;
import java.net.URL;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class RecentTest {
    private static final String NOW = "2026-12-20T14:25:34.100Z";
    private static final String PAGE = "fcd5a416-4e38-4795-95a9-d116ceaf5997";

    private static JSONObject row() throws JSONException {
        JSONObject props = new JSONObject()
                .put("Idea", new JSONObject().put("title", new JSONArray()
                        .put(new JSONObject().put("plain_text", "Blue "))
                        .put(new JSONObject().put("text", new JSONObject().put("content", "hour")))))
                .put("Captured", new JSONObject().put("date", new JSONObject().put("start", "2026-12-20T14:25Z")))
                .put("Captured UTC", new JSONObject().put("rich_text", Notion.richText(NOW)))
                .put("Capture ID", new JSONObject().put("rich_text", Notion.richText("c1")));
        return new JSONObject().put("id", PAGE).put("properties", props)
                .put("icon", new JSONObject().put("type", "emoji").put("emoji", Notion.CAMERA));
    }

    @Test public void sortedUnfinishedPagesFollowTheNotionCursor() throws Exception {
        Notion api = new Notion("fake") {
            @Override JSONObject request(String path, JSONObject body) throws JSONException {
                assertEquals("/data_sources/" + DeliveryTest.SOURCE + "/query", path);
                assertEquals(30, body.getInt("page_size"));
                JSONObject filter = body.getJSONObject("filter");
                assertEquals("Done", filter.getString("property"));
                assertFalse(filter.getJSONObject("checkbox").getBoolean("equals"));
                JSONArray sorts = body.getJSONArray("sorts");
                assertEquals("Captured", sorts.getJSONObject(0).getString("property"));
                assertEquals("Captured UTC", sorts.getJSONObject(1).getString("property"));
                assertEquals("descending", sorts.getJSONObject(0).getString("direction"));
                if (body.has("start_cursor")) {
                    assertEquals("older", body.getString("start_cursor"));
                    return new JSONObject().put("results", new JSONArray()).put("has_more", false);
                }
                JSONObject done = row();
                done.getJSONObject("properties").put("Done", new JSONObject().put("checkbox", true));
                return new JSONObject().put("results", new JSONArray().put(row()).put(done)
                        .put(row().put("archived", true)).put(row().put("in_trash", true)))
                        .put("has_more", true).put("next_cursor", "older");
            }
        };
        Recent recent = new Recent(api, DeliveryTest.SOURCE);
        Recent.Batch first = recent.fetch(null);
        assertEquals(1, first.items().size());
        Recent.Item entry = first.items().get(0);
        assertEquals("Blue hour", entry.body());
        assertEquals("c1", entry.id());
        assertEquals(Instant.parse(NOW), entry.captured());
        assertEquals("https://www.notion.so/" + PAGE.replace("-", ""), entry.url());
        assertTrue(entry.screenshot());
        assertFalse(entry.local());
        assertEquals("older", first.next());
        assertNull(recent.fetch(first.next()).next());
    }

    @Test public void missingOptionalDoneColumnIsCheckedOnlyOnce() throws Exception {
        int[] calls = {0};
        Notion api = new Notion("test") {
            @Override JSONObject request(String path, JSONObject body) throws JSONException, IOException {
                calls[0]++;
                if (body == null) {
                    assertEquals("/data_sources/" + DeliveryTest.SOURCE, path);
                    return new JSONObject().put("properties", row().getJSONObject("properties"));
                }
                if (body.has("filter")) {
                    Problem e = Notion.apiError(400, new JSONObject(), 0);
                    e.status = 400;
                    throw e;
                }
                JSONObject page = row();
                page.remove("icon");
                page.getJSONObject("properties").getJSONObject("Captured UTC").put("rich_text", new JSONArray());
                return new JSONObject().put("results", new JSONArray().put(page));
            }
        };
        Recent recent = new Recent(api, DeliveryTest.SOURCE);
        assertFalse(recent.fetch(null).items().get(0).screenshot());
        assertEquals(Instant.parse("2026-12-20T14:25:00Z"), recent.fetch(null).items().get(0).captured());
        assertEquals(4, calls[0]);
    }

    @Test public void mergeKeepsRepeatedTitlesAndHidesDuplicateDeliveries() {
        Outbox.Note waiting = new Outbox.Note("c1", "Blue hour", NOW, 0, 0, false, true, null);
        Outbox.Note newer = new Outbox.Note("c2", "Blue hour", "2026-12-20T16:00:00.000+01:00", 0, 0, false, false, null);
        Recent.Item received = new Recent.Item(PAGE, "c1", "Blue hour", Instant.parse(NOW), true);
        List<Outbox.Note> local = List.of(waiting, newer);
        List<Recent.Item> pages = List.of(received, received);
        List<Recent.Item> result = Recent.merge(local, pages, "  BlUe  ", false);
        assertEquals(2, result.size());
        assertTrue(result.get(0).local());
        assertEquals("c2", result.get(0).id());
        assertSame(received, result.get(1));
        assertEquals(List.of(received), Recent.merge(local, pages, "", true));
        assertTrue(Recent.merge(local, pages, "green", false).isEmpty());
    }

    @Test public void previewDoesNotLoadArbitraryLinks() throws Exception {
        assertTrue(Recent.trusted(new URL("https://prod-files-secure.s3.us-west-2.amazonaws.com/object")));
        assertTrue(Recent.trusted(new URL("https://file.notion.so/signed")));
        assertFalse(Recent.trusted(new URL("http://files.notion.so/image")));
        assertFalse(Recent.trusted(new URL("https://file.notion.so.evil.example/image")));
        assertFalse(Recent.trusted(new URL("https://localhost:8000/image")));
        assertFalse(Recent.trusted(new URL("https://someone@file.notion.so/image")));
        assertFalse(Recent.trusted(new URL("https://file.notion.so:444/image")));
        Notion api = new Notion("fake") {
            @Override JSONObject request(String path, JSONObject body) throws JSONException {
                assertEquals("/blocks/" + PAGE + "/children?page_size=20", path);
                assertNull(body);
                JSONObject img = new JSONObject().put("type", "external")
                        .put("external", new JSONObject().put("url", "https://example.org/test.jpg"));
                return new JSONObject().put("results", new JSONArray().put(new JSONObject().put("image", img)));
            }
        };
        Recent recent = new Recent(api, DeliveryTest.SOURCE);
        Recent.Item item = new Recent.Item(PAGE, "c1", "Lake", Instant.parse(NOW), true);
        assertThrows(IOException.class, () -> recent.image(item));
    }

    @Test public void inboxOpensWithoutLeavingTheAppAndWorksOffline() {
        Context context = RuntimeEnvironment.getApplication();
        new Vault(context).prefs.edit().clear().commit();
        Outbox db = Outbox.get(context);
        db.getWritableDatabase().delete("notes", null, null);
        db.save("Morning hike");
        db.save("Lake at dusk", OffsetDateTime.now(), new byte[]{12});
        CaptureActivity capture = Robolectric.buildActivity(CaptureActivity.class).setup().get();
        EditText draft = capture.findViewById(R.id.idea);
        draft.setText("Unfinished");
        capture.findViewById(R.id.inbox).performClick();
        Intent next = Shadows.shadowOf(capture).getNextStartedActivity();
        assertEquals(InboxActivity.class.getName(), next.getComponent().getClassName());
        assertFalse(capture.isFinishing());
        InboxActivity activity = Robolectric.buildActivity(InboxActivity.class, next).setup().get();
        assertTrue((activity.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE) != 0);
        ListView list = activity.findViewById(R.id.results);
        EditText search = activity.findViewById(R.id.search);
        assertEquals(2, list.getCount());
        search.setText("HIKE");
        assertEquals(1, list.getCount());
        View filter = activity.findViewById(R.id.filter);
        filter.performClick();
        assertEquals(0, list.getCount());
        search.setText("");
        assertEquals(1, list.getCount());
        assertTrue(((Recent.Item) list.getItemAtPosition(0)).screenshot());
        filter.performClick();
        assertEquals(2, list.getCount());
        activity.finish();
        assertEquals("Unfinished", draft.getText().toString());
        assertEquals(2, db.count());
        capture.finish();
        db.close();
    }

    @Test public void theLastPageReopensUntilItsInboxIsDisconnectedOrReplaced() {
        Context context = RuntimeEnvironment.getApplication();
        Outbox db = Outbox.get(context);
        db.getWritableDatabase().delete("notes", null, null);
        Vault vault = new Vault(context);
        vault.prefs.edit().clear().putString("secret", "x").putString("source", DeliveryTest.SOURCE).commit();
        Recent recent = new Recent(new Notion("fake"), DeliveryTest.SOURCE);
        Recent.Item item = new Recent.Item(PAGE, "c1", "Lake", Instant.parse(NOW), false);
        Recent.Batch page = new Recent.Batch(List.of(item), null, true);
        recent.cache(vault, false, page);
        InboxActivity screen = Robolectric.buildActivity(InboxActivity.class).setup().get();
        ListView list = screen.findViewById(R.id.results);
        assertEquals(1, list.getCount());
        list.getAdapter().getView(0, null, list).findViewById(R.id.tick).performClick();
        assertEquals(0, list.getCount());
        screen.finish();
        assertTrue(Recent.cached(vault, false).items().isEmpty());
        db.getWritableDatabase().delete("checks", null, null);

        recent.cache(vault, false, page);
        vault.prefs.edit().putString("source", "another").commit();
        assertNull(Recent.cached(vault, false));
        vault.prefs.edit().putString("source", DeliveryTest.SOURCE).commit();
        vault.disconnect();
        // The answer to a request that was already on its way.
        recent.cache(vault, false, page);
        vault.prefs.edit().putString("secret", "x").commit();
        assertNull(Recent.cached(vault, false));
        vault.prefs.edit().clear().commit();
        db.close();
    }
}
