package dev.quickjot;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** Inbox data is fetched only while browsing. Only pending edits need a local copy. */
final class Recent {
    record Item(String page, String id, String body, Instant captured, boolean screenshot,
                boolean done, boolean syncing) {
        Item(String page, String id, String body, Instant captured, boolean screenshot) {
            this(page, id, body, captured, screenshot, false, false);
        }
        boolean local() { return page == null; }
        String url() { return "https://www.notion.so/" + page.replace("-", ""); }
    }
    record Batch(List<Item> items, String next, boolean hasDone) {}

    /** A listed idea, with its search text worked out once instead of on every keystroke. */
    static final class Row {
        final Item item;
        final String search;
        String time;

        Row(Item item) {
            this.item = item;
            search = item.body().toLowerCase(Locale.ROOT);
        }
    }

    // The first page of each view, so that reopening the inbox has something to show. It lives as long
    // as the process and is never written to disk.
    private static final Batch[] firstPages = new Batch[2];
    private static String cachedSource;

    static synchronized Batch cached(Vault vault, boolean completed) {
        return vault.connected() && vault.source().equals(cachedSource) ? firstPages[completed ? 1 : 0] : null;
    }

    void cache(Vault vault, boolean completed, Batch batch) {
        synchronized (Recent.class) {
            // A page can arrive after its inbox was disconnected or replaced.
            if (!vault.connected() || !vault.source().equals(source)) return;
            if (!source.equals(cachedSource)) forget();
            cachedSource = source;
            firstPages[completed ? 1 : 0] = batch;
        }
    }

    static synchronized void forget() {
        cachedSource = null;
        Arrays.fill(firstPages, null);
    }

    /** A tick moves the idea to the other view, and only Notion can say where it goes there. */
    static synchronized void forget(Item item) {
        for (int i = 0; i < 2; i++) {
            Batch page = firstPages[i];
            if (page == null) continue;
            List<Item> items = new ArrayList<>(page.items());
            if (items.removeIf(entry -> entry.id().equals(item.id())))
                firstPages[i] = new Batch(items, page.next(), page.hasDone());
        }
    }

    private final Notion api;
    private final String source;
    private boolean hasDone = true;

    Recent(Notion api, String source) {
        this.api = api;
        this.source = source;
    }

    Batch fetch(String cursor) throws IOException, JSONException {
        return fetch(cursor, false);
    }

