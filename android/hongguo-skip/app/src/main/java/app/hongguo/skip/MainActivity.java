package app.hongguo.skip;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.accessibility.AccessibilityManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

public final class MainActivity extends Activity {
    private static final String SECURITY_CENTER_PACKAGE = "com.miui.securitycenter";

    private int surface;
    private int textColor;
    private int mutedColor;
    private int primaryColor;
    private int onPrimaryColor;
    private int outlineColor;
    private int idleSurface;
    private int enabledSurface;
    private boolean isDark;

    private LinearLayout statusCard;
    private TextView statusTitle;
    private TextView statusBody;
    private TextView actionMessage;
    private Button settingsButton;
    private Button launchButton;
    private AccessibilityManager.AccessibilityServicesStateChangeListener serviceStateListener;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        isDark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        surface = color(0xFFFAF9F5, 0xFF111815);
        textColor = color(0xFF192521, 0xFFE7F1EB);
        mutedColor = color(0xFF42564E, 0xFFB8C9C0);
        primaryColor = color(0xFF165746, 0xFFA8DAC5);
        onPrimaryColor = color(Color.WHITE, 0xFF15372C);
        outlineColor = color(0xFF73877C, 0xFF899D92);
        idleSurface = color(0xFFEDEFE8, 0xFF202D26);
        enabledSurface = color(0xFFE4F1E8, 0xFF20372D);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(surface);
        FrameLayout frame = new FrameLayout(this);
        scroll.addView(frame);

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(24), dp(34), dp(24), dp(36));
        int width = getResources().getConfiguration().screenWidthDp >= 560
                ? dp(520) : FrameLayout.LayoutParams.MATCH_PARENT;
        frame.addView(page, new FrameLayout.LayoutParams(
                width, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL));

        TextView title = text("红果跳过助手", 30, textColor, true);
        if (Build.VERSION.SDK_INT >= 28) {
            title.setAccessibilityHeading(true);
        }
        page.addView(title);
        add(page, text("广告出现「上滑继续看短剧」提示后，助手会自动上滑。", 16, mutedColor, false), 10);

        statusCard = new LinearLayout(this);
        statusCard.setOrientation(LinearLayout.VERTICAL);
        statusCard.setPadding(dp(18), dp(16), dp(18), dp(16));
        statusTitle = text("", 18, textColor, true);
        statusTitle.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        statusBody = text("", 15, mutedColor, false);
        statusCard.addView(statusTitle);
        add(statusCard, statusBody, 6);
        add(page, statusCard, 26);

        settingsButton = button("开启无障碍");
        settingsButton.setOnClickListener(view -> openAccessibilitySettings());
        add(page, settingsButton, 20);
        launchButton = button("打开红果免费短剧");
        launchButton.setOnClickListener(view -> openTarget());
        add(page, launchButton, 10);

        actionMessage = text("", 14, color(0xFF9A3329, 0xFFFFB4A7), false);
        actionMessage.setVisibility(View.GONE);
        actionMessage.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        add(page, actionMessage, 12);

        View divider = new View(this);
        divider.setBackgroundColor(color(0xFFD8DFD7, 0xFF3D5046));
        LinearLayout.LayoutParams dividerParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(1));
        dividerParams.topMargin = dp(26);
        page.addView(divider, dividerParams);
        if (isXiaomiDevice()) {
            add(page, text("开启「自启动」，并将「省电策略」设为「无限制」，以便切回红果时继续工作。",
                    14, mutedColor, false), 14);
            Button appInfoButton = button("打开应用信息");
            styleButton(appInfoButton, false);
            appInfoButton.setOnClickListener(view -> openAppInfo());
            add(page, appInfoButton, 10);

            add(page, text("手机管家 → 设置 → 优化加速 → 锁定任务，打开「红果跳过助手」，可防止一键清理关闭助手。",
                    14, mutedColor, false), 20);
            Button securityButton = button("打开手机管家");
            styleButton(securityButton, false);
            securityButton.setOnClickListener(view -> openSecurityCenter());
            add(page, securityButton, 10);
        }
        add(page, text("提示仅在本机内存中识别。", 14, mutedColor, false), 14);

        setContentView(scroll);
        configureSystemBars(scroll);
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (Build.VERSION.SDK_INT >= 33) {
            serviceStateListener = manager -> refreshStatus();
            getSystemService(AccessibilityManager.class)
                    .addAccessibilityServicesStateChangeListener(serviceStateListener);
        }
    }

    @Override
    protected void onStop() {
        if (Build.VERSION.SDK_INT >= 33 && serviceStateListener != null) {
            getSystemService(AccessibilityManager.class)
                    .removeAccessibilityServicesStateChangeListener(serviceStateListener);
            serviceStateListener = null;
        }
        super.onStop();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshStatus();
    }

    private void refreshStatus() {
        boolean enabled = isServiceEnabled();
        statusCard.setBackground(shape(enabled ? enabledSurface : idleSurface, 0, 16));
        statusTitle.setText(enabled ? "已开启 · 等待红果" : "无障碍服务未开启");
        statusBody.setText(enabled
                ? "进入红果播放页后自动工作。离开播放页或关闭红果后暂停。"
                : "请在系统设置中开启「红果跳过助手」。"
                        + (isXiaomiDevice() ? "一键清理后如果服务关闭，请重新开启。" : ""));
        settingsButton.setText(enabled ? "管理无障碍权限" : "开启无障碍");
        launchButton.setEnabled(enabled);
        launchButton.setText(enabled ? "打开红果免费短剧" : "授权后打开红果");
        styleButton(settingsButton, !enabled);
        styleButton(launchButton, enabled);
    }

    private boolean isServiceEnabled() {
        AccessibilityManager manager = getSystemService(AccessibilityManager.class);
        for (AccessibilityServiceInfo info
                : manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)) {
            ServiceInfo service = info.getResolveInfo().serviceInfo;
            if (getPackageName().equals(service.packageName)
                    && SkipService.class.getName().equals(service.name)) {
                return true;
            }
        }
        return false;
    }

    private void openAccessibilitySettings() {
        actionMessage.setVisibility(View.GONE);
        try {
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
        } catch (ActivityNotFoundException exception) {
            showMessage("请在系统设置中搜索「无障碍」，然后开启「红果跳过助手」。");
        }
    }

    private void openTarget() {
        actionMessage.setVisibility(View.GONE);
        if (!isServiceEnabled()) {
            refreshStatus();
            return;
        }
        Intent launch = getPackageManager().getLaunchIntentForPackage(SkipService.TARGET_PACKAGE);
        if (launch == null) {
            showMessage("找不到红果免费短剧。请确认它已安装。");
            return;
        }
        try {
            startActivity(launch);
            finish();
        } catch (ActivityNotFoundException exception) {
            showMessage("暂时无法打开红果免费短剧。请从桌面启动。");
        }
    }

    private boolean isXiaomiDevice() {
        return "xiaomi".equalsIgnoreCase(Build.MANUFACTURER)
                || "redmi".equalsIgnoreCase(Build.BRAND)
                || "poco".equalsIgnoreCase(Build.BRAND);
    }

    private void openAppInfo() {
        actionMessage.setVisibility(View.GONE);
        try {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", getPackageName(), null)));
        } catch (ActivityNotFoundException | SecurityException exception) {
            showMessage("请长按桌面的助手图标，进入应用信息。");
        }
    }

    private void openSecurityCenter() {
        actionMessage.setVisibility(View.GONE);
        Intent launch = new Intent(Intent.ACTION_VIEW, Uri.parse("securitycenter://home:8888/mainActivity"))
                .setPackage(SECURITY_CENTER_PACKAGE);
        try {
            startActivity(launch);
        } catch (ActivityNotFoundException | SecurityException exception) {
            showMessage("请从桌面打开「手机管家」，按下方路径设置。");
        }
    }

    private void showMessage(String message) {
        actionMessage.setText(message);
        actionMessage.setVisibility(View.VISIBLE);
    }

    private void configureSystemBars(View content) {
        Window window = getWindow();
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false);
            window.setStatusBarColor(Color.TRANSPARENT);
            window.setNavigationBarColor(Color.TRANSPARENT);
            window.setNavigationBarContrastEnforced(false);
            content.post(() -> {
                WindowInsetsController controller = content.getWindowInsetsController();
                if (controller != null) {
                    int appearance = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                            | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                    controller.setSystemBarsAppearance(isDark ? 0 : appearance, appearance);
                }
            });
            content.setOnApplyWindowInsetsListener((view, insets) -> {
                Insets safe = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
                return insets;
            });
            content.requestApplyInsets();
            return;
        }
        window.setStatusBarColor(surface);
        window.setNavigationBarColor(Build.VERSION.SDK_INT >= 26 ? surface : Color.BLACK);
        if (!isDark) {
            int appearance = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (Build.VERSION.SDK_INT >= 26) {
                appearance |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
            window.getDecorView().setSystemUiVisibility(appearance);
        }
    }

    private TextView text(String value, int size, int foreground, boolean heading) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(foreground);
        if (heading) {
            view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        } else {
            view.setLineSpacing(dp(3), 1f);
        }
        return view;
    }

    private Button button(String label) {
        Button view = new Button(this);
        view.setText(label);
        view.setTextSize(16);
        view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        view.setMinHeight(dp(52));
        view.setPadding(dp(14), dp(10), dp(14), dp(10));
        view.setAllCaps(false);
        view.setStateListAnimator(null);
        view.setBackgroundTintList(null);
        return view;
    }

    private void styleButton(Button view, boolean primary) {
        if (!view.isEnabled()) {
            view.setTextColor(mutedColor);
            view.setBackground(shape(idleSurface, 0, 20));
            return;
        }
        int tint = primary ? onPrimaryColor : primaryColor;
        int ripple = (tint & 0x00FFFFFF) | 0x34000000;
        int focus = (tint & 0x00FFFFFF) | 0x54000000;
        ColorStateList states = new ColorStateList(
                new int[][] {new int[] {android.R.attr.state_focused}, new int[0]},
                new int[] {focus, ripple});
        view.setTextColor(tint);
        view.setBackground(new RippleDrawable(states,
                shape(primary ? primaryColor : surface, primary ? 0 : outlineColor, 20), null));
    }

    private GradientDrawable shape(int fill, int stroke, int radius) {
        GradientDrawable background = new GradientDrawable();
        background.setColor(fill);
        background.setCornerRadius(dp(radius));
        if (stroke != 0) {
            background.setStroke(dp(1), stroke);
        }
        return background;
    }

    private void add(LinearLayout parent, View view, int topMargin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(topMargin);
        parent.addView(view, params);
    }

    private int color(int light, int dark) {
        return isDark ? dark : light;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
