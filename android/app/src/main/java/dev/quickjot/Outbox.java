package dev.quickjot;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

final class Outbox extends SQLiteOpenHelper {
    record Note(String id, String body, String captured, int attempts, long due, boolean committed,
                boolean screenshot, String uploadId) {}

    record Check(Recent.Item item, String revision, int attempts, long due, String error) {}

    private static Outbox instance;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern(
            "uuuu-MM-dd'T'HH:mm:ss.SSSXXX", java.util.Locale.ROOT);

    static synchronized Outbox get(Context context) {
        if (instance == null) instance = new Outbox(context.getApplicationContext());
        return instance;
    }

    Outbox(Context context) {
        super(context, "quickjot.db", null, 3);
        setWriteAheadLoggingEnabled(true);
    }

    @Override public void onConfigure(SQLiteDatabase db) {
        db.execSQL("PRAGMA synchronous = FULL");
        try (Cursor c = db.rawQuery("PRAGMA secure_delete = ON", null)) { c.moveToFirst(); }
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE notes (id TEXT PRIMARY KEY, body TEXT NOT NULL, captured TEXT NOT NULL,"
                + " attempts INTEGER NOT NULL DEFAULT 0, due INTEGER NOT NULL DEFAULT 0,"
                + " committed INTEGER NOT NULL DEFAULT 0, screenshot BLOB, upload_id TEXT)");
        createChecks(db);
    }

    private static void createChecks(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE checks (id TEXT PRIMARY KEY, page TEXT, body TEXT NOT NULL,"
                + " captured TEXT NOT NULL, image INTEGER NOT NULL, done INTEGER NOT NULL,"
                + " revision TEXT NOT NULL, attempts INTEGER NOT NULL DEFAULT 0,"
                + " due INTEGER NOT NULL DEFAULT 0, error TEXT NOT NULL DEFAULT '')");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE notes ADD COLUMN screenshot BLOB");
            db.execSQL("ALTER TABLE notes ADD COLUMN upload_id TEXT");
        }
        if (oldVersion < 3) createChecks(db);
    }

    void save(String text) {
        save(text, OffsetDateTime.now(), null);
    }

    void save(String text, OffsetDateTime captured, byte[] screenshot) {
        String body = text.trim();
        if (screenshot != null) {
            if (screenshot.length == 0 || screenshot.length > Screenshots.MAX_BYTES)
                throw new IllegalArgumentException("Couldn’t prepare this screenshot. Try again.");
            if (body.isEmpty()) body = "Screenshot";
        }
        if (body.isEmpty()) throw new IllegalArgumentException("Type an idea first.");
        if (body.codePointCount(0, body.length()) > 20000)
            throw new IllegalArgumentException("Split this into ideas of up to 20,000 characters.");
        ContentValues values = new ContentValues();
        values.put("id", UUID.randomUUID().toString());
        values.put("body", body);
        values.put("captured", captured.format(TIME));
        if (screenshot != null) values.put("screenshot", screenshot);
        // The image and the text commit together and are removed by the same DELETE.
        getWritableDatabase().insertOrThrow("notes", null, values);
    }

    /** Opens the queue and loads the clock and random source, so that a save pays only for its own commit. */
    int open() {
        OffsetDateTime.now().format(TIME);
        UUID.randomUUID();
        return count();
    }

    int count() {
        try (Cursor cursor = getReadableDatabase().rawQuery(
                "SELECT COUNT(*) FROM (SELECT id FROM notes UNION SELECT id FROM checks)", null)) {
            cursor.moveToFirst();
            return cursor.getInt(0);
        }
    }

    // Coalesce repeated taps. Only a response for the current revision may clear it.
    void check(Recent.Item item, boolean done) {
        ContentValues values = new ContentValues();
        values.put("id", item.id());
        values.put("page", item.page());
        values.put("body", item.body());
        values.put("captured", item.captured().toString());
        values.put("image", item.screenshot());
        values.put("done", done);
        values.put("revision", UUID.randomUUID().toString());
        getWritableDatabase().replaceOrThrow("checks", null, values);
    }

    List<Check> checks() {
        List<Check> changes = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT page, id, body, captured, image, done, revision, attempts, due, error"
                        + " FROM checks ORDER BY due < 0, due, rowid", null)) {
            while (c.moveToNext()) {
                Recent.Item item = new Recent.Item(c.getString(0), c.getString(1), c.getString(2),
                        java.time.Instant.parse(c.getString(3)), c.getInt(4) == 1, c.getInt(5) == 1, true);
                changes.add(new Check(item, c.getString(6), c.getInt(7), c.getLong(8), c.getString(9)));
            }
        }
        return changes;
    }

    void checked(Check change) {
        getWritableDatabase().delete("checks", "id=? AND revision=?",
                new String[]{change.item().id(), change.revision()});
    }

    void deferCheck(Check change, String error, long until) {
        getWritableDatabase().execSQL("UPDATE checks SET error=?, due=?, attempts=attempts+1"
                        + " WHERE id=? AND revision=?",
                new Object[]{error, until, change.item().id(), change.revision()});
    }

    List<Note> pending(int limit) {
        return notes(limit, false);
    }

    List<Note> recent(int limit) {
        return notes(limit, true);
    }

    private List<Note> notes(int limit, boolean newestFirst) {
        List<Note> notes = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT id, body, captured, attempts, due, committed, screenshot IS NOT NULL, upload_id"
                        + " FROM notes ORDER BY rowid " + (newestFirst ? "DESC" : "ASC") + " LIMIT ?",
                new String[]{String.valueOf(limit)})) {
            while (c.moveToNext())
                notes.add(new Note(c.getString(0), c.getString(1), c.getString(2),
                        c.getInt(3), c.getLong(4), c.getInt(5) == 1, c.getInt(6) == 1, c.getString(7)));
        }
        return notes;
    }

    byte[] screenshot(String id) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT screenshot FROM notes WHERE id=?", new String[]{id})) {
            return c.moveToFirst() ? c.getBlob(0) : null;
        }
    }

    void rememberUpload(String id, String uploadId) {
        getWritableDatabase().execSQL("UPDATE notes SET upload_id=? WHERE id=?", new Object[]{uploadId, id});
    }

    void beginAttempt(Note note, long now) {
        getWritableDatabase().execSQL("UPDATE notes SET attempts=attempts+1, due=? WHERE id=?",
                new Object[]{now + 60000, note.id()});
    }

    void defer(Note note, long until, boolean committed) {
        getWritableDatabase().execSQL("UPDATE notes SET due=?, committed=? WHERE id=?",
                new Object[]{until, committed || note.committed() ? 1 : 0, note.id()});
    }

    void retryFirst() {
        // Leave the attempt count and committed flag intact for reconciliation.
        getWritableDatabase().execSQL("UPDATE notes SET due=0 WHERE rowid=(SELECT min(rowid) FROM notes)");
        getWritableDatabase().execSQL("UPDATE checks SET due=0 WHERE due<>0");
    }

    void delivered(Note note, String page) {
        // Preserve the page link for pending checks when the local image is removed.
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransactionNonExclusive();
        try {
            db.execSQL("UPDATE checks SET page=? WHERE id=?", new Object[]{page, note.id()});
            db.delete("notes", "id=?", new String[]{note.id()});
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }
}