    Batch fetch(String cursor, boolean completed) throws IOException, JSONException {
        if (!hasDone && completed) return new Batch(Collections.emptyList(), null, false);
        JSONObject body = new JSONObject().put("page_size", 30).put("start_cursor", cursor)
                .put("sorts", new JSONArray().put(descending("Captured")).put(descending("Captured UTC")));
        if (hasDone) body.put("filter", new JSONObject().put("property", "Done")
                .put("checkbox", new JSONObject().put("equals", completed)));
        String path = "/data_sources/" + source + "/query";
        JSONObject result;
        try {
            result = api.request(path, body);
        } catch (Notion.Problem e) {
            // Done was optional in 1.0. Check the schema before dropping that filter.
            if (!hasDone || e.status != 400) throw e;
            JSONObject properties = api.request("/data_sources/" + source, null).getJSONObject("properties");
            if (properties.has("Done")) throw e;
            hasDone = false;
            if (completed) return new Batch(Collections.emptyList(), null, false);
            body.remove("filter");
            result = api.request(path, body);
        }

        List<Item> items = new ArrayList<>();
        JSONArray rows = result.getJSONArray("results");
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            if (row.optBoolean("archived") || row.optBoolean("in_trash")) continue;
            String page = UUID.fromString(row.getString("id")).toString();
            JSONObject properties = row.getJSONObject("properties");
            JSONObject done = properties.optJSONObject("Done");
            if ((done != null && done.optBoolean("checkbox")) != completed) continue;
            String title = read(properties, "Idea", "title");
            String captureId = read(properties, "Capture ID", "rich_text");
            JSONObject date = properties.getJSONObject("Captured").optJSONObject("date");
            Instant instant = firstTime(read(properties, "Captured UTC", "rich_text"),
                    date == null ? "" : date.optString("start"), row.optString("created_time"));
            JSONObject icon = row.optJSONObject("icon");
            boolean image = icon != null && Notion.CAMERA.equals(icon.optString("emoji"));
            items.add(new Item(page, captureId.isEmpty() ? page : captureId, title.isEmpty() ? "Untitled" : title,
                    instant, image, completed, false));
        }
        return new Batch(items, result.optBoolean("has_more") ? result.getString("next_cursor") : null, hasDone);
    }

    static List<Item> merge(List<Outbox.Note> local, List<Item> remote, String query, boolean images) {
        return merge(local, remote, query, images, Collections.emptyList(), false);
    }

    static List<Item> merge(List<Outbox.Note> local, List<Item> remote, String query,
                            boolean images, List<Outbox.Check> changes, boolean completed) {
        List<Item> items = new ArrayList<>();
        for (Row row : filter(merge(local, remote, changes), query, images, completed)) items.add(row.item);
        return items;
    }

    static List<Row> merge(List<Outbox.Note> local, List<Item> remote, List<Outbox.Check> changes) {
        Map<String, Item> byId = new HashMap<>();
        for (Outbox.Note note : local) {
            byId.put(note.id(), new Item(null, note.id(), note.body(),
                    OffsetDateTime.parse(note.captured()).toInstant(), note.screenshot()));
        }
        // A successful send can be visible remotely just before the local DELETE.
        for (Item item : remote) byId.put(item.id(), item);
        for (Outbox.Check change : changes) byId.put(change.item().id(), change.item());
        List<Row> rows = new ArrayList<>(byId.size());
        for (Item item : byId.values()) rows.add(new Row(item));
        rows.sort((a, b) -> b.item.captured().compareTo(a.item.captured()));
        return rows;
    }

    static List<Row> filter(List<Row> rows, String query, boolean images, boolean completed) {
        String search = query.trim().toLowerCase(Locale.ROOT);
        List<Row> shown = new ArrayList<>();
        for (Row row : rows)
            if (row.item.done() == completed && (!images || row.item.screenshot()) && row.search.contains(search))
                shown.add(row);
        return shown;
    }

    private static JSONObject descending(String field) throws JSONException {
        return new JSONObject().put("property", field).put("direction", "descending");
    }

    private static String read(JSONObject props, String property, String type) throws JSONException {
        JSONArray parts = props.getJSONObject(property).getJSONArray(type);
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < parts.length(); i++) {
            JSONObject part = parts.getJSONObject(i);
            JSONObject raw = part.optJSONObject("text");
            text.append(part.optString("plain_text", raw == null ? "" : raw.optString("content")));
        }
        return text.toString();
    }

    private static Instant firstTime(String... choices) {
        for (String value : choices) {
            try { return OffsetDateTime.parse(value).toInstant(); }
            catch (DateTimeParseException ignored) {}
        }
        return Instant.EPOCH;
    }

    byte[] image(Item item) throws IOException, JSONException {
        JSONArray children = api.request("/blocks/" + item.page() + "/children?page_size=20", null)
                .getJSONArray("results");
        for (int i = 0; i < children.length(); i++) {
            JSONObject image = children.getJSONObject(i).optJSONObject("image");
            if (image != null && "file".equals(image.optString("type"))) {
                return download(new URL(image.getJSONObject("file").getString("url")));
            }
        }
        throw new IOException("Missing screenshot");
    }

    // Signed Notion file URLs carry their own authorization. Never send the connection
    // token, follow redirects or load arbitrary external images embedded in a page.
    static boolean trusted(URL url) {
        String host = url.getHost().toLowerCase(Locale.ROOT);
        return "https".equals(url.getProtocol()) && url.getUserInfo() == null
                && (url.getPort() == -1 || url.getPort() == 443)
                && (host.endsWith(".notion.so") || host.endsWith(".notion.com")
                || host.endsWith(".notion-static.com")
                || host.matches("(?:[a-z0-9.-]+\\.)?s3(?:[.-][a-z0-9-]+)?\\.amazonaws\\.com"));
    }

    private static byte[] download(URL url) throws IOException {
        if (!trusted(url)) throw new IOException("Unexpected host");
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setUseCaches(false);
        connection.setConnectTimeout(8000);
        connection.setReadTimeout(12000);
        try {
            if (connection.getResponseCode() != 200) throw new IOException("Preview unavailable");
            try (InputStream input = connection.getInputStream();
                 ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[16384];
                for (int n; (n = input.read(buffer)) != -1; ) {
                    if (output.size() + n > Screenshots.MAX_BYTES) throw new IOException("Image too large");
                    output.write(buffer, 0, n);
                }
                return output.toByteArray();
            }
        } finally {
            connection.disconnect();
        }
    }
}
