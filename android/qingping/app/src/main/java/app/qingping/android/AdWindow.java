package app.qingping.android;

import android.accessibilityservice.AccessibilityService;
import android.graphics.Point;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.view.Display;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.ArrayDeque;
import java.util.List;

@SuppressWarnings("deprecation")
final class AdWindow implements AutoCloseable {
    private static final int NODE_LIMIT = 320;

    static final class Scan implements AutoCloseable {
        final AccessibilityNodeInfo skipButton;
        final boolean hasSkipLabel;
        final boolean complete;
        final Rect explicitBounds;

        Scan(AccessibilityNodeInfo skipButton, boolean hasSkipLabel, boolean complete, Rect explicitBounds) {
            this.skipButton = skipButton;
            this.hasSkipLabel = hasSkipLabel;
            this.complete = complete;
            this.explicitBounds = explicitBounds;
        }

        @Override
        public void close() {
            if (skipButton != null) {
                skipButton.recycle();
            }
        }
    }

    final String packageName;
    final int windowId;
    final boolean fillsDisplay;
    private final AccessibilityNodeInfo root;
    final Rect bounds;

    private AdWindow(AccessibilityNodeInfo root, Rect bounds, boolean fillsDisplay) {
        this.root = root;
        this.bounds = bounds;
        this.fillsDisplay = fillsDisplay;
        packageName = root.getPackageName().toString();
        windowId = root.getWindowId();
    }

    static AdWindow current(AccessibilityService service) {
        List<AccessibilityWindowInfo> windows = service.getWindows();
        try {
            for (AccessibilityWindowInfo window : windows) {
                if (window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION
                        || !window.isActive() || !window.isFocused()) {
                    continue;
                }
                AccessibilityNodeInfo root = window.getRoot();
                if (root == null) {
                    return null;
                }
                if (root.getPackageName() == null) {
                    root.recycle();
                    return null;
                }
                Rect bounds = new Rect();
                window.getBoundsInScreen(bounds);
                Display display = service.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
                Point size = new Point();
                if (display != null) {
                    display.getRealSize(size);
                }
                boolean fillsDisplay = size.x > 0 && size.y > 0 && !window.isInPictureInPictureMode()
                        && bounds.width() >= size.x * 0.72 && bounds.height() >= size.y * 0.68;
                return new AdWindow(root, bounds, fillsDisplay);
            }
            return null;
        } finally {
            for (AccessibilityWindowInfo window : windows) {
                window.recycle();
            }
        }
    }

    // The home page behind an ad can exhaust the traversal budget before the overlay is visited.
    private Scan searchByText() {
        if (windowId < 0) return null;
        List<AccessibilityNodeInfo> hits = root.findAccessibilityNodeInfosByText("跳过");
        if (hits == null) return null;
        try {
            for (AccessibilityNodeInfo node : hits) {
                if (node == null || node.getWindowId() != windowId || node.getPackageName() == null
                        || !packageName.contentEquals(node.getPackageName()) || !node.isVisibleToUser()
                        || !node.isEnabled() || node.isEditable() || node.isPassword()) continue;
                Rect area = new Rect();
                node.getBoundsInScreen(area);
                if (fitsControl(area) && topRight(node, area) && (AdRules.skip(node.getText()) == AdRules.Skip.EXPLICIT
                        || AdRules.skip(node.getContentDescription()) == AdRules.Skip.EXPLICIT)) {
                    return new Scan(clickableControl(node, area), true, false, area);
                }
            }
            return null;
        } finally {
            for (AccessibilityNodeInfo node : hits) if (node != null) node.recycle();
        }
    }

    private boolean topRight(AccessibilityNodeInfo node, Rect area) {
        return area.centerX() >= bounds.left + bounds.width() * .68
                && area.centerY() <= bounds.top + bounds.height() * .24
                && area.width() <= bounds.width() * .32 && area.height() <= bounds.height() * .10
                && bounds.contains(area) && node.isEnabled() && node.isVisibleToUser();
    }

