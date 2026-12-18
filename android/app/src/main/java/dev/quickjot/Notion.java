package dev.quickjot;

import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;

class Notion {
    static final String OFFLINE = "Can’t reach Notion. Quickjot will try again automatically.";
    static final String CONFIRM = "Notion saved the idea. Waiting for it to appear.";
    private static final String API = "https://api.notion.com/v1";
    private static final DateTimeFormatter UTC = new DateTimeFormatterBuilder().appendInstant(3).toFormatter(Locale.ROOT);
    private static final Pattern ID = Pattern.compile("(?i)([a-f0-9]{8})-?([a-f0-9]{4})-?([a-f0-9]{4})-?([a-f0-9]{4})-?([a-f0-9]{12})/?$");

    record Inbox(String database, String source) {}

    static final class Problem extends IOException {
        final boolean pause;
        final long retryMs;
        final boolean committed;

        Problem(String message, boolean pause, long retryMs, boolean committed) {
            super(message);
            this.pause = pause;
            this.retryMs = retryMs;
            this.committed = committed;
        }

        Problem(String message) {
            this(message, true, 0, false);
        }
    }

    private final String token;
    private long nextRequest;

    Notion(String token) {
        this.token = token;
    }

    static String databaseId(String link) throws Problem {
        String path = Uri.parse(link.trim()).getPath();
        Matcher m = ID.matcher(path == null ? "" : path);
        if (!m.find()) throw new Problem("Paste a Notion database link or ID.");
        return (m.group(1) + "-" + m.group(2) + "-" + m.group(3) + "-" + m.group(4)
                + "-" + m.group(5)).toLowerCase(Locale.ROOT);
    }

    Inbox resolve(String link) throws IOException, JSONException {
        if (!token.matches("[!-~]+")) throw new Problem("Enter the internal connection token.");
        JSONArray sources;
        if (!link.trim().isEmpty()) {
            JSONObject database = request("/databases/" + databaseId(link), null);
            JSONArray ids = database.getJSONArray("data_sources");
            sources = new JSONArray();
            for (int i = 0; i < ids.length(); i++) {
                String id = UUID.fromString(ids.getJSONObject(i).getString("id")).toString();
                sources.put(request("/data_sources/" + id, null));
            }
        } else {
            JSONObject response = request("/search", new JSONObject().put("page_size", 100)
                    .put("filter", new JSONObject().put("property", "object").put("value", "data_source")));
            if (response.optBoolean("has_more")) throw new Problem("Paste the inbox link to choose a database.");
            sources = response.getJSONArray("results");
        }
        List<Inbox> matches = new ArrayList<>();
        for (int i = 0; i < sources.length(); i++) {
            JSONObject source = sources.getJSONObject(i);
            JSONObject props = source.optJSONObject("properties");
            if (props != null && hasType(props, "Idea", "title") && hasType(props, "Captured", "date")
                    && hasType(props, "Captured UTC", "rich_text") && hasType(props, "Capture ID", "rich_text")) {
                matches.add(new Inbox(UUID.fromString(source.getJSONObject("parent").getString("database_id")).toString(),
                        UUID.fromString(source.getString("id")).toString()));
            }
        }
        if (matches.isEmpty()) throw new Problem("Share a database with Idea (title), Captured (date), Captured UTC and Capture ID (text). If you just shared it, paste its link.");
        if (matches.size() != 1) throw new Problem("More than one inbox matches. Paste a link to a database with one inbox.");
        return matches.get(0);
    }

    private static boolean hasType(JSONObject props, String name, String type) {
        JSONObject field = props.optJSONObject(name);
        return field != null && type.equals(field.optString("type"));
    }

    boolean exists(String source, Outbox.Note note) throws IOException, JSONException {
        JSONObject filter = new JSONObject().put("property", "Capture ID")
                .put("rich_text", new JSONObject().put("equals", note.id()));
        JSONArray hits = request("/data_sources/" + source + "/query",
                new JSONObject().put("filter", filter).put("page_size", 1)).getJSONArray("results");
        if (hits.length() == 0) return false;
        if (hits.getJSONObject(0).optString("id").isEmpty()) throw new IOException(OFFLINE);
        return true;
    }

