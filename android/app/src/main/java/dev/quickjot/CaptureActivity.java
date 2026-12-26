package dev.quickjot;

import android.app.KeyguardManager;
import android.content.Intent;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;

import java.time.OffsetDateTime;
import java.util.concurrent.FutureTask;

/** The editor for the icon and for assistants without a session window. Only a screenshot tap saves an image. */
public class CaptureActivity extends Ui implements Editor.Host {
    private static final int SCREEN_PERMISSION = 71;
    // A draft on its way between the editors. Never take one from an intent: any app can send one.
    private static String handover = "";
    private static boolean captureNext;
    private Editor editor;
    private boolean projecting;

    static void receive(String draft) {
        // An assistant that was refused on the lock screen also hides, with nothing typed.
        if (!draft.isEmpty()) handover = draft;
    }

    /** The next editor to open asks for a screenshot right away. */
    static void captureNext() { captureNext = true; }

    static String handover() {
        String draft = handover;
        handover = "";
        return draft;
    }

    @Override public void onCreate(Bundle bundle) {
        super.onCreate(bundle);
        setIntent(new Intent());
        editor = new Editor(this, this);
        content(editor);
        editor.join(handover());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(new Intent());
        editor.join(handover());
        editor.focusEditor();
    }

    @Override protected void onResume() {
        super.onResume();
        editor.shown();
        if (captureNext) editor.post(editor::screenshot);
        captureNext = false;
    }

    @Override public void navigate(Class<? extends Ui> destination) {
        startActivity(new Intent(this, destination));
    }

    @Override public void dismiss() { finish(); }
    @Override public boolean gone() { return isFinishing() || isDestroyed(); }

    @Override public void save(String text) { persist(text); }

    void persist(String text) {
        Outbox.get(this).save(text);
    }

    // Hide both the editor and IME before asking Android for one single-use projection.
    @Override public void screenshot() {
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(editor.getWindowToken(), 0);
        editor.setVisibility(View.INVISIBLE);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        try {
            MediaProjectionManager manager = getSystemService(MediaProjectionManager.class);
            Intent permission = Build.VERSION.SDK_INT >= 34
                    ? manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
                    : manager.createScreenCaptureIntent();
            startActivityForResult(permission, SCREEN_PERMISSION);
        } catch (RuntimeException e) {
            editor.failed("Android couldn’t start screen capture.");
        }
    }

    @Override public void failed() {
        editor.setVisibility(View.VISIBLE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != SCREEN_PERMISSION || !editor.submitting()) return;
        if (result != RESULT_OK || data == null) {
            editor.failed(null);
            return;
        }
        // Let Android's consent dialog finish its exit animation before the first frame.
        editor.postDelayed(() -> {
            if (gone()) return;
            if (!hasWindowFocus() || getSystemService(KeyguardManager.class).isDeviceLocked()) {
                editor.failed("Screen capture interrupted. Try again.");
                return;
            }
            try {
                projecting = true;
                ProjectionService.capture(this, data, bitmap -> {
                    projecting = false;
                    if (gone()) return;
                    if (bitmap == null || !hasWindowFocus()) editor.failed("Screen capture stopped. Try again.");
                    else editor.saveImage(new FutureTask<>(() -> Screenshots.encode(bitmap)), OffsetDateTime.now());
                });
            } catch (RuntimeException e) {
                projecting = false;
                editor.failed("Android couldn’t start screen capture.");
            }
        }, 350);
    }

    @Override protected void onStop() {
        super.onStop();
        if (projecting) stopService(new Intent(this, ProjectionService.class));
    }
}