    Scan scan(AdRules.Splash splash) {
        Scan direct = searchByText();
        if (direct != null) return direct;
        Rect explicitBounds = null;
        Rect timedBounds = null;
        AdRules.Skip[] strengths = AdRules.Skip.values();
        AccessibilityNodeInfo[] buttons = new AccessibilityNodeInfo[strengths.length];
        boolean[] labels = new boolean[strengths.length];
        boolean adNotice = false;
        boolean complete = true;
        ArrayDeque<AccessibilityNodeInfo> queue = new ArrayDeque<>();
        queue.add(root);
        Rect rect = new Rect();
        int seen = 0;
        while (!queue.isEmpty()) {
            AccessibilityNodeInfo node = queue.removeFirst();
            seen++;
            try {
                if (node != root && !node.isVisibleToUser()) {
                    continue;
                }
                if (!node.isEditable() && !node.isPassword()) {
                    node.getBoundsInScreen(rect);
                    if (fitsControl(rect)) {
                        CharSequence text = node.getText();
                        CharSequence description = node.getContentDescription();
                        boolean atEdge = atVerticalEdge(rect);
                        adNotice |= atEdge && (AdRules.isAdNotice(text) || AdRules.isAdNotice(description));
                        AdRules.Skip fromText = AdRules.skip(text);
                        AdRules.Skip fromDescription = AdRules.skip(description);
                        int strength = Math.max(fromText.ordinal(), fromDescription.ordinal());
                        String id = node.getViewIdResourceName();
                        if (strength != AdRules.Skip.NONE.ordinal() && topRight(node, rect)) {
                            if (strength == AdRules.Skip.EXPLICIT.ordinal()
                                    || AdRules.isCainiaoClose(splash, id, strengths[strength])) {
                                explicitBounds = new Rect(rect);
                                strength = AdRules.Skip.EXPLICIT.ordinal();
                            } else if (strength == AdRules.Skip.COUNTDOWN.ordinal()) {
                                timedBounds = new Rect(rect);
                            }
                        }
                        if (atEdge && (AdRules.isAdSkipId(id) || (splash == AdRules.Splash.ZHIHU
                                && AdRules.isZhihuSkip(splash, id, text, description,
                                (rect.exactCenterX() - bounds.left) / bounds.width(),
                                (rect.exactCenterY() - bounds.top) / bounds.height(),
                                (float) rect.width() / bounds.width(), (float) rect.height() / bounds.height())))) {
                            strength = AdRules.Skip.EXPLICIT.ordinal();
                        }
                        if (strength != AdRules.Skip.NONE.ordinal()
                                && (strength == AdRules.Skip.EXPLICIT.ordinal() || atEdge)) {
                            labels[strength] = true;
                            if (buttons[strength] == null) {
                                buttons[strength] = clickableControl(node, rect);
                            }
                        }
                    }
                }
                for (int childIndex = 0; childIndex < node.getChildCount(); childIndex++) {
                    if (seen + queue.size() == NODE_LIMIT) {
                        complete = false;
                        break;
                    }
                    AccessibilityNodeInfo child = node.getChild(childIndex);
                    if (child != null) {
                        queue.addLast(child);
                    }
                }
            } finally {
                if (node != root) {
                    node.recycle();
                }
            }
        }

        AccessibilityNodeInfo best = null;
        boolean hasSkipLabel = false;
        int minimum = AdRules.minimumSkip(adNotice, splash == AdRules.Splash.BILI_HOT).ordinal();
        for (int strength = strengths.length - 1; strength > 0; strength--) {
            if (strength >= minimum) {
                hasSkipLabel |= labels[strength];
                if (best == null) {
                    best = buttons[strength];
                    continue;
                }
            }
            if (buttons[strength] != null) {
                buttons[strength].recycle();
            }
        }
        if (explicitBounds == null && adNotice) explicitBounds = timedBounds;
        return new Scan(best, hasSkipLabel, complete && seen > 1, explicitBounds);
    }

    private boolean atVerticalEdge(Rect rect) {
        int y = rect.centerY();
        return y <= bounds.top + bounds.height() * 0.27 || y >= bounds.bottom - bounds.height() * 0.24;
    }

    private boolean fitsControl(Rect rect) {
        return !rect.isEmpty() && bounds.contains(rect.centerX(), rect.centerY())
                && rect.width() <= bounds.width() * 0.52 && rect.height() <= bounds.height() * 0.18;
    }

    private AccessibilityNodeInfo clickableControl(AccessibilityNodeInfo label, Rect labelBounds) {
        AccessibilityNodeInfo node = AccessibilityNodeInfo.obtain(label);
        Rect targetBounds = new Rect();
        for (int depth = 0; node != null && depth <= 2; depth++) {
            node.getBoundsInScreen(targetBounds);
            if (!fitsControl(targetBounds) || !targetBounds.contains(labelBounds.centerX(), labelBounds.centerY())
                    || !node.isEnabled() || !node.isVisibleToUser() || node.isEditable() || node.isPassword()) {
                node.recycle();
                return null;
            }
            if (node.isClickable() || node.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)) {
                return node;
            }
            AccessibilityNodeInfo parent = depth < 2 ? node.getParent() : null;
            node.recycle();
            node = parent;
        }
        return null;
    }

    @Override
    public void close() {
        root.recycle();
    }
}
