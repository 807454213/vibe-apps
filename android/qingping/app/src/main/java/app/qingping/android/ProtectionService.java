package app.qingping.android;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.app.KeyguardManager;
import android.content.Intent;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.io.FileDescriptor;
import java.io.PrintWriter;

public final class ProtectionService extends AccessibilityService {
    private static final long OPENING_MS = 5000;
    private static final long ZHIHU_LAUNCH_MS = 8000;
    private static final long ZHIHU_RECHECK_MS = 240;
    private static final long AD_TAP_MS = 1500;
    private static final long CONFIRM_MS = 1500;
    private static final long IMAGE_INTERVAL_MS = 410;
    private static final int MAX_IMAGE_FRAMES = 7;
    private static final long SCAN_INTERVAL_MS = 120;
    private static final long[] OPENING_RECHECKS = {160, 410, 850, 1400, 2100, 2900, 3800, 4700};
    private static volatile boolean connected;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable inspect = this::inspect;
    private AppCatalog catalog;
    private StatsStore stats;
    private ProtectionSettings settings;
    private PowerManager power;
    private KeyguardManager keyguard;

    private String foreground;
    private Launch launch;
    private SkipCheck pendingSkip;
    private ReturnCheck pendingReturn;
    private AdRules.Splash splash = AdRules.Splash.NONE;
    private int splashWindowId = -1;
    private long splashSince;
    private String startingPackage;
    private int startingWindowId = -1;
    private long startingSince;
    private long transitionUntil;
    private long scheduledAt = Long.MAX_VALUE;
    private int imageReads, imageFailures, imageHits;
    private long lastImageMs, totalImageMs;
    private int scanCount, clickCount, gestureCount, confirmedSkips;

    @Override
    protected void dump(FileDescriptor fd, PrintWriter writer, String[] args) {
        writer.println("Qingping image reads=" + imageReads + " failures=" + imageFailures
                + " matches=" + imageHits + " lastMs=" + lastImageMs
                + " averageMs=" + totalImageMs / Math.max(1, imageReads));
        writer.println("Qingping scans=" + scanCount + " clicks=" + clickCount
                + " gestures=" + gestureCount + " confirmed=" + confirmedSkips);
    }

    private static final class Launch {
        final String packageName;
        final long since;
        final boolean fullWindow;
        long lastAdTap = -1;
        long nextScan;
        int skipAttempts;
        boolean skipSent;
        boolean returnSent;
        boolean userClicked;
        boolean readingImage;
        int frames;
        long nextImage;
        Rect previousImage;
        int imageWindow = -1;
        Rect previousLabel;
        int labelWindow = -1;

        Launch(String packageName, long since, boolean fullWindow) {
            this.packageName = packageName;
            this.since = since;
            this.fullWindow = fullWindow;
            nextImage = since + 320;
        }

        boolean opening(long now) {
            return since >= 0 && now - since <= OPENING_MS;
        }
    }

    private static final class SkipCheck {
        final long deadline;
        final int imageWindow;
        Rect retryLabel;
        int retryWindow;
        long firstMissing = -1;

        SkipCheck(long deadline, int imageWindow) {
            this.deadline = deadline;
            this.imageWindow = imageWindow;
        }
    }

    private static final class ReturnCheck {
        final Launch origin;
        final String destination;
        final long deadline;

        ReturnCheck(Launch origin, String destination, long deadline) {
            this.origin = origin;
            this.destination = destination;
            this.deadline = deadline;
        }
    }

