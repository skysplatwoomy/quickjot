package dev.quickjot;

import android.content.SharedPreferences;

import org.json.JSONException;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/** Called on the sync executor only. Returns a delay in ms, or -1 for no scheduled retry. */
final class Delivery {
    private final Outbox store;
    private final SharedPreferences prefs;
    private final Notion api;
    private final String source;

    Delivery(Outbox store, SharedPreferences prefs, Notion api) {
        this.store = store;
        this.prefs = prefs;
        this.api = api;
        this.source = prefs.getString("source", "");
    }

    @android.annotation.SuppressLint("ApplySharedPref") // Persist the server's retry deadline before exiting the job.
    long flush() {
        for (int i = 0; i < 30; i++) {
            if (prefs.getBoolean("paused", false)) return -1;
            List<Outbox.Note> notes = store.pending(1);
            if (notes.isEmpty()) {
                prefs.edit().remove("error").apply();
                return -1;
            }
            Outbox.Note note = notes.get(0);
            long now = System.currentTimeMillis();
            long due = Math.max(note.due(), prefs.getLong("rateLimit", 0));
            if (due > now) return due - now;
            store.beginAttempt(note, now);
            try {
                if (note.attempts() == 0) {
                    api.create(source, note);
                } else if (!api.exists(source, note)) {
                    if (note.committed()) throw new Notion.Problem(Notion.CONFIRM, false, 0, true);
                    // A read replica can lag after an ambiguous POST. Space two
                    // empty reads apart before risking another write.
                    if (!api.exists(source, note)) api.create(source, note);
                }
                store.delivered(note);
                prefs.edit().remove("error").putString("lastSent", note.id()).apply();
            } catch (IOException | JSONException failure) {
                Notion.Problem problem = failure instanceof Notion.Problem p
                        ? p : new Notion.Problem(Notion.OFFLINE, false, 0, false);
                long backoff = Math.min(300000, 5000L << Math.min(note.attempts(), 6));
                long delay = Math.max(backoff, problem.retryMs) + ThreadLocalRandom.current().nextInt(1000);
                long failedAt = System.currentTimeMillis();
                store.defer(note, failedAt + delay, problem.committed);
                SharedPreferences.Editor editor = prefs.edit().putString("error", problem.getMessage())
                        .putBoolean("paused", problem.pause);
                if (problem.retryMs > 0) editor.putLong("rateLimit", failedAt + problem.retryMs);
                editor.commit();
                return problem.pause ? -1 : delay;
            }
        }
        return 500;
    }
}
