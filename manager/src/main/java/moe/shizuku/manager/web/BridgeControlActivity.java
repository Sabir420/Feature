package moe.shizuku.manager.web;

import android.Manifest;
import android.app.Activity;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import androidx.lifecycle.Observer;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import moe.shizuku.manager.adb.AdbMdns;
import moe.shizuku.manager.authorization.AuthorizationManager;
import moe.shizuku.manager.starter.StarterActivity;
import moe.shizuku.manager.utils.EnvironmentUtils;
import rikka.shizuku.Shizuku;

/**
 * Hidden, no-UI entry point for other apps (Sketchware etc.).
 * Commands (intent action) + extra "key":
 *   BRIDGE_START, BRIDGE_STOP, BRIDGE_STATUS, BRIDGE_START_ALL (bridge + original Shizuku), ORIG_START, ORIG_STOP
 * Result extras (startActivityForResult): command, success, running, message.
 * Needs: paired once, and (to switch wireless debugging on by itself) the "auto switch" enabled in Sabir Bridge.
 */
public class BridgeControlActivity extends Activity {
    private static final String ORIG = "moe.shizuku.privileged.api";
    private static int fails;
    private static long windowStart, lockUntil, lastTs;
    private static String lastKey = "";

    private final Handler ui = new Handler(Looper.getMainLooper());
    private String cmd = "";
    private AdbMdns mdns;
    private boolean started, finished;
    private String outExtra = "";
    private int exitExtra = -1;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Intent in = getIntent();
        cmd = in.getAction() == null ? "" : in.getAction();
        if (cmd.equals("BRIDGE_ME")) {
            String who = getCallingPackage();
            boolean ok = TrustStore.isAllowedNow(this, who);
            done(ok, (ok ? "ALLOWED:" : "NOT_ALLOWED:") + who);
            return;
        }
        // BRIDGE_RUN has its own allow check (same key / Apps tab / one Allow box); other commands need the key or an allowed app
        if (!cmd.equals("BRIDGE_RUN") && !TrustStore.isAllowedNow(this, getCallingPackage()) && !auth(in)) {
            done(false, "UNAUTHORIZED");
            return;
        }
        synchronized (BridgeControlActivity.class) {
            long now = SystemClock.elapsedRealtime();
            if (!cmd.equals("BRIDGE_RUN") && cmd.equals(lastKey) && now - lastTs < 700) { done(true, "DUPLICATE_IGNORED"); return; }
            lastKey = cmd; lastTs = now;
        }
        switch (cmd) {
            case "BRIDGE_RUN": runCommand(in); break;
            case "BRIDGE_STATUS": {
                boolean rn = running();
                toast(rn ? "Bridge: RUNNING" : "Bridge: NOT RUNNING");
                done(true, rn ? "RUNNING" : "NOT_RUNNING");
                break;
            }
            case "BRIDGE_START": startBridge(false); break;
            case "BRIDGE_START_ALL": startBridge(true); break;
            case "BRIDGE_STOP":
                new Thread(() -> { try { Shizuku.exit(); } catch (Throwable ignored) { } }).start();
                ui.postDelayed(() -> done(!running(), running() ? "STILL_RUNNING" : "STOPPED"), 800);
                break;
            case "ORIG_START": origStart(); break;
            case "ORIG_STOP": origStop(); break;
            default: done(false, "UNKNOWN_COMMAND");
        }
    }

    @Override protected void onDestroy() {
        stopMdns();
        super.onDestroy();
    }

    // ---------- auth ----------
    private static byte[] sha(String s) {
        try { return MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)); }
        catch (Exception e) { throw new RuntimeException(e); }
    }

    private boolean auth(Intent in) {
        long now = SystemClock.elapsedRealtime();
        synchronized (BridgeControlActivity.class) { if (now < lockUntil) return false; }
        String k = in.getStringExtra("key");
        boolean ok = k != null && MessageDigest.isEqual(sha(k), sha(BridgeKey.KEY));
        synchronized (BridgeControlActivity.class) {
            if (ok) { fails = 0; return true; }
            if (now - windowStart > 60000) { windowStart = now; fails = 0; }
            if (++fails >= 5) lockUntil = now + 60000;
        }
        return false;
    }

    // ---------- bridge ----------
    private boolean running() {
        try { return Shizuku.pingBinder(); } catch (Throwable t) { return false; }
    }

    private boolean hasSecure() {
        return checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED;
    }

    private void stopMdns() {
        try { if (mdns != null) mdns.stop(); } catch (Throwable ignored) { }
        mdns = null;
    }

    private void startBridge(final boolean withOrig) {
        if (!Integrity.ok(this)) { done(false, "MODIFIED_COPY"); return; }
        if (running()) { if (withOrig) origStartThen("ALREADY_RUNNING_ORIG_STARTED"); else done(true, "ALREADY_RUNNING"); return; }
        try {
            if (hasSecure()) {
                ContentResolver cr = getContentResolver();
                Settings.Global.putInt(cr, "adb_wifi_enabled", 1);
                Settings.Global.putInt(cr, Settings.Global.ADB_ENABLED, 1);
                Settings.Global.putLong(cr, "adb_allowed_connection_time", 0L);
            }
            int tcp = EnvironmentUtils.INSTANCE.getAdbTcpPort();
            if (tcp <= 0) tcp = tlsPortFromProp();
            if (tcp > 0) { launchStarter(tcp); waitRunning(withOrig); return; }
            if (Build.VERSION.SDK_INT < 30) { done(false, "NEEDS_ANDROID_11"); return; }
            mdns = new AdbMdns(this, AdbMdns.TLS_CONNECT, (Observer<Integer>) port -> {
                if (port == null || port < 1 || port > 65535) return;
                ui.post(() -> {
                    if (started) return;
                    started = true;
                    stopMdns();
                    launchStarter(port);
                    waitRunning(withOrig);
                });
            });
            mdns.start();
            ui.postDelayed(() -> {
                if (started) return;
                started = true;
                stopMdns();
                done(false, hasSecure() ? "NO_WIRELESS_DEBUGGING_PORT_CHECK_WIFI" : "TURN_ON_WIRELESS_DEBUGGING_FIRST");
            }, 20000);
        } catch (Throwable t) { done(false, "START_ERROR:" + t.getClass().getSimpleName()); }
    }

    private int tlsPortFromProp() {
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"getprop", "service.adb.tls.port"});
            String o = read(p.getInputStream()).trim();
            p.waitFor();
            int v = Integer.parseInt(o);
            return v > 0 && v < 65536 ? v : -1;
        } catch (Throwable t) { return -1; }
    }

    private void launchStarter(int port) {
        Intent i = new Intent(this, StarterActivity.class);
        i.putExtra(StarterActivity.EXTRA_IS_ROOT, false);
        i.putExtra(StarterActivity.EXTRA_HOST, "127.0.0.1");
        i.putExtra(StarterActivity.EXTRA_PORT, port);
        startActivity(i);
    }

    private void waitRunning(final boolean withOrig) {
        final long end = SystemClock.elapsedRealtime() + 30000;
        ui.post(new Runnable() {
            @Override public void run() {
                if (running()) { if (withOrig) origStartThen("RUNNING_ORIG_STARTED"); else done(true, "RUNNING"); }
                else if (SystemClock.elapsedRealtime() > end) done(false, "START_FAILED");
                else ui.postDelayed(this, 300);
            }
        });
    }

    // ---------- run a command for an app ----------
    /**
     * Needs startActivityForResult (Android then tells us exactly which app is calling).
     * No box for: apps signed with the same key as Sabir Bridge, apps switched ON in the Apps tab,
     * and every app when "Auto-allow" is ON in the More tab. Any other app gets one Allow / Deny box, once.
     * Optional extras: timeout (seconds; 0 or less = NO time limit, any size job runs to the end),
     * detach (true = start in the background with nohup, the app can be closed).
     * Output goes to a log file instead of a pipe, so big jobs (3-5 GB) are fast and use no memory.
     * Result extras: success (true only when exit code is 0), message, output, exit.
     */
    private void runCommand(Intent in) {
        if (!Integrity.ok(this)) { done(false, "MODIFIED_COPY"); return; }
        final String pkg = getCallingPackage();
        if (pkg == null) { toast("Sabir Bridge: caller unknown, use startActivityForResult"); done(false, "USE_START_ACTIVITY_FOR_RESULT"); return; }
        if (!TrustStore.runEnabled(this)) { toast("Sabir Bridge: commands are off (More tab)"); done(false, "COMMANDS_DISABLED_IN_BRIDGE_MORE_TAB"); return; }
        if (!running()) { toast("Sabir Bridge: bridge NOT running"); done(false, "BRIDGE_NOT_RUNNING"); return; }
        final String c = in.getStringExtra("cmd");
        if (c == null || c.trim().isEmpty()) { done(false, "NO_COMMAND"); return; }
        if (c.length() > 8000) { done(false, "COMMAND_TOO_LONG"); return; }
        // 0 (default) or less = no time limit; a positive number = kill after that many seconds
        final int timeout = in.getIntExtra("timeout", 0);
        final boolean detach = in.getBooleanExtra("detach", false);
        final boolean turbo = in.getBooleanExtra("turbo", false);
        if (TrustStore.isAllowed(this, pkg)) {
            TrustStore.autoGrantAsync(this);
            execute(pkg, c, timeout, detach, turbo);
        } else {
            askAllow(pkg, c, timeout, detach, turbo);
        }
    }

    private void askAllow(final String pkg, final String c, final int timeout, final boolean detach, final boolean turbo) {
        String label = pkg;
        try { label = String.valueOf(getPackageManager().getApplicationLabel(getPackageManager().getApplicationInfo(pkg, 0))); }
        catch (Throwable ignored) { }
        new android.app.AlertDialog.Builder(this)
                .setTitle("Allow " + label + "?")
                .setMessage(pkg + "\n\nThis app wants to run commands as the shell user through Sabir Bridge. Allow only apps you trust.")
                .setCancelable(false)
                .setPositiveButton("Allow all the time", (d, w) -> {
                    if (!TrustStore.add(this, pkg)) { toast("Sabir Bridge: cannot read app signature"); done(false, "CANNOT_READ_APP_SIGNATURE"); return; }
                    TrustStore.autoGrantAsync(this, true);
                    execute(pkg, c, timeout, detach, turbo);
                })
                .setNegativeButton("Deny", (d, w) -> { toast("Sabir Bridge: denied"); done(false, "DENIED_BY_USER"); })
                .show();
    }

    private void execute(final String pkg, final String c, final int timeout, final boolean detach, final boolean turbo) {
        final String log = logPath();
        toast(detach ? "Sabir Bridge: started (background)" : "Sabir Bridge: started");
        new Thread(() -> {
            String out = "";
            int code = -1;
            String msg;
            try {
                Object[] r = detach ? shRunDetached(c, log, turbo) : shRun(c, timeout, log, turbo);
                out = (String) r[0];
                code = (Integer) r[1];
                msg = code == 0 ? (detach ? "STARTED" : "OK") : code == -2 ? "TIMEOUT" : "EXIT_" + code;
                if (detach && code == 0) watch(log);
            } catch (Throwable t) {
                Throwable e = t.getCause() != null ? t.getCause() : t;
                msg = "RUN_ERROR:" + e.getClass().getSimpleName();
            }
            TrustStore.log(getApplicationContext(), pkg, c, msg);
            final String fo = out, fm = msg;
            final int fc = code;
            if (!detach) ui.post(() -> toast(fc == 0 ? "Sabir Bridge: SUCCESS" : "Sabir Bridge: FAILED (exit " + fc + ")"));
            ui.post(() -> { outExtra = fo; exitExtra = fc; done(fc == 0, fm); });
        }).start();
    }

    /** Log file for the running command, in our own external files dir (the shell user can write there). */
    private String logPath() {
        try {
            File d = getExternalFilesDir(null);
            if (d == null) d = getFilesDir();
            if (!d.exists()) d.mkdirs();
            return new File(d, "run.log").getAbsolutePath();
        } catch (Throwable t) { return "/data/local/tmp/sabir_run.log"; }
    }

    /**
     * Keeps a big job from freezing the phone: lowest I/O priority (best effort) and low CPU priority,
     * only when the device has ionice / nice. Throughput stays the same, the UI stays smooth.
     */
    private static final String NICE_ON =
            "N=''; "
            + "command -v ionice >/dev/null 2>&1 && ionice -c 2 -n 7 true >/dev/null 2>&1 && N='ionice -c 2 -n 7'; "
            + "command -v nice >/dev/null 2>&1 && nice -n 10 true >/dev/null 2>&1 && N=\"$N nice -n 10\"; ";
    /** turbo: no priority lowering at all, the job gets the full storage bandwidth. */
    private static final String NICE_OFF = "N=''; ";

    /**
     * Runs a command through the bridge with all output going to a file, so nothing is piped through
     * the app: fast on low-end devices, no memory use, and the job can be any size (3-5 GB is fine).
     * timeoutSec <= 0 means no time limit at all. Returns {last lines of the log, exit code; -2 = timeout}.
     */
    private Object[] shRun(String command, final int timeoutSec, final String log, final boolean turbo) throws Exception {
        final String f = "/data/local/tmp/sabir_cmd_" + System.currentTimeMillis() + ".sh";
        final String script = "printf '%s\\n' \"$1\" > '" + f + "'; " + (turbo ? NICE_OFF : NICE_ON)
                + "$N sh '" + f + "' > '" + log + "' 2>&1; "
                + "echo \"EXIT $?\" >> '" + log + "'; rm -f '" + f + "'";
        Method m = Shizuku.class.getDeclaredMethod("newProcess", String[].class, String[].class, String.class);
        m.setAccessible(true);
        final Process p = (Process) m.invoke(null, new Object[]{new String[]{"sh", "-c", script, "sh", command}, null, null});
        final boolean[] timedOut = {false};
        Thread wd = null;
        if (timeoutSec > 0) {
            wd = new Thread(() -> {
                try { Thread.sleep(timeoutSec * 1000L); timedOut[0] = true; p.destroy(); } catch (InterruptedException ignored) { }
            });
            wd.start();
        }
        Thread et = new Thread(() -> { try { drain(p.getErrorStream()); } catch (Throwable ignored) { } });
        et.start();
        drain(p.getInputStream());
        int code = p.waitFor();
        if (wd != null) wd.interrupt();
        et.join(500);
        return new Object[]{tail(log, 16000), timedOut[0] ? -2 : code};
    }

    /** Same command, but started with nohup so it keeps running at full speed even if this app is closed. */
    private Object[] shRunDetached(String command, final String log, final boolean turbo) throws Exception {
        final String f = "/data/local/tmp/sabir_cmd_" + System.currentTimeMillis() + ".sh";
        final String script = "printf '%s\\n' \"$1\" > '" + f + "'; " + (turbo ? NICE_OFF : NICE_ON)
                + "nohup sh -c \"$N sh '" + f + "' > '" + log + "' 2>&1; echo EXIT \\$? >> '" + log + "'; rm -f '" + f + "'\" "
                + "</dev/null >/dev/null 2>&1 & echo STARTED";
        Method m = Shizuku.class.getDeclaredMethod("newProcess", String[].class, String[].class, String.class);
        m.setAccessible(true);
        Process p = (Process) m.invoke(null, new Object[]{
                new String[]{"sh", "-c", script, "sh", command},
                null, null});
        String out = read(p.getInputStream()).trim();
        p.waitFor();
        return new Object[]{out, 0};
    }

    /** Waits for a background command to write its EXIT line, then shows a toast. Best effort. */
    private void watch(final String log) {
        new Thread(() -> {
            long end = System.currentTimeMillis() + 12 * 3600 * 1000L;
            while (System.currentTimeMillis() < end) {
                String last = lastLine(tail(log, 600));
                if (last.startsWith("EXIT ")) {
                    final String ec = last.substring(5).trim();
                    ui.post(() -> toast("0".equals(ec) ? "Sabir Bridge: SUCCESS" : "Sabir Bridge: FAILED (exit " + ec + ")"));
                    return;
                }
                try { Thread.sleep(1500); } catch (InterruptedException e) { return; }
            }
        }).start();
    }

    private static String lastLine(String s) {
        if (s == null) return "";
        s = s.trim();
        int i = s.lastIndexOf('\n');
        return i < 0 ? s : s.substring(i + 1).trim();
    }

    private static void drain(InputStream in) {
        try {
            byte[] b = new byte[131072]; // 128 KB buffer
            while (in.read(b) > 0) { }
        } catch (Throwable ignored) { }
        try { in.close(); } catch (Throwable ignored) { }
    }

    /** Last maxBytes of a file as text; nothing beyond that is held in memory. */
    private static String tail(String path, int maxBytes) {
        RandomAccessFile f = null;
        try {
            f = new RandomAccessFile(path, "r");
            long len = f.length();
            long from = Math.max(0, len - maxBytes);
            f.seek(from);
            byte[] b = new byte[(int) (len - from)];
            f.readFully(b);
            String s = new String(b, StandardCharsets.UTF_8);
            if (from > 0) s = "..." + s;
            return s.trim();
        } catch (Throwable t) {
            return "";
        } finally {
            try { if (f != null) f.close(); } catch (Throwable ignored) { }
        }
    }

    /** Copies one file with a 128 KB buffer: fast and low on memory. */
    static void copyFile(File from, File to) throws Exception {
        InputStream in = new java.io.FileInputStream(from);
        java.io.OutputStream out = new java.io.FileOutputStream(to);
        try {
            byte[] buf = new byte[131072]; // 128 KB buffer for fast copy
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
        } finally {
            try { in.close(); } catch (Throwable ignored) { }
            try { out.close(); } catch (Throwable ignored) { }
        }
    }

    private void toast(final String msg) {
        try {
            ui.post(() -> {
                try { android.widget.Toast.makeText(getApplicationContext(), msg, android.widget.Toast.LENGTH_SHORT).show(); }
                catch (Throwable ignored) { }
            });
        } catch (Throwable ignored) { }
    }

    // ---------- original Shizuku (separate app) ----------
    private static String read(InputStream in) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] b = new byte[4096];
        int n;
        while ((n = in.read(b)) > 0) o.write(b, 0, n);
        return new String(o.toByteArray(), StandardCharsets.UTF_8);
    }

    private String sh(String command) throws Exception {
        Method m = Shizuku.class.getDeclaredMethod("newProcess", String[].class, String[].class, String.class);
        m.setAccessible(true);
        Process p = (Process) m.invoke(null, new Object[]{new String[]{"sh", "-c", command}, null, null});
        String o = read(p.getInputStream());
        String e = read(p.getErrorStream());
        int c = p.waitFor();
        return (o + e).trim() + (c == 0 ? "" : " (exit " + c + ")");
    }

    private static boolean pids(String out) { return out != null && out.matches("\\d+(\\s+\\d+)*"); }

    private void origStart() { origStartThen("ORIG_STARTED"); }

    private void origStartThen(final String okMsg) {
        if (!Integrity.ok(this)) { done(false, "MODIFIED_COPY"); return; }
        if (!running()) { done(false, "START_BRIDGE_FIRST"); return; }
        new Thread(() -> {
            String res;
            boolean ok = false;
            try {
                if (!pids(sh("pidof sabir_bridge"))) res = "RESTART_BRIDGE_ONCE";
                else {
                    String c = "apk=$(pm path " + ORIG + " | grep base.apk | head -n1 | sed 's/package://'); "
                            + "if [ -z \"$apk\" ]; then echo NOT_INSTALLED; exit 3; fi; "
                            + "dir=$(dirname \"$apk\"); lib=$(ls -d \"$dir\"/lib/*/libshizuku.so 2>/dev/null | head -n1); "
                            + "if [ -z \"$lib\" ]; then echo NO_NATIVE_LIB; exit 4; fi; "
                            + "\"$lib\" --apk=\"$apk\" > /data/local/tmp/sabir_orig.log 2>&1; sleep 1; tail -n 3 /data/local/tmp/sabir_orig.log";
                    String out = sh(c);
                    ok = !out.contains("NOT_INSTALLED") && !out.contains("NO_NATIVE_LIB") && !out.contains("(exit");
                    res = ok ? okMsg : "ORIG_FAILED: " + out.replace('\n', ' ');
                }
            } catch (Throwable t) { res = "ORIG_ERROR:" + t.getClass().getSimpleName(); }
            final boolean fo = ok;
            final String fr = res;
            ui.post(() -> done(fo, fr));
        }).start();
    }

    private void origStop() {
        if (!running()) { done(false, "START_BRIDGE_FIRST"); return; }
        new Thread(() -> {
            String res;
            boolean ok = false;
            try {
                if (!pids(sh("pidof sabir_bridge"))) res = "RESTART_BRIDGE_ONCE";
                else { sh("kill $(pidof shizuku_server) 2>&1"); ok = true; res = "ORIG_STOPPED"; }
            } catch (Throwable t) { res = "ORIG_ERROR:" + t.getClass().getSimpleName(); }
            final boolean fo = ok;
            final String fr = res;
            ui.post(() -> done(fo, fr));
        }).start();
    }

    private void done(boolean ok, String msg) {
        if (finished) return;
        finished = true;
        Intent r = new Intent();
        r.putExtra("command", cmd);
        r.putExtra("success", ok);
        r.putExtra("message", msg);
        r.putExtra("running", running());
        r.putExtra("output", outExtra);
        r.putExtra("exit", exitExtra);
        setResult(ok ? RESULT_OK : RESULT_CANCELED, r);
        finish();
        overridePendingTransition(0, 0);
    }
}
