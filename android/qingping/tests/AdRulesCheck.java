package app.qingping.android;

public final class AdRulesCheck {
    private static int checks;

    public static void main(String[] ignored) {
        skip("跳过广告", AdRules.Skip.EXPLICIT);
        skip("1 跳过广告", AdRules.Skip.EXPLICIT);
        skip("５  跳 过 广 告", AdRules.Skip.EXPLICIT);
        skip("跳过\u200b广告 | 3秒", AdRules.Skip.EXPLICIT);
        skip("跳过广告设置", AdRules.Skip.NONE);
        skip("向上滑动或点击", AdRules.Skip.NONE);
        skip("跳转至详情页", AdRules.Skip.NONE);
        expect(AdRules.isSplashActivity("ctrip.business.splash.CtripSplashActivity"), "Ctrip startup");
        expect(AdRules.isSplashActivity("sample.ad.SplashAdActivity"), "generic startup");
        expect(!AdRules.isSplashActivity("sample.app.MainActivity"), "normal home page");
        expect(!AdRules.isSplashActivity(null), "missing activity");
        String ads = "com.cainiao.wireless.homepage.view.activity.AdsActivity";
        String close = "com.cainiao.wireless:id/homesplash_close_fullscreen";
        expect(AdRules.isSplashActivity(ads), "separate ad page");
        expect(AdRules.isSplashActivity("example.app.WelcomeActivity"), "welcome page");
        expect(AdRules.Splash.identify("com.cainiao.wireless", ads) == AdRules.Splash.CAINIAO, "Cainiao ad page");
        expect(AdRules.Splash.identify("other.app", ads) == AdRules.Splash.NONE, "unrelated activity");
        expect(AdRules.isCainiaoClose(AdRules.Splash.CAINIAO, close, AdRules.skip("跳过 3")), "Cainiao countdown");
        expect(!AdRules.isCainiaoClose(AdRules.Splash.NONE, close, AdRules.skip("跳过")), "non-ad window");
        expect(!AdRules.isCainiaoClose(AdRules.Splash.CAINIAO, close, AdRules.skip("扭动手机开启详情")), "ad details");
        expect(!AdRules.isCainiaoClose(AdRules.Splash.CAINIAO, "com.cainiao.wireless:id/homesplash_mp4", AdRules.Skip.PLAIN), "full-screen video");
        skip("跳過廣告（３秒）", AdRules.Skip.EXPLICIT);
        skip("Skip Ad (5s)", AdRules.Skip.EXPLICIT);
        skip("跳过｜5s", AdRules.Skip.COUNTDOWN);
        skip("3 秒后跳过", AdRules.Skip.COUNTDOWN);
        skip("跳过", AdRules.Skip.PLAIN);
        skip("跳过教程", AdRules.Skip.NONE);
        skip("跳过登录", AdRules.Skip.NONE);
        skip("立即打开", AdRules.Skip.NONE);
        skip("Skip sign-in", AdRules.Skip.NONE);
        skip("重新播放 · 跳过", AdRules.Skip.NONE);
        skip("×", AdRules.Skip.NONE);
        skip(null, AdRules.Skip.NONE);
        expect(AdRules.isAdNotice("廣告"), "traditional ad disclosure");
        expect(!AdRules.isAdNotice("广告设置"), "ad settings aren't a disclosure");
        expect(AdRules.isAdAction("查看广告详情"), "explicit ad click");
        expect(AdRules.isAdAction("Open ad link"), "English ad click");
        expect(!AdRules.isAdAction("打开链接"), "ordinary link isn't an ad click");
        expect(!AdRules.isAdAction("跳过广告"), "skip isn't an ad click");
        expect(AdRules.isAdSkipId("example.app:id/tt_splash_skip_btn"), "ad SDK skip id");
        expect(AdRules.isAdSkipId("example.app:id/button_skip_ad"), "explicit skip id");
        expect(!AdRules.isAdSkipId("example.app:id/splash_skip"), "plain splash UI id");
        expect(!AdRules.isAdSkipId("example.app:id/skip_tutorial"), "tutorial resource id");
        String hotSplash = "tv.danmaku.bili.splash.ad.page.HotSplashActivity";
        expect(AdRules.Splash.identify("tv.danmaku.bili", hotSplash) == AdRules.Splash.BILI_HOT, "Bilibili warm splash");
        expect(AdRules.Splash.identify("example.app", hotSplash) == AdRules.Splash.NONE, "other app with the same class name");
        expect(AdRules.Splash.identify("tv.danmaku.bili", "tv.danmaku.bili.MainActivityV2") == AdRules.Splash.NONE, "ordinary main window");
        expect(AdRules.Splash.identify("tv.danmaku.bili", null) == AdRules.Splash.NONE, "missing activity class");
        String launcher = "com.zhihu.android.app.ui.activity.LauncherActivity";
        AdRules.Splash zhihu = AdRules.Splash.identify("com.zhihu.android", launcher);
        expect(zhihu == AdRules.Splash.ZHIHU, "Zhihu launcher window");
        expect(AdRules.Splash.identify("example.app", launcher) == AdRules.Splash.NONE, "unrelated launcher");
        expect(AdRules.Splash.identify("com.zhihu.android", "com.zhihu.android.app.ui.activity.MainActivity")
                == AdRules.Splash.NONE, "Zhihu feed");
        String circle = "com.zhihu.android:id/ksad_splash_circle_skip_right_view";
        expect(ring(zhihu, null, "跳过", null), "ring with no accessible countdown");
        expect(ring(zhihu, null, null, "跳过"), "ring content description");
        expect(ring(zhihu, circle, null, null), "custom drawn SDK skip view");
        expect(ring(zhihu, "com.zhihu.android:id/btn_skip", "", ""), "empty native skip label");
        expect(!ring(zhihu, "com.zhihu.android:id/btn_skip_invisible", "跳过", null), "placeholder");
        expect(!ring(zhihu, null, "开心收下", null), "coupon");
        expect(!ring(zhihu, circle, "领取优惠券", null), "conflicting text");
        expect(!ring(zhihu, null, "跳过登录", null), "login");
        expect(!ring(zhihu, null, null, null), "no blind coordinate taps");
        expect(!ring(AdRules.Splash.NONE, circle, "跳过", null), "ordinary activity");
        expect(!ring(AdRules.Splash.BILI_HOT, circle, null, null), "wrong app");
        expect(!AdRules.isZhihuSkip(zhihu, circle, "跳过", null, .5f, .58f, .1f, .05f), "middle of the screen");
        expect(!AdRules.isZhihuSkip(zhihu, circle, null, null, .9f, .15f, .6f, .4f), "large ad container");
        skip("跳过3", AdRules.Skip.COUNTDOWN);
        expect(AdRules.minimumSkip(false, true) == AdRules.Skip.PLAIN, "plain skip on confirmed ad");
        expect(AdRules.minimumSkip(false, false) == AdRules.Skip.COUNTDOWN, "plain skip on normal screen");
        skip("跳过\u00a0５秒", AdRules.Skip.COUNTDOWN);
        System.out.println(checks + " ad detection checks passed.");
    }

    private static boolean ring(AdRules.Splash page, String id, String label, String description) {
        return AdRules.isZhihuSkip(page, id, label, description,
                1092f / 1200, 389f / 2670, 113f / 1200, 113f / 2670);
    }

    private static void skip(String label, AdRules.Skip expected) {
        expect(AdRules.skip(label) == expected, String.valueOf(label));
    }

    private static void expect(boolean passed, String label) {
        checks++;
        if (!passed) {
            throw new AssertionError(label);
        }
    }
}
