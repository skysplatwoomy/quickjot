package dev.quickjot;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.os.Looper;
import android.view.View;
import android.widget.EditText;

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
import org.robolectric.annotation.GraphicsMode;

import java.io.IOException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class ScreenshotTest {
    private static final OffsetDateTime TIME = OffsetDateTime.parse("2026-12-16T09:35:34.975+05:30");
    private static final byte[] PHOTO = new byte[]{(byte) 0xff, (byte) 0xd8, 42, (byte) 0xff, (byte) 0xd9};
    private Context context;
    private Outbox db;
    private SharedPreferences prefs;
    private final UploadServer server = new UploadServer();

    @Before public void setup() {
        context = RuntimeEnvironment.getApplication();
        db = new Outbox(context);
        db.getWritableDatabase().delete("notes", null, null);
        prefs = new Vault(context).prefs;
        prefs.edit().clear().putString("source", DeliveryTest.SOURCE).commit();
    }

    @After public void close() { db.close(); }

    @Test public void upgradeKeepsOldRetryMetadataAndDoesNotLoadBlobsWithTitles() {
        db.close();
        context.deleteDatabase("quickjot.db");
        try (SQLiteDatabase legacy = context.openOrCreateDatabase("quickjot.db", Context.MODE_PRIVATE, null)) {
            legacy.execSQL("CREATE TABLE notes (id TEXT PRIMARY KEY,body TEXT NOT NULL,captured TEXT NOT NULL,"
                    + "attempts INTEGER NOT NULL DEFAULT 0,due INTEGER NOT NULL DEFAULT 0,committed INTEGER NOT NULL DEFAULT 0)");
            legacy.execSQL("INSERT INTO notes VALUES ('old','Existing',?,3,456,1)", new Object[]{TIME.toString()});
            legacy.setVersion(1);
        }
        db = new Outbox(context);
        Outbox.Note old = db.pending(1).get(0);
        assertEquals("Existing", old.body());
        assertEquals(TIME.toString(), old.captured());
        assertEquals(3, old.attempts());
        assertEquals(456, old.due());
        assertTrue(old.committed());
        assertFalse(old.screenshot());
        byte[] large = new byte[Screenshots.MAX_BYTES];
        large[100] = 19;
        db.save("", TIME, large);
        db.save("Second", TIME, PHOTO);
        assertEquals(3, db.pending(100).size());
        assertEquals("Second", db.recent(1).get(0).body());
        Outbox.Note note = db.pending(2).get(1);
        assertArrayEquals(large, db.screenshot(note.id()));
        db.delivered(note, "test-page");
        assertNull(db.screenshot(note.id()));
        assertEquals(2, db.count());
    }

    @Test public void emptyOrOversizeImagesNeverLeaveAPartialPage() {
        assertThrows(IllegalArgumentException.class, () -> db.save("Draft", TIME, new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> db.save("Draft", TIME, new byte[Screenshots.MAX_BYTES + 1]));
        assertThrows(IllegalArgumentException.class, () -> db.save("x".repeat(20001), TIME, PHOTO));
        assertEquals(0, db.count());
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void readableJpegAndBlockedScreenRejection() {
        Bitmap image = Bitmap.createBitmap(120, 340, Bitmap.Config.ARGB_8888);
        image.eraseColor(Color.BLACK);
        for (int x = 0; x < image.getWidth(); x++) image.setPixel(x, 2, Color.RED);
        assertThrows(IllegalArgumentException.class, () -> Screenshots.encode(image));
        for (int y = 90; y < 180; y++)
            for (int x = 33; x < 90; x++) image.setPixel(x, y, Color.GREEN);
        byte[] bytes = Screenshots.encode(image);
        assertTrue(bytes.length <= Screenshots.MAX_BYTES);
        Bitmap result = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
        assertEquals(120, result.getWidth());
        assertEquals(340, result.getHeight());
        assertTrue(Color.green(result.getPixel(60, 125)) > 235);
        assertFalse(image.isRecycled());
    }

    @Test public void aFrameIsNeverSavedOrReusedAfterDismissal() {
        QuickjotAssistant.Frame frame = new QuickjotAssistant.Frame();
        Bitmap image = Bitmap.createBitmap(18, 18, Bitmap.Config.ARGB_8888);
        frame.receive(image);
        assertSame(image, frame.image());
        frame.close();
        frame.receive(image);
        frame.close();
        assertNull(frame.image());
        assertEquals(0, db.count());
        QuickjotAssistant.Frame open = new QuickjotAssistant.Frame();
        open.receive(image);
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(119));
        assertSame(image, open.image());
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1));
        assertNull(open.image());
    }

    @Test public void projectionCancelPreservesDraftAndDoesNotSave() {
        CaptureActivity activity = Robolectric.buildActivity(CaptureActivity.class).setup().get();
        EditText draft = activity.findViewById(R.id.idea);
        draft.setText("Keep the idea");
        activity.findViewById(R.id.screenshot).performClick();
        activity.onActivityResult(71, android.app.Activity.RESULT_CANCELED, null);
        assertTrue(draft.isEnabled());
        assertEquals("Keep the idea", draft.getText().toString());
        assertEquals(View.VISIBLE, activity.findViewById(R.id.screenshot).getVisibility());
        assertFalse(activity.isFinishing());
        assertEquals(0, db.count());
        activity.finish();
    }

    private long flush() { return new Delivery(db, prefs, server).flush(); }
    private void reboot() {
        db.close();
        db = new Outbox(context);
        db.retryFirst();
    }

    @Test public void offlineRestartFileAndPageBothLoseReplies() throws Exception {
        db.save("  Lights  ", TIME, PHOTO);
        Outbox.Note note = db.pending(1).get(0);
        server.offline = true;
        assertTrue(flush() > 0);
        reboot();
        assertArrayEquals(PHOTO, db.screenshot(note.id()));
        server.offline = false;
        server.loseUpload = true;
        assertTrue(flush() > 0);
        reboot();
        assertEquals(server.uploadId, db.pending(1).get(0).uploadId());
        assertEquals(0, server.pagePosts);
        server.losePage = true;
        assertTrue(flush() > 0);
        reboot();
        assertEquals(1, server.pagePosts);
        assertEquals(1, db.count());
        assertEquals(-1, flush());
        assertEquals(1, server.slots);
        assertEquals(1, server.sends);
        assertEquals(1, server.pagePosts);
        assertEquals(0, db.count());
        assertNull(db.screenshot(note.id()));
        JSONObject saved = server.payload;
        assertEquals(Notion.CAMERA, saved.getJSONObject("icon").getString("emoji"));
        assertEquals(server.uploadId, saved.getJSONArray("children").getJSONObject(0)
                .getJSONObject("image").getJSONObject("file_upload").getString("id"));
        JSONObject props = saved.getJSONObject("properties");
        assertEquals(TIME.toString(), props.getJSONObject("Captured").getJSONObject("date").getString("start"));
        assertEquals("Lights", props.getJSONObject("Idea").getJSONArray("title").getJSONObject(0)
                .getJSONObject("text").getString("content"));
        assertEquals(TIME.toInstant().toString(), props.getJSONObject("Captured UTC").getJSONArray("rich_text")
                .getJSONObject(0).getJSONObject("text").getString("content"));
    }

    @Test public void expiredUploadIsReplacedAndImageOnlyHasReadableTitle() {
        db.save("  ", TIME, PHOTO);
        assertEquals("Screenshot", db.pending(1).get(0).body());
        server.loseUpload = true;
        assertTrue(flush() > 0);
        server.status = "expired";
        reboot();
        assertEquals(-1, flush());
        assertEquals(2, server.slots);
        assertEquals(2, server.sends);
        assertEquals(1, server.pagePosts);
    }

    @Test public void committedFileIsNotTreatedAsCommittedPage() {
        db.save("Lake", TIME, PHOTO);
        server.file503 = true;
        assertTrue(flush() > 0);
        assertFalse(db.pending(1).get(0).committed());
        reboot();
        assertEquals(-1, flush());
        assertEquals(1, server.pagePosts);
        assertEquals(1, server.sends);
    }

    private static final class UploadServer extends Notion {
        String status, uploadId;
        int slots, sends, pagePosts;
        boolean offline, loseUpload, losePage, file503;
        JSONObject payload;
        final Set<String> ids = new HashSet<>();

        UploadServer() { super("fake"); }

        private JSONObject slot() throws JSONException {
            return new JSONObject().put("object", "file_upload").put("status", status).put("id", uploadId);
        }

        @Override JSONObject request(String path, JSONObject body) throws IOException, JSONException {
            if (offline) throw new IOException();
            if (path.endsWith("/query")) {
                String key = body.getJSONObject("filter").getJSONObject("rich_text").getString("equals");
                JSONArray hits = new JSONArray();
                if (ids.contains(key)) hits.put(new JSONObject().put("id", "found"));
                return new JSONObject().put("results", hits);
            }
            if (path.equals("/file_uploads")) {
                assertEquals("image/jpeg", body.getString("content_type"));
                assertEquals("single_part", body.getString("mode"));
                slots++;
                uploadId = UUID.randomUUID().toString();
                status = "pending";
                return slot();
            }
            if (path.equals("/file_uploads/" + uploadId)) {
                assertNull(body);
                return slot();
            }
            assertEquals("/pages", path);
            payload = body;
            pagePosts++;
            ids.add(body.getJSONObject("properties").getJSONObject("Capture ID").getJSONArray("rich_text")
                    .getJSONObject(0).getJSONObject("text").getString("content"));
            if (losePage) throw new IOException();
            return new JSONObject().put("id", "created").put("object", "page");
        }

        @Override JSONObject sendImage(String id, byte[] image) throws IOException, JSONException {
            assertEquals(uploadId, id);
            assertArrayEquals(PHOTO, image);
            sends++;
            status = "uploaded";
            if (file503) throw new Problem("Stored file", false, 0, true);
            if (loseUpload) {
                loseUpload = false;
                throw new IOException();
            }
            return slot();
        }
    }
}