    static boolean isConnected() {
        return connected;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        catalog = new AppCatalog(this);
        stats = StatsStore.get(this);
        settings = new ProtectionSettings(this);
        power = getSystemService(PowerManager.class);
        keyguard = getSystemService(KeyguardManager.class);
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        catalog.refresh();
        connected = true;
        settings.noteServiceConnection(this);
        onWindowChange(SystemClock.uptimeMillis());
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (!settings.enabled()) {
            clearObservation();
            return;
        }

        int type = event.getEventType();
        long now = SystemClock.uptimeMillis();
        CharSequence name = event.getPackageName();
        if (type == AccessibilityEvent.TYPE_VIEW_CLICKED) {
            noteClick(event, name, now);
            return;
        }
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            // A splash activity may be replaced by a home window carrying the actual ad.
            if (name != null && event.getWindowId() >= 0 && AdRules.isSplashActivity(event.getClassName())
                    && (startingWindowId != event.getWindowId() || !name.toString().equals(startingPackage))) {
                startingPackage = name.toString();
                startingWindowId = event.getWindowId();
                startingSince = now;
            }
            AdRules.Splash page = AdRules.Splash.identify(name, event.getClassName());
            if (page != AdRules.Splash.NONE && event.getWindowId() >= 0
                    && (event.getWindowId() != splashWindowId || page != splash)) {
                splash = page;
                splashWindowId = event.getWindowId();
                splashSince = now;
            }
            // An intervening launcher, chooser, or settings screen breaks redirect attribution.
            if (name != null && catalog.isBoundary(name.toString())) {
                // The outgoing launcher can post a late window event over a new app.
                // Invalidate redirect attribution but keep the observed startup until
                // the focused application window actually changes.
                if (launch != null) {
                    launch.lastAdTap = -1;
                    launch.returnSent = true;
                }
                pendingSkip = null;
                pendingReturn = null;
            }
            onWindowChange(now);
        } else if (type == AccessibilityEvent.TYPE_WINDOWS_CHANGED && activeWindowChange(event)) {
            onWindowChange(now);
        } else if (type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED && name != null
                && name.toString().equals(foreground) && launch != null && !launch.skipSent
                && launch.skipAttempts < 2 && launch.opening(now)) {
            schedule(Math.max(now + 24, launch.nextScan));
        }
    }

    @Override
    public void onInterrupt() {
        clearObservation();
    }

    @Override
    public boolean onUnbind(Intent intent) {
        connected = false;
        clearObservation();
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        connected = false;
        clearObservation();
        super.onDestroy();
    }

    private void onWindowChange(long now) {
        transitionUntil = now + 430;
        schedule(now + 16);
    }

    private static boolean activeWindowChange(AccessibilityEvent event) {
        if (Build.VERSION.SDK_INT < 28) {
            return true;
        }
        int relevant = AccessibilityEvent.WINDOWS_CHANGE_ADDED | AccessibilityEvent.WINDOWS_CHANGE_REMOVED
                | AccessibilityEvent.WINDOWS_CHANGE_ACTIVE | AccessibilityEvent.WINDOWS_CHANGE_FOCUSED;
        return (event.getWindowChanges() & relevant) != 0;
    }

    @SuppressWarnings("deprecation")
    private void noteClick(AccessibilityEvent event, CharSequence packageName, long now) {
        if (launch != null && packageName != null && launch.packageName.contentEquals(packageName)
                && pendingSkip == null && event.getEventTime() >= launch.since) {
            launch.userClicked = true;
        }
        if (launch == null || !launch.fullWindow || !settings.jumpEnabled() || now - event.getEventTime() > 500
                || packageName == null || !launch.packageName.contentEquals(packageName)) {
            return;
        }

        launch.lastAdTap = -1;
        if (pendingSkip != null && now < pendingSkip.deadline - CONFIRM_MS + 350) {
            return;
        }
        boolean ad = AdRules.isAdAction(event.getContentDescription());
        boolean skip = AdRules.skip(event.getContentDescription()) != AdRules.Skip.NONE;
        for (CharSequence text : event.getText()) {
            ad |= AdRules.isAdAction(text);
            skip |= AdRules.skip(text) != AdRules.Skip.NONE;
        }
        if (!ad && !skip) {
            AccessibilityNodeInfo source = event.getSource();
            if (source != null) {
                try {
                    if (source.isPassword() || source.isEditable()) {
                        return;
                    }
                    ad = AdRules.isAdAction(source.getText()) || AdRules.isAdAction(source.getContentDescription());
                    skip = AdRules.skip(source.getText()) != AdRules.Skip.NONE
                            || AdRules.skip(source.getContentDescription()) != AdRules.Skip.NONE;
                } finally {
                    source.recycle();
                }
            }
        }
        if (ad && !skip) {
            launch.lastAdTap = event.getEventTime();
        }
    }

    private void inspect() {
        scheduledAt = Long.MAX_VALUE;
        if (!connected || !settings.enabled() || !power.isInteractive() || keyguard.isKeyguardLocked()) {
            clearObservation();
            return;
        }

        long now = SystemClock.uptimeMillis();
        try (AdWindow window = AdWindow.current(this)) {
            if (window == null) {
                long giveUp = transitionUntil;
                if (startingPackage != null) giveUp = Math.max(giveUp, startingSince + 1800);
                if (pendingReturn != null) {
                    giveUp = Math.max(giveUp, pendingReturn.deadline);
                }
                if (pendingSkip != null) {
                    giveUp = Math.max(giveUp, pendingSkip.deadline);
                }
                if (now < giveUp) {
                    schedule(now + 85);
                } else {
                    clearObservation();
                }
                return;
            }
            catalog.refreshIfNeeded();
            if (checkReturn(window, now)) {
                return;
            }
            if (!window.packageName.equals(foreground) && changeForeground(window, now)) {
                return;
            }
            long duration = splash == AdRules.Splash.ZHIHU ? ZHIHU_LAUNCH_MS : OPENING_MS;
            boolean matches = splashWindowId >= 0 && window.windowId == splashWindowId
                    && splash.packageName.equals(window.packageName) && now - splashSince <= duration;
            if (splashWindowId >= 0 && !matches && now - splashSince < 430) {
                schedule(now + 85);
            }
            if (!window.fillsDisplay || settings.appRule(window.packageName) == ProtectionSettings.EXCLUDED) {
                return;
            }
            if (window.packageName.equals(startingPackage) && now - startingSince <= OPENING_MS
                    && pendingSkip == null && (launch == null || launch.since < 0 || !launch.opening(now))
                    && catalog.canProtect(window.packageName)) {
                launch = new Launch(window.packageName, startingSince, true);
            }
            if (matches && pendingSkip == null && (launch == null || launch.since != splashSince)
                    && catalog.canProtect(window.packageName)) {
                launch = new Launch(window.packageName, splashSince, true);
            }
            if (launch != null) {
                inspectSplash(window, now, matches ? splash : AdRules.Splash.NONE);
            }
        }
    }

    private boolean changeForeground(AdWindow window, long now) {
        boolean alreadyObserved = foreground != null;
        foreground = window.packageName;
        Launch origin = launch;
        launch = null;
        pendingSkip = null;

        if (canReturn(origin, window, now)) {
            origin.returnSent = true;
            if (performGlobalAction(GLOBAL_ACTION_BACK)) {
                pendingReturn = new ReturnCheck(origin, window.packageName, now + CONFIRM_MS);
                schedule(now + 85);
            }
            return true;
        }
        if (catalog.canProtect(foreground) && settings.appRule(foreground) != ProtectionSettings.EXCLUDED) {
            launch = new Launch(foreground, alreadyObserved ? now : -1, window.fillsDisplay);
        }
        return false;
    }

    private boolean canReturn(Launch origin, AdWindow window, long now) {
        if (origin == null || origin.returnSent || !origin.fullWindow || !window.fillsDisplay || !settings.jumpEnabled()
                || catalog.isDestination(origin.packageName) || !catalog.isDestination(window.packageName)) {
            return false;
        }
        int rule = settings.appRule(origin.packageName);
        if (rule == ProtectionSettings.EXCLUDED) {
            return false;
        }
        boolean recentAdTap = origin.lastAdTap >= 0 && now - origin.lastAdTap <= AD_TAP_MS;
        return recentAdTap || (rule == ProtectionSettings.EARLY_RETURN && origin.opening(now));
    }

    private boolean checkReturn(AdWindow window, long now) {
        if (pendingReturn == null) {
            return false;
        }
        ReturnCheck check = pendingReturn;
        if (now <= check.deadline && window.fillsDisplay && check.origin.packageName.equals(window.packageName)) {
            stats.record(check.origin.packageName, StatsStore.Action.RETURN);
            pendingReturn = null;
            launch = check.origin;
            foreground = window.packageName;
            return false;
        }
        if (now < check.deadline && check.destination.equals(window.packageName)) {
            schedule(now + 85);
            return true;
        }
        pendingReturn = null;
        return false;
    }

    private void inspectSplash(AdWindow window, long now, AdRules.Splash page) {
        if (pendingSkip != null && now > pendingSkip.deadline) {
            pendingSkip = null;
        }
        if (pendingSkip == null && (launch.skipSent || launch.skipAttempts >= 2
                || (!launch.opening(now) && page != AdRules.Splash.ZHIHU))) {
            return;
        }
        if (now < launch.nextScan) {
            schedule(launch.nextScan);
            return;
        }
        launch.nextScan = now + SCAN_INTERVAL_MS;
        if (pendingSkip != null && pendingSkip.imageWindow == window.windowId) {
            readImage(window, now, pendingSkip);
            return;
        }
        try (AdWindow.Scan scan = window.scan(page)) {
            scanCount++;
            if (pendingSkip != null) {
                if (pendingSkip.retryLabel != null && window.windowId == pendingSkip.retryWindow
                        && now >= pendingSkip.deadline - CONFIRM_MS + 420
                        && stable(pendingSkip.retryLabel, scan.explicitBounds)) {
                    // A few ad views accept ACTION_CLICK but leave the button on screen.
                    pendingSkip.retryLabel = null;
                    launch.skipSent = false;
                    if (tap(window, scan.explicitBounds, false)) return;
                    launch.skipSent = true;
                }
                confirmMissing(scan.complete && !scan.hasSkipLabel, now);
                return;
            }
            if (scan.skipButton != null) {
                launch.skipAttempts++;
                if (scan.skipButton.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    clickCount++;
                    launch.skipSent = true;
                    pendingSkip = new SkipCheck(now + CONFIRM_MS, -1);
                    pendingSkip.retryLabel = scan.explicitBounds;
                    pendingSkip.retryWindow = window.windowId;
                    schedule(launch.nextScan);
                    return;
                }
            }
            if (scan.explicitBounds != null && !launch.userClicked) {
                if (launch.labelWindow == window.windowId && stable(launch.previousLabel, scan.explicitBounds)) {
                    if (tap(window, scan.explicitBounds, false)) return;
                }
                launch.previousLabel = scan.explicitBounds;
                launch.labelWindow = window.windowId;
                schedule(launch.nextScan);
            } else {
                launch.previousLabel = null;
                if (!scan.hasSkipLabel && !launch.userClicked && launch.opening(now)
                        && launch.frames < MAX_IMAGE_FRAMES && settings.imageEnabled(window.packageName)) {
                    readImage(window, now, null);
                }
            }
            if (page == AdRules.Splash.ZHIHU) {
                // Zhihu can replace the loading view several seconds later without an event.
                schedule(now + ZHIHU_RECHECK_MS);
            } else {
                scheduleOpeningRecheck(now);
            }
        }
    }

    private void confirmMissing(boolean absent, long now) {
        if (absent && pendingSkip.firstMissing >= 0) {
            stats.record(launch.packageName, StatsStore.Action.SKIP);
            confirmedSkips++;
            pendingSkip = null;
            return;
        }
        pendingSkip.firstMissing = absent ? now : -1;
        schedule(launch.nextScan);
    }

    private static boolean stable(Rect previous, Rect current) {
        return previous != null && current != null && Math.abs(previous.centerX() - current.centerX()) <= 8
                && Math.abs(previous.centerY() - current.centerY()) <= 8 && Math.abs(previous.width() - current.width()) <= 12;
    }

    private boolean tap(AdWindow target, Rect label, boolean fromImage) {
        if (launch.userClicked || launch.skipSent || !launch.fullWindow || !target.bounds.contains(label)
                || !launch.opening(SystemClock.uptimeMillis()) || !settings.enabled()
                || !power.isInteractive() || keyguard.isKeyguardLocked()) return false;
        try (AdWindow current = AdWindow.current(this)) {
            if (current == null || !current.fillsDisplay || target.windowId != current.windowId
                    || !current.packageName.equals(target.packageName) || !target.bounds.equals(current.bounds)) return false;
        }
        Path path = new Path();
        path.moveTo(label.exactCenterX(), label.exactCenterY());
        GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path, 0, 45)).build();
        Launch origin = launch;
        if (!dispatchGesture(gesture, new GestureResultCallback() {
            @Override public void onCancelled(GestureDescription gesture) {
                if (launch == origin) pendingSkip = null;
            }
        }, main)) return false;
        long sent = SystemClock.uptimeMillis();
        gestureCount++;
        launch.skipSent = true;
        pendingSkip = new SkipCheck(sent + CONFIRM_MS, fromImage ? target.windowId : -1);
        launch.nextImage = sent + IMAGE_INTERVAL_MS;
        schedule(sent + SCAN_INTERVAL_MS);
        return true;
    }

    private void readImage(AdWindow window, long now, SkipCheck confirmation) {
        Launch origin = launch;
        if (Build.VERSION.SDK_INT < 34 || origin.readingImage || !origin.fullWindow
                || !settings.imageEnabled(origin.packageName) || window.bounds.width() > window.bounds.height()) return;
        if (now < origin.nextImage) {
            schedule(origin.nextImage);
            return;
        }
        origin.readingImage = true;
        origin.frames++;
        int id = window.windowId;
        Rect bounds = new Rect(window.bounds);
        long requested = SystemClock.uptimeMillis();
        origin.nextImage = requested + IMAGE_INTERVAL_MS;
        WindowImage.read(this, id, bounds, (readable, text) -> {
            origin.readingImage = false;
            long time = SystemClock.uptimeMillis();
            imageReads++;
            if (!readable) imageFailures++;
            if (text != null) imageHits++;
            lastImageMs = time - requested;
            totalImageMs += lastImageMs;
            if (origin != launch || !connected || pendingSkip != confirmation || !settings.enabled()
                    || !settings.imageEnabled(origin.packageName) || keyguard.isKeyguardLocked()
                    || !power.isInteractive() || origin.userClicked) return;
            if (confirmation != null && time > confirmation.deadline) {
                pendingSkip = null;
                return;
            }
            if (confirmation == null && (!origin.opening(time) || origin.skipSent)) return;
            try (AdWindow current = AdWindow.current(this)) {
                if (current == null || id != current.windowId || !current.fillsDisplay
                        || !origin.packageName.equals(current.packageName) || !bounds.equals(current.bounds)
                        || !readable || time - requested > 350) {
                    origin.previousImage = null;
                } else if (confirmation != null) {
                    confirmMissing(text == null, time);
                    return;
                } else {
                    if (id == origin.imageWindow && stable(origin.previousImage, text) && tap(current, text, true)) return;
                    origin.previousImage = text;
                    origin.imageWindow = id;
                }
            }
            if (confirmation != null || origin.frames < MAX_IMAGE_FRAMES) schedule(origin.nextImage);
        });
    }

    private void scheduleOpeningRecheck(long now) {
        for (long delay : OPENING_RECHECKS) {
            long recheck = launch.since + delay;
            if (recheck > now) {
                schedule(Math.max(recheck, launch.nextScan));
                break;
            }
        }
    }

    private void schedule(long at) {
        if (at < scheduledAt) {
            main.removeCallbacks(inspect);
            scheduledAt = at;
            main.postAtTime(inspect, at);
        }
    }

    private void clearObservation() {
        foreground = null;
        launch = null;
        pendingReturn = null;
        pendingSkip = null;
        transitionUntil = 0;
        splash = AdRules.Splash.NONE;
        splashWindowId = -1;
        startingPackage = null;
        startingWindowId = -1;
        main.removeCallbacks(inspect);
        scheduledAt = Long.MAX_VALUE;
    }
}
