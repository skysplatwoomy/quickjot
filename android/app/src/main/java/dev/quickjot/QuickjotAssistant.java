package dev.quickjot;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.database.SQLException;
import android.graphics.Bitmap;
import android.graphics.HardwareRenderer;
import android.graphics.PixelFormat;
import android.graphics.RenderNode;
import android.hardware.HardwareBuffer;
import android.media.ImageReader;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.service.voice.VoiceInteractionService;
import android.service.voice.VoiceInteractionSession;
import android.service.voice.VoiceInteractionSessionService;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;

import java.time.OffsetDateTime;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;

/** Android supplies a still from immediately before the assistant opens. No audio or view data is used. */
public final class QuickjotAssistant extends VoiceInteractionService {
    @Override public void onReady() {
        super.onReady();
        new Handler(Looper.getMainLooper()).postDelayed(this::warm, 1000);
    }

    /**
     * Android keeps this service running, so do the work of a first launch now rather than on the first
     * press after a restart: classes, drawables, fonts, the queue and the graphics driver. Nothing is kept.
     */
    private void warm() {
        if (Build.VERSION.SDK_INT < 31) return;
        Screenshots.DISK.execute(() -> {
            try { Outbox.get(this).open(); } catch (SQLException ignored) {} // The editor reports it when opened.
        });
        DisplayMetrics screen = getResources().getDisplayMetrics();
        int w = screen.widthPixels, h = screen.heightPixels;
        HardwareRenderer renderer = new HardwareRenderer();
        try (ImageReader target = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2,
                HardwareBuffer.USAGE_GPU_COLOR_OUTPUT | HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE)) {
            Editor editor = new Editor(new ContextThemeWrapper(this, R.style.CaptureTheme), null);
            editor.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
            editor.layout(0, 0, w, h);
            RenderNode drawing = new RenderNode("editor");
            drawing.setPosition(0, 0, w, h);
            editor.draw(drawing.beginRecording());
            drawing.endRecording();
            renderer.setSurface(target.getSurface());
            renderer.setContentRoot(drawing);
            renderer.createRenderRequest().setWaitForPresent(true).syncAndDraw();
        } catch (RuntimeException e) {
            Log.w("Quickjot", "Not warmed up", e); // Only a head start. The first launch does the rest.
        } finally {
            renderer.destroy();
        }
    }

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
     * The editor is drawn in the session's own window. Starting an activity instead waits for Android to
     * copy the screenshot, then for the previous app to pause and a task transition to run.
     */
    private static final class Session extends VoiceInteractionSession {
        private Frame frame = new Frame();
        private Showing showing;
        private boolean visible;

        Session(Context context) {
            super(context);
            setTheme(R.style.CaptureTheme);
        }

        private boolean locked() {
            return getContext().getSystemService(KeyguardManager.class).isDeviceLocked();
        }

        @Override public void onPrepareShow(Bundle args, int flags) {
            setUiEnabled(!locked());
        }

        @Override public View onCreateContentView() {
            showing = new Showing();
            Window window = getWindow().getWindow();
            window.setTitle(getContext().getString(R.string.app_name));
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
                    | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            showing.editor.fit(window, showing.editor);
            return showing.editor;
        }

        @Override public void setContentView(View view) {
            super.setContentView(view);
            view.setLayoutParams(new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        }

        @Override public void onShow(Bundle args, int flags) {
            frame.close();
            leaving = null;
            if (locked()) {
                finish();
                return;
            }
            frame = new Frame();
            if ((flags & SHOW_WITH_SCREENSHOT) == 0) frame.receive(null);
            if (showing.dismissed || showing.outdated()) {
                String draft = showing.dismissed ? "" : showing.editor.text();
                setContentView(onCreateContentView());
                showing.editor.join(draft);
            }
            showing.editor.join(CaptureActivity.handover());
            // Left to the framework, showing the window ends in a call that blocks this thread until
            // Android has copied the screenshot. Draw first and let it report the window afterwards.
            // A second press finds the window up, and this would take it down for a moment.
            if (!visible) {
                visible = true;
                getWindow().show();
                setUiEnabled(false);
                showing.editor.postDelayed(() -> setUiEnabled(true), 1000);
            }
            showing.editor.shown();
        }

        @Override public void onHandleScreenshot(Bitmap image) { frame.receive(image); }

        @Override public void onBackPressed() { showing.dismiss(); }

        @Override public void onHide() {
            visible = false;
            frame.close();
            if (showing == null) return;
            if (!showing.dismissed && leaving == null) {
                // The draft is being saved with a screenshot. It only comes back if that fails.
                if (showing.editor.submitting()) return;
                // Home and the lock screen keep a draft, for whichever editor opens next.
                CaptureActivity.receive(showing.editor.text());
            }
            setContentView(onCreateContentView());
        }

        @Override public void onDestroy() { frame.close(); }

        private final class Showing implements Editor.Host {
            final Editor editor = new Editor(new ContextThemeWrapper(getContext(), R.style.CaptureTheme), this);
            private final Configuration built = new Configuration(getContext().getResources().getConfiguration());
            boolean dismissed;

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
                getWindow().hide();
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
