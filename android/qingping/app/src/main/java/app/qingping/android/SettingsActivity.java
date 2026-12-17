package app.qingping.android;

import android.app.ActivityManager;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

public final class SettingsActivity extends QingpingActivity {
    private TextView serviceSummary;
    private TextView batterySummary;
    private TextView bootSummary;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        makeShell("保护设置", true, null, null);
        LinearLayout body = scrollBody();
        add(body, heading("拦截", 19), 0);
        addSwitch(body, "自动拦截", "暂停时保留统计和应用规则。", settings.enabled(),
                (button, enabled) -> settings.setEnabled(enabled));
        divider(body, line, 8);
        addSwitch(body, "跳转后返回", "识别到广告点击并跳到浏览器或应用商店时，返回原应用。", settings.jumpEnabled(),
                (button, enabled) -> settings.setJumpEnabled(enabled));
        divider(body, line, 8);
        addLink(body, "应用规则", Build.VERSION.SDK_INT >= 34 ? "为单个应用开启图片识别、加强防跳或排除该应用。" : "为单个应用加强开屏防跳，或排除应用。",
                view -> startActivity(new Intent(this, RulesActivity.class)));

        add(body, heading("系统运行", 19), 24);
        serviceSummary = addLink(body, "无障碍服务", "", view -> openAccessibility());
        divider(body, line, 8);
        addLink(body, "开机自启动", "到系统设置允许清屏后台自启动。", view -> openAutoStart());
        bootSummary = label("", 13, muted, false);
        add(body, bootSummary, 2);
        divider(body, line, 8);
        batterySummary = addLink(body, "电池与后台", "", view -> openAppInfo());

        add(body, heading("权限和数据", 19), 25);
        TextView note = label("清屏读取前台控件，按规则点击或返回。拦截次数和应用规则保存在本机。"
                + (Build.VERSION.SDK_INT >= 34 ? "图片识别默认关闭，仅在你选定的应用开屏时截取该窗口，在本机处理，不存图、不上传。" : ""), 14, muted, false);
        note.setLineSpacing(dp(3), 1);
        add(body, note, 6);
    }

    @Override
    protected void onResume() {
        super.onResume();
        serviceSummary.setText(stateLabel(state()));
        ActivityManager processes = getSystemService(ActivityManager.class);
        boolean restricted = Build.VERSION.SDK_INT >= 28 && processes.isBackgroundRestricted();
        batterySummary.setText(restricted ? "系统限制了清屏在后台运行。" : "查看清屏的系统电池和后台设置。");
        if (settings.connectedThisBoot(this)) {
            bootSummary.setText("本次开机已连接过无障碍服务");
        } else if (settings.receivedBootThisSession(this)) {
            bootSummary.setText("已收到系统启动信号，尚无连接记录");
        } else {
            bootSummary.setText("本次开机尚无连接记录");
        }
    }

    private void openAutoStart() {
        Intent autoStart = new Intent("miui.intent.action.OP_AUTO_START").setPackage("com.miui.securitycenter");
        try {
            startActivity(autoStart);
        } catch (ActivityNotFoundException | SecurityException ignored) {
            openAppInfo();
        }
    }

    private void addSwitch(LinearLayout body, String name, String summary, boolean checked,
                           CompoundButton.OnCheckedChangeListener listener) {
        Switch control = new Switch(this);
        control.setText(name);
        control.setTextSize(16);
        control.setTextColor(text);
        control.setTypeface(MEDIUM);
        control.setSwitchPadding(dp(12));
        control.setMinHeight(dp(48));
        control.setChecked(checked);
        control.setOnCheckedChangeListener(listener);
        add(body, control, 1);
        add(body, label(summary, 14, muted, false), 0);
    }

    private TextView addLink(LinearLayout body, String name, String summary, View.OnClickListener action) {
        LinearLayout row = horizontal();
        row.setMinimumHeight(dp(54));
        row.setPadding(0, dp(7), 0, dp(7));
        row.setBackground(interactive(surface, 8));
        row.setFocusable(true);
        row.setOnClickListener(action);
        if (Build.VERSION.SDK_INT >= 28) {
            row.setScreenReaderFocusable(true);
        }
        LinearLayout copy = vertical();
        row.addView(copy, new LinearLayout.LayoutParams(0, WRAP, 1));
        add(copy, label(name, 16, text, true), 0);
        TextView subheading = label(summary, 14, muted, false);
        add(copy, subheading, 2);
        Glyph arrow = new Glyph(Shape.NEXT, muted);
        row.addView(arrow, new LinearLayout.LayoutParams(dp(30), dp(40)));
        add(body, row, 2);
        return subheading;
    }
}
