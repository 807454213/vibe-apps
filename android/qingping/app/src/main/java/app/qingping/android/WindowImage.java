package app.qingping.android;

import android.accessibilityservice.AccessibilityService;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.hardware.HardwareBuffer;

import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/** API 34+. Only the nominated window is captured. Never fall back to the display. */
final class WindowImage {
    private static final Executor WORKER = Executors.newSingleThreadExecutor();

    interface Result {
        void accept(boolean readable, Rect text);
    }

    static void read(AccessibilityService service, int id, Rect bounds, Result callback) {
        try {
            service.takeScreenshotOfWindow(id, WORKER, new AccessibilityService.TakeScreenshotCallback() {
                @Override
                public void onSuccess(AccessibilityService.ScreenshotResult frame) {
                    Rect text = null;
                    boolean readable = false;
                    try (HardwareBuffer buffer = frame.getHardwareBuffer()) {
                        if (buffer.getWidth() == bounds.width() && buffer.getHeight() == bounds.height()) {
                            Bitmap bitmap = Bitmap.wrapHardwareBuffer(buffer, frame.getColorSpace());
                            if (bitmap != null) {
                                try {
                                    text = SkipImage.find(bitmap);
                                    if (text != null) text.offset(bounds.left, bounds.top);
                                    readable = true;
                                } finally {
                                    bitmap.recycle();
                                }
                            }
                        }
                    } catch (RuntimeException ignored) {
                        // A window can be destroyed while the frame is being delivered.
                    }
                    finish(readable, text);
                }

                @Override
                public void onFailure(int reason) {
                    finish(false, null);
                }

                private void finish(boolean readable, Rect text) {
                    service.getMainExecutor().execute(() -> callback.accept(readable, text));
                }
            });
        } catch (RuntimeException unavailable) {
            callback.accept(false, null);
        }
    }
}
