package dev.quickjot;

import android.content.Intent;
import android.database.SQLException;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

/** The icon and ACTION_ASSIST both reach this editor. Incoming assist data is ignored. */
public class CaptureActivity extends Ui {
    private EditText field;
    private TextView warning;
    private TextView state;
    private Vault vault;
    private boolean submitting;
    private boolean showKeyboard = true;

    @Override public void onCreate(Bundle bundle) {
        super.onCreate(bundle);
        setIntent(new Intent());
        vault = new Vault(this);
        FrameLayout root = new FrameLayout(this);
        root.setOnClickListener(v -> finish());
        LinearLayout card = stack(false);
        card.setClickable(true);
        card.setBackground(rounded(INK, 22, true));
        card.setPadding(dp(8), dp(7), dp(8), dp(3));
        card.setElevation(dp(12));
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                Math.min(dp(580), getResources().getDisplayMetrics().widthPixels - dp(24)),
                WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        params.bottomMargin = dp(12);
        root.addView(card, params);
        LinearLayout row = stack(true);
        row.setPadding(dp(6), 0, dp(3), dp(5));
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_mark);
        row.addView(logo, dp(34), dp(34));
        field = field("What’s on your mind?", R.id.idea);
        field.setTextSize(18);
        field.setBackground(null);
        field.setPadding(dp(9), 0, dp(6), 0);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        field.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        field.setOnEditorActionListener((v, action, event) -> {
            boolean enter = event != null && (event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                    || event.getKeyCode() == KeyEvent.KEYCODE_NUMPAD_ENTER);
            if (action == EditorInfo.IME_ACTION_DONE || action == EditorInfo.IME_ACTION_SEND || enter) {
                if (!enter || (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0)) save();
                return true;
            }
            return false;
        });
        row.addView(field, new LinearLayout.LayoutParams(0, dp(54), 1));
        ImageButton send = new ImageButton(this);
        send.setId(R.id.save);
        send.setContentDescription("Save idea");
        send.setImageResource(R.drawable.ic_enter);
        send.setBackground(touch(MINT, 14));
        send.setOnClickListener(v -> save());
        row.addView(send, dp(48), dp(48));
        card.addView(row);
        warning = text("", 13, ERROR);
        warning.setId(R.id.warning);
        warning.setPadding(dp(12), 0, dp(10), dp(8));
        warning.setVisibility(View.GONE);
        card.addView(warning);
        divider(card);
        LinearLayout actions = stack(true);
        TextView inbox = button("Open in Notion ↗", MUTED, v -> {
            if (!vault.connected()) settings();
            else if (open(vault.url())) finish();
        });
        inbox.setId(R.id.inbox);
        inbox.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_inbox, 0, 0, 0);
        inbox.setCompoundDrawablePadding(dp(7));
        actions.addView(inbox);
        actions.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        state = button("", GOLD, v -> settings());
        state.setTextSize(12);
        actions.addView(state);
        ImageButton settings = new ImageButton(this);
        settings.setId(R.id.settings);
        settings.setContentDescription("Settings and pending ideas");
        settings.setImageResource(R.drawable.ic_settings);
        settings.setBackground(touch(0, 12));
        settings.setOnClickListener(v -> settings());
        actions.addView(settings, dp(48), dp(48));
        card.addView(actions);
        content(root);
        field.requestFocus();
    }

    private void settings() {
        startActivity(new Intent(this, SettingsActivity.class));
    }

    @Override protected void onNewIntent(Intent ignored) {
        super.onNewIntent(ignored);
        setIntent(new Intent());
        showKeyboard = true;
        focusEditor();
    }

    @Override protected void onResume() {
        super.onResume();
        showKeyboard = true;
        try {
            int count = Outbox.get(this).count();
            String message = !vault.connected() ? (count == 0 ? "Connect" : count + " local")
                    : count == 0 ? "" : count + " pending";
            state.setText(message);
            state.setVisibility(message.isEmpty() ? View.GONE : View.VISIBLE);
            if (count > 0) SyncJob.request(this);
        } catch (SQLException e) {
            error("Couldn’t open local storage. Check free space.");
        }
    }

    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus && showKeyboard) focusEditor();
    }

    private void focusEditor() {
        if (field == null || !hasWindowFocus()) return;
        showKeyboard = false;
        field.requestFocus();
        field.post(() -> {
            if (!isFinishing() && field.hasWindowFocus())
                getSystemService(InputMethodManager.class).showSoftInput(field, InputMethodManager.SHOW_IMPLICIT);
        });
    }

    private void error(String message) {
        warning.setText(message);
        warning.setVisibility(View.VISIBLE);
        field.requestFocus();
    }

    void persist(String text) {
        Outbox.get(this).save(text);
    }

    private void save() {
        if (submitting || isFinishing()) return;
        String idea = field.getText().toString();
        if (idea.trim().isEmpty()) return;
        submitting = true;
        try {
            persist(idea);
        } catch (IllegalArgumentException e) {
            submitting = false;
            error(e.getMessage());
            return;
        } catch (SQLException | IllegalStateException e) {
            submitting = false;
            error("Couldn’t save locally. Check free space, then tap save again.");
            return;
        }
        finish();
        SyncJob.request(getApplicationContext());
    }
}
