package dev.quickjot;

import android.annotation.TargetApi;
import android.app.Dialog;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.database.SQLException;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.service.voice.VoiceInteractionService;
import android.service.voice.VoiceInteractionSession;
import android.service.voice.VoiceInteractionSessionService;
import android.view.ContextThemeWrapper;
import android.view.Window;
import android.view.WindowManager;

import java.time.OffsetDateTime;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;

/** Android supplies a still from immediately before the assistant opens. No audio or view data is used. */
public final class QuickjotAssistant extends VoiceInteractionService {
    private static final String PREPARE = "dev.quickjot.PREPARE";
    private static final int DIM = 0x4a000000;

    /** Android keeps this service running, so build the session and its window now and not on the first press. */
    @Override public void onReady() {
        super.onReady();
        Screenshots.DISK.execute(() -> {
            try { Outbox.get(this).open(); } catch (SQLException ignored) {} // The editor reports it when opened.
        });
        Bundle args = new Bundle();
        args.putBoolean(PREPARE, true);
        showSession(args, 0);
    }

    /** Android 14 says a press is on its way before it takes the screenshot, and only shows the session after. */
    @Override public void onPrepareToShowSession(Bundle args, int flags) {
        if (session != null && !args.getBoolean(PREPARE)) session.expect();
    }

    private static Session session;

    // Set while an activity opened from the session window has yet to draw underneath it.
    private static Runnable leaving;

    static void arrived() {
        if (leaving != null) leaving.run();
    }

    public static final class Sessions extends VoiceInteractionSessionService {
        @Override public VoiceInteractionSession onNewSession(Bundle args) {
            return new Session(this);
        }
    }

    static final class Frame {
        final OffsetDateTime captured = OffsetDateTime.now();
        private final Handler handler = new Handler(Looper.getMainLooper());
        private final Runnable timeout = this::close;
        private final Runnable waitForImage = this::notifyListener;
        private boolean ready, closed;
        private Bitmap bitmap;
        private FutureTask<byte[]> jpeg;
        private Future<?> ahead;
        private Runnable listener;

        Frame() { handler.postDelayed(timeout, 120_000); }

        void receive(Bitmap value) {
            if (closed || ready) return;
            ready = true;
            bitmap = value;
            if (value != null) {
                // Compress it in memory once the keyboard has settled, so that a tap only has to store it.
                jpeg = new FutureTask<>(() -> Screenshots.encode(value));
                ahead = Screenshots.AHEAD.schedule(jpeg, 700, TimeUnit.MILLISECONDS);
            }
            notifyListener();
        }

        void whenReady(Runnable action) {
            listener = action;
            if (ready || closed) notifyListener();
            else handler.postDelayed(waitForImage, 2000);
        }

        private void notifyListener() {
            handler.removeCallbacks(waitForImage);
            Runnable action = listener;
            listener = null;
            if (action != null) action.run();
        }

        Bitmap image() { return bitmap; }
        FutureTask<byte[]> jpeg() { return jpeg; }
        boolean closed() { return closed; }

        void close() {
            if (closed) return;
            closed = true;
            handler.removeCallbacks(timeout);
            // Only the head start. A tap that is already saving holds the task and finishes it.
            if (ahead != null) ahead.cancel(false);
            bitmap = null;
            jpeg = null;
            notifyListener();
        }
    }

    /**
     * The editor lives in one window that stays attached for as long as Android keeps the session. Showing
     * it then takes no new window and no first layout, only a change of attributes and one frame. While
     * asleep it is fully transparent, which Android leaves out of the picture, and takes no input.
     */
    @TargetApi(31) // The service is off on older versions.
    private static final class Session extends VoiceInteractionSession {
        private Frame frame = new Frame();
        private Panel panel;
        private Showing showing;

        Session(Context context) {
            super(context);
            setTheme(R.style.CaptureTheme);
        }

        private boolean locked() {
            return getContext().getSystemService(KeyguardManager.class).isDeviceLocked();
        }

        @Override public void onCreate() {
            super.onCreate();
            WindowManager.LayoutParams own = getWindow().getWindow().getAttributes();
            setUiEnabled(false); // Android would create and draw the framework's window again for every press.
            panel = new Panel(own.type, own.token);
            renew("");
            panel.show();
            // Draw it once behind the scenes to load classes, fonts and the graphics driver.
            panel.draw(true);
            panel.sleepIn(300);
            session = this;
        }

        private void renew(String draft) {
            showing = new Showing();
            panel.setContentView(showing.editor);
            showing.editor.join(draft);
            showing.editor.refresh(false);
        }

        /**
         * Wakes the window while it is still empty, because that takes Android longer than drawing the editor
         * does. The screenshot may be taken after this, so nothing is drawn before onShow.
         */
        void expect() {
            if (panel.awake || showing.editor.getAlpha() != 0 || locked()) return;
            panel.wake(true);
            panel.sleepIn(1000);
        }

        /** Dialog supplies the back key and input handling. */
        private final class Panel extends Dialog {
            private final Runnable asleep = this::sleep;
            private boolean awake;

