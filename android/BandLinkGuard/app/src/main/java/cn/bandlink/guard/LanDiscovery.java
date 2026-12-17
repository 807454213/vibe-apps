package cn.bandlink.guard;

import android.content.Context;
import android.net.Network;
import android.net.wifi.WifiManager;
import android.os.SystemClock;
import java.io.IOException;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Only a hint for the subsequent pinned TLS connection. */
final class LanDiscovery {
    static String find(Context context, Network wifi, int port, String token)
            throws IOException, GeneralSecurityException, InterruptedException {
        byte[] secret = hex(token);
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret, "HmacSHA256"));
        WifiManager manager = context.getApplicationContext().getSystemService(WifiManager.class);
        WifiManager.MulticastLock lock = manager.createMulticastLock("WristLink:discovery");
        try (DatagramSocket socket = new DatagramSocket(null)) {
            socket.setReuseAddress(true);
            wifi.bindSocket(socket);
            socket.bind(new InetSocketAddress(port + 1));
            socket.setSoTimeout(1000);
            lock.acquire();
            long deadline = SystemClock.elapsedRealtime() + 8000;
            byte[] buf = new byte[192];
            while (SystemClock.elapsedRealtime() < deadline) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                DatagramPacket packet = new DatagramPacket(buf, buf.length);
                try { socket.receive(packet); } catch (SocketTimeoutException timeout) { continue; }
                String text = new String(buf, 0, packet.getLength(), StandardCharsets.US_ASCII);
                String[] fields = text.split("\\|", -1);
                if (fields.length != 5 || !"WRIST1".equals(fields[0])
                        || !packet.getAddress().getHostAddress().equals(fields[1])
                        || !Integer.toString(port).equals(fields[2])
                        || !fields[3].matches("[0-9]{10}") || !fields[4].matches("[a-f0-9]{64}")) continue;
                if (Math.abs(System.currentTimeMillis()/1000 - Long.parseLong(fields[3])) > 120) continue;
                byte[] signed = text.substring(0, text.lastIndexOf('|')).getBytes(StandardCharsets.US_ASCII);
                if (MessageDigest.isEqual(mac.doFinal(signed), hex(fields[4]))) return fields[1];
            }
        } finally {
            if (lock.isHeld()) lock.release();
        }
        throw new SocketTimeoutException("discovery");
    }

    private static byte[] hex(String value) throws GeneralSecurityException {
        if (!value.matches("[0-9a-f]{64}")) throw new GeneralSecurityException("key format");
        byte[] result = new byte[32];
        for (int i = 0; i < result.length; i++) result[i] = (byte) Integer.parseInt(value.substring(2*i, 2*i+2), 16);
        return result;
    }
}
