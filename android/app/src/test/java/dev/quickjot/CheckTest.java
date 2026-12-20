package dev.quickjot;

import static org.junit.Assert.*;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.View;
import android.widget.CheckBox;
import android.widget.ListView;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class CheckTest {
    private static final String PAGE = "b622d1e6-6e9d-4b0f-90c7-7f40479ad6d5";
    private static final Recent.Item IDEA = new Recent.Item(PAGE, "c1", "Watch the swifts", Instant.now(), false);
    private Outbox store;
    private SharedPreferences prefs;
    private Server api;
    private Context context;

    private static class Server extends Notion {
        String created;
        String mode = "";
        final List<Boolean> assignments = new ArrayList<>();

        Server() { super("fake"); }

        @Override JSONObject request(String path, JSONObject body) throws JSONException {
            if (path.equals("/pages")) {
                assertNull(created);
                created = body.getJSONObject("properties").getJSONObject("Capture ID").getJSONArray("rich_text")
                        .getJSONObject(0).getJSONObject("text").getString("content");
                return new JSONObject().put("object", "page").put("id", PAGE);
            }
            assertEquals("/data_sources/" + DeliveryTest.SOURCE + "/query", path);
            assertEquals(created, body.getJSONObject("filter").getJSONObject("rich_text").getString("equals"));
            return new JSONObject().put("results", new JSONArray().put(new JSONObject().put("id", PAGE)));
        }

        @Override JSONObject patch(String path, JSONObject body) throws IOException, JSONException {
            assertEquals("/pages/" + PAGE, path);
            assertEquals(1, body.length());
            JSONObject properties = body.getJSONObject("properties");
            assertEquals(1, properties.length());
            boolean done = properties.getJSONObject("Done").getBoolean("checkbox");
            if ("denied".equals(mode)) {
                Problem error = apiError(403, new JSONObject(), 0);
                error.status = 403;
                throw error;
            }
            assignments.add(done);
            if ("lost".equals(mode)) throw new IOException("Reply lost");
            return new JSONObject().put("object", "page").put("id", PAGE).put("properties", properties);
        }
    }

    @Before public void setup() {
        context = RuntimeEnvironment.getApplication();
        store = Outbox.get(context);
        store.getWritableDatabase().delete("notes", null, null);
        store.getWritableDatabase().delete("checks", null, null);
        prefs = new Vault(context).prefs;
        prefs.edit().clear().putString("source", DeliveryTest.SOURCE).commit();
        api = new Server();
    }

    @After public void close() { store.close(); }

    private long sync() { return new Delivery(store, prefs, api).flush(); }

    @Test public void lostReplyAndRestartReassignTheDesiredStateWithoutCreatingAnotherPage() {
        store.save(IDEA.body());
        Recent.Item local = Recent.merge(store.pending(1), List.of(), "", false).get(0);
        store.check(local, true);
        assertEquals(1, store.count());
        assertTrue(Recent.merge(store.recent(1), List.of(), "", false, store.checks(), false).isEmpty());
        store.close();
        assertTrue(Recent.merge(store.recent(1), List.of(), "", false, store.checks(), true).get(0).done());
        api.mode = "lost";
        assertTrue(sync() > 0);
        assertEquals(local.id(), api.created);
        assertEquals(1, store.count());
        assertTrue(store.pending(1).isEmpty());
        assertEquals(PAGE, store.checks().get(0).item().page());
        store.close();
        store.retryFirst();
        api.mode = "";
        assertEquals(-1, sync());
        assertEquals(List.of(true, true), api.assignments);
        assertEquals(0, store.count());
    }

    @Test public void anEarlierReplyCannotUndoTheNextTap() {
        store.check(IDEA, true);
        Outbox.Check first = store.checks().get(0);
        store.check(IDEA, false);
        store.checked(first);
        store.deferCheck(first, "old error", -1);
        assertEquals(1, store.count());
        assertFalse(store.checks().get(0).item().done());
        assertEquals(0, store.checks().get(0).due());
        assertEquals(-1, sync());
        assertEquals(List.of(false), api.assignments);
    }

    @Test public void missingUpdatePermissionDoesNotBlockNewIdeas() {
        store.check(IDEA, true);
        api.mode = "denied";
        assertEquals(-1, sync());
        assertTrue(prefs.getString("error", "").contains("Update content"));
        assertFalse(prefs.getBoolean("paused", false));
        store.save("Catch the train");
        assertEquals(-1, sync());
        assertTrue(store.pending(1).isEmpty());
        assertNotNull(api.created);
        assertEquals(1, store.count());
        api.mode = "";
        store.retryFirst();
        assertEquals(-1, sync());
        assertEquals(List.of(true), api.assignments);
        assertEquals(0, store.count());
    }

    @Test public void newInboxShowsOnlyOpenItemsAndTicksCanBeUndoneOffline() {
        store.save("Plan a walk");
        InboxActivity screen = Robolectric.buildActivity(InboxActivity.class).setup().get();
        ListView list = screen.findViewById(R.id.results);
        assertTrue(screen.findViewById(R.id.open_items).isSelected());
        assertEquals(1, list.getCount());
        View row = list.getAdapter().getView(0, null, list);
        CheckBox tick = row.findViewById(R.id.tick);
        assertFalse(tick.isChecked());
        tick.performClick();
        assertEquals(0, list.getCount());
        screen.findViewById(R.id.done_items).performClick();
        assertEquals(1, list.getCount());
        assertTrue(((Recent.Item) list.getItemAtPosition(0)).done());
        screen.finish();
        InboxActivity next = Robolectric.buildActivity(InboxActivity.class).setup().get();
        list = next.findViewById(R.id.results);
        assertEquals(0, list.getCount());
        next.findViewById(R.id.done_items).performClick();
        row = list.getAdapter().getView(0, null, list);
        tick = row.findViewById(R.id.tick);
        assertTrue(tick.isChecked());
        tick.performClick();
        assertEquals(0, list.getCount());
        next.findViewById(R.id.open_items).performClick();
        assertEquals(1, list.getCount());
        assertFalse(((Recent.Item) list.getItemAtPosition(0)).done());
        next.finish();
    }
}
