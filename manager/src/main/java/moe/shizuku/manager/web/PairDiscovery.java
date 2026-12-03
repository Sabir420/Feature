package moe.shizuku.manager.web;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Build;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Finds the pairing port of this phone's own "Pair device with pairing code" box, so only the code has to be typed. */
final class PairDiscovery {
    private PairDiscovery() { }

    /** Android's service discovery. Returns {host, port} or null. */
    @SuppressWarnings("deprecation")
    static String[] find(Context c, long timeoutMs) {
        if (Build.VERSION.SDK_INT < 30) return null;
        final NsdManager nsd = (NsdManager) c.getSystemService(Context.NSD_SERVICE);
        final CountDownLatch latch = new CountDownLatch(1);
        final String[] out = new String[2];
        NsdManager.DiscoveryListener dl = new NsdManager.DiscoveryListener() {
            @Override public void onDiscoveryStarted(String t) { }
            @Override public void onStartDiscoveryFailed(String t, int e) { latch.countDown(); }
            @Override public void onDiscoveryStopped(String t) { }
            @Override public void onStopDiscoveryFailed(String t, int e) { }
            @Override public void onServiceLost(NsdServiceInfo i) { }
            @Override public void onServiceFound(NsdServiceInfo info) {
                try {
                    nsd.resolveService(info, new NsdManager.ResolveListener() {
                        @Override public void onResolveFailed(NsdServiceInfo i, int e) { }
                        @Override public void onServiceResolved(NsdServiceInfo i) {
                            out[0] = i.getHost() == null ? "" : i.getHost().getHostAddress();
                            out[1] = String.valueOf(i.getPort());
                            latch.countDown();
                        }
                    });
                } catch (Throwable ignored) { }
            }
        };
        try {
            nsd.discoverServices("_adb-tls-pairing._tcp", NsdManager.PROTOCOL_DNS_SD, dl);
            latch.await(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (Throwable ignored) {
        } finally {
            try { nsd.stopServiceDiscovery(dl); } catch (Throwable ignored) { }
        }
        return out[1] == null ? null : out;
    }

    /** Fallback: list the open ports of this phone's own addresses (ephemeral range). */
    static List<Integer> scan(List<String> hosts) {
        final List<Integer> open = Collections.synchronizedList(new ArrayList<Integer>());
        ExecutorService ex = Executors.newFixedThreadPool(64);
        for (final String h : hosts) {
            for (int start = 20000; start < 65536; start += 500) {
                final int s = start, e = Math.min(start + 500, 65536);
                ex.execute(() -> {
                    for (int p = s; p < e; p++) {
                        try (Socket k = new Socket()) {
                            k.connect(new InetSocketAddress(h, p), 120);
                            if (!open.contains(p)) open.add(p);
                        } catch (Throwable ignored) { }
                    }
                });
            }
        }
        ex.shutdown();
        try { ex.awaitTermination(6, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
        ex.shutdownNow();
        return new ArrayList<>(open);
    }
}
