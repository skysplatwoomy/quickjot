package dev.quickjot;

import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.content.Context;
import android.content.res.Configuration;
import android.database.SQLException;
import android.os.Build;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsAnimationControlListener;
import android.view.WindowInsetsAnimationController;
import android.view.WindowInsetsController;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.time.OffsetDateTime;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;

/** The capture card. An activity shows it for the icon and the voice session for the side button. */
@SuppressLint("ViewConstructor")
final class Editor extends FrameLayout implements Kit {
    interface Host {
        void save(String text);
        void screenshot();
        void navigate(Class<? extends Ui> destination);
        void dismiss();
        boolean gone();
        default void failed() {}
    }

    private final Host host;
    private final LinearLayout card;
    private final EditText field;
    private final TextView warning, screenshot, state;
    private boolean submitting;
    private boolean showKeyboard = true;

    Editor(Context context, Host host) {
        super(context);
        this.host = host;
        setOnClickListener(v -> { if (!submitting) host.dismiss(); });
        card = stack(false);
        card.setClickable(true);
        card.setBackground(rounded(INK, 22, true));
        card.setPadding(dp(8), dp(7), dp(8), dp(3));
        card.setElevation(dp(12));
        LayoutParams params = new LayoutParams(0, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        params.bottomMargin = dp(12);
        addView(card, params);
        LinearLayout row = stack(true);
        row.setPadding(dp(6), 0, dp(3), dp(5));
        ImageView logo = new ImageView(context);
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
        ImageButton send = new ImageButton(context);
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
        TextView inbox = button("Inbox", MUTED, v -> navigate(InboxActivity.class));
        inbox.setId(R.id.inbox);
        inbox.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_inbox, 0, 0, 0);
        inbox.setCompoundDrawablePadding(dp(7));
        actions.addView(inbox);
        screenshot = button("Screenshot", MINT, v -> screenshot());
        screenshot.setId(R.id.screenshot);
        screenshot.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_screenshot, 0, 0, 0);
        screenshot.setCompoundDrawablePadding(dp(7));
        screenshot.setContentDescription("Save screenshot to inbox with optional idea");
        actions.addView(screenshot);
        state = button("", GOLD, v -> navigate(SettingsActivity.class));
        state.setTextSize(12);
        state.setSingleLine(true);
        state.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        state.setVisibility(View.INVISIBLE);
        actions.addView(state, new LinearLayout.LayoutParams(0, dp(48), 1));
        ImageButton settings = new ImageButton(context);
        settings.setId(R.id.settings);
        settings.setContentDescription("Settings and pending ideas");
        settings.setImageResource(R.drawable.ic_settings);
        settings.setBackground(touch(0, 12));
        settings.setOnClickListener(v -> navigate(SettingsActivity.class));
        actions.addView(settings, dp(48), dp(48));
        card.addView(actions);
        field.requestFocus();
    }

    // Measured rather than read from the display, so the assistant's window can rotate without a new editor.
    @Override protected void onMeasure(int width, int height) {
        card.getLayoutParams().width = Math.min(dp(580), MeasureSpec.getSize(width) - dp(24));
        super.onMeasure(width, height);
    }

    void shown() {
        showKeyboard = !hasWindowFocus(); // The assistant's window can have it already, and the keyboard with it.
        refresh(true);
    }

    /** The queue, preferences and job scheduler are slower than the first frame, so none of them hold it up. */
    void refresh(boolean upload) {
        Context app = getContext().getApplicationContext();
        Screenshots.DISK.execute(() -> {
            try {
                int count = Outbox.get(app).open();
                boolean connected = new Vault(app).connected();
                post(() -> status(count, connected));
                if (upload && count > 0) SyncJob.request(app);
            } catch (SQLException e) {
                post(() -> error("Couldn’t open local storage. Check free space."));
            }
        });
    }

    private void status(int count, boolean connected) {
        Configuration screen = getResources().getConfiguration();
        boolean compact = screen.screenWidthDp < 360 || screen.fontScale > 1.1f;
        String message = count == 0 ? (connected || compact ? "" : "Connect")
                : compact ? String.valueOf(count) : getContext().getString(R.string.pending_count, count);
        if (message.contentEquals(state.getText())) return;
        state.setText(message);
        state.setContentDescription(count == 0 ? "Connect Notion" : count + " pending ideas");
        state.setVisibility(message.isEmpty() ? View.INVISIBLE : View.VISIBLE);
    }

    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus && showKeyboard && !submitting) focusEditor();
    }

    void focusEditor() {
        if (!hasWindowFocus()) return;
        showKeyboard = false;
        field.requestFocus();
        field.post(() -> {
            if (host.gone() || !field.hasWindowFocus()) return;
            if (Build.VERSION.SDK_INT >= 30 && getWindowInsetsController() != null) new Instant(getWindowInsetsController());
            else showKeyboard();
        });
    }

    private void showKeyboard() {
        getContext().getSystemService(InputMethodManager.class)
                .showSoftInput(field, InputMethodManager.SHOW_IMPLICIT);
    }

    /** Puts the keyboard in place in one step. Android would slide it up over a quarter of a second. */
    @TargetApi(30)
    private final class Instant implements WindowInsetsAnimationControlListener,
            WindowInsetsController.OnControllableInsetsChangedListener {
        Instant(WindowInsetsController insets) {
            showKeyboard();
            // Android hands over the keyboard some time after the focus.
            insets.addOnControllableInsetsChangedListener(this);
        }

        @Override public void onControllableInsetsChanged(WindowInsetsController insets, int types) {
            if ((types & WindowInsets.Type.ime()) == 0) return;
            insets.removeOnControllableInsetsChangedListener(this);
            if (host.gone() || !field.hasWindowFocus()) return;
            insets.controlWindowInsetsAnimation(WindowInsets.Type.ime(), 0, null, null, this);
        }

        @Override public void onReady(WindowInsetsAnimationController controller, int types) { controller.finish(true); }
        @Override public void onFinished(WindowInsetsAnimationController controller) {}
        @Override public void onCancelled(WindowInsetsAnimationController controller) {}
    }

    String text() { return field.getText().toString(); }

    /** Adds a draft that was left in the other editor. */
    void join(String draft) {
        if (draft.isEmpty()) return;
        String own = text();
        field.setText(own.isEmpty() ? draft : own + " " + draft);
        field.setSelection(field.length());
    }

    private void error(String message) {
        warning.setText(message);
        warning.setVisibility(View.VISIBLE);
        field.requestFocus();
    }

    private void navigate(Class<? extends Ui> destination) {
        if (!submitting) host.navigate(destination);
    }

    void screenshot() {
        if (submitting || host.gone()) return;
        submitting = true;
        field.setEnabled(false);
        screenshot.setEnabled(false);
        warning.setVisibility(View.GONE);
        host.screenshot();
    }

    boolean submitting() { return submitting; }

    void saveImage(FutureTask<byte[]> jpeg, OffsetDateTime captured) {
        String draft = text();
        Context app = getContext().getApplicationContext();
        Screenshots.DISK.execute(() -> {
            try {
                jpeg.run(); // Does nothing if it was already compressed while the editor was open.
                Outbox.get(app).save(draft, captured, jpeg.get());
            } catch (Exception | OutOfMemoryError e) {
                Throwable cause = e instanceof ExecutionException ? e.getCause() : e;
                post(() -> failed(cause instanceof IllegalArgumentException ? cause.getMessage()
                        : "Couldn’t save the screenshot. Check free space and try again."));
                return;
            }
            post(() -> { if (!host.gone()) host.dismiss(); });
            SyncJob.request(app);
        });
    }

    void failed(String message) {
        if (host.gone()) return;
        submitting = false;
        field.setEnabled(true);
        screenshot.setEnabled(true);
        host.failed();
        if (message != null) error(message);
        showKeyboard = true;
        focusEditor();
    }

    private void save() {
        if (submitting || host.gone()) return;
        String idea = text();
        if (idea.trim().isEmpty()) return;
        submitting = true;
        try {
            host.save(idea);
        } catch (IllegalArgumentException e) {
            submitting = false;
            error(e.getMessage());
            return;
        } catch (SQLException | IllegalStateException e) {
            submitting = false;
            error("Couldn’t save locally. Check free space, then tap save again.");
            return;
        }
        host.dismiss();
        Context app = getContext().getApplicationContext();
        Screenshots.DISK.execute(() -> SyncJob.request(app));
    }
}
