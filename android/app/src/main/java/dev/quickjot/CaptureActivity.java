package dev.quickjot;

import android.app.KeyguardManager;
import android.content.Intent;
import android.database.SQLException;
import android.graphics.Bitmap;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.time.OffsetDateTime;

import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

/** Both the icon and the assistant reach this editor. Only a screenshot tap saves an image. */
public class CaptureActivity extends Ui {
    private static final int SCREEN_PERMISSION = 71;
    private EditText field;
    private TextView warning, screenshot;
    private FrameLayout root;
    private QuickjotAssistant.Frame frame;
    private boolean projecting;
    private TextView state;
    private Vault vault;
    private boolean submitting;
    private boolean showKeyboard = true;

    @Override public void onCreate(Bundle bundle) {
        super.onCreate(bundle);
        frame = QuickjotAssistant.claim(getIntent());
        setIntent(new Intent());
        vault = new Vault(this);
        root = new FrameLayout(this);
        root.setOnClickListener(v -> { if (!submitting) finish(); });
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
        actions.addView(state, new LinearLayout.LayoutParams(0, dp(48), 1));
        ImageButton settings = new ImageButton(this);
        settings.setId(R.id.settings);
        settings.setContentDescription("Settings and pending ideas");
        settings.setImageResource(R.drawable.ic_settings);
        settings.setBackground(touch(0, 12));
        settings.setOnClickListener(v -> navigate(SettingsActivity.class));
        actions.addView(settings, dp(48), dp(48));
        card.addView(actions);
        content(root);
        field.requestFocus();
    }

    private void navigate(Class<? extends Ui> destination) {
        if (submitting) return;
        releaseFrame();
        startActivity(new Intent(this, destination));
    }

    private void releaseFrame() {
        if (frame != null) frame.close();
        frame = null;
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        releaseFrame();
        frame = QuickjotAssistant.claim(intent);
        setIntent(new Intent());
        showKeyboard = true;
        focusEditor();
    }

    @Override protected void onResume() {
        super.onResume();
        showKeyboard = true;
        try {
            int count = Outbox.get(this).count();
            boolean compact = getResources().getConfiguration().screenWidthDp < 360
                    || getResources().getConfiguration().fontScale > 1.1f;
            String message = count == 0 ? (vault.connected() || compact ? "" : "Connect")
                    : compact ? String.valueOf(count) : getString(R.string.pending_count, count);
            state.setText(message);
            state.setContentDescription(count == 0 ? "Connect Notion" : count + " pending ideas");
            state.setVisibility(message.isEmpty() ? View.INVISIBLE : View.VISIBLE);
            if (count > 0) SyncJob.request(this);
        } catch (SQLException e) {
            error("Couldn’t open local storage. Check free space.");
        }
    }

    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus && showKeyboard && !submitting) focusEditor();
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

    private void screenshot() {
        if (submitting || isFinishing()) return;
        submitting = true;
        field.setEnabled(false);
        screenshot.setEnabled(false);
        warning.setVisibility(View.GONE);
        if (frame != null && !frame.closed()) {
            QuickjotAssistant.Frame current = frame;
            current.whenReady(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (current.image() == null) {
                    failed("Android didn’t share this screen. Check screenshot and screen text access in assistant settings, or try a different app.");
                    return;
                }
                saveImage(current.image(), current.captured);
            });
            return;
        }

        // An icon launch or older assistant provides no screenshot. Hide both the
        // editor and IME before asking Android for one single-use projection.
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(field.getWindowToken(), 0);
        root.setVisibility(View.INVISIBLE);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        try {
            MediaProjectionManager manager = getSystemService(MediaProjectionManager.class);
            Intent permission = Build.VERSION.SDK_INT >= 34
                    ? manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
                    : manager.createScreenCaptureIntent();
            startActivityForResult(permission, SCREEN_PERMISSION);
        } catch (RuntimeException e) {
            failed("Android couldn’t start screen capture.");
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != SCREEN_PERMISSION || !submitting) return;
        if (result != RESULT_OK || data == null) {
            failed(null);
            return;
        }
        // Let Android's consent dialog finish its exit animation before the first frame.
        root.postDelayed(() -> {
            if (isFinishing() || isDestroyed()) return;
            if (!hasWindowFocus() || getSystemService(KeyguardManager.class).isDeviceLocked()) {
                failed("Screen capture interrupted. Try again.");
                return;
            }
            try {
                projecting = true;
                ProjectionService.capture(this, data, bitmap -> {
                    projecting = false;
                    if (isFinishing() || isDestroyed()) return;
                    if (bitmap == null || !hasWindowFocus()) failed("Screen capture stopped. Try again.");
                    else saveImage(bitmap, OffsetDateTime.now());
                });
            } catch (RuntimeException e) {
                projecting = false;
                failed("Android couldn’t start screen capture.");
            }
        }, 350);
    }

    private void saveImage(Bitmap bitmap, OffsetDateTime captured) {
        String draft = field.getText().toString();
        Screenshots.DISK.execute(() -> {
            try {
                Outbox.get(this).save(draft, captured, Screenshots.encode(bitmap));
            } catch (IllegalArgumentException e) {
                runOnUiThread(() -> failed(e.getMessage()));
                return;
            } catch (RuntimeException | OutOfMemoryError e) {
                runOnUiThread(() -> failed("Couldn’t save the screenshot. Check free space and try again."));
                return;
            }
            runOnUiThread(() -> {
                finish();
                SyncJob.request(getApplicationContext());
            });
        });
    }

    private void failed(String message) {
        if (isFinishing() || isDestroyed()) return;
        submitting = false;
        field.setEnabled(true);
        screenshot.setEnabled(true);
        root.setVisibility(View.VISIBLE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        if (message != null) error(message);
        showKeyboard = true;
        focusEditor();
    }

    @Override protected void onStop() {
        super.onStop();
        releaseFrame();
        if (projecting) stopService(new Intent(this, ProjectionService.class));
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
