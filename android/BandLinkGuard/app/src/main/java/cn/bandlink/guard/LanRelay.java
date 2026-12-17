package cn.bandlink.guard;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;
import org.json.JSONObject;
import java.io.*;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import javax.net.ssl.*;

final class LanRelay implements AutoCloseable {
    private final Context context;
    private final File pairing;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Thread worker;
    private volatile boolean closed;
    private Socket socket;

    LanRelay(Context context) {
        this.context = context;
        pairing = new File(context.getFilesDir(), "wrist-pair.json");
        worker = new Thread(this::run, "WristLink-WiFi");
        worker.start();
    }

    private void status(String message) {
        main.post(() -> { if (!closed) GuardState.get(context).relayStatus = message; });
    }

    private void run() {
        int retry = 1;
        while (!closed) {
            try {
                if (!pairing.isFile()) { status("等待电脑配对"); return; }
                JSONObject cfg = new JSONObject(new String(Files.readAllBytes(pairing.toPath()), StandardCharsets.UTF_8));
                ConnectivityManager cm = context.getSystemService(ConnectivityManager.class);
                Network wifi = null;
                for (Network network : cm.getAllNetworks()) {
                    NetworkCapabilities cap = cm.getNetworkCapabilities(network);
                    if (cap != null && cap.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                            && !cap.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) { wifi = network; break; }
                }
                if (wifi == null) {
                    status("等待 Wi-Fi");
                } else {
                    SharedPreferences cache = context.getSharedPreferences("lan_endpoints", Context.MODE_PRIVATE);
                    String lastHost = cache.getString(cfg.getString("pin"), cfg.getString("host"));
                    try {
                        connect(wifi, cfg, lastHost, cache, false);
                    } catch (IOException | GeneralSecurityException unavailable) {
                        if (closed) return;
                        status("正在查找已配对的电脑");
                        String host = LanDiscovery.find(context, wifi, cfg.getInt("port"), cfg.getString("token"));
                        connect(wifi, cfg, host, cache, true);
                    }
                    retry = 1;
                    status("等待电脑重连");
                }
            } catch (Exception e) {
                status("等待连接 · 检查电脑和 Wi-Fi");
            } finally {
                synchronized (this) { socket = null; }
            }
            try { Thread.sleep(retry * 1000L); } catch (InterruptedException e) { return; }
            retry = Math.min(15, retry * 2);
        }
    }

    private void connect(Network wifi, JSONObject cfg, String host, SharedPreferences cache, boolean discovered)
            throws IOException, GeneralSecurityException, org.json.JSONException {
        try (Socket raw = wifi.getSocketFactory().createSocket()) {
            synchronized (this) { if (closed) return; socket = raw; }
            raw.connect(new InetSocketAddress(host, cfg.getInt("port")), 5000);
            raw.setSoTimeout(40000);
            SSLSocketFactory factory = pinnedFactory(cfg.getString("pin"));
            try (SSLSocket tls = (SSLSocket) factory.createSocket(raw, host, cfg.getInt("port"), true)) {
                tls.startHandshake();
                BufferedReader in = new BufferedReader(new InputStreamReader(tls.getInputStream(), StandardCharsets.UTF_8));
                Writer out = new OutputStreamWriter(tls.getOutputStream(), StandardCharsets.UTF_8);
                send(out, cfg.getString("token") + " apps1");
                if (!"OK".equals(in.readLine())) throw new IOException("pairing");
                cache.edit().putString(cfg.getString("pin"), host).apply();
                if (discovered) main.post(() -> GuardState.get(context).log("已自动找到配对电脑并验证身份"));
                status("已连接电脑 · Wi-Fi");
                String line;
                while (!closed && (line = in.readLine()) != null) {
                    if ("PING".equals(line)) { send(out, "PONG"); continue; }
                    JSONObject notice = new JSONObject(line);
                    if ("sources".equals(notice.optString("type"))) {
                        PcSources.mergeCatalog(context, notice.getJSONObject("apps"));
                        continue;
                    }
                    String key = notice.getString("key");
                    if ("offer".equals(notice.optString("type"))) {
                        String mode = received(key) ? PcSources.OFF : PcSources.mode(context, PcSources.id(notice));
                        send(out, mode + " " + key);
                        continue;
                    }
                    if (!received(key)) {
                        if (!Alerts.postPc(context, notice)) throw new IOException("notification blocked");
                        remember(key);
                        if (!PcSources.OFF.equals(PcSources.mode(context, PcSources.id(notice))))
                            main.post(() -> GuardState.get(context).log("已收到电脑无线通知"));
                    }
                    send(out, key);
                }
            }
        }
    }

    private static void send(Writer out, String text) throws IOException {
        out.write(text); out.write('\n'); out.flush();
    }

    private SharedPreferences receipts() { return context.getSharedPreferences("lan_receipts", Context.MODE_PRIVATE); }
    private boolean received(String key) {
        return Arrays.asList(receipts().getString("recent", "").split(",")).contains(key);
    }
    private void remember(String key) {
        ArrayList<String> keys = new ArrayList<>(Arrays.asList(receipts().getString("recent", "").split(",")));
        keys.add(key);
        while (keys.size() > 100) keys.remove(0);
        receipts().edit().putString("recent", String.join(",", keys)).apply();
    }

    private static SSLSocketFactory pinnedFactory(String hex) throws GeneralSecurityException {
        if (!hex.matches("[a-f0-9]{64}")) throw new CertificateException("pin");
        byte[] pin = new byte[32];
        for (int i=0; i<pin.length; i++) pin[i]=(byte)Integer.parseInt(hex.substring(i*2, i*2+2),16);
        X509TrustManager trust = new X509TrustManager() {
            public void checkServerTrusted(X509Certificate[] chain, String auth) throws CertificateException {
                if (chain == null || chain.length == 0) throw new CertificateException("certificate");
                chain[0].checkValidity();
                try {
                    byte[] fingerprint = MessageDigest.getInstance("SHA-256").digest(chain[0].getEncoded());
                    if (!MessageDigest.isEqual(pin, fingerprint)) throw new CertificateException("computer mismatch");
                } catch (java.security.NoSuchAlgorithmException e) { throw new CertificateException(e); }
            }
            public void checkClientTrusted(X509Certificate[] chain, String auth) throws CertificateException {
                throw new CertificateException("client");
            }
            public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        };
        SSLContext tls = SSLContext.getInstance("TLS");
        tls.init(null, new TrustManager[]{trust}, null);
        return tls.getSocketFactory();
    }

    @Override public synchronized void close() {
        closed = true;
        worker.interrupt();
        if (socket != null) try { socket.close(); } catch (IOException ignored) {}
    }
}
