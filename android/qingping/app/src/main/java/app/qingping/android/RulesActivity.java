package app.qingping.android;

import android.app.AlertDialog;
import android.content.Context;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.Switch;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class RulesActivity extends QingpingActivity {
    private AppCatalog catalog;
    private EditText search;
    private TextView empty;
    private List<AppCatalog.Entry> apps;
    private final List<AppCatalog.Entry> results = new ArrayList<>();
    private AppAdapter adapter;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        catalog = new AppCatalog(this);
        catalog.refresh();
        apps = catalog.entries();
        makeShell("应用规则", true, null, null);

        LinearLayout introduction = vertical();
        introduction.setPadding(dp(22), 0, dp(22), dp(8));
        TextView guidance = label("加强防跳适用于打开应用后 5 秒内跳到浏览器或商店的情况，主动打开的链接也可能被返回。", 14, muted, false);
        guidance.setLineSpacing(dp(2), 1);
        add(introduction, guidance, 5);
        search = new EditText(this);
        search.setHint("搜索应用");
        search.setTextSize(16);
        search.setTextColor(text);
        search.setHintTextColor(muted);
        search.setBackground(rounded(panel, 12));
        search.setPadding(dp(13), dp(8), dp(13), dp(8));
        search.setMinHeight(dp(50));
        search.setSingleLine(true);
        search.setInputType(InputType.TYPE_CLASS_TEXT);
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        search.setOnEditorActionListener((view, action, event) -> {
            if (action == EditorInfo.IME_ACTION_SEARCH) {
                getSystemService(InputMethodManager.class).hideSoftInputFromWindow(view.getWindowToken(), 0);
                return true;
            }
            return false;
        });
        add(introduction, search, 10);
        add(column, introduction, 0);

        ListView list = new ListView(this);
        list.setPadding(dp(22), 0, dp(22), dp(12));
        list.setClipToPadding(false);
        list.setDivider(null);
        adapter = new AppAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id) -> showRule(results.get(position)));
        column.addView(list, new LinearLayout.LayoutParams(MATCH, 0, 1));
        empty = label("没有匹配的应用", 14, muted, false);
        empty.setPadding(dp(22), dp(12), dp(22), dp(20));
        add(column, empty, 0);
        list.setEmptyView(empty);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence value, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence value, int start, int before, int count) { filter(value); }
            @Override public void afterTextChanged(Editable value) {}
        });
        if (saved != null) {
            search.setText(saved.getString("query", ""));
        }
        filter(search.getText());
        column.setFocusableInTouchMode(true);
        column.requestFocus();
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        state.putString("query", search.getText().toString());
        super.onSaveInstanceState(state);
    }

    private void filter(CharSequence value) {
        String query = value.toString().trim().toLowerCase(Locale.ROOT);
        results.clear();
        for (AppCatalog.Entry app : apps) {
            if (app.label.toLowerCase(Locale.ROOT).contains(query) || app.packageName.toLowerCase(Locale.ROOT).contains(query)) {
                results.add(app);
            }
        }
        empty.setText(query.isEmpty() ? "没有可配置的应用" : "没有匹配的应用");
        adapter.notifyDataSetChanged();
    }

    private void showRule(AppCatalog.Entry app) {
        boolean destination = catalog.isDestination(app.packageName);
        int[] rules = destination
                ? new int[]{ProtectionSettings.DEFAULT, ProtectionSettings.EXCLUDED}
                : new int[]{ProtectionSettings.DEFAULT, ProtectionSettings.EARLY_RETURN, ProtectionSettings.EXCLUDED};
        String[] choices = new String[rules.length];
        int previous = settings.appRule(app.packageName);
        int selected = 0;
        for (int index = 0; index < rules.length; index++) {
            choices[index] = ruleName(rules[index]);
            if (rules[index] == previous) {
                selected = index;
            }
        }
        AlertDialog.Builder builder = new AlertDialog.Builder(this).setTitle(app.label)
                .setSingleChoiceItems(choices, selected, null);
        Switch image = new Switch(this);
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            LinearLayout section = vertical();
            section.setPadding(dp(24), dp(8), dp(24), dp(6));
            image.setText("开屏图片识别");
            image.setTextSize(16);
            image.setMinHeight(dp(46));
            image.setChecked(settings.imageEnabled(app.packageName));
            add(section, image, 0);
            TextView note = new TextView(this);
            note.setText("仅在此应用打开后的几秒内，找不到跳过控件时截取应用窗口，在本机识别右上角的「跳过广告」。不保存、不上传。排除应用后停用。");
            note.setTextSize(13);
            note.setLineSpacing(dp(2), 1);
            add(section, note, 3);
            builder.setView(section);
        }
        AlertDialog dialog = builder
                .setNegativeButton("取消", null)
                .setPositiveButton("保存", (popup, which) -> {
                    int row = ((AlertDialog) popup).getListView().getCheckedItemPosition();
                    if (row >= 0 && row < rules.length) {
                        settings.setAppRule(app.packageName, rules[row]);
                        settings.setImageEnabled(app.packageName, image.isChecked() && rules[row] != ProtectionSettings.EXCLUDED);
                        adapter.notifyDataSetChanged();
                    }
                }).create();
        dialog.show();
    }

    private static String ruleName(int rule) {
        switch (rule) {
            case ProtectionSettings.EARLY_RETURN: return "加强开屏防跳";
            case ProtectionSettings.EXCLUDED: return "排除该应用";
            default: return "使用默认规则";
        }
    }

    private final class AppAdapter extends BaseAdapter {
        @Override public int getCount() { return results.size(); }
        @Override public AppCatalog.Entry getItem(int index) { return results.get(index); }
        @Override public long getItemId(int index) { return index; }

        @Override
        public View getView(int index, View reusable, ViewGroup parent) {
            AppRow row = reusable instanceof AppRow ? (AppRow) reusable : new AppRow(RulesActivity.this);
            AppCatalog.Entry app = getItem(index);
            row.icon.setImageDrawable(catalog.icon(app.packageName));
            row.name.setText(app.label);
            row.rule.setText(ruleName(settings.appRule(app.packageName))
                    + (settings.imageEnabled(app.packageName) ? " · 图片识别" : ""));
            return row;
        }
    }

    private final class AppRow extends LinearLayout {
        final ImageView icon;
        final TextView name;
        final TextView rule;

        AppRow(Context context) {
            super(context);
            setGravity(android.view.Gravity.CENTER_VERTICAL);
            setMinimumHeight(dp(62));
            setPadding(dp(7), dp(6), dp(7), dp(6));
            icon = new ImageView(context);
            icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(icon, new LinearLayout.LayoutParams(dp(36), dp(36)));

            LinearLayout copy = vertical();
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, WRAP, 1);
            params.leftMargin = dp(12);
            addView(copy, params);
            name = label("", 16, text, true);
            name.setMaxLines(2);
            name.setEllipsize(TextUtils.TruncateAt.END);
            rule = label("", 13, muted, false);
            add(copy, name, 0);
            add(copy, rule, 2);
            addView(new Glyph(Shape.NEXT, muted), new LinearLayout.LayoutParams(dp(24), dp(42)));
        }
    }
}
