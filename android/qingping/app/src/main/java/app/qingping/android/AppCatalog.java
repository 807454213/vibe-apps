package app.qingping.android;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.SystemClock;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

final class AppCatalog {
    private static final Set<String> SETTINGS_PACKAGES = new HashSet<>(Arrays.asList(
            "android", "com.android.systemui", "com.android.settings", "com.android.permissioncontroller",
            "com.google.android.permissioncontroller", "com.android.packageinstaller",
            "com.google.android.packageinstaller", "com.miui.securitycenter", "com.coloros.safecenter",
            "com.oplus.safecenter", "com.huawei.systemmanager", "com.hihonor.systemmanager",
            "com.iqoo.secure", "com.samsung.android.lool"));
    private static final Set<String> KNOWN_DESTINATIONS = new HashSet<>(Arrays.asList(
            "com.android.browser", "com.android.chrome", "com.chrome.beta", "org.mozilla.firefox",
            "com.microsoft.emmx", "com.sec.android.app.sbrowser", "com.brave.browser",
            "com.mi.globalbrowser", "com.heytap.browser", "com.huawei.browser", "com.hihonor.browser",
            "com.vivo.browser", "com.UCMobile", "com.tencent.mtt", "com.quark.browser",
            "com.android.vending", "com.xiaomi.market", "com.huawei.appmarket", "com.hihonor.appmarket",
            "com.bbk.appstore", "com.oppo.market", "com.heytap.market", "com.sec.android.app.samsungapps",
            "com.meizu.mstore", "com.tencent.android.qqdownloader"));

    private final PackageManager manager;
    private final String ownPackage;
    private final Set<String> launchable = new HashSet<>();
    private final Set<String> home = new HashSet<>();
    private final Set<String> destinations = new HashSet<>();
    private long refreshAfter;

    static final class Entry {
        final String packageName;
        final String label;

        Entry(String packageName, String label) {
            this.packageName = packageName;
            this.label = label;
        }
    }

    AppCatalog(Context context) {
        manager = context.getPackageManager();
        ownPackage = context.getPackageName();
    }

    void refresh() {
        launchable.clear();
        home.clear();
        destinations.clear();
        destinations.addAll(KNOWN_DESTINATIONS);
        query(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), launchable, false);
        query(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), home, false);
        query(new Intent(Intent.ACTION_VIEW, Uri.parse("https://example.invalid/"))
                .addCategory(Intent.CATEGORY_BROWSABLE), destinations, true);
        query(new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + ownPackage)), destinations, false);
        refreshAfter = SystemClock.uptimeMillis() + 60_000;
    }

    void refreshIfNeeded() {
        if (SystemClock.uptimeMillis() >= refreshAfter) {
            refresh();
        }
    }

    boolean canProtect(String packageName) {
        return launchable.contains(packageName) && !isBoundary(packageName);
    }

    boolean isBoundary(String packageName) {
        return ownPackage.equals(packageName) || home.contains(packageName) || SETTINGS_PACKAGES.contains(packageName);
    }

    boolean isDestination(String packageName) {
        return destinations.contains(packageName) && !isBoundary(packageName);
    }

    List<Entry> entries() {
        List<Entry> entries = new ArrayList<>();
        for (String packageName : launchable) {
            if (canProtect(packageName)) {
                entries.add(new Entry(packageName, label(packageName)));
            }
        }
        Collator collator = Collator.getInstance(Locale.SIMPLIFIED_CHINESE);
        entries.sort((first, second) -> {
            int comparison = collator.compare(first.label, second.label);
            return comparison == 0 ? first.packageName.compareTo(second.packageName) : comparison;
        });
        return entries;
    }

    String label(String packageName) {
        try {
            ApplicationInfo app = manager.getApplicationInfo(packageName, 0);
            return app.loadLabel(manager).toString();
        } catch (PackageManager.NameNotFoundException ignored) {
            return packageName;
        }
    }

    Drawable icon(String packageName) {
        try {
            return manager.getApplicationIcon(packageName);
        } catch (PackageManager.NameNotFoundException ignored) {
            return manager.getDefaultActivityIcon();
        }
    }

    private void query(Intent intent, Set<String> output, boolean browserOnly) {
        int flags = browserOnly ? PackageManager.GET_RESOLVED_FILTER | PackageManager.MATCH_DEFAULT_ONLY : 0;
        for (ResolveInfo info : manager.queryIntentActivities(intent, flags)) {
            // A filter without a host can handle general web navigation. Domain-specific links aren't browsers.
            if (info.activityInfo != null && (!browserOnly
                    || (info.filter != null && info.filter.countDataAuthorities() == 0))) {
                output.add(info.activityInfo.packageName);
            }
        }
    }
}
