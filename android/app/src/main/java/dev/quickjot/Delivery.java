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
                long retry = syncCheck();
                if (retry == 0) continue;
                return retry;
            }
            Outbox.Note note = notes.get(0);
            long now = System.currentTimeMillis();
            long due = Math.max(note.due(), prefs.getLong("rateLimit", 0));
            if (due > now) return due - now;
            store.beginAttempt(note, now);
            boolean creatingPage = false;
            try {
                String page = note.attempts() == 0 ? null : api.findPage(source, note.id());
                if (note.attempts() > 0 && page == null) {
                    if (note.committed()) throw new Notion.Problem(Notion.CONFIRM, false, 0, true);
                    // A read replica can lag after an ambiguous POST. Space two
                    // empty reads apart before risking another write.
                    page = api.findPage(source, note.id());
                }
                if (page == null) {
                    String attachment = note.screenshot() ? api.upload(store, note) : null;
                    creatingPage = true;
                    page = api.create(source, note, attachment);
                }
                store.delivered(note, page);
                prefs.edit().remove("error").putString("lastSent", note.id()).apply();
            } catch (IOException | JSONException failure) {
                Notion.Problem problem = failure instanceof Notion.Problem p
                        ? p : new Notion.Problem(Notion.OFFLINE, false, 0, false);
                long backoff = Math.min(300000, 5000L << Math.min(note.attempts(), 6));
                long delay = Math.max(backoff, problem.retryMs) + ThreadLocalRandom.current().nextInt(1000);
                long failedAt = System.currentTimeMillis();
                // An acknowledged file upload isn't an acknowledged inbox page.
                store.defer(note, failedAt + delay, creatingPage && problem.committed);
                SharedPreferences.Editor editor = prefs.edit().putString("error", problem.getMessage())
                        .putBoolean("paused", problem.pause);
                if (problem.retryMs > 0) editor.putLong("rateLimit", failedAt + problem.retryMs);
                editor.commit();
                return problem.pause ? -1 : delay;
            }
        }
        return 500;
    }

    // Checkboxes use an idempotent assignment. A rejected update must not pause new captures.
    @android.annotation.SuppressLint("ApplySharedPref")
    private long syncCheck() {
        List<Outbox.Check> changes = store.checks();
        if (changes.isEmpty()) {
            prefs.edit().remove("error").apply();
            return -1;
        }
        Outbox.Check change = changes.get(0);
        if (change.due() < 0) {
            prefs.edit().putString("error", change.error()).apply();
            return -1;
        }
        long delay = Math.max(change.due(), prefs.getLong("rateLimit", 0)) - System.currentTimeMillis();
        if (delay > 0) return delay;
        try {
            api.setDone(source, change.item());
            store.checked(change);
            prefs.edit().remove("error").putString("lastSent", change.revision()).apply();
        } catch (IOException | JSONException e) {
            Notion.Problem problem = e instanceof Notion.Problem p
                    ? p : new Notion.Problem(Notion.OFFLINE, false, 0, false);
            long backoff = Math.min(300000, 5000L << Math.min(change.attempts(), 6));
            long now = System.currentTimeMillis();
            store.deferCheck(change, problem.getMessage(), problem.pause ? -1 :
                    now + Math.max(backoff, problem.retryMs) + ThreadLocalRandom.current().nextInt(1000));
            SharedPreferences.Editor editor = prefs.edit().putString("error", problem.getMessage());
            if (problem.retryMs > 0) editor.putLong("rateLimit", now + problem.retryMs);
            editor.commit();
        }
        return 0;
    }
}
