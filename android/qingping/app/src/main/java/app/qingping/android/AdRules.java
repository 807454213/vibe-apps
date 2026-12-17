package app.qingping.android;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

final class AdRules {
    enum Skip { NONE, PLAIN, COUNTDOWN, EXPLICIT }

    enum Splash {
        NONE("", ""),
        BILI_HOT("tv.danmaku.bili", ".splash.ad.page.HotSplashActivity"),
        CAINIAO("com.cainiao.wireless", ".homepage.view.activity.AdsActivity"),
        ZHIHU("com.zhihu.android", ".app.ui.activity.LauncherActivity");

        final String packageName;
        final String activity;

        Splash(String packageName, String activity) {
            this.packageName = packageName;
            this.activity = packageName + activity;
        }

        static Splash identify(CharSequence pkg, CharSequence activity) {
            if (pkg != null && activity != null) {
                for (Splash splash : values()) {
                    if (splash.packageName.contentEquals(pkg) && splash.activity.contentEquals(activity)) {
                        return splash;
                    }
                }
            }
            return NONE;
        }
    }

    private static final String EXPLICIT_WORDS = "(?:跳过广告|跳過廣告|略过广告|略過廣告|skip (?:ad|ads|advertisement))";
    private static final String PLAIN_WORDS = "(?:跳过|跳過|略过|略過|skip)";
    private static final String TIMER = "[0-9]{1,2}\\s*(?:s|秒|sec(?:ond)?s?)?";
    // Android already uses Unicode character classes and rejects the desktop Java flag.
    private static final Pattern PUNCTUATION = Pattern.compile("[\\s\\p{Z}|·:：()\\[\\]【】，,／/]+");
    private static final Pattern EXPLICIT = Pattern.compile(EXPLICIT_WORDS + "|" + timed(EXPLICIT_WORDS));
    private static final Pattern TIMED_PLAIN = Pattern.compile(timed(PLAIN_WORDS));
    private static final Pattern PLAIN = Pattern.compile(PLAIN_WORDS);
    private static final Pattern INVISIBLE = Pattern.compile("[\\u200B-\\u200F\\u2060\\uFEFF]");
    private static final Pattern GLYPH_GAP = Pattern.compile("(?<=[跳過过略广廣告]) +(?=[過过广廣告])");
    private static final Pattern AD_NOTICE = Pattern.compile("广告|廣告|付费广告|付費廣告|ad|advertisement");
    private static final Pattern AD_SKIP_ID = Pattern.compile("(?:[a-z0-9]+_)*(?:ad_skip|skip_ad|skip_ads|advert_skip|skip_advert)"
            + "(?:_[a-z0-9]+)*|(?:tt|ksad|gdt|mbridge|pangle|taku|sigmob)_splash_skip(?:_[a-z0-9]+)*");
    private static final Pattern AD_ACTION = Pattern.compile("(?:点击|点按|查看|打开|前往)(?:查看)?广告(?:详情|链接)?"
            + "|(?:點擊|點按|檢視|查看|開啟|前往)(?:查看)?廣告(?:詳情|連結)?"
            + "|(?:广告|廣告) ?(?:详情|詳情|立即查看|查看详情|查看詳情|立即打开|立即開啟)"
            + "|(?:open|view|visit) (?:ad|advertisement)(?: details| link)?|ad details");

    private AdRules() {}

    static boolean isSplashActivity(CharSequence name) {
        if (name == null) return false;
        String activity = name.toString();
        return activity.endsWith("SplashActivity") || activity.endsWith("SplashAdActivity")
                || activity.endsWith("SplashScreenActivity") || activity.endsWith(".WelcomeActivity")
                || activity.endsWith(".AdsActivity") || activity.endsWith(".LaunchAdActivity");
    }

    static boolean isCainiaoClose(Splash page, String id, Skip label) {
        return page == Splash.CAINIAO && label != Skip.NONE
                && ("com.cainiao.wireless:id/homesplash_close_fullscreen".equals(id)
                || "com.cainiao.wireless:id/homesplash_close".equals(id));
    }

    // A progress ring can be drawn by the ad SDK without any accessible timer or text.
    static boolean isZhihuSkip(Splash splash, String id, CharSequence text, CharSequence description,
                               float centerX, float centerY, float width, float height) {
        if (splash != Splash.ZHIHU || centerX < 0.78f || centerX >= 1 || centerY <= 0 || centerY > 0.25f
                || width <= 0 || width > 0.26f || height <= 0 || height > 0.10f) {
            return false;
        }
        if ("com.zhihu.android:id/btn_skip_invisible".equals(id)) {
            return false;
        }
        if (skip(text) == Skip.PLAIN || skip(description) == Skip.PLAIN) {
            return true;
        }
        return (text == null || text.length() == 0) && (description == null || description.length() == 0)
                && ("com.zhihu.android:id/ksad_splash_circle_skip_right_view".equals(id)
                || "com.zhihu.android:id/btn_skip".equals(id));
    }

    static Skip minimumSkip(boolean adNotice, boolean knownAdWindow) {
        return adNotice || knownAdWindow ? Skip.PLAIN : Skip.COUNTDOWN;
    }

    static Skip skip(CharSequence text) {
        String label = normalize(text);
        if (label.isEmpty()) return Skip.NONE;
        if (label.indexOf(' ') >= 0) label = GLYPH_GAP.matcher(label).replaceAll("");
        if (EXPLICIT.matcher(label).matches()) {
            return Skip.EXPLICIT;
        }
        if (TIMED_PLAIN.matcher(label).matches()) {
            return Skip.COUNTDOWN;
        }
        return PLAIN.matcher(label).matches() ? Skip.PLAIN : Skip.NONE;
    }

    static boolean isAdNotice(CharSequence text) {
        return AD_NOTICE.matcher(normalize(text)).matches();
    }

    static boolean isAdSkipId(String resourceName) {
        if (resourceName == null) {
            return false;
        }
        String id = resourceName.substring(resourceName.lastIndexOf('/') + 1);
        return id.length() <= 96 && AD_SKIP_ID.matcher(id).matches();
    }

    static boolean isAdAction(CharSequence text) {
        String label = normalize(text);
        return AD_NOTICE.matcher(label).matches() || AD_ACTION.matcher(label).matches();
    }

    private static String timed(String words) {
        return words + "\\s*" + TIMER + "|" + TIMER + "\\s*(?:(?:后|後)\\s*)?" + words;
    }

    private static String normalize(CharSequence value) {
        if (value == null || value.length() == 0 || value.length() > 64) {
            return "";
        }
        String folded = Normalizer.normalize(value, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        return PUNCTUATION.matcher(INVISIBLE.matcher(folded).replaceAll("")).replaceAll(" ").trim();
    }
}
