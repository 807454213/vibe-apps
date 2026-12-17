package app.qingping.android;

import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.NumberFormat;
import java.util.List;
import java.util.Locale;

public final class MainActivity extends QingpingActivity {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final NumberFormat number = NumberFormat.getIntegerInstance(Locale.SIMPLIFIED_CHINESE);
    private final Runnable statusCheck = new Runnable() {
        @Override
        public void run() {
            showStatus();
            main.postDelayed(this, 1000);
        }
    };

    private AppCatalog catalog;
    private TextView statusTitle;
    private TextView statusSummary;
    private Button statusAction;
    private State displayed;
    private boolean displayedJump;
    private TextView total;
    private TextView skipped;
    private TextView returned;
    private TextView appCount;
    private LinearLayout rows;
    private int readGeneration;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        catalog = new AppCatalog(this);
        makeShell(getString(R.string.app_name), false, "设置", view -> startActivity(new Intent(this, SettingsActivity.class)));
        LinearLayout body = scrollBody();
        add(body, statusPanel(), 0);
        add(body, totalsPanel(), 20);

        LinearLayout listHeader = horizontal();
        TextView listTitle = heading("按应用统计", 19);
        listHeader.addView(listTitle, new LinearLayout.LayoutParams(0, WRAP, 1));
        appCount = label("", 13, muted, false);
        listHeader.addView(appCount, new LinearLayout.LayoutParams(WRAP, WRAP));
        add(body, listHeader, 27);
        rows = vertical();
        add(body, rows, 9);
        showMessage("正在读取统计");
    }

    @Override
    protected void onResume() {
        super.onResume();
        statusCheck.run();
        int generation = ++readGeneration;
        StatsStore.get(this).read(entries -> {
            if (generation == readGeneration && !isFinishing() && !isDestroyed()) {
                showCounts(entries);
            }
        });
    }

    @Override
    protected void onPause() {
        main.removeCallbacks(statusCheck);
        readGeneration++;
        super.onPause();
    }

    private LinearLayout statusPanel() {
        LinearLayout card = vertical();
        card.setBackground(rounded(tint, 16));
        inset(card, 16);
        LinearLayout row = horizontal();
        Glyph icon = new Glyph(Shape.MARK, tintText);
        row.addView(icon, new LinearLayout.LayoutParams(dp(32), dp(34)));
        LinearLayout copy = vertical();
        LinearLayout.LayoutParams copyParams = new LinearLayout.LayoutParams(0, WRAP, 1);
        copyParams.leftMargin = dp(9);
        row.addView(copy, copyParams);
        statusTitle = label("", 17, tintText, true);
        statusTitle.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        statusSummary = label("", 14, tintText, false);
        statusSummary.setLineSpacing(dp(2), 1);
        add(copy, statusTitle, 0);
        add(copy, statusSummary, 3);
        add(card, row, 0);

        statusAction = button("开启无障碍", true);
        statusAction.setOnClickListener(view -> {
            if (displayed == State.PAUSED) {
                settings.setEnabled(true);
                showStatus();
            } else {
                openAccessibility();
            }
        });
        add(card, statusAction, 14);
        return card;
    }

    private LinearLayout totalsPanel() {
        LinearLayout card = vertical();
        card.setBackground(rounded(meter, 16));
        inset(card, 17);

        LinearLayout record = horizontal();
        TextView title = label("累计拦截", 19, meterText, true);
        record.addView(title, new LinearLayout.LayoutParams(0, WRAP, 1));
        total = label("—", 38, meterText, true);
        total.setGravity(Gravity.END);
        record.addView(total, new LinearLayout.LayoutParams(WRAP, WRAP));
        TextView unit = label("次", 14, meterSecondary, false);
        LinearLayout.LayoutParams unitParams = new LinearLayout.LayoutParams(WRAP, WRAP);
        unitParams.gravity = Gravity.BOTTOM;
        unitParams.leftMargin = dp(6);
        unitParams.bottomMargin = dp(7);
        record.addView(unit, unitParams);
        add(card, record, 0);
        divider(card, meterLine, 12);

        LinearLayout detail = horizontal();
        skipped = addMetric(detail, "开屏跳过");
        View rule = new View(this);
        rule.setBackgroundColor(meterLine);
        LinearLayout.LayoutParams ruleParams = new LinearLayout.LayoutParams(dp(1), dp(26));
        ruleParams.leftMargin = dp(8);
        ruleParams.rightMargin = dp(16);
        detail.addView(rule, ruleParams);
        returned = addMetric(detail, "跳转返回");
        add(card, detail, 0);
        return card;
    }

    private TextView addMetric(LinearLayout detail, String name) {
        LinearLayout metric = vertical();
        detail.addView(metric, new LinearLayout.LayoutParams(0, WRAP, 1));
        add(metric, label(name, 13, meterSecondary, false), 0);
        TextView value = label("—", 23, meterText, true);
        add(metric, value, 2);
        return value;
    }

    private void showStatus() {
        State state = state();
        boolean jumpEnabled = settings.jumpEnabled();
        if (state == displayed && jumpEnabled == displayedJump) {
            return;
        }
        displayed = state;
        displayedJump = jumpEnabled;
        statusTitle.setText(stateLabel(state));
        statusAction.setVisibility(state == State.ACTIVE ? View.GONE : View.VISIBLE);
        switch (state) {
            case OFF:
                statusSummary.setText("开启服务后，清屏才能自动处理可识别的广告。");
                statusAction.setText("开启无障碍");
                break;
            case CONNECTING:
                statusSummary.setText("系统已启用此服务，正在等待连接。");
                statusAction.setText("检查无障碍设置");
                break;
            case PAUSED:
                statusSummary.setText("拦截已暂停，已累计的记录会保留。");
                statusAction.setText("恢复保护");
                break;
            case ACTIVE:
                statusSummary.setText(jumpEnabled ? "开屏跳过和跳转返回已启用。" : "开屏跳过已启用，跳转返回已关闭。");
                break;
        }
    }

    private void showCounts(List<StatsStore.Row> entries) {
        rows.removeAllViews();
        if (entries == null) {
            appCount.setText("");
            showMessage("暂时无法读取拦截记录。重新打开清屏可重试。");
            return;
        }
        long skipCount = 0;
        long returnCount = 0;
        for (StatsStore.Row row : entries) {
            skipCount += row.skips;
            returnCount += row.returns;
            add(rows, appRow(row), rows.getChildCount() == 0 ? 0 : 7);
        }
        total.setText(number.format(skipCount + returnCount));
        skipped.setText(number.format(skipCount));
        returned.setText(number.format(returnCount));
        appCount.setText(getResources().getQuantityString(R.plurals.app_total, entries.size(), entries.size()));
        if (entries.isEmpty()) {
            showMessage("首次成功拦截后，这里会显示来源应用和次数。");
        }
    }

    private LinearLayout appRow(StatsStore.Row item) {
        LinearLayout row = horizontal();
        row.setBackground(rounded(panel, 12));
        inset(row, 12);
        ImageView icon = new ImageView(this);
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        icon.setImageDrawable(catalog.icon(item.packageName));
        row.addView(icon, new LinearLayout.LayoutParams(dp(36), dp(36)));

        LinearLayout names = vertical();
        LinearLayout.LayoutParams nameParams = new LinearLayout.LayoutParams(0, WRAP, 1);
        nameParams.leftMargin = dp(12);
        nameParams.rightMargin = dp(5);
        row.addView(names, nameParams);
        TextView title = label(catalog.label(item.packageName), 15, text, true);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        add(names, title, 0);
        add(names, label("开屏 " + number.format(item.skips) + "  ·  跳转 " + number.format(item.returns), 13, muted, false), 2);
        TextView amount = label(number.format(item.total()) + " 次", 15, primary, true);
        row.addView(amount, new LinearLayout.LayoutParams(WRAP, WRAP));
        return row;
    }

    private void showMessage(String message) {
        TextView hint = label(message, 14, muted, false);
        hint.setLineSpacing(dp(3), 1);
        hint.setBackground(rounded(panel, 12));
        hint.setPadding(dp(14), dp(17), dp(14), dp(17));
        add(rows, hint, 0);
    }
}
