package dev.quickjot;

import static org.junit.Assert.*;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.IOException;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.Map;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class DeliveryTest {
    static final String SOURCE = "8e1f26d8-18aa-42cf-9b89-6ab94f43b731";
    static final String DB = "ae2eb210-7a29-4142-abce-477d7d7d288d";

    static final class Server extends Notion {
        Map<String, JSONObject> rows = new HashMap<>();
        String mode = "";
        int posts;
        int queries;

        Server() { super("test-only"); }

        @Override JSONObject request(String path, JSONObject body) throws IOException, JSONException {
            if (mode.equals("offline")) throw new IOException();
            if (path.equals("/data_sources/" + SOURCE + "/query")) {
                queries++;
                if (mode.equals("cannotQuery")) throw new IOException();
                if (mode.equals("delayed")) {
                    mode = "";
                    return new JSONObject().put("results", new JSONArray());
                }
                String key = body.getJSONObject("filter").getJSONObject("rich_text").getString("equals");
                JSONArray results = new JSONArray();
                if (rows.containsKey(key)) results.put(new JSONObject().put("id", "existing"));
                return new JSONObject().put("results", results);
            }
            assertEquals("/pages", path);
            assertEquals(SOURCE, body.getJSONObject("parent").getString("data_source_id"));
            posts++;
            if (mode.equals("rate")) throw Notion.apiError(429, new JSONObject(), 65);
            if (mode.equals("denied")) throw Notion.apiError(401, new JSONObject(), 0);
            if (mode.equals("committed")) throw Notion.apiError(503,
                    new JSONObject().put("additional_data", new JSONObject().put("committed_resource_id", "page")), 0);
            String key = body.getJSONObject("properties").getJSONObject("Capture ID")
                    .getJSONArray("rich_text").getJSONObject(0).getJSONObject("text").getString("content");
            rows.put(key, body);
            if (mode.equals("lost")) throw new IOException();
            return new JSONObject().put("id", "page").put("object", "page");
        }
    }

    private Context context;
    private Outbox store;
    private SharedPreferences prefs;
    private Server server;

    @Before public void setup() {
        context = RuntimeEnvironment.getApplication();
        store = new Outbox(context);
        store.getWritableDatabase().delete("notes", null, null);
        prefs = new Vault(context).prefs;
        prefs.edit().clear().putString("source", SOURCE).commit();
        server = new Server();
    }

    @After public void close() { store.close(); }

    private long sync() { return new Delivery(store, prefs, server).flush(); }

    private void restartAfterBackoff() {
        store.close();
        store = new Outbox(context);
        store.getWritableDatabase().execSQL("UPDATE notes SET due=0");
    }

    @Test public void offlineRestartAndReconnection() throws Exception {
        store.save("A tiny garden on the windowsill");
        Outbox.Note note = store.pending(1).get(0);
        server.mode = "offline";
        assertTrue(sync() >= 5000);
        restartAfterBackoff();
        assertEquals(note.body(), store.pending(1).get(0).body());
        server.mode = "";
        assertEquals(-1, sync());
        assertEquals(0, store.count());
        assertEquals(1, server.posts);
        assertEquals(note.captured(), server.rows.get(note.id()).getJSONObject("properties")
                .getJSONObject("Captured").getJSONObject("date").getString("start"));
        String exact = server.rows.get(note.id()).getJSONObject("properties").getJSONObject("Captured UTC")
                .getJSONArray("rich_text").getJSONObject(0).getJSONObject("text").getString("content");
        assertEquals(OffsetDateTime.parse(note.captured()).toInstant(), OffsetDateTime.parse(exact).toInstant());
        assertTrue(exact.endsWith("Z"));
        assertEquals(24, exact.length());
    }

    @Test public void responseLostAndFailedReconciliation() {
        store.save("Only once");
        server.mode = "lost";
        assertTrue(sync() > 0);
        restartAfterBackoff();
        server.mode = "cannotQuery";
        assertTrue(sync() > 0);
        assertEquals(1, store.count());
        restartAfterBackoff();
        server.mode = "";
        assertEquals(-1, sync());
        assertEquals(1, server.posts);
        assertEquals(2, server.queries);
        assertEquals(0, store.count());
    }

    @Test public void identicalIdeasHaveIndependentIds() {
        store.save("A thought");
        store.save("A thought");
        assertEquals(-1, sync());
        assertEquals(2, server.rows.size());
    }

    @Test public void lostReplyWithBriefReadReplicaLag() {
        store.save("Eventually visible");
        server.mode = "lost";
        assertTrue(sync() > 0);
        restartAfterBackoff();
        server.mode = "delayed";
        assertEquals(-1, sync());
        assertEquals(1, server.posts);
        assertEquals(2, server.queries);
        assertEquals(0, store.count());
    }

    @Test public void saved503DoesNotRepostOnIndexLag() {
        store.save("Committed");
        server.mode = "committed";
        assertTrue(sync() > 0);
        restartAfterBackoff();
        server.mode = "";
        assertTrue(sync() > 0);
        assertEquals(1, server.posts);
        Outbox.Note note = store.pending(1).get(0);
        assertTrue(note.committed());
        server.rows.put(note.id(), new JSONObject());
        restartAfterBackoff();
        assertEquals(-1, sync());
        assertEquals(0, store.count());
    }

    @Test public void retryAfterAndAuthFailuresKeepData() {
        store.save("Queue it");
        server.mode = "rate";
        assertTrue(sync() >= 65000);
        restartAfterBackoff();
        store.retryFirst();
        assertTrue(sync() > 60000);
        assertEquals(1, server.posts);
        prefs.edit().remove("rateLimit").commit();
        server.mode = "denied";
        assertEquals(-1, sync());
        assertTrue(prefs.getBoolean("paused", false));
        assertEquals(1, store.count());
    }

    @Test public void manualRetryClearsLocalDelayAndStillChecksForDuplicates() {
        store.save("Uncertain");
        server.mode = "lost";
        assertTrue(sync() > 0);
        assertTrue(store.pending(1).get(0).due() > System.currentTimeMillis());
        store.retryFirst();
        server.mode = "";
        assertEquals(-1, sync());
        assertEquals(0, store.count());
        assertEquals(1, server.queries);
        assertEquals(1, server.posts);
    }

    @Test public void parsesLinkAndSplitsWithoutBreakingEmoji() throws Exception {
        assertEquals(DB, Notion.databaseId("https://www.notion.so/ideas-" + DB.replace("-", "") + "?v=" + SOURCE));
        String body = "a".repeat(1999) + "🌿" + "b".repeat(4000);
        JSONArray parts = Notion.richText(body);
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < parts.length(); i++) {
            String snippet = parts.getJSONObject(i).getJSONObject("text").getString("content");
            assertTrue(snippet.length() <= 2000);
            assertFalse(Character.isHighSurrogate(snippet.charAt(snippet.length() - 1)));
            result.append(snippet);
        }
        assertEquals(body, result.toString());
    }
}
