package dev.quickjot;

import android.app.role.RoleManager;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.service.voice.VoiceInteractionService;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class SettingsActivity extends Ui {
    private Vault vault;
    private EditText token, database;
    private TextView connect, status, disconnect, helper, retry, assistant, screenHelp;
    private LinearLayout pending, form;
    private boolean busy;
    private final DateTimeFormatter time = DateTimeFormatter.ofPattern("d MMM · HH:mm");
    private Map<String, View> rows = Collections.emptyMap();
    private final Runnable refresh = this::refresh;
    private final SharedPreferences.OnSharedPreferenceChangeListener change = (prefs, key) -> {
        // One edit reports every key it changed.
        status.removeCallbacks(refresh);
        status.post(refresh);
    };

    @Override protected void onCreate(Bundle bundle) {
        super.onCreate(bundle);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        vault = new Vault(this);
        ScrollView scroll = new ScrollView(this);
        LinearLayout column = stack(false);
        column.setPadding(dp(22), dp(16), dp(22), dp(28));
        scroll.addView(column);
        LinearLayout heading = stack(true);
        TextView title = text("Quickjot", 26, WHITE);
        title.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_mark, 0, 0, 0);
        title.setCompoundDrawablePadding(dp(9));
        heading.addView(title, new LinearLayout.LayoutParams(0, dp(56), 1));
        heading.addView(button("Done", MINT, v -> finish()));
        add(column, heading, 0);
        divider(column);

        add(column, text("Hold the side button", 18, WHITE), 20);
        add(column, text("Choose Quickjot under Default digital assistant app. On Galaxy, open Settings → Advanced features → Side button → Long press → Digital assistant. Double press can stay on Camera.", 14, MUTED), 9);
        screenHelp = text("", 14, MUTED);
        add(column, screenHelp, 9);
        assistant = button("Choose digital assistant", MINT, v -> chooseAssistant());
        assistant.setId(R.id.assistant);
        add(column, assistant, 6);
        divider(column);

        add(column, text("Notion inbox", 18, WHITE), 20);
        helper = text("", 14, MUTED);
        add(column, helper, 8);
        form = stack(false);
        token = field("Internal connection token", R.id.token);
        token.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        token.setSaveEnabled(false);
        token.setImeOptions(EditorInfo.IME_ACTION_NEXT | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        database = field("Database link  ·  optional", R.id.database);
        database.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        database.setImeOptions(EditorInfo.IME_ACTION_DONE);
        database.setOnEditorActionListener((v, id, event) -> {
            if (id == EditorInfo.IME_ACTION_DONE) connect();
            return id == EditorInfo.IME_ACTION_DONE;
        });
        add(form, token, 12);
        add(form, database, 9);
        add(form, button("Notion developer portal ↗", MUTED, v -> open(Vault.PORTAL)), 0);
        connect = button(getString(R.string.connect_notion), 0xff132e28, v -> connect());
        connect.setId(R.id.connect);
        connect.setBackground(touch(MINT, 12));
        add(form, connect, 0);
        column.addView(form);
        disconnect = button("Disconnect", MUTED, v -> {
            disconnect.setEnabled(false);
            SyncJob.WORK.execute(() -> {
                vault.disconnect();
                SyncJob.cancelFastPath(getApplicationContext());
                runOnUiThread(() -> {
                    disconnect.setEnabled(true);
                    refresh();
                });
            });
        });
        add(column, disconnect, 0);
        status = text("", 14, ERROR);
        add(column, status, 8);
        add(column, text("On this device", 18, WHITE), 22);
        pending = stack(false);
        add(column, pending, 8);
        retry = button("Retry now", MINT, v -> SyncJob.retry(this));
        add(column, retry, 6);
        content(scroll);
        column.setFocusableInTouchMode(true);
        column.requestFocus();
    }

    private void chooseAssistant() {
        try {
            // Android can expose the assistant role but reject direct role requests.
            startActivity(new Intent(Settings.ACTION_VOICE_INPUT_SETTINGS));
        } catch (ActivityNotFoundException | SecurityException e) {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS));
            } catch (ActivityNotFoundException | SecurityException ignored) {
                Toast.makeText(this, "Choose Quickjot in Settings → Apps → Default apps.", Toast.LENGTH_LONG).show();
            }
        }
    }

    @Override protected void onResume() {
        super.onResume();
        vault.prefs.registerOnSharedPreferenceChangeListener(change);
        boolean selected = false;
        if (Build.VERSION.SDK_INT >= 29) {
            RoleManager roles = getSystemService(RoleManager.class);
            selected = roles != null && roles.isRoleHeld(RoleManager.ROLE_ASSISTANT);
        }
        boolean upgrade = selected && Build.VERSION.SDK_INT >= 31
                && !VoiceInteractionService.isActiveService(this, new ComponentName(this, QuickjotAssistant.class));
        screenHelp.setText(Build.VERSION.SDK_INT < 31 ? R.string.assistant_legacy :
                upgrade ? R.string.assistant_upgrade : R.string.assistant_access);
        screenHelp.setTextColor(upgrade ? GOLD : MUTED);
        assistant.setText(selected ? "Digital assistant settings ↗" : "Choose digital assistant");
        refresh();
    }

    @Override protected void onPause() {
        vault.prefs.unregisterOnSharedPreferenceChangeListener(change);
        super.onPause();
    }

    private void refresh() {
        if (isFinishing() || isDestroyed()) return;
        boolean linked = vault.connected();
        helper.setText(linked ? "Connected. New ideas sync automatically."
                : "Share only the inbox with your connection. Allow read and insert for captures, plus update to tick ideas.");
        form.setVisibility(linked ? View.GONE : View.VISIBLE);
        disconnect.setVisibility(linked ? View.VISIBLE : View.GONE);
        String error = vault.prefs.getString("error", "");
        status.setText(error);
        status.setVisibility(error.isEmpty() ? View.GONE : View.VISIBLE);
        pending.removeAllViews();
        try {
            Outbox store = Outbox.get(this);
            int count = store.count();
            retry.setVisibility(linked && count > 0 ? View.VISIBLE : View.GONE);
            if (count == 0) {
                add(pending, text("No ideas waiting to sync.", 14, MUTED), 0);
                return;
            }
            List<Outbox.Note> notes = store.pending(100);
            // Each delivery comes back here, and the ideas still waiting have not changed.
            Map<String, View> shown = new HashMap<>();
            add(pending, text(count + " pending · Tap an idea to copy", 13, MUTED), 0);
            for (Outbox.Note note : notes) {
                View row = rows.get(note.id());
                if (row == null) row = row(note);
                shown.put(note.id(), row);
                add(pending, row, 6);
            }
            rows = shown;
            for (Outbox.Check change : store.checks()) {
                Recent.Item item = change.item();
                String operation = item.done() ? "Mark done" : "Reopen";
                add(pending, text(operation + "  ·  " + item.body(), 14, MUTED), 8);
            }
            if (notes.size() == 100) add(pending, text("Showing the first 100 pending ideas.", 13, MUTED), 8);
        } catch (android.database.SQLException e) {
            add(pending, text("Couldn’t open the local queue. Check free space.", 14, ERROR), 0);
        }
    }

    private View row(Outbox.Note note) {
        TextView row = text(OffsetDateTime.parse(note.captured()).format(time) + "    " + note.body(), 15, WHITE);
        if (note.screenshot()) {
            row.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_screenshot, 0, 0, 0);
            row.setCompoundDrawablePadding(dp(8));
        }
        row.setPadding(dp(8), dp(14), dp(8), dp(14));
        row.setBackground(touch(INK, 9));
        row.setOnClickListener(v -> getSystemService(ClipboardManager.class)
                .setPrimaryClip(ClipData.newPlainText("Quickjot idea", note.body())));
        return row;
    }

    private void connect() {
        if (busy) return;
        String secret = token.getText().toString().trim();
        String link = database.getText().toString().trim();
        busy = true;
        connect.setEnabled(false);
        connect.setText(R.string.checking);
        status.setVisibility(View.GONE);
        SyncJob.WORK.execute(() -> {
            String failure = null;
            try {
                Notion.Inbox inbox = new Notion(secret).resolve(link);
                String oldSource = vault.prefs.getString("source", "");
                if (!oldSource.isEmpty() && !oldSource.equals(inbox.source()) && Outbox.get(this).count() > 0)
                    throw new Notion.Problem("Sync the pending ideas to their original inbox first.");
                vault.save(inbox, secret);
                SyncJob.retry(this);
            } catch (Notion.Problem e) {
                failure = e.getMessage();
            } catch (java.security.GeneralSecurityException e) {
                failure = "Couldn’t use the Android Keystore. Unlock your phone and retry.";
            } catch (java.io.IOException | org.json.JSONException | RuntimeException e) {
                failure = "Couldn’t connect. Check your network and inbox.";
            }
            String message = failure;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                busy = false;
                connect.setEnabled(true);
                connect.setText(R.string.connect_notion);
                if (message == null) {
                    token.setText("");
                    refresh();
                } else {
                    status.setText(message);
                    status.setVisibility(View.VISIBLE);
                }
            });
        });
    }
}
