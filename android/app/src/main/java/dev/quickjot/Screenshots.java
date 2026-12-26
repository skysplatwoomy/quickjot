package dev.quickjot;

import android.graphics.Bitmap;

import java.io.ByteArrayOutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

final class Screenshots {
    // Leave room in a 2 MiB Android CursorWindow and stay below Notion’s free-plan limit.
    static final int MAX_BYTES = 1536 * 1024;
    static final String UNAVAILABLE = "This screen is blank or protected. Nothing was saved.";
    static final ExecutorService DISK = Executors.newSingleThreadExecutor();
    static final ScheduledExecutorService AHEAD = Executors.newSingleThreadScheduledExecutor();

    private Screenshots() {}

    static byte[] encode(Bitmap source) {
        if (source == null || source.isRecycled())
            throw new IllegalArgumentException(UNAVAILABLE);
        Bitmap bitmap = source;
        try {
            if (bitmap.getConfig() == Bitmap.Config.HARDWARE)
                bitmap = source.copy(Bitmap.Config.ARGB_8888, false);
            if (bitmap == null || !hasContent(bitmap))
                throw new IllegalArgumentException(UNAVAILABLE);
            int side = Math.max(bitmap.getWidth(), bitmap.getHeight());
            if (side > 3072) {
                Bitmap reduced = resize(bitmap, 3072f / side);
                if (bitmap != source) bitmap.recycle();
                bitmap = reduced;
            }
            ByteArrayOutputStream stream = new ByteArrayOutputStream();
            for (int quality : new int[]{94, 86, 80, 76}) {
                stream.reset();
                if (bitmap.compress(Bitmap.CompressFormat.JPEG, quality, stream)
                        && stream.size() > 0 && stream.size() <= MAX_BYTES) return stream.toByteArray();
                Bitmap reduced = resize(bitmap, 0.8f);
                if (bitmap != source && bitmap != reduced) bitmap.recycle();
                bitmap = reduced;
            }
            throw new IllegalArgumentException("Couldn’t shrink this screenshot. Try again.");
        } finally {
            if (bitmap != null && bitmap != source) bitmap.recycle();
        }
    }

    private static Bitmap resize(Bitmap image, float scale) {
        return Bitmap.createScaledBitmap(image, Math.max(1, Math.round(image.getWidth() * scale)),
                Math.max(1, Math.round(image.getHeight() * scale)), true);
    }

    // A protected window may leave only Android's status and navigation bars visible.
    private static boolean hasContent(Bitmap bitmap) {
        int w = bitmap.getWidth(), h = bitmap.getHeight();
        int reference = bitmap.getPixel(w / 2, h / 2) & 0xffffff;
        for (int y = h / 10; y < h - h / 10; y += Math.max(1, h / 96)) {
            for (int x = w / 14; x < w - w / 14; x += Math.max(1, w / 64)) {
                if ((bitmap.getPixel(x, y) & 0xffffff) != reference) return true;
            }
        }
        return false;
    }
}
