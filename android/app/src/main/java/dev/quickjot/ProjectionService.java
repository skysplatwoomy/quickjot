package dev.quickjot;

import android.app.Activity;
import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.DisplayMetrics;

import java.util.function.Consumer;

/** One user-approved frame for launches where Android didn't supply an assistant screenshot. */
public final class ProjectionService extends Service {
    private static final String CHANNEL = "screenshot";
    private final Handler main = new Handler(Looper.getMainLooper());
    private MediaProjection projection;
    private VirtualDisplay display;
    private ImageReader reader;
    private Result result;

    // Both ends are local. A full-resolution bitmap is too large to parcel across Binder.
    private static final class Result extends Binder {
        final Consumer<Bitmap> consumer;
        Result(Consumer<Bitmap> consumer) { this.consumer = consumer; }
    }

    @SuppressWarnings("deprecation")
    static void capture(Activity activity, Intent permission, Consumer<Bitmap> consumer) {
        DisplayMetrics metrics = new DisplayMetrics();
        activity.getWindowManager().getDefaultDisplay().getRealMetrics(metrics);
        Bundle args = new Bundle();
        args.putBinder("result", new Result(consumer));
        args.putParcelable("permission", permission);
        args.putInt("width", metrics.widthPixels);
        args.putInt("height", metrics.heightPixels);
        args.putInt("dpi", metrics.densityDpi);
        activity.startForegroundService(new Intent(activity, ProjectionService.class).putExtras(args));
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @SuppressWarnings("deprecation")
    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        Bundle args = intent == null ? null : intent.getExtras();
        if (args == null || !(args.getBinder("result") instanceof Result callback)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (result != null) {
            callback.consumer.accept(null);
            return START_NOT_STICKY;
        }
        result = callback;
        try {
            getSystemService(NotificationManager.class).createNotificationChannel(
                    new NotificationChannel(CHANNEL, "Screenshot", NotificationManager.IMPORTANCE_LOW));
            Notification notification = new Notification.Builder(this, CHANNEL)
                    .setSmallIcon(R.drawable.ic_screenshot).setContentTitle("Taking a screenshot")
                    .setOngoing(true).setOnlyAlertOnce(true).build();
            if (Build.VERSION.SDK_INT >= 29)
                startForeground(11, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
            else startForeground(11, notification);

            projection = getSystemService(MediaProjectionManager.class)
                    .getMediaProjection(Activity.RESULT_OK, args.getParcelable("permission"));
            projection.registerCallback(new MediaProjection.Callback() {
                @Override public void onStop() { complete(null); }
            }, main);
            int w = args.getInt("width"), h = args.getInt("height");
            float scale = Math.min(1f, 3072f / Math.max(w, h));
            w = Math.round(w * scale);
            h = Math.round(h * scale);
            reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2);
            reader.setOnImageAvailableListener(this::frame, main);
            display = projection.createVirtualDisplay("Quickjot screenshot", w, h, args.getInt("dpi"),
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, main);
            main.postDelayed(() -> complete(null), 8000);
        } catch (RuntimeException e) {
            complete(null);
        }
        return START_NOT_STICKY;
    }

    private void frame(ImageReader source) {
        if (source != reader || result == null) return;
        Bitmap bitmap = null;
        try (Image image = source.acquireLatestImage()) {
            if (image == null) return;
            if (!getSystemService(KeyguardManager.class).isDeviceLocked()) {
                Image.Plane plane = image.getPlanes()[0];
                int stride = plane.getRowStride() / plane.getPixelStride();
                Bitmap padded = Bitmap.createBitmap(stride, image.getHeight(), Bitmap.Config.ARGB_8888);
                padded.copyPixelsFromBuffer(plane.getBuffer());
                bitmap = Bitmap.createBitmap(padded, 0, 0, image.getWidth(), image.getHeight());
                if (padded != bitmap) padded.recycle();
            }
        } catch (RuntimeException | OutOfMemoryError e) {
            bitmap = null;
        }
        complete(bitmap);
    }

    private void complete(Bitmap bitmap) {
        Result callback = result;
        if (callback == null) return;
        result = null;
        main.removeCallbacksAndMessages(null);
        if (display != null) display.release();
        if (reader != null) reader.close();
        if (projection != null) projection.stop();
        display = null;
        reader = null;
        projection = null;
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
        callback.consumer.accept(bitmap);
    }

    @Override public void onDestroy() {
        complete(null);
        super.onDestroy();
    }
}