            Panel(int type, IBinder token) {
                super(Session.this.getContext(), R.style.CaptureTheme);
                Window window = getWindow();
                window.setType(type);
                window.setLayout(MATCH_PARENT, MATCH_PARENT);
                window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND); // Fades in. The editor draws its own.
                window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
                        | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
                String name = getContext().getString(R.string.app_name);
                window.setTitle(name); // For TalkBack.
                WindowManager.LayoutParams params = window.getAttributes();
                params.setTitle(name); // For Android's own logs.
                params.token = token;
                window.setAttributes(params);
                wake(false);
            }

            private void wake(boolean value) {
                awake = value;
                WindowManager.LayoutParams params = getWindow().getAttributes();
                int inert = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
                params.flags = value ? params.flags & ~inert : params.flags | inert;
                params.alpha = value ? 1 : 0;
                getWindow().setAttributes(params);
            }

            void sleepIn(long millis) { getWindow().getDecorView().postDelayed(asleep, millis); }

            void reveal() {
                getWindow().getDecorView().removeCallbacks(asleep);
                if (!awake) wake(true);
                draw(true);
            }

            void sleep() {
                getWindow().getDecorView().removeCallbacks(asleep);
                if (awake) wake(false);
                draw(false);
            }

            private void draw(boolean value) {
                showing.editor.setAlpha(value ? 1 : 0);
                getWindow().setNavigationBarContrastEnforced(value); // The window's own shade behind the buttons.
            }

            @Override public void onBackPressed() { showing.dismiss(); }
        }

        @Override public void onShow(Bundle args, int flags) {
            if (args != null && args.getBoolean(PREPARE)) {
                if (!panel.awake) hide(); // Otherwise a press is already on its way.
                return;
            }
            leaving = null;
            // Pressed again. The new picture would be of the editor, so keep the first.
            if (panel.awake && showing.editor.getAlpha() != 0) return;
            frame.close();
            if (locked()) {
                hide();
                return;
            }
            frame = new Frame();
            if ((flags & SHOW_WITH_SCREENSHOT) == 0) frame.receive(null);
            if (showing.dismissed || showing.outdated()) renew(showing.dismissed ? "" : showing.editor.text());
            showing.editor.join(CaptureActivity.handover());
            panel.reveal();
            showing.editor.shown();
        }

        @Override public void onHandleScreenshot(Bitmap image) { frame.receive(image); }

        @Override public void onHide() {
            boolean shown = panel.awake;
            panel.sleep();
            frame.close();
            if (!showing.dismissed && leaving == null) {
                // The draft is being saved with a screenshot. It only comes back if that fails.
                if (showing.editor.submitting()) return;
                // Home and the lock screen keep a draft, for whichever editor opens next.
                CaptureActivity.receive(showing.editor.text());
            }
            if (shown || showing.dismissed) renew("");
        }

        @Override public void onConfigurationChanged(Configuration configuration) {
            super.onConfigurationChanged(configuration);
            if (panel != null && !panel.awake && !showing.editor.submitting() && showing.outdated()) renew(showing.editor.text());
        }

        @Override public void onDestroy() {
            if (session == this) session = null;
            frame.close();
            if (panel != null) panel.dismiss();
        }

        private final class Showing implements Editor.Host {
            final Editor editor = new Editor(new ContextThemeWrapper(getContext(), R.style.CaptureTheme), this);
            private final Configuration built = new Configuration(getContext().getResources().getConfiguration());
            boolean dismissed;

            Showing() {
                editor.setAlpha(0);
                editor.setBackgroundColor(DIM);
                editor.fit(panel.getWindow(), editor);
            }

            // Rotation only needs a new layout. An activity would be recreated for the others too.
            boolean outdated() {
                return (built.diff(getContext().getResources().getConfiguration())
                        & (ActivityInfo.CONFIG_FONT_SCALE | ActivityInfo.CONFIG_DENSITY | ActivityInfo.CONFIG_LOCALE)) != 0;
            }

            @Override public void save(String text) { Outbox.get(getContext()).save(text); }
            @Override public boolean gone() { return dismissed; }

            @Override public void dismiss() {
                if (dismissed) return;
                dismissed = true;
                leaving = null;
                panel.sleep();
                hide();
            }

            // The activity editor goes underneath with the draft, so closing the inbox returns to it.
            @Override public void navigate(Class<? extends Ui> destination) {
                leave(new Intent(getContext(), CaptureActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        new Intent(getContext(), destination));
            }

            private void leave(Intent... activities) {
                if (leaving != null) return;
                leaving = this::dismiss;
                CaptureActivity.receive(editor.text());
                getContext().startActivities(activities);
            }

            @Override public void screenshot() {
                Frame current = frame;
                if (current.closed()) {
                    // The still has expired. Only an activity can ask Android for a new picture.
                    CaptureActivity.captureNext();
                    leave(new Intent(getContext(), CaptureActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    return;
                }
                current.whenReady(() -> {
                    if (dismissed) return;
                    FutureTask<byte[]> jpeg = current.jpeg();
                    if (jpeg == null) editor.failed("Android didn’t share this screen. Check screenshot and screen text access in assistant settings, or try a different app.");
                    else editor.saveImage(jpeg, current.captured);
                });
            }
        }
    }
}
