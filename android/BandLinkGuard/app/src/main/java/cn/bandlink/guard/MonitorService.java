package cn.bandlink.guard;

import android.Manifest;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.VibratorManager;
import java.io.FileDescriptor;
import java.io.PrintWriter;

public class MonitorService extends Service {
    static final String SAMPLE = "sample", PAUSE = "pause", QUIET = "quiet";
    private GuardState state;
    private LanRelay relay;
    private PowerManager power;
    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean receiverRegistered, foreground;

    @Override public void onCreate() {
        super.onCreate();
        state = GuardState.get(this);
        power = getSystemService(PowerManager.class);
        Alerts.channels(this);
    }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        try {
            if (!foreground) {
                startForeground(Alerts.MONITOR_ID, Alerts.monitor(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
                foreground = true;
                state.service = true;
                state.classicConnected = null;
                IntentFilter filter = new IntentFilter(BluetoothDevice.ACTION_ACL_CONNECTED);
                filter.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
                filter.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
                if (Build.VERSION.SDK_INT >= 33) registerReceiver(linkEvents, filter, Context.RECEIVER_EXPORTED);
                else registerReceiver(linkEvents, filter);
                receiverRegistered = true;
                state.log("静默服务已启动");
            }
            if (state.prefs.getBoolean("lanEnabled", true)) {
                if (relay == null) relay = new LanRelay(this);
            } else if (relay != null) {
                relay.close(); relay = null; state.relayStatus = "已暂停";
            }
            String action = intent == null ? null : intent.getAction();
            if (SAMPLE.equals(action)) {
                startSampling();
            } else if (PAUSE.equals(action) || QUIET.equals(action)) {
                boolean wasSampling = state.sampling;
                stopSampling();
                if (wasSampling) state.log("已暂停信号采集");
            }
            return START_NOT_STICKY;
        } catch (SecurityException | IllegalStateException ex) {
            state.log("系统未允许启动监测 · " + ex.getClass().getSimpleName());
            stopSelf();
            return START_NOT_STICKY;
        }
    }

    private BluetoothGatt client;
    private long pending, connectedAt;
    private boolean connected;
    private final BluetoothGattCallback readings = new BluetoothGattCallback() {
        @Override public void onConnectionStateChange(BluetoothGatt g, int status, int next) {
            main.post(() -> {
                if (g != client) return;
                if (status != BluetoothGatt.GATT_SUCCESS || next == BluetoothProfile.STATE_DISCONNECTED) {
                    fail("读取连接已结束 · " + status);
                } else if (next == BluetoothProfile.STATE_CONNECTED) {
                    connected = true;
                    main.removeCallbacks(poll);
                    main.post(poll);
                }
            });
        }
        @Override public void onReadRemoteRssi(BluetoothGatt g, int value, int status) {
            main.post(() -> {
                if (g != client || pending == 0) return;
                long now = SystemClock.elapsedRealtime();
                long delay = now - pending;
                pending = 0;
                if (status != BluetoothGatt.GATT_SUCCESS || delay > SignalWindow.MAX_GAP) {
                    fail("读取超时或失败 · " + status);
                    return;
                }
                if (!state.window.add(now, value)) return;
                state.record(now, value, !power.isInteractive());
                if (state.warnings() && !Boolean.FALSE.equals(state.classicConnected)
                        && state.window.shouldAlert(now, state.threshold(), Math.min(-state.threshold(), state.hysteresis()),
                            state.hold() * 1000L, state.cooldown() * 1000L, state.prefs.getLong("relativeAlertElapsed", -1))) {
                    if (Alerts.send(MonitorService.this, false, state.window.median()))
                        state.prefs.edit().putLong("relativeAlertElapsed", now).apply();
                }
            });
        }
    };

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (client == null) return;
            long now = SystemClock.elapsedRealtime();
            if ((!connected && now - connectedAt > 12_000) || (pending != 0 && now - pending > SignalWindow.MAX_GAP)) {
                fail("读取超时，请确认运动健康已连接后重新开始");
                return;
            }
            if (connected && pending == 0) {
                try {
                    if (!client.readRemoteRssi()) { fail("系统未接受信号读取"); return; }
                    pending = now;
                } catch (SecurityException | IllegalStateException ex) { fail("读取失败，请检查蓝牙和附近设备权限"); return; }
            }
            main.postDelayed(this, 1500);
        }
    };

    private BluetoothDevice targetBand;

    private void startSampling() {
        if (client != null) return;
        if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            problem("缺少附近设备权限");
            return;
        }
        BluetoothManager manager = getSystemService(BluetoothManager.class);
        BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
        if (adapter == null || !adapter.isEnabled()) { problem("手机蓝牙未开启"); return; }
        BluetoothDevice device = null;
        try {
            for (BluetoothDevice paired : adapter.getBondedDevices()) {
                String name = paired.getName();
                if (name == null || !name.matches("(?i)^(Xiaomi Smart Band 10|Mi Smart Band 10|小米手环 ?10)([ _-].*)?$")) continue;
                if (device != null) {
                    problem("已配对多只手环 10，无法确定目标");
                    return;
                }
                device = paired;
            }
        } catch (SecurityException denied) {
            problem("请检查附近设备权限");
            return;
        }
        if (device == null) { problem("未找到已配对的小米手环 10，请检查蓝牙名称"); return; }
        if (!device.equals(targetBand)) state.classicConnected = null;
        targetBand = device;
        if (device.getBondState() != BluetoothDevice.BOND_BONDED || Boolean.FALSE.equals(state.classicConnected)) {
            problem("请先确认小米运动健康已连接手环");
            return;
        }
        state.beginSampling();
        connectedAt = SystemClock.elapsedRealtime();
        try {
            client = device.connectGatt(this, false, readings, BluetoothDevice.TRANSPORT_BREDR);
            if (client == null) { fail("无法启动信号读取"); return; }
            main.postDelayed(poll, 1500);
            state.log("开始读取经典蓝牙相对信号");
        } catch (SecurityException | IllegalStateException ex) { fail("无法开始读取，请检查蓝牙与附近设备权限"); }
    }

    private void stopSampling() {
        main.removeCallbacks(poll);
        BluetoothGatt old = client;
        client = null;
        pending = 0;
        connected = false;
        if (old != null) {
            try { old.close(); } catch (SecurityException | IllegalStateException ignored) {}
        }
        state.sampling = false;
        state.window.reset();
    }

    private void fail(String message) { stopSampling(); problem(message); }

    private void problem(String message) { state.sampleProblem = message; state.log(message); }

    private final BroadcastReceiver linkEvents = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (BluetoothAdapter.ACTION_STATE_CHANGED.equals(action)) {
                int value = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1);
                if ((value == BluetoothAdapter.STATE_OFF || value == BluetoothAdapter.STATE_TURNING_OFF) && state.sampling) {
                    stopSampling();
                    problem("手机蓝牙已关闭，采集已暂停");
                }
                return;
            }
            BluetoothDevice device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
            if (device == null) return;
            try { if (!device.equals(targetBand)) return; }
            catch (SecurityException denied) { return; }
            // The phone's verified companion link is BR/EDR. An unclassified or LE event
            // is insufficient to claim that this link was lost.
            if (Build.VERSION.SDK_INT < 33) return;
            int transport = intent.getIntExtra(BluetoothDevice.EXTRA_TRANSPORT, BluetoothDevice.TRANSPORT_AUTO);
            if (transport != BluetoothDevice.TRANSPORT_BREDR) return;
            boolean connected = BluetoothDevice.ACTION_ACL_CONNECTED.equals(action);
            if (Boolean.valueOf(connected).equals(state.classicConnected)) return;
            state.classicConnected = connected;
            state.window.reset();
            if (connected) state.log("系统报告手环经典蓝牙已连接");
            else {
                state.log("系统报告经典蓝牙断开 · " + state.recent(SystemClock.elapsedRealtime()));
                stopSampling();
                if (state.alarm()) localAlarm();
            }
        }
    };

    private void localAlarm() {
        VibratorManager vm = getSystemService(VibratorManager.class);
        if (vm != null) vm.getDefaultVibrator().vibrate(VibrationEffect.createOneShot(650, VibrationEffect.DEFAULT_AMPLITUDE));
        try {
            ToneGenerator tone = new ToneGenerator(AudioManager.STREAM_NOTIFICATION, 80);
            tone.startTone(ToneGenerator.TONE_PROP_BEEP2, 650);
            main.postDelayed(tone::release, 850);
        } catch (RuntimeException ignored) { state.log("手机通知音暂不可用"); }
    }

    @Override public void onDestroy() {
        if (relay != null) relay.close();
        state.relayStatus = "未启动";
        stopSampling();
        if (receiverRegistered) unregisterReceiver(linkEvents);
        if (foreground) stopForeground(STOP_FOREGROUND_REMOVE);
        state.service = false;
        state.log("监测服务已停止");
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override protected void dump(FileDescriptor fd, PrintWriter writer, String[] args) {
        long now = SystemClock.elapsedRealtime();
        writer.printf("service=%s sampling=%s uptimeSamplingMs=%d samples=%d phoneScreenOffSamples=%d%n",
                state.service, state.sampling, state.sampling ? now-state.started : 0,
                state.samples, state.phoneScreenOffSamples);
        writer.printf("lastRssi=%s lastAgeMs=%d median=%s maxGapMs=%d classicAcl=%s warnings=%s%n",
                state.lastSample < 0 ? "unknown" : state.lastRssi, state.lastSample < 0 ? -1 : now-state.lastSample,
                state.window.median(), state.maxGap, state.classicConnected, state.warnings());
        writer.printf("thresholdDb=%d hysteresisDb=%d holdSeconds=%d cooldownSeconds=%d%n",
                state.threshold(), state.hysteresis(), state.hold(), state.cooldown());
        writer.println("lan=" + state.relayStatus);
        writer.println(state.status(now));
        writer.println(state.logText());
    }
}
