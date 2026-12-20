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
    static final String CAMERA = "📸";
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
        int status;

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

    String findPage(String source, String captureId) throws IOException, JSONException {
        JSONObject filter = new JSONObject().put("property", "Capture ID")
                .put("rich_text", new JSONObject().put("equals", captureId));
        JSONArray hits = request("/data_sources/" + source + "/query",
                new JSONObject().put("filter", filter).put("page_size", 1)).getJSONArray("results");
        if (hits.length() == 0) return null;
        String id = hits.getJSONObject(0).optString("id");
        if (id.isEmpty()) throw new IOException(OFFLINE);
        return id;
    }

    void setDone(String source, Recent.Item item) throws IOException, JSONException {
        String id = item.local() ? findPage(source, item.id()) : item.page();
        if (id == null) throw new Problem("Waiting for the idea to appear in Notion.", false, 0, false);
        if (!ID.matcher(id).matches() || id.contains("/")) throw new IOException(OFFLINE);
        JSONObject properties = new JSONObject().put("Done", new JSONObject().put("checkbox", item.done()));
        JSONObject result;
        try {
            result = patch("/pages/" + id, new JSONObject().put("properties", properties));
        } catch (Problem e) {
            if (e.status == 403)
                throw new Problem("Ticks saved locally. Enable Update content in Notion, then choose Retry now.");
            if (e.status == 400)
                throw new Problem("Add a Done checkbox to the Notion inbox, then choose Retry now.");
            throw e;
        }
        if (!"page".equals(result.optString("object")) || !id.equals(result.optString("id"))
                || result.getJSONObject("properties").getJSONObject("Done").getBoolean("checkbox") != item.done())
            throw new IOException(OFFLINE);
    }

    JSONObject patch(String path, JSONObject body) throws IOException, JSONException {
        return exchange("PATCH", path, "application/json", body.toString().getBytes(UTF_8));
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

    String create(String source, Outbox.Note note, String attachment) throws IOException, JSONException {
        // Notion rounds date properties to the minute. Preserve milliseconds for sorting.
        String exact = UTC.format(OffsetDateTime.parse(note.captured()).toInstant());
        JSONObject properties = new JSONObject()
                .put("Idea", new JSONObject().put("title", richText(note.body())))
                .put("Captured", new JSONObject().put("date", new JSONObject().put("start", note.captured())))
                .put("Captured UTC", new JSONObject().put("rich_text", richText(exact)))
                .put("Capture ID", new JSONObject().put("rich_text", richText(note.id())));
        JSONObject payload = new JSONObject().put("parent",
                new JSONObject().put("type", "data_source_id").put("data_source_id", source))
                .put("properties", properties);
        if (note.screenshot()) {
            if (attachment == null) throw new IOException("Missing upload");
            JSONObject image = new JSONObject().put("type", "file_upload")
                    .put("file_upload", new JSONObject().put("id", attachment));
            payload.put("icon", new JSONObject().put("type", "emoji").put("emoji", CAMERA))
                    .put("children", new JSONArray().put(new JSONObject()
                            .put("object", "block").put("type", "image").put("image", image)));
        }
        JSONObject page = request("/pages", payload);
        if (!"page".equals(page.optString("object")) || page.optString("id").isEmpty())
            throw new IOException(OFFLINE);
        return page.getString("id");
    }

    String upload(Outbox store, Outbox.Note note) throws IOException, JSONException {
        String id = note.uploadId();
        if (id != null) {
            // A response may have been lost after the bytes reached Notion.
            try {
                JSONObject remote = request("/file_uploads/" + id, null);
                checkUpload(remote, id);
                switch (remote.getString("status")) {
                    case "uploaded": return id;
                    case "pending": break;
                    case "expired": case "failed": id = null; break;
                    default: throw new IOException("Unknown upload status");
                }
            } catch (Problem e) {
                if (e.status != 404) throw e;
                id = null;
            }
        }
        byte[] image = store.screenshot(note.id());
        if (image == null || image.length == 0) throw new Problem("Can’t read the saved screenshot.");
        if (id == null) {
            JSONObject slot = request("/file_uploads", new JSONObject().put("mode", "single_part")
                    .put("filename", "Quickjot.jpg").put("content_type", "image/jpeg"));
            id = slot.getString("id");
            if (!ID.matcher(id).matches() || id.contains("/")) throw new IOException("Invalid upload ID");
            checkUpload(slot, id);
            store.rememberUpload(note.id(), id);
        }
        JSONObject sent = sendImage(id, image);
        checkUpload(sent, id);
        if (!"uploaded".equals(sent.getString("status"))) throw new IOException("Upload incomplete");
        return id;
    }

    private static void checkUpload(JSONObject data, String id) throws IOException {
        if (!"file_upload".equals(data.optString("object")) || !id.equals(data.optString("id")))
            throw new IOException("Invalid upload response");
    }

    JSONObject sendImage(String id, byte[] image) throws IOException, JSONException {
        String boundary = "quickjot-" + UUID.randomUUID();
        String head = "--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; "
                + "filename=\"Quickjot.jpg\"\r\nContent-Type: image/jpeg\r\n\r\n";
        String end = "\r\n--" + boundary + "--\r\n";
        return exchange("POST", "/file_uploads/" + id + "/send", "multipart/form-data; boundary=" + boundary,
                head.getBytes(UTF_8), image, end.getBytes(UTF_8));
    }

    JSONObject request(String path, JSONObject body) throws IOException, JSONException {
        if (body == null) return exchange("GET", path, "application/json");
        return exchange("POST", path, "application/json", body.toString().getBytes(UTF_8));
    }

    private JSONObject exchange(String method, String path, String contentType, byte[]... parts)
            throws IOException, JSONException {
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
            conn.setRequestProperty("Content-Type", contentType);
            conn.setRequestProperty("User-Agent", "Quickjot/1.1");
            if (parts.length != 0) {
                int size = 0;
                for (byte[] part : parts) size += part.length;
                conn.setRequestMethod(method);
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(size);
                try (OutputStream out = conn.getOutputStream()) {
                    for (byte[] part : parts) out.write(part);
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
            Problem problem = apiError(status, error, conn.getHeaderFieldInt("Retry-After", 0));
            problem.status = status;
            throw problem;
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