    static JSONArray richText(String text) throws JSONException {
        JSONArray values = new JSONArray();
        for (int start = 0; start < text.length(); ) {
            int end = Math.min(start + 2000, text.length());
            if (Character.isHighSurrogate(text.charAt(end - 1)) && end < text.length()) end--;
            values.put(new JSONObject().put("type", "text").put("text",
                    new JSONObject().put("content", text.substring(start, end))));
            start = end;
        }
        return values;
    }

    void create(String source, Outbox.Note note) throws IOException, JSONException {
        // Notion rounds date properties to the minute. Preserve milliseconds for sorting.
        String exact = UTC.format(OffsetDateTime.parse(note.captured()).toInstant());
        JSONObject properties = new JSONObject()
                .put("Idea", new JSONObject().put("title", richText(note.body())))
                .put("Captured", new JSONObject().put("date", new JSONObject().put("start", note.captured())))
                .put("Captured UTC", new JSONObject().put("rich_text", richText(exact)))
                .put("Capture ID", new JSONObject().put("rich_text", richText(note.id())));
        JSONObject page = request("/pages", new JSONObject().put("parent",
                new JSONObject().put("type", "data_source_id").put("data_source_id", source))
                .put("properties", properties));
        if (!"page".equals(page.optString("object")) || page.optString("id").isEmpty())
            throw new IOException(OFFLINE);
    }

    JSONObject request(String path, JSONObject body) throws IOException, JSONException {
        long wait = nextRequest - android.os.SystemClock.elapsedRealtime();
        if (wait > 0) android.os.SystemClock.sleep(wait);
        nextRequest = android.os.SystemClock.elapsedRealtime() + 400;
        HttpURLConnection conn = (HttpURLConnection) new URL(API + path).openConnection();
        try {
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(15000);
            conn.setRequestProperty("Authorization", "Bearer " + token);
            conn.setRequestProperty("Notion-Version", "2026-03-11");
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setRequestProperty("User-Agent", "Quickjot/1.0");
            if (body != null) {
                byte[] json = body.toString().getBytes(UTF_8);
                conn.setRequestMethod("POST");
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(json.length);
                try (OutputStream out = conn.getOutputStream()) {
                    out.write(json);
                }
            }
            int status = conn.getResponseCode();
            if (status >= 200 && status < 300) return read(conn.getInputStream());
            JSONObject error;
            try {
                error = read(conn.getErrorStream());
            } catch (JSONException | IOException ignored) {
                error = new JSONObject();
            }
            throw apiError(status, error, conn.getHeaderFieldInt("Retry-After", 0));
        } finally {
            conn.disconnect();
        }
    }

    private static JSONObject read(InputStream stream) throws IOException, JSONException {
        if (stream == null) return new JSONObject();
        try (InputStream input = stream; ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            for (int n; (n = input.read(buffer)) != -1; ) bytes.write(buffer, 0, n);
            return new JSONObject(bytes.toString("UTF-8"));
        }
    }

    static Problem apiError(int status, JSONObject error, int retrySeconds) {
        JSONObject extra = error.optJSONObject("additional_data");
        if (status == 503 && extra != null && (extra.has("committed_resource_id")
                || extra.optString("retry_guidance").contains("Do not repeat the write.")))
            return new Problem(CONFIRM, false, 0, true);
        if (status == 401) return new Problem("The token was rejected. Check the connection token.");
        if (status == 403) return new Problem("Give the connection permission to read and insert content.");
        if (status == 404) return new Problem("Share the inbox database with the connection, then try again.");
        if ((status == 429 || status == 529) && !"public_api_request_blocked".equals(error.optString("code")))
            return new Problem("Notion is busy. Quickjot will retry.", false, retrySeconds * 1000L, false);
        if (status == 408 || status == 409 || status >= 500)
            return new Problem(OFFLINE, false, retrySeconds * 1000L, false);
        return new Problem("Notion returned " + status + ". Check the inbox fields and permissions.");
    }
}
