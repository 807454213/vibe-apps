package app.hongguo.skip;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.Path;
import android.graphics.Point;
import android.graphics.Rect;
import android.hardware.HardwareBuffer;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import android.view.Display;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public final class SkipService extends AccessibilityService {
    static final String TARGET_PACKAGE = "com.phoenix.read";
    private static final String PLAYBACK_ACTIVITY =
            "com.dragon.read.component.shortvideo.impl.ShortSeriesActivity";
    private static final String EPISODE_PICKER_LABEL = TARGET_PACKAGE + ":id/k01";
    private static final String TAG = "HongguoSkip";
    private static final int NONE = -1;
    private static final int CHECK_MS = 900;
    private static final int COUNTDOWN_CHECK_MS = 220;
    private static final int TEXT_CONFIRM_MS = 100;
    private static final int WINDOW_SETTLE_MS = 1800;
    private static final int FRAME_MS = 1150;
    private static final int FRAME_CONFIRM_MS = 420;
    private static final int MAX_FRAME_AGE_MS = 850;
    private static final int SWIPE_MS = 240;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable check = () -> {
        checkAt = 0;
        checkActiveWindow();
    };
    private final BroadcastReceiver screenState = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) {
                stopSession();
            } else if (connected) {
                scheduleSoon();
            }
        }
    };
    private final ExecutorService imageWorker = createImageWorker();

    private int playbackWindow = NONE;
    private int activeWindow = NONE;
    private int discoveryWindow = NONE;
    private long nextDiscoveryAt;
    private long windowSettlesAt;
    private int session;
    private boolean connected;
    private boolean screenReceiverRegistered;
    private boolean framePending;
    private long checkAt;
    private long lastFrameAt = -FRAME_MS;
    private long lastReadyAt;
    private int readyCount;
    private int clearCount;
    private boolean swiped;
    private FooterText.State lastState = FooterText.State.NONE;

    @Override
    protected void onServiceConnected() {
        connected = true;
        Log.i(TAG, "Listener connected");
        if (!screenReceiverRegistered) {
            IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
            filter.addAction(Intent.ACTION_SCREEN_ON);
            filter.addAction(Intent.ACTION_USER_PRESENT);
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(screenState, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(screenState, filter);
            }
            screenReceiverRegistered = true;
        }
        windowSettlesAt = SystemClock.uptimeMillis() + WINDOW_SETTLE_MS;
        scheduleSoon();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (!connected) return;
        CharSequence eventPackage = event.getPackageName();
        boolean fromTarget = eventPackage != null && TARGET_PACKAGE.contentEquals(eventPackage);
        int type = event.getEventType();
        if (fromTarget && type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            CharSequence name = event.getClassName();
            if (PLAYBACK_ACTIVITY.equals(name)) {
                playbackWindow = event.getWindowId();
            } else if (name != null && name.toString().endsWith("Activity")) {
                playbackWindow = NONE;
                stopSession();
            }
        }
        boolean windowChanged = type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || isFocusChange(event);
        if (windowChanged) {
            windowSettlesAt = SystemClock.uptimeMillis() + WINDOW_SETTLE_MS;
        }
        if (fromTarget || windowChanged) {
            scheduleSoon();
        }
    }

    private static boolean isFocusChange(AccessibilityEvent event) {
        if (event.getEventType() != AccessibilityEvent.TYPE_WINDOWS_CHANGED) return false;
        if (Build.VERSION.SDK_INT < 28) return true;
        int changes = event.getWindowChanges();
        return (changes & (AccessibilityEvent.WINDOWS_CHANGE_ADDED | AccessibilityEvent.WINDOWS_CHANGE_REMOVED
                | AccessibilityEvent.WINDOWS_CHANGE_ACTIVE | AccessibilityEvent.WINDOWS_CHANGE_FOCUSED)) != 0;
    }

    @Override
    public void onInterrupt() {
        waitForWindow();
    }

    @Override
    public void onDestroy() {
        connected = false;
        stopSession();
        if (screenReceiverRegistered) unregisterReceiver(screenState);
        if (!framePending) imageWorker.shutdown();
        super.onDestroy();
    }

    private void scheduleSoon() {
        if (activeWindow == NONE || checkAt == 0) scheduleCheck(120);
    }

    private void scheduleCheck(long delay) {
        long when = SystemClock.uptimeMillis() + delay;
        if (checkAt != 0) {
            if (checkAt <= when) return;
            main.removeCallbacks(check);
        }
        checkAt = when;
        main.postAtTime(check, when);
    }

    private void checkActiveWindow() {
        if (!connected || !isScreenOn()) {
            stopSession();
            return;
        }
        AccessibilityNodeInfo root = targetRoot();
        if (root == null) {
            waitForWindow();
            return;
        }
        int windowId = root.getWindowId();
        try {
            if (activeWindow != NONE && activeWindow != windowId) stopSession();
            boolean discover = playbackWindow != windowId;
            if (discover && !startDiscovery(windowId)) {
                waitForWindow();
                return;
            }
            Rect bounds = fullscreenBounds(windowId);
            if (bounds == null) {
                waitForWindow();
                return;
            }
            FooterText.State state = readFooter(root, bounds);
            if (discover) {
                if (state == FooterText.State.NONE && !hasEpisodePicker(root, bounds)) {
                    waitForWindow();
                    return;
                }
                playbackWindow = windowId;
                Log.i(TAG, "Playback identified from current window");
            }
            if (activeWindow != windowId) {
                activeWindow = windowId;
                Log.i(TAG, "Playback active");
            }
            if (state != FooterText.State.NONE) {
                observe(state, bounds, false);
            } else if (Build.VERSION.SDK_INT >= 34) {
                requestFrame(windowId, bounds);
            } else {
                observe(FooterText.State.NONE, bounds, false);
            }
        } finally {
            root.recycle();
        }
        if (activeWindow != NONE) scheduleCheck(CHECK_MS);
    }

    private void waitForWindow() {
        stopSession();
        if (connected && isScreenOn() && SystemClock.uptimeMillis() < windowSettlesAt) scheduleCheck(240);
    }

    private boolean isScreenOn() {
        return getSystemService(PowerManager.class).isInteractive();
    }

    private boolean startDiscovery(int windowId) {
        long now = SystemClock.uptimeMillis();
        if (windowId == discoveryWindow && now < nextDiscoveryAt) return false;
        discoveryWindow = windowId;
        nextDiscoveryAt = now + CHECK_MS;
        return true;
    }

    private AccessibilityNodeInfo targetRoot() {
        KeyguardManager keyguard = getSystemService(KeyguardManager.class);
        if (keyguard != null && keyguard.isKeyguardLocked()) return null;
        if (Build.VERSION.SDK_INT >= 33 && (activeWindow == NONE || (readyCount == 1 && !swiped))) clearCache();
        List<AccessibilityWindowInfo> windows = getWindows();
        try {
            for (AccessibilityWindowInfo window : windows) {
                if (window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION || !window.isFocused()) continue;
                AccessibilityNodeInfo root = Build.VERSION.SDK_INT >= 33 ? window.getRoot(0) : window.getRoot();
                if (root != null) {
                    CharSequence app = root.getPackageName();
                    if (app != null && TARGET_PACKAGE.contentEquals(app)) return root;
                    root.recycle();
                }
                break;
            }
        } finally {
            for (AccessibilityWindowInfo window : windows) window.recycle();
        }
        return null;
    }

    private static boolean hasEpisodePicker(AccessibilityNodeInfo root, Rect window) {
        List<AccessibilityNodeInfo> labels = root.findAccessibilityNodeInfosByViewId(EPISODE_PICKER_LABEL);
        boolean present = false;
        Rect bounds = new Rect();
        for (AccessibilityNodeInfo label : labels) {
            try {
                label.getBoundsInScreen(bounds);
                CharSequence text = label.getText();
                if (text != null && "选集".contentEquals(text) && label.isVisibleToUser()
                        && window.contains(bounds)
                        && bounds.centerY() >= window.top + window.height() * .90) {
                    present = true;
                }
            } finally {
                label.recycle();
            }
        }
        return present;
    }

    private Rect fullscreenBounds(int windowId) {
        Rect bounds = null;
        for (AccessibilityWindowInfo window : getWindows()) {
            try {
                if (window.getId() == windowId && window.getType() == AccessibilityWindowInfo.TYPE_APPLICATION
                        && window.isActive() && window.isFocused()) {
                    bounds = new Rect();
                    window.getBoundsInScreen(bounds);
                }
            } finally {
                window.recycle();
            }
        }
        if (bounds == null || bounds.height() <= bounds.width()) return null;
        Display display = getSystemService(WindowManager.class).getDefaultDisplay();
        Point size = new Point();
        display.getRealSize(size);
        if (bounds.width() < size.x * .95 || bounds.height() < size.y * .87) return null;
        return bounds;
    }

    private static FooterText.State readFooter(AccessibilityNodeInfo root, Rect window) {
        ArrayDeque<AccessibilityNodeInfo> queue = new ArrayDeque<>();
        Rect bounds = new Rect();
        int footerTop = window.top + window.height() * 86 / 100;
        FooterText.State state = FooterText.State.NONE;
        queue.add(root);
        for (int visited = 0; visited < 200 && !queue.isEmpty(); visited++) {
            AccessibilityNodeInfo node = queue.removeFirst();
            try {
                node.getBoundsInScreen(bounds);
                if (node != root && (!node.isVisibleToUser() || bounds.bottom < footerTop)) continue;
                if (node != root && bounds.centerY() >= footerTop && bounds.bottom <= window.bottom
                        && Math.abs(bounds.centerX() - window.centerX()) <= window.width() * .28) {
                    FooterText.State text = FooterText.classify(node.getText());
                    FooterText.State description = FooterText.classify(node.getContentDescription());
                    if (text == FooterText.State.COUNTDOWN || description == FooterText.State.COUNTDOWN) {
                        state = FooterText.State.COUNTDOWN;
                        break;
                    }
                    if (text == FooterText.State.READY || description == FooterText.State.READY) {
                        state = FooterText.State.READY;
                    }
                }
                for (int i = 0; i < node.getChildCount(); i++) {
                    AccessibilityNodeInfo child = node.getChild(i);
                    if (child != null) queue.addLast(child);
                }
            } finally {
                if (node != root) node.recycle();
            }
        }
        for (AccessibilityNodeInfo node : queue) node.recycle();
        return state;
    }

    private static ExecutorService createImageWorker() {
        ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 5, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>());
        worker.allowCoreThreadTimeOut(true);
        return worker;
    }

    private void requestFrame(int windowId, Rect bounds) {
        if (framePending) return;
        long now = SystemClock.uptimeMillis();
        boolean confirming = readyCount == 1 && !swiped;
        long remaining = lastFrameAt + (confirming ? FRAME_CONFIRM_MS : FRAME_MS) - now;
        if (remaining > 0) {
            if (confirming) scheduleCheck(remaining);
            return;
        }
        lastFrameAt = now;
        framePending = true;
        int frameSession = session;
        try {
            takeScreenshotOfWindow(windowId, imageWorker, new TakeScreenshotCallback() {
                @Override
                public void onSuccess(ScreenshotResult result) {
                    FooterText.State state = FooterText.State.NONE;
                    try (HardwareBuffer buffer = result.getHardwareBuffer()) {
                        if (buffer.getWidth() == bounds.width()
                                && Math.abs(buffer.getHeight() - bounds.height()) <= bounds.height() * .08) {
                            if (frameIsReady(buffer, result)) state = FooterText.State.READY;
                        }
                    } catch (RuntimeException failure) {
                        Log.d(TAG, "Window frame could not be decoded");
                    }
                    FooterText.State observed = state;
                    main.post(() -> finishFrame(frameSession, windowId, bounds, now, observed));
                }

                @Override
                public void onFailure(int errorCode) {
                    main.post(() -> finishFrame(frameSession, windowId, bounds, now, FooterText.State.NONE));
                }
            });
        } catch (RuntimeException unavailable) {
            framePending = false;
        }
    }

    private static boolean frameIsReady(HardwareBuffer buffer, ScreenshotResult result) {
        Bitmap hardware = Bitmap.wrapHardwareBuffer(buffer, result.getColorSpace());
        if (hardware == null) return false;
        int width = hardware.getWidth();
        int height = hardware.getHeight();
        int firstRow = height * 84 / 100;
        Bitmap strip = null;
        Bitmap pixels = null;
        try {
            strip = Bitmap.createBitmap(hardware, 0, firstRow, width, height - firstRow);
            pixels = strip.copy(Bitmap.Config.ARGB_8888, false);
            if (pixels == null) return false;
            int[] argb = new int[width * (height - firstRow)];
            pixels.getPixels(argb, 0, width, 0, 0, width, height - firstRow);
            return FooterImage.isReady(argb, width, height, firstRow);
        } finally {
            if (pixels != null) pixels.recycle();
            if (strip != null && strip != hardware) strip.recycle();
            hardware.recycle();
        }
    }

    private void finishFrame(int frameSession, int windowId, Rect bounds, long requestedAt,
                             FooterText.State state) {
        framePending = false;
        if (!connected) {
            imageWorker.shutdown();
            return;
        }
        if (frameSession != session || windowId != activeWindow) return;
        if (state == FooterText.State.READY
                && (requestedAt < lastReadyAt || SystemClock.uptimeMillis() - requestedAt > MAX_FRAME_AGE_MS
                || !bounds.equals(fullscreenBounds(windowId)))) return;
        AccessibilityNodeInfo root = targetRoot();
        if (root == null) return;
        try {
            if (root.getWindowId() != windowId) return;
            FooterText.State liveText = readFooter(root, bounds);
            if (liveText == FooterText.State.NONE) observe(state, bounds, true);
        } finally {
            root.recycle();
        }
    }

    private void observe(FooterText.State state, Rect bounds, boolean fromImage) {
        if (state != lastState) {
            if (state != FooterText.State.NONE) Log.i(TAG, (fromImage ? "image" : "text") + " footer " + state);
            lastState = state;
        }
        if (state != FooterText.State.READY) {
            readyCount = 0;
            if (++clearCount >= 2) swiped = false;
            if (state == FooterText.State.COUNTDOWN && !swiped) scheduleCheck(COUNTDOWN_CHECK_MS);
            return;
        }
        clearCount = 0;
        long now = SystemClock.uptimeMillis();
        readyCount = now - lastReadyAt <= 2500 ? Math.min(2, readyCount + 1) : 1;
        lastReadyAt = now;
        if (swiped) return;
        if (readyCount >= 2) {
            sendSwipe(bounds);
        } else {
            long confirmDelay = fromImage ? Math.max(1, lastFrameAt + FRAME_CONFIRM_MS - now) : TEXT_CONFIRM_MS;
            scheduleCheck(confirmDelay);
        }
    }

    private void sendSwipe(Rect observedBounds) {
        Rect current = fullscreenBounds(activeWindow);
        if (!observedBounds.equals(current)) return;
        Path path = new Path();
        path.moveTo(current.centerX(), current.top + current.height() * .79f);
        path.lineTo(current.centerX(), current.top + current.height() * .35f);
        GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path, 0, SWIPE_MS)).build();
        swiped = dispatchGesture(gesture, new GestureResultCallback() {
            @Override
            public void onCompleted(GestureDescription gestureDescription) {
                Log.i(TAG, "Swipe completed");
            }
        }, main);
        if (swiped) Log.i(TAG, "Swipe submitted");
    }

    private void stopSession() {
        main.removeCallbacks(check);
        checkAt = 0;
        if (activeWindow == NONE) return;
        activeWindow = NONE;
        session++;
        readyCount = 0;
        clearCount = 0;
        swiped = false;
        lastState = FooterText.State.NONE;
        Log.i(TAG, "Playback idle");
    }
}
