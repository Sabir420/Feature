package moe.shizuku.manager.gfx;

import android.content.Intent;
import android.net.VpnService;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.widget.Toast;

import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

public class DnsVpnService extends VpnService {

    public static volatile boolean running = false;
    public static volatile String active = "";
    public static volatile String status = "IDLE";
    public static volatile String statusMsg = "";

    private static final AtomicInteger answered = new AtomicInteger(0);
    private static final String VIRTUAL_DNS = "10.111.0.1";
    private static final String TUN_ADDRESS = "10.111.0.2";

    private ParcelFileDescriptor tun;
    private Thread reader;
    private ExecutorService pool;
    private volatile boolean stop = false;
    private volatile int session = 0;

    private void setStatus(String s, String msg) {
        status = s;
        statusMsg = msg;
        toast(msg);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String dns = intent != null ? intent.getStringExtra("dns") : null;
        String name = intent != null ? intent.getStringExtra("name") : null;
        if (dns == null || dns.length() == 0) {
            shutdown(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        shutdown(true);
        begin(dns, name == null ? dns : name);
        return START_STICKY;
    }

    private void begin(final String dns, final String name) {
        final int mySession = ++session;
        setStatus("CONNECTING", "DNS connecting: " + name + "...");

        try {
            Builder b = new Builder();
            b.setSession("DNS Changer");
            b.addAddress(TUN_ADDRESS, 32);
            b.addDnsServer(VIRTUAL_DNS);
            b.addRoute(VIRTUAL_DNS, 32);
            b.setBlocking(true);
            tun = b.establish();
            if (tun == null) {
                setStatus("PROBLEM", "DNS failed: permission missing. Apply dobara dabao.");
                stopSelf();
                return;
            }
        } catch (Exception e) {
            setStatus("PROBLEM", "DNS failed: " + e.getMessage());
            stopSelf();
            return;
        }

        stop = false;
        answered.set(0);
        pool = Executors.newFixedThreadPool(8);
        final FileInputStream in = new FileInputStream(tun.getFileDescriptor());
        final FileOutputStream out = new FileOutputStream(tun.getFileDescriptor());

        reader = new Thread(new Runnable() {
            @Override
            public void run() {
                byte[] pkt = new byte[32767];
                try {
                    while (!stop) {
                        final int n = in.read(pkt);
                        if (n <= 0) continue;
                        if (((pkt[0] >> 4) & 0x0F) != 4) continue;
                        final int ihl = (pkt[0] & 0x0F) * 4;
                        if (n < ihl + 8 || pkt[9] != 17) continue;
                        int dport = ((pkt[ihl + 2] & 0xFF) << 8) | (pkt[ihl + 3] & 0xFF);
                        if (dport != 53) continue;
                        final byte[] copy = new byte[n];
                        System.arraycopy(pkt, 0, copy, 0, n);
                        pool.execute(new Runnable() {
                            @Override
                            public void run() {
                                answer(copy, ihl, n, out, dns);
                            }
                        });
                    }
                } catch (Exception e) {
                    // tunnel closed
                }
            }
        });
        reader.start();

        running = true;
        active = name;

        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Thread.sleep(700);

                    long direct = probe(dns);
                    if (mySession != session) return;
                    if (direct < 0) {
                        setStatus("PROBLEM", "DNS server (" + dns + ") reply nahi de raha. Network ya server blocked hai.");
                        return;
                    }

                    final int before = answered.get();
                    final long t0 = System.currentTimeMillis();
                    Thread lk = new Thread(new Runnable() {
                        @Override
                        public void run() {
                            try {
                                InetAddress.getByName("dnstest-" + System.nanoTime() + ".example.com");
                            } catch (Exception ignore) {
                            }
                        }
                    });
                    lk.start();
                    lk.join(7000);
                    long ms = System.currentTimeMillis() - t0;
                    if (mySession != session) return;

                    if (answered.get() > before) {
                        setStatus("CONNECTED", "DNS connected: " + name + " (" + dns + ") " + ms + " ms");
                    } else if (lk.isAlive()) {
                        setStatus("PROBLEM", "DNS test timeout. Server slow ya blocked hai.");
                    } else {
                        setStatus("PROBLEM", "Server theek hai par lookup nahi gaya. Phone ka Private DNS Off karke Apply karo.");
                    }
                } catch (Exception e) {
                    if (mySession == session) setStatus("PROBLEM", "DNS test error: " + e.getMessage());
                }
            }
        }).start();
    }

    private long probe(String dns) {
        DatagramSocket s = null;
        try {
            byte[] q = {0x12, 0x34, 0x01, 0x00, 0, 1, 0, 0, 0, 0, 0, 0,
                    7, 'e', 'x', 'a', 'm', 'p', 'l', 'e', 3, 'c', 'o', 'm', 0, 0, 1, 0, 1};
            s = new DatagramSocket();
            protect(s);
            s.setSoTimeout(3000);
            long t0 = System.currentTimeMillis();
            s.send(new DatagramPacket(q, q.length, InetAddress.getByName(dns), 53));
            byte[] buf = new byte[512];
            DatagramPacket rp = new DatagramPacket(buf, buf.length);
            s.receive(rp);
            boolean ok = rp.getLength() > 12 && buf[0] == 0x12 && buf[1] == 0x34;
            return ok ? System.currentTimeMillis() - t0 : -1;
        } catch (Exception e) {
            return -1;
        } finally {
            if (s != null) s.close();
        }
    }

    private void answer(byte[] req, int ihl, int n, FileOutputStream out, String dns) {
        DatagramSocket s = null;
        try {
            int plen = n - ihl - 8;
            if (plen <= 0) return;
            s = new DatagramSocket();
            protect(s);
            s.setSoTimeout(4000);
            InetAddress server = InetAddress.getByName(dns);
            s.send(new DatagramPacket(req, ihl + 8, plen, server, 53));

            byte[] buf = new byte[4096];
            DatagramPacket rp = new DatagramPacket(buf, buf.length);
            s.receive(rp);
            answered.incrementAndGet();
            int rl = rp.getLength();

            int total = 20 + 8 + rl;
            byte[] o = new byte[total];
            o[0] = 0x45;
            o[2] = (byte) (total >> 8);
            o[3] = (byte) total;
            o[8] = 64;
            o[9] = 17;
            System.arraycopy(req, 16, o, 12, 4);
            System.arraycopy(req, 12, o, 16, 4);
            int ck = checksum(o, 0, 20);
            o[10] = (byte) (ck >> 8);
            o[11] = (byte) ck;
            o[20] = 0;
            o[21] = 53;
            o[22] = req[ihl];
            o[23] = req[ihl + 1];
            int ul = 8 + rl;
            o[24] = (byte) (ul >> 8);
            o[25] = (byte) ul;
            System.arraycopy(buf, 0, o, 28, rl);

            synchronized (out) {
                out.write(o);
            }
        } catch (Exception e) {
        } finally {
            if (s != null) s.close();
        }
    }

    private static int checksum(byte[] b, int off, int len) {
        long sum = 0;
        for (int i = 0; i < len; i += 2) {
            int w = ((b[off + i] & 0xFF) << 8) | ((i + 1 < len) ? (b[off + i + 1] & 0xFF) : 0);
            sum += w;
        }
        while ((sum >> 16) != 0) sum = (sum & 0xFFFF) + (sum >> 16);
        return (int) (~sum & 0xFFFF);
    }

    private void toast(final String m) {
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override
            public void run() {
                Toast.makeText(getApplicationContext(), m, Toast.LENGTH_LONG).show();
            }
        });
    }

    private void shutdown(boolean resetStatus) {
        session++;
        stop = true;
        running = false;
        active = "";
        if (resetStatus || !"PROBLEM".equals(status)) {
            status = "IDLE";
            statusMsg = "";
        }
        try { if (tun != null) tun.close(); } catch (Exception e) {}
        tun = null;
        if (pool != null) pool.shutdownNow();
        pool = null;
        reader = null;
    }

    @Override
    public void onRevoke() {
        shutdown(true);
        stopSelf();
    }

    @Override
    public void onDestroy() {
        shutdown(false);
        super.onDestroy();
    }
}