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
    record Note(String id, String body, String captured, int attempts, long due, boolean committed) {}

    private static Outbox instance;

    static synchronized Outbox get(Context context) {
        if (instance == null) instance = new Outbox(context.getApplicationContext());
        return instance;
    }

    Outbox(Context context) {
        super(context, "quickjot.db", null, 1);
        setWriteAheadLoggingEnabled(true);
    }

    @Override public void onConfigure(SQLiteDatabase db) {
        db.execSQL("PRAGMA synchronous = FULL");
        try (Cursor c = db.rawQuery("PRAGMA secure_delete = ON", null)) { c.moveToFirst(); }
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE notes (id TEXT PRIMARY KEY, body TEXT NOT NULL, captured TEXT NOT NULL,"
                + " attempts INTEGER NOT NULL DEFAULT 0, due INTEGER NOT NULL DEFAULT 0,"
                + " committed INTEGER NOT NULL DEFAULT 0)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        throw new IllegalStateException("Unknown queue version");
    }

    void save(String text) {
        String body = text.trim();
        if (body.isEmpty()) throw new IllegalArgumentException("Type an idea first.");
        if (body.codePointCount(0, body.length()) > 20000)
            throw new IllegalArgumentException("Split this into ideas of up to 20,000 characters.");
        ContentValues values = new ContentValues();
        values.put("id", UUID.randomUUID().toString());
        values.put("body", body);
        values.put("captured", OffsetDateTime.now().format(DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSSXXX", java.util.Locale.ROOT)));
        getWritableDatabase().insertOrThrow("notes", null, values);
    }

    int count() {
        try (Cursor cursor = getReadableDatabase().rawQuery("SELECT COUNT(*) FROM notes", null)) {
            cursor.moveToFirst();
            return cursor.getInt(0);
        }
    }

    List<Note> pending(int limit) {
        List<Note> notes = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT id, body, captured, attempts, due, committed FROM notes ORDER BY rowid LIMIT ?",
                new String[]{String.valueOf(limit)})) {
            while (c.moveToNext())
                notes.add(new Note(c.getString(0), c.getString(1), c.getString(2),
                        c.getInt(3), c.getLong(4), c.getInt(5) == 1));
        }
        return notes;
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
    }

    void delivered(Note note) {
        getWritableDatabase().delete("notes", "id=?", new String[]{note.id()});
    }
}
