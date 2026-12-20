package dev.quickjot;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.service.voice.VoiceInteractionService;
import android.service.voice.VoiceInteractionSession;
import android.service.voice.VoiceInteractionSessionService;

import java.time.OffsetDateTime;
import java.util.UUID;
import java.util.function.Consumer;

/** Android supplies a still from immediately before the assistant opens. No audio or view data is used. */
public final class QuickjotAssistant extends VoiceInteractionService {
    private static final String KEY = "dev.quickjot.invocation";
    private static Frame offered;

    public static final class Sessions extends VoiceInteractionSessionService {
        @Override public VoiceInteractionSession onNewSession(Bundle args) {
            return new Session(this);
        }
    }

    // The assistant and editor run on the same main looper. Never put a bitmap in a
    // Bundle, read one from an external intent, or fall back to the previous invocation.
    static Frame claim(Intent intent) {
        Frame frame = offered;
        if (frame == null || !frame.id.equals(intent.getStringExtra(KEY))) return null;
        offered = null;
        return frame;
    }

    static final class Frame {
        final String id = UUID.randomUUID().toString();
        final OffsetDateTime captured = OffsetDateTime.now();
        private final Handler handler = new Handler(Looper.getMainLooper());
        private final Runnable timeout = this::close;
        private final Runnable waitForImage = this::notifyListener;
        private final Consumer<Frame> released;
        private boolean ready, closed;
        private Bitmap bitmap;
        private Runnable listener;

        Frame(Consumer<Frame> released) {
            this.released = released;
            handler.postDelayed(timeout, 120_000);
        }

        void receive(Bitmap value) {
            if (closed || ready) return;
            ready = true;
            bitmap = value;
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
        boolean closed() { return closed; }

        void close() {
            if (closed) return;
            closed = true;
            handler.removeCallbacks(timeout);
            if (offered == this) offered = null;
            bitmap = null;
            notifyListener();
            released.accept(this);
        }
    }

    private static final class Session extends VoiceInteractionSession {
        private Frame current;

        Session(Context context) { super(context); }

        @Override public void onPrepareShow(Bundle args, int flags) {
            setUiEnabled(false);
        }

        @Override public void onShow(Bundle args, int flags) {
            discard();
            if (getContext().getSystemService(KeyguardManager.class).isDeviceLocked()) {
                finish();
                return;
            }
            // Closing an assistant activity doesn't hide the voice session on every
            // device. Release Android's interaction boost and binding explicitly.
            offered = current = new Frame(frame -> {
                if (current == frame) {
                    current = null;
                    hide();
                }
            });
            if ((flags & SHOW_WITH_SCREENSHOT) == 0) current.receive(null);
            startAssistantActivity(new Intent(getContext(), CaptureActivity.class).putExtra(KEY, current.id));
        }

        @Override public void onHandleScreenshot(Bitmap image) {
            if (current != null) current.receive(image);
        }

        private void discard() {
            Frame previous = current;
            current = null;
            if (previous != null) previous.close();
        }

        @Override public void onHide() { discard(); }
        @Override public void onDestroy() { discard(); }
    }
}
