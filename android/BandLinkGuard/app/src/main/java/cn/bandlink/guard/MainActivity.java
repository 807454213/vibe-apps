package cn.bandlink.guard;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.View;
import android.view.WindowInsets;
import android.widget.*;
import java.util.ArrayList;

public class MainActivity extends Activity {
    private static final int HOME=0, SETTINGS=1, HISTORY=2, SOURCES=3;
    private static final int PLUM=0xff30223d, CREAM=0xffffd599, PALE=0xffe7dbe9;
    private int ink, muted, accent, paper, surface, edge, soft, primary;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ScrollView[] screens = new ScrollView[4];
    private GuardState state;
    private FrameLayout body;
    private int tab;
    private LinearLayout page, sourceList;
    private final android.content.SharedPreferences.OnSharedPreferenceChangeListener sourceChanged =
            (prefs, key) -> { if (tab == SOURCES) renderSources(); };
    private BackNavigation backNavigation;
    private TextView title, rssi, status, stats, evidence, events, latest, wireless, thresholdLabel;
    private ImageView logo;
    private Button back, settingsButton, permissions, scanButton, serviceButton;
    private SignalScale scale;
    private Runnable afterPermissions;
    private final Runnable refresh = new Runnable() {
        @Override public void run() { render(); handler.postDelayed(this, 1000); }
    };

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        state = GuardState.get(this);
        Alerts.channels(this);
        boolean dark = (getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        ink=dark?0xfff5ebf4:0xff30263a; muted=dark?0xffc3b4c2:0xff665d69;
        paper=dark?0xff1f1924:0xfffaf7f4; surface=dark?0xff2b242f:0xfffffdfb;
        edge=dark?0xff514553:0xffded6da; soft=dark?0xff483646:0xffefe5e6;
        accent=dark?0xffffb299:0xff903c2f; primary=dark?0xfff1c6ae:PLUM;
        LinearLayout root = column();
        root.setBackgroundColor(paper);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            Insets bars=insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            v.setPadding(bars.left,bars.top,bars.right,bars.bottom);
            return insets;
        });
        LinearLayout bar = row(root);
        bar.setPadding(px(16),px(4),px(12),px(4));
        back = action(bar,"返回",()->show(HOME),false);
        logo=new ImageView(this);
        logo.setImageResource(R.mipmap.ic_wrist);
        logo.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        bar.addView(logo,new LinearLayout.LayoutParams(px(35),px(35)));
        title=text(bar,"腕讯",23,ink,true); title.setPadding(px(8),0,0,0); weight(title);
        settingsButton=action(bar,"设置",()->show(SETTINGS),false);
        body=new FrameLayout(this);root.addView(body,new LinearLayout.LayoutParams(-1,0,1));
        setContentView(root);
        createPage(HOME); buildHome();
        createPage(SETTINGS); buildSettings();
        createPage(HISTORY); events=text(page,"",15,ink,false); events.setTextIsSelectable(true);
        createPage(SOURCES);
        text(page,"新来源默认转发完整内容。仅标题保留 Windows 通知的原始标题，隐藏正文。",15,muted,false);
        gap(page,12);
        sourceList=column(); page.addView(sourceList);
        show(saved == null ? HOME : saved.getInt("page",HOME));
        if (saved!=null) screens[tab].post(()->screens[tab].scrollTo(0,saved.getInt("offset")));
        render();
    }

    private void buildHome() {
        LinearLayout hero=column();hero.setPadding(px(20),px(17),px(20),px(17));
        hero.setBackground(shape(PLUM,16));page.addView(hero);
        LinearLayout heading=row(hero);
        text(heading,"小米手环 10",19,Color.WHITE,true);
        status=text(hero,"",15,PALE,false);
        gap(hero,10);
        LinearLayout numbers=row(hero);
        rssi=text(numbers,"—",48,CREAM,true);
        rssi.setIncludeFontPadding(false);
        rssi.setFontFeatureSettings("tnum");
        TextView unit=text(numbers,"dB",18,CREAM,false);unit.setPadding(px(6),0,0,0);
        scale=new SignalScale(this);
        hero.addView(scale,new LinearLayout.LayoutParams(-1,px(31)));
        LinearLayout legend=row(hero);
        weight(text(legend,"−30",12,PALE,false));
        thresholdLabel=text(legend,"",13,PALE,true);
        TextView zero=text(legend,"0",12,PALE,false);weight(zero);zero.setGravity(android.view.Gravity.END);
        stats=text(hero,"",13,PALE,false);
        section("电脑通知");
        LinearLayout relay=column();relay.setPadding(px(14),px(5),px(14),px(12));
        relay.setBackground(shape(surface,12));page.addView(relay);
        toggle(relay,"接收电脑通知","lanEnabled",state.prefs.getBoolean("lanEnabled",true));
        wireless=text(relay,"",15,accent,true);
        gap(relay,8);
        action(relay,"按应用设置转发内容",()->show(SOURCES),false);
        section("手环监测");
        permissions=action(page,"授予通知和附近设备权限",()->requestAccess(null,true),false);
        scanButton=action(page,"开始读取手环信号",()->{
            if(state.sampling) command(MonitorService.PAUSE);
            else requestAccess(()->command(MonitorService.SAMPLE),true);
        },true);
        gap(page,6);
        action(page,"发送手环测试通知",()->requestAccess(()->{
            boolean sent=Alerts.send(this,true,null);
            toast(sent?"测试通知已提交，请确认手环是否震动":"请在系统设置中开启预警通知");
        },false),false);
        gap(page,16);
        LinearLayout recent=row(page);weight(text(recent,"最近事件",19,ink,true));
        action(recent,"查看全部",()->show(HISTORY),false);
        latest=text(page,"",14,muted,false);
    }

    private void buildSettings() {
        section("防丢预警");
        toggle(page,"启用弱信号预警","relativeWarnings",state.warnings());
        slider(page,"弱信号阈值","relativeThreshold",state.threshold(),-30,0," dB");
        slider(page,"重新布防所需回升","relativeHysteresis",state.hysteresis(),2,12," dB");
        slider(page,"持续低信号时间","relativeHold",state.hold(),2,12," 秒");
        slider(page,"两次提醒最短间隔","cooldown",state.cooldown(),30,90," 秒");
        toggle(page,"蓝牙断开时手机响铃和震动","alarm",state.alarm());
        section("距离校准");
        evidence=text(page,"",14,muted,false);
        LinearLayout distances=row(page);
        for(int m:new int[]{3,5,8}) {
            if(m!=3) distances.addView(new View(this),new LinearLayout.LayoutParams(px(8),1));
            weight(action(distances,m+" 米",()->markDistance(m),false));
        }
        section("后台服务");
        serviceButton=action(page,"启动静默服务",()->{
            if(state.service) stopService(new Intent(this,MonitorService.class));
            else requestAccess(()->command(MonitorService.QUIET),true);
        },false);
        section("通知与系统权限");
        text(page,"在小米运动健康的设备页打开「消息通知」，勾选「腕讯」。",14,muted,false);
        systemRow("小米运动健康",()->{
            Intent launch=getPackageManager().getLaunchIntentForPackage("com.mi.health");
            if(launch!=null) open(launch,false); else toast("请手动打开小米运动健康");
        });
        systemRow("腕讯通知设置",()->open(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE,getPackageName()),true));
        systemRow("电池优化",()->open(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),true));
        systemRow("自启动管理",()->open(new Intent().setComponent(new ComponentName("com.miui.securitycenter",
                "com.miui.permcenter.autostart.AutoStartManagementActivity")),true));
    }

    private void renderSources() {
        sourceList.removeAllViews();
        java.util.Map<String, ?> apps = PcSources.names(this).getAll();
        if (apps.isEmpty()) {
            text(sourceList,"连接电脑后，这里会显示 Windows 通知中心的来源。新应用发来通知时也会加入。",15,muted,false);
            return;
        }
        ArrayList<String> ids = new ArrayList<>(apps.keySet());
        java.text.Collator order = java.text.Collator.getInstance(java.util.Locale.CHINA);
        ids.sort((a,b) -> {
            int byName = order.compare(apps.get(a), apps.get(b));
            return byName == 0 ? a.compareTo(b) : byName;
        });
        for (String id : ids) {
            String name = (String)apps.get(id);
            int index = PcSources.index(PcSources.mode(this,id));
            Button button = action(sourceList, name+"  ·  "+PcSources.LABELS[index], () -> {
                new AlertDialog.Builder(this).setTitle(name)
                        .setSingleChoiceItems(PcSources.LABELS, PcSources.index(PcSources.mode(this,id)), (dialog, i) -> {
                            PcSources.setMode(this,id,i); dialog.dismiss();
                        }).setNegativeButton("取消",null).show();
            }, false);
            button.setGravity(android.view.Gravity.START | android.view.Gravity.CENTER_VERTICAL);
            gap(sourceList,8);
        }
    }

    private void createPage(int route) {
        ScrollView scroll=new ScrollView(this);screens[route]=scroll;
        scroll.setFillViewport(true);body.addView(scroll);
        page=column();page.setPadding(px(18),px(12),px(18),px(28));scroll.addView(page);
    }
    private void show(int route) {
        tab=route;
        if (Build.VERSION.SDK_INT >= 33) {
            if (backNavigation == null) backNavigation = new BackNavigation();
            backNavigation.update(route != HOME);
        }
        for(int i=0;i<screens.length;i++) screens[i].setVisibility(i==route?View.VISIBLE:View.GONE);
        back.setVisibility(route==HOME?View.GONE:View.VISIBLE);
        settingsButton.setVisibility(route==HOME?View.VISIBLE:View.GONE);
        logo.setVisibility(route==HOME?View.VISIBLE:View.GONE);
        title.setText(route==HOME?"腕讯":route==SETTINGS?"设置":route==SOURCES?"电脑应用转发":"事件记录");
        setTitle(title.getText());
        if (route==SOURCES) renderSources();
    }
    @android.annotation.TargetApi(33)
    private final class BackNavigation {
        private final android.window.OnBackInvokedCallback callback = () -> show(HOME);
        private boolean registered;
        void update(boolean needed) {
            if (needed == registered) return;
            if (needed) getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback);
            else getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(callback);
            registered = needed;
        }
    }
    // Android 12 and earlier deliver back presses to the Activity.
    @SuppressWarnings("deprecation")
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Override public void onBackPressed() { if(tab!=HOME) show(HOME); else super.onBackPressed(); }
    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);out.putInt("page",tab);out.putInt("offset",screens[tab].getScrollY());
    }
    void command(String action) {
        try { startForegroundService(new Intent(this, MonitorService.class).setAction(action)); }
        catch (SecurityException | IllegalStateException ex) { toast("系统拒绝启动，请检查附近设备权限"); }
    }

    private ArrayList<String> missing(boolean nearby) {
        ArrayList<String> needed = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) needed.add(Manifest.permission.POST_NOTIFICATIONS);
        if (nearby && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)
            needed.add(Manifest.permission.BLUETOOTH_CONNECT);
        return needed;
    }

    void requestAccess(Runnable action, boolean nearby) {
        ArrayList<String> needed = missing(nearby);
        if (needed.isEmpty()) {
            if (action != null) action.run();
            else toast("权限已就绪");
            return;
        }
        afterPermissions = action;
        requestPermissions(needed.toArray(new String[0]), 9);
    }

    @Override public void onRequestPermissionsResult(int code, String[] names, int[] results) {
        super.onRequestPermissionsResult(code, names, results);
        if (code != 9) return;
        Runnable action = afterPermissions;
        afterPermissions = null;
        boolean ok = results.length > 0;
        for (int result : results) ok &= result == PackageManager.PERMISSION_GRANTED;
        if (ok && action != null) action.run();
        if (!ok) new AlertDialog.Builder(this).setMessage("可在系统的应用详情中手动打开通知和附近设备权限。")
                .setPositiveButton("打开应用详情", (dlg, which) -> details()).setNegativeButton("稍后", null).show();
        render();
    }

    private void open(Intent intent, boolean fallback) {
        try { startActivity(intent); }
        catch (android.content.ActivityNotFoundException | SecurityException ex) {
            if (fallback) details(); else toast("请手动打开小米运动健康");
        }
    }
    private void details() {
        startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
    }

    private void markDistance(int metres) {
        long now = SystemClock.elapsedRealtime();
        Integer median = state.window.median();
        if (!state.fresh(now) || median == null) { toast("需要至少 3 次新鲜目标读数"); return; }
        state.log(metres + " 米校准 · 中位数 " + median + " dB · " + state.recent(now));
        render();
    }

    private void render() {
        long now=SystemClock.elapsedRealtime();
        boolean fresh=state.fresh(now);
        wireless.setText(state.prefs.getBoolean("lanEnabled",true)?state.relayStatus:"转发已暂停");
        status.setText(state.status(now));
        rssi.setText(fresh?Integer.toString(state.lastRssi):"—");
        scale.update(fresh?state.lastRssi:null,state.threshold());
        thresholdLabel.setText("预警门槛  "+state.threshold()+" dB");
        Integer median=fresh?state.window.median():null;
        stats.setText("中位数 "+(median==null?"—":median+" dB")+"   ·   "+(state.lastSample<0?"尚无样本":
                Math.max(0,now-state.lastSample)/1000+" 秒前采样"));
        evidence.setText("共 "+state.samples+" 次读数，其中熄屏 "+state.phoneScreenOffSamples+" 次。到达对应距离后，点按记录。");
        serviceButton.setText(state.service?"停止后台监测服务":"启动静默服务");
        scanButton.setText(state.sampling?"暂停读取手环信号":"开始读取手环信号");
        permissions.setVisibility(missing(true).isEmpty()?View.GONE:View.VISIBLE);
        String log=state.logText();
        if(log.isEmpty()) log="暂无事件";
        if(!log.contentEquals(events.getText())) {
            events.setText(log);String[] parts=log.split("\\n\\n",3);
            latest.setText(parts.length<2?parts[0]:parts[0]+"\n"+parts[1]);
        }
    }
    @Override protected void onResume() { super.onResume(); PcSources.names(this).registerOnSharedPreferenceChangeListener(sourceChanged); PcSources.rules(this).registerOnSharedPreferenceChangeListener(sourceChanged); if(tab==SOURCES) renderSources(); handler.post(refresh); }
    @Override protected void onPause() { PcSources.names(this).unregisterOnSharedPreferenceChangeListener(sourceChanged); PcSources.rules(this).unregisterOnSharedPreferenceChangeListener(sourceChanged); handler.removeCallbacks(refresh); super.onPause(); }

    private LinearLayout column() {
        LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);return box;
    }
    private LinearLayout row(LinearLayout parent) {
        LinearLayout r=new LinearLayout(this);r.setGravity(android.view.Gravity.CENTER_VERTICAL);parent.addView(r);return r;
    }
    private void weight(View v) { v.setLayoutParams(new LinearLayout.LayoutParams(0,-2,1)); }
    private void gap(LinearLayout parent,int height) { parent.addView(new View(this),new LinearLayout.LayoutParams(1,px(height))); }
    private GradientDrawable shape(int color,int radius) {
        GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(px(radius));return d;
    }
    private void section(String label) { gap(page,14);text(page,label,19,ink,true);gap(page,6); }
    private TextView text(LinearLayout parent,String value,int sp,int color,boolean bold) {
        TextView v=new TextView(this);v.setText(value);v.setTextSize(sp);v.setTextColor(color);
        if(bold) v.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        v.setPadding(0,px(2),0,px(2));parent.addView(v);return v;
    }
    private Button action(LinearLayout parent,String label,Runnable click,boolean filled) {
        Button b=new Button(this);b.setText(label);b.setAllCaps(false);b.setTextSize(15);
        b.setTextColor(filled?(primary==PLUM?Color.WHITE:PLUM):ink);
        b.setMinHeight(px(48));b.setMinimumHeight(px(48));b.setMinWidth(px(48));b.setMinimumWidth(px(48));
        b.setPadding(px(12),px(6),px(12),px(6));b.setStateListAnimator(null);
        b.setBackgroundTintList(null);
        b.setBackground(new android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(0x33796774),
                shape(filled?primary:soft,12),null));
        b.setOnClickListener(v->click.run());
        parent.addView(b,new LinearLayout.LayoutParams(parent.getOrientation()==LinearLayout.VERTICAL?-1:-2,-2));
        return b;
    }
    private void systemRow(String label,Runnable click) {
        Button b=action(page,label,click,false);b.setGravity(android.view.Gravity.START|android.view.Gravity.CENTER_VERTICAL);
        b.setBackground(new android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(soft),shape(paper,0),null));
        View line=new View(this);line.setBackgroundColor(edge);page.addView(line,new LinearLayout.LayoutParams(-1,px(1)));
    }
    private void toggle(LinearLayout parent, String label, String key, boolean selected) {
        Switch sw = new Switch(this);
        sw.setText(label);
        sw.setTextColor(ink);
        sw.setMinHeight(px(48));
        sw.setChecked(selected);
        sw.setOnCheckedChangeListener((v, on) -> {
            state.prefs.edit().putBoolean(key, on).apply();
            if (key.equals("lanEnabled") && (on || state.service)) requestAccess(() -> command("relay"), true);
            if (key.equals("relativeWarnings")) state.window.reset();
        });
        parent.addView(sw);
    }

    private void slider(LinearLayout parent, String title, String key, int current, int min, int max, String unit) {
        TextView label = text(parent, title + "   " + current + unit, 15, ink, false);
        SeekBar bar = new SeekBar(this);
        bar.setMax(max-min);
        bar.setProgress(current-min);
        bar.setContentDescription(title);
        bar.setStateDescription(current + unit);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onStartTrackingTouch(SeekBar seek) {}
            public void onStopTrackingTouch(SeekBar seek) {}
            public void onProgressChanged(SeekBar seek, int position, boolean fromUser) {
                if (!fromUser) return;
                int value = min + position;
                label.setText(title + "   " + value + unit);
                seek.setStateDescription(value + unit);
                state.prefs.edit().putInt(key, value).apply();
                state.window.reset();
            }
        });
        parent.addView(bar, new LinearLayout.LayoutParams(-1, px(48)));
    }

    private void toast(String text) { Toast.makeText(this, text, Toast.LENGTH_SHORT).show(); }
    private int px(int dp) { return Math.round(dp * getResources().getDisplayMetrics().density); }
}
