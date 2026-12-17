package app.qingping.android;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.accessibility.AccessibilityManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

abstract class QingpingActivity extends Activity {
    enum State { OFF, CONNECTING, PAUSED, ACTIVE }
    enum Shape { MARK, BACK, NEXT }

    static final int MATCH = LinearLayout.LayoutParams.MATCH_PARENT;
    static final int WRAP = LinearLayout.LayoutParams.WRAP_CONTENT;
    static final Typeface MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL);

    int surface;
    int panel;
    int line;
    int text;
    int muted;
    int primary;
    int onPrimary;
    int tint;
    int tintText;
    int meter;
    int meterText;
    int meterSecondary;
    int meterLine;
    ProtectionSettings settings;
    LinearLayout column;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        settings = new ProtectionSettings(this);
        boolean dark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        surface = dark ? 0xff151c17 : 0xfff6f7f0;
        panel = dark ? 0xff1d2820 : 0xfffcfdf7;
        line = dark ? 0xff3e4d40 : 0xffd8dfd0;
        text = dark ? 0xffe8f0e3 : 0xff18271d;
        muted = dark ? 0xffb2c2b4 : 0xff4e6051;
        primary = dark ? 0xffbde6a3 : 0xff285a3e;
        onPrimary = dark ? 0xff142614 : Color.WHITE;
        tint = dark ? 0xff2b3d2d : 0xffe8f0df;
        tintText = dark ? 0xffd4e7ca : 0xff294330;
        meter = dark ? 0xff24382b : 0xff19372b;
        meterText = 0xffeff7df;
        meterSecondary = 0xffc4d5bf;
        meterLine = 0xff516b59;
        configureWindow(dark);
    }

    void makeShell(String title, boolean back, String action, View.OnClickListener listener) {
        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(surface);
        frame.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()
                        | WindowInsets.Type.ime());
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            } else {
                view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                        insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            }
            return insets;
        });
        column = new LinearLayout(this) {
            @Override
            protected void onMeasure(int width, int height) {
                int max = Math.min(View.MeasureSpec.getSize(width), dp(600));
                super.onMeasure(View.MeasureSpec.makeMeasureSpec(max, View.MeasureSpec.EXACTLY), height);
            }
        };
        column.setOrientation(LinearLayout.VERTICAL);
        frame.addView(column, new FrameLayout.LayoutParams(MATCH, MATCH, Gravity.TOP | Gravity.CENTER_HORIZONTAL));
        setContentView(frame);
        frame.requestApplyInsets();

        LinearLayout bar = horizontal();
        bar.setMinimumHeight(dp(62));
        bar.setPadding(dp(back ? 12 : 22), dp(4), dp(16), dp(4));
        if (back) {
            Glyph glyph = new Glyph(Shape.BACK, text);
            glyph.setContentDescription("返回");
            glyph.setBackground(interactive(surface, 24));
            glyph.setFocusable(true);
            glyph.setOnClickListener(view -> finish());
            bar.addView(glyph, new LinearLayout.LayoutParams(dp(48), dp(48)));
        } else {
            Glyph mark = new Glyph(Shape.MARK, 0xffe4f4b2);
            mark.setBackground(rounded(0xff19372b, 10));
            bar.addView(mark, new LinearLayout.LayoutParams(dp(34), dp(34)));
        }
        TextView name = heading(title, 23);
        LinearLayout.LayoutParams nameParams = new LinearLayout.LayoutParams(0, WRAP, 1);
        nameParams.leftMargin = dp(11);
        bar.addView(name, nameParams);
        if (action != null) {
            Button button = button(action, false);
            button.setOnClickListener(listener);
            bar.addView(button, new LinearLayout.LayoutParams(WRAP, WRAP));
        }
        column.addView(bar, new LinearLayout.LayoutParams(MATCH, WRAP));
    }

    LinearLayout scrollBody() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        column.addView(scroll, new LinearLayout.LayoutParams(MATCH, 0, 1));
        LinearLayout body = vertical();
        body.setPadding(dp(22), dp(12), dp(22), dp(26));
        scroll.addView(body, new ScrollView.LayoutParams(MATCH, WRAP));
        return body;
    }

    LinearLayout vertical() {
        LinearLayout view = new LinearLayout(this);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    LinearLayout horizontal() {
        LinearLayout view = new LinearLayout(this);
        view.setOrientation(LinearLayout.HORIZONTAL);
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    TextView label(String value, float size, int color, boolean emphasis) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        if (emphasis) {
            view.setTypeface(MEDIUM);
        }
        return view;
    }

    TextView heading(String value, float size) {
        TextView view = label(value, size, text, true);
        if (Build.VERSION.SDK_INT >= 28) {
            view.setAccessibilityHeading(true);
        }
        return view;
    }

    Button button(String title, boolean filled) {
        Button button = new Button(this);
        button.setText(title);
        button.setAllCaps(false);
        button.setTextSize(15);
        button.setTypeface(MEDIUM);
        button.setTextColor(filled ? onPrimary : primary);
        button.setMinimumHeight(dp(48));
        button.setMinHeight(dp(48));
        button.setMinWidth(dp(48));
        button.setMinimumWidth(dp(48));
        button.setPadding(dp(16), dp(9), dp(16), dp(9));
        button.setGravity(Gravity.CENTER);
        button.setStateListAnimator(null);
        button.setBackground(interactive(filled ? primary : surface, 24));
        button.setBackgroundTintList(null);
        return button;
    }

    GradientDrawable rounded(int color, int radius) {
        GradientDrawable background = new GradientDrawable();
        background.setColor(color);
        background.setCornerRadius(dp(radius));
        return background;
    }

    RippleDrawable interactive(int color, int radius) {
        return new RippleDrawable(ColorStateList.valueOf(0x28869f7e), rounded(color, radius),
                rounded(Color.WHITE, radius));
    }

    void add(LinearLayout parent, View view, int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(MATCH, WRAP);
        params.topMargin = dp(top);
        parent.addView(view, params);
    }

    void inset(LinearLayout layout, int padding) {
        int px = dp(padding);
        layout.setPadding(px, px, px, px);
    }

    void divider(LinearLayout parent, int color, int margin) {
        View rule = new View(this);
        rule.setBackgroundColor(color);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(MATCH, dp(1));
        params.topMargin = dp(margin);
        params.bottomMargin = dp(margin);
        parent.addView(rule, params);
    }

    int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    State state() {
        if (!isServiceEnabled()) {
            return State.OFF;
        }
        if (!settings.enabled()) {
            return State.PAUSED;
        }
        return ProtectionService.isConnected() ? State.ACTIVE : State.CONNECTING;
    }

    String stateLabel(State state) {
        switch (state) {
            case ACTIVE: return "保护运行中";
            case PAUSED: return "保护已暂停";
            case CONNECTING: return "等待系统连接";
            default: return "无障碍未开启";
        }
    }

    void openAccessibility() {
        if (isServiceEnabled()) {
            launchSettings(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("开启清屏无障碍服务")
                .setMessage("清屏读取前台应用公开的控件，用于识别开屏广告和部分广告点击，并按规则执行点击或返回。拦截次数仅保存在手机上。\n\n在系统页面找到「清屏」，打开服务并确认。")
                .setNegativeButton("暂不开启", null)
                .setPositiveButton("去系统设置", (dialog, which) -> launchSettings(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)))
                .show();
    }

    void openAppInfo() {
        launchSettings(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", getPackageName(), null)));
    }

    private boolean isServiceEnabled() {
        if (ProtectionService.isConnected()) {
            return true;
        }
        try {
            String enabled = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (enabled != null) {
                ComponentName component = new ComponentName(this, ProtectionService.class);
                for (String entry : enabled.split(":")) {
                    if (component.equals(ComponentName.unflattenFromString(entry))) {
                        return true;
                    }
                }
            }
        } catch (SecurityException ignored) {
            // Some devices restrict access to this setting; the framework list remains available.
        }
        AccessibilityManager manager = getSystemService(AccessibilityManager.class);
        for (AccessibilityServiceInfo info : manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)) {
            ServiceInfo service = info.getResolveInfo().serviceInfo;
            if (getPackageName().equals(service.packageName) && ProtectionService.class.getName().equals(service.name)) {
                return true;
            }
        }
        return false;
    }

    private void launchSettings(Intent intent) {
        try {
            startActivity(intent);
        } catch (ActivityNotFoundException error) {
            new AlertDialog.Builder(this).setTitle("请从手机设置打开")
                    .setMessage("在系统设置中搜索「无障碍」或进入「清屏」的应用信息。")
                    .setPositiveButton("知道了", null).show();
        }
    }

    @SuppressWarnings("deprecation")
    private void configureWindow(boolean dark) {
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            int mask = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            getWindow().getDecorView().post(() -> {
                WindowInsetsController controller = getWindow().getInsetsController();
                if (controller != null) {
                    controller.setSystemBarsAppearance(dark ? 0 : mask, mask);
                }
            });
        } else {
            int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
            if (!dark) {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
            getWindow().getDecorView().setSystemUiVisibility(flags);
        }
        if (Build.VERSION.SDK_INT >= 29) {
            getWindow().setNavigationBarContrastEnforced(false);
        }
    }

    final class Glyph extends View {
        private final Shape shape;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        Glyph(Shape shape, int color) {
            super(QingpingActivity.this);
            this.shape = shape;
            paint.setColor(color);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.75f);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float size = dp(shape == Shape.NEXT ? 18 : 22);
            canvas.save();
            canvas.translate((getWidth() - size) / 2, (getHeight() - size) / 2);
            canvas.scale(size / 24, size / 24);
            path.reset();
            switch (shape) {
                case BACK:
                    path.moveTo(19, 12); path.lineTo(5, 12);
                    path.moveTo(11, 6); path.lineTo(5, 12); path.lineTo(11, 18);
                    break;
                case NEXT:
                    path.moveTo(9, 5); path.lineTo(16, 12); path.lineTo(9, 19);
                    break;
                case MARK:
                    path.moveTo(9, 3); path.lineTo(3, 3); path.lineTo(3, 9);
                    path.moveTo(15, 3); path.lineTo(21, 3); path.lineTo(21, 9);
                    path.moveTo(3, 15); path.lineTo(3, 21); path.lineTo(9, 21);
                    path.moveTo(15, 21); path.lineTo(21, 21); path.lineTo(21, 15);
                    path.moveTo(8, 12); path.lineTo(11, 15); path.lineTo(16, 9);
                    break;
            }
            canvas.drawPath(path, paint);
            canvas.restore();
        }
    }
}
