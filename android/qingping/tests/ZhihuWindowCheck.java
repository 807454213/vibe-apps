package app.qingping.android;

import android.graphics.Rect;
import android.view.accessibility.AccessibilityNodeInfo;
import java.lang.reflect.Constructor;

/** Replay individual accessible controls, without sending any input to the device. */
@SuppressWarnings("deprecation")
public final class ZhihuWindowCheck {
    private static final Rect DISPLAY = new Rect(0, 0, 1200, 2670);
    private static final Rect RING = new Rect(1036, 332, 1149, 445);
    private static final String CIRCLE_ID = "com.zhihu.android:id/ksad_splash_circle_skip_right_view";
    private static int checks;

    public static void main(String[] ignored) throws Exception {
        check(AdRules.Splash.CAINIAO, new Rect(939,188,1146,275),
                "com.cainiao.wireless:id/homesplash_close_fullscreen", "跳过 3", true, true, true);
        check(AdRules.Splash.CAINIAO, new Rect(105,2290,1095,2460),
                "com.cainiao.wireless:id/tv_move_top_title", "扭动手机开启详情", true, true, false);
        check(AdRules.Splash.NONE, new Rect(892,170,1148,266), null, "1 跳过广告", true, true, true);
        check(AdRules.Splash.NONE, new Rect(371,2422,828,2549), null, "跳转至详情页", true, true, false);
        AdRules.Splash launcher = AdRules.Splash.ZHIHU;
        check(launcher, RING, null, "跳过", true, true, true);
        check(launcher, RING, CIRCLE_ID, null, true, true, true);
        check(launcher, new Rect(991, 123, 1155, 199), "com.zhihu.android:id/btn_skip", "跳过3", true, true, true);
        check(launcher, new Rect(345, 1502, 855, 1658), null, "开心收下", true, true, false);
        check(launcher, new Rect(249, 867, 945, 1726), CIRCLE_ID, "跳过", true, true, false);
        check(launcher, RING, null, null, true, true, false);
        check(launcher, RING, CIRCLE_ID, null, false, true, false);
        check(launcher, RING, CIRCLE_ID, null, true, false, false);
        check(AdRules.Splash.NONE, RING, null, "跳过", true, true, false);
        check(AdRules.Splash.NONE, RING, CIRCLE_ID, null, true, true, false);
        System.out.println(checks + " Android window scan checks passed.");
    }

    private static void check(AdRules.Splash page, Rect bounds, String id, String text, boolean visible,
                              boolean enabled, boolean expected) throws Exception {
        AccessibilityNodeInfo node = AccessibilityNodeInfo.obtain();
        node.setPackageName(page == AdRules.Splash.CAINIAO ? "com.cainiao.wireless" : "com.zhihu.android");
        node.setBoundsInScreen(bounds);
        node.setText(text);
        node.setViewIdResourceName(id);
        node.setClickable(true);
        node.setVisibleToUser(visible);
        node.setEnabled(enabled);
        Constructor<AdWindow> constructor = AdWindow.class.getDeclaredConstructor(
                AccessibilityNodeInfo.class, Rect.class, boolean.class);
        constructor.setAccessible(true);
        try (AdWindow window = constructor.newInstance(node, DISPLAY, true);
             AdWindow.Scan scan = window.scan(page)) {
            checks++;
            if (page == AdRules.Splash.CAINIAO && expected && !bounds.equals(scan.explicitBounds)) {
                throw new AssertionError("Missing verified skip button bounds");
            }
            if ((scan.skipButton != null) != expected || (expected && !scan.hasSkipLabel)) {
                throw new AssertionError("Unexpected target in case " + checks + ": " + bounds + " " + id);
            }
        }
    }
}
