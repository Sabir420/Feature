package moe.shizuku.manager.web;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import moe.shizuku.manager.ShizukuSettings;
import moe.shizuku.manager.adb.AdbInvalidPairingCodeException;
import moe.shizuku.manager.adb.AdbKey;
import moe.shizuku.manager.adb.AdbPairingClient;
import moe.shizuku.manager.adb.PreferenceAdbKeyStore;

/** Pairs with the phone's own wireless-debugging pairing service. Tries every local address until one answers. */
final class PairHelper {
    private PairHelper() { }

    static List<String> localAddrs() {
        List<String> l = new ArrayList<>();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces()))
                for (InetAddress a : Collections.list(ni.getInetAddresses()))
                    if (!a.isLoopbackAddress() && a instanceof Inet4Address) l.add(a.getHostAddress());
        } catch (Throwable ignored) { }
        return l;
    }

    /** Returns "OK" or "ERR: reason". */
    static String pair(String hostHint, int port, String code) {
        LinkedHashSet<String> hosts = new LinkedHashSet<>();
        if (hostHint != null && !hostHint.isEmpty()) hosts.add(hostHint);
        hosts.add("127.0.0.1");
        hosts.addAll(localAddrs());
        String last = "no address";
        try {
            AdbKey key = new AdbKey(new PreferenceAdbKeyStore(ShizukuSettings.getPreferences()), "shizuku");
            for (String h : hosts) {
                AdbPairingClient client = null;
                try {
                    client = new AdbPairingClient(h, port, code, key);
                    if (client.start()) return "OK";
                    last = h + " -> pairing refused";
                } catch (Throwable t) {
                    if (t instanceof AdbInvalidPairingCodeException) return "ERR: wrong code";
                    last = h + " -> " + t.getClass().getSimpleName();
                } finally {
                    try { if (client != null) client.close(); } catch (Throwable ignored) { }
                }
            }
        } catch (Throwable t) { return "ERR: " + t; }
        return "ERR: nothing is listening on port " + port + " (" + last + "). Keep the Pair with device box open and use its current port and code.";
    }

    /** Reads the code and, if present, the port: "873145", "43221 873145" or "10.0.0.5:43221 873145". Returns {port or null, code} or null. */
    static String[] parse(String text) {
        if (text == null) return null;
        String port = null, code = null;
        for (String t : text.trim().split("\\s+")) {
            if (t.matches("\\d{6}")) code = t;
            else if (t.contains(":") && t.substring(t.lastIndexOf(':') + 1).matches("\\d{4,5}")) port = t.substring(t.lastIndexOf(':') + 1);
            else if (t.matches("\\d{4,5}")) port = t;
        }
        return code == null ? null : new String[]{port, code};
    }

    private static String pairWithTimeout(final int port, final String code, long ms) {
        final String[] res = {"ERR: timeout"};
        Thread t = new Thread(() -> res[0] = pair("", port, code));
        t.setDaemon(true);
        t.start();
        try { t.join(ms); } catch (InterruptedException ignored) { }
        return res[0];
    }

    /** Only the code is known: find the pairing port by itself (service discovery first, then a local port scan). */
    static String pairAuto(android.content.Context c, String code) {
        long end = System.currentTimeMillis() + 16000;
        String[] f = PairDiscovery.find(c, 2500);
        if (f != null) {
            String r = pair(f[0], Integer.parseInt(f[1]), code);
            if (r.equals("OK") || r.contains("wrong code")) return r;
        }
        List<String> hosts = new ArrayList<>();
        hosts.add("127.0.0.1");
        hosts.addAll(localAddrs());
        List<Integer> ports = PairDiscovery.scan(hosts);
        int tried = 0;
        for (int p : ports) {
            if (System.currentTimeMillis() > end || tried++ >= 6) break;
            String r = pairWithTimeout(p, code, 3000);
            if (r.equals("OK") || r.contains("wrong code")) return r;
        }
        return "ERR: pairing box not found. Keep Pair device with pairing code open on screen, then enter the code again.";
    }
}
