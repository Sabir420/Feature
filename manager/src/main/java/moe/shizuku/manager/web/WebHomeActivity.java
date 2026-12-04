package moe.shizuku.manager.web;

import android.Manifest;
import android.app.Activity;
import android.app.ActivityManager;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.WindowInsets;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import androidx.lifecycle.Observer;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.net.ConnectException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import moe.shizuku.manager.MainActivity;
import moe.shizuku.manager.ShizukuSettings;
import moe.shizuku.manager.adb.AdbInvalidPairingCodeException;
import moe.shizuku.manager.adb.AdbKey;
import moe.shizuku.manager.adb.AdbMdns;
import moe.shizuku.manager.adb.AdbPairingClient;
import moe.shizuku.manager.adb.AdbPairingService;
import moe.shizuku.manager.adb.PreferenceAdbKeyStore;
import moe.shizuku.manager.authorization.AuthorizationManager;
import moe.shizuku.manager.starter.StarterActivity;
import moe.shizuku.manager.utils.EnvironmentUtils;
import rikka.shizuku.Shizuku;

/** Premium HTML front-end for Sabir Bridge. All real work is done by the existing manager classes. */
public class WebHomeActivity extends Activity {
    private WebView wv;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile int pairPort = -1;
    private volatile boolean pairBusy, paired;
    private volatile String pairResult = "", note = "";
    private volatile String pairHost = "";
    private NsdManager nsd;
    private NsdManager.DiscoveryListener pairListener;
    private AdbMdns connectMdns;
    private volatile long origTs;
    private volatile boolean origRun, bridgeNamed;
    private volatile String origOut = "";

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);

        wv = new WebView(this);
        wv.setBackgroundColor(0xFF070A18);
        setContentView(wv);
        // Keep the page clear of the status bar / navigation bar (Android 15+ draws apps edge to edge)
        if (Build.VERSION.SDK_INT >= 30) {
            wv.setOnApplyWindowInsetsListener((v, insets) -> {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                return WindowInsets.CONSUMED;
            });
        } else {
            wv.setFitsSystemWindows(true);
        }
        WebSettings s = wv.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(false);
        s.setAllowFileAccessFromFileURLs(false);
        s.setAllowUniversalAccessFromFileURLs(false);
        s.setAllowContentAccess(false);
        wv.addJavascriptInterface(new Bridge(), "Android");
        wv.setWebViewClient(new WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if ("icon.fw".equals(u.getHost())) {
                    byte[] png = icon(u.getLastPathSegment());
                    if (png != null) return new WebResourceResponse("image/png", null, new ByteArrayInputStream(png));
                }
                return null;
            }
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                return !r.getUrl().toString().startsWith("file:///android_asset/");
            }
        });
        wv.loadUrl("file:///android_asset/web/index.html");
    }

    @Override protected void onPause() {
        super.onPause();
        if (wv != null) { wv.onPause(); wv.pauseTimers(); } // no background work on weak phones
    }

    @Override protected void onResume() {
        super.onResume();
        if (wv != null) { wv.onResume(); wv.resumeTimers(); }
    }

    /** Lite mode = no blur / animations. Automatic on low-memory phones, can be changed in More. */
    private boolean lite() {
        SharedPreferences p = getSharedPreferences("web", MODE_PRIVATE);
        if (p.contains("lite")) return p.getBoolean("lite", false);
        try {
            ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            return am.isLowRamDevice() || am.getMemoryClass() <= 192 || mi.totalMem < 4L * 1024 * 1024 * 1024;
        } catch (Throwable t) { return false; }
    }

    /** Port of wireless debugging, if this phone lets apps read it. */
    private int tlsPortFromProp() {
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"getprop", "service.adb.tls.port"});
            String o = read(p.getInputStream()).trim();
            p.waitFor();
            int v = Integer.parseInt(o);
            return v > 0 && v < 65536 ? v : -1;
        } catch (Throwable t) { return -1; }
    }

    @Override protected void onDestroy() {
        stopMdns();
        if (wv != null) { wv.removeJavascriptInterface("Android"); wv.destroy(); }
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        wv.evaluateJavascript("(window.goBack?window.goBack():false)", v -> {
            if (!"true".equals(v)) finish();
        });
    }

    private byte[] icon(String pkg) {
        try {
            Drawable d = getPackageManager().getApplicationIcon(pkg);
            int sz = 96;
            Bitmap bm = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888);
            d.setBounds(0, 0, sz, sz);
            d.draw(new Canvas(bm));
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            bm.compress(Bitmap.CompressFormat.PNG, 100, o);
            bm.recycle();
            return o.toByteArray();
        } catch (Throwable t) { return null; }
    }

    private void stopMdns() {
        stopPairDiscovery();
        try { if (connectMdns != null) connectMdns.stop(); } catch (Throwable ignored) { }
        connectMdns = null;
    }

    /** Own discovery of the pairing service (no "is the port free on 127.0.0.1" filter, which hides it on some phones). */
    private void startPairDiscovery() {
        if (Build.VERSION.SDK_INT < 30 || pairListener != null) return;
        try {
            nsd = (NsdManager) getSystemService(Context.NSD_SERVICE);
            pairListener = new NsdManager.DiscoveryListener() {
                @Override public void onDiscoveryStarted(String t) { }
                @Override public void onStartDiscoveryFailed(String t, int e) { note = "Auto search failed (" + e + "). Type the port by hand."; pairListener = null; }
                @Override public void onDiscoveryStopped(String t) { }
                @Override public void onStopDiscoveryFailed(String t, int e) { }
                @Override public void onServiceFound(NsdServiceInfo info) { resolvePair(info, 0); }
                @Override public void onServiceLost(NsdServiceInfo info) { pairPort = -1; pairHost = ""; }
            };
            nsd.discoverServices("_adb-tls-pairing._tcp", NsdManager.PROTOCOL_DNS_SD, pairListener);
        } catch (Throwable t) { note = "Auto search failed: " + t; pairListener = null; }
    }

    @SuppressWarnings("deprecation")
    private void resolvePair(final NsdServiceInfo info, final int attempt) {
        try {
            nsd.resolveService(info, new NsdManager.ResolveListener() {
                @Override public void onResolveFailed(NsdServiceInfo i, int e) {
                    if (attempt < 4) ui.postDelayed(() -> resolvePair(info, attempt + 1), 400);
                }
                @Override public void onServiceResolved(NsdServiceInfo i) {
                    pairPort = i.getPort();
                    pairHost = i.getHost() == null ? "" : i.getHost().getHostAddress();
                }
            });
        } catch (Throwable ignored) { }
    }

    private void stopPairDiscovery() {
        try { if (nsd != null && pairListener != null) nsd.stopServiceDiscovery(pairListener); } catch (Throwable ignored) { }
        pairListener = null;
        pairPort = -1;
        pairHost = "";
    }

    private static List<String> localAddrs() {
        List<String> l = new ArrayList<>();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces()))
                for (InetAddress a : Collections.list(ni.getInetAddresses()))
                    if (!a.isLoopbackAddress() && a instanceof Inet4Address) l.add(a.getHostAddress());
        } catch (Throwable ignored) { }
        return l;
    }

    /** Accepts "32913" or "10.208.184.251:32913". Returns {host, port} or null. */
    private static String[] parseTarget(String t) {
        String x = t == null ? "" : t.trim();
        if (x.isEmpty()) return new String[]{"", "0"};
        try {
            int c = x.lastIndexOf(':');
            String host = c > 0 ? x.substring(0, c).trim() : "";
            int port = Integer.parseInt(c >= 0 ? x.substring(c + 1).trim() : x);
            if (port < 1 || port > 65535) return null;
            return new String[]{host, String.valueOf(port)};
        } catch (NumberFormatException e) { return null; }
    }

    /** Some phone brands block shell permissions until one Developer options switch is set (seen in the official Shizuku guide). */
    private String vendorTip() {
        String m = (Build.MANUFACTURER + " " + Build.BRAND).toLowerCase(Locale.ROOT);
        if (m.contains("oppo") || m.contains("oneplus") || m.contains("realme")) return "Turn ON \"Disable permission monitoring\" in Developer options (near the end of the list).";
        if (m.contains("infinix") || m.contains("tecno") || m.contains("itel")) return "Turn ON \"Disable permission monitoring\" in Developer options.";
        if (m.contains("xiaomi") || m.contains("redmi") || m.contains("poco")) return "Turn ON \"USB debugging (Security settings)\" in Developer options.";
        if (m.contains("meizu")) return "Turn OFF \"Flyme payment protection\" in Developer options.";
        if (m.contains("vivo") || m.contains("iqoo")) return "Developer options > Running services > Permission monitoring > Stop.";
        return "";
    }

    private boolean hasSecure() {
        return checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED;
    }

    private static String read(InputStream in) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] b = new byte[4096];
        int n;
        while ((n = in.read(b)) > 0) o.write(b, 0, n);
        return new String(o.toByteArray(), StandardCharsets.UTF_8);
    }

    /** Runs a shell command through the bridge itself (shell user). Needs the bridge to be running. */
    private String sh(String command) throws Exception {
        Method m = Shizuku.class.getDeclaredMethod("newProcess", String[].class, String[].class, String.class);
        m.setAccessible(true);
        Process p = (Process) m.invoke(null, new Object[]{new String[]{"sh", "-c", command}, null, null});
        String o = read(p.getInputStream());
        String e = read(p.getErrorStream());
        int c = p.waitFor();
        return (o + e).trim() + (c == 0 ? "" : " (exit " + c + ")");
    }

    private void openDevSettings(boolean wirelessPage) {
        Intent i = new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS);
        i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        if (wirelessPage) i.putExtra(":settings:fragment_args_key", "toggle_adb_wireless");
        try { startActivity(i); } catch (ActivityNotFoundException e) {
            try { startActivity(new Intent(Settings.ACTION_DEVICE_INFO_SETTINGS)); } catch (Throwable ignored) { }
        }
    }

    private void launchStarter(int port) {
        Intent i = new Intent(this, StarterActivity.class);
        i.putExtra(StarterActivity.EXTRA_IS_ROOT, false);
        i.putExtra(StarterActivity.EXTRA_HOST, "127.0.0.1");
        i.putExtra(StarterActivity.EXTRA_PORT, port);
        startActivity(i);
    }

    private class Bridge {
        @JavascriptInterface public String status() {
            try {
                JSONObject o = new JSONObject();
                boolean running = false;
                try { running = Shizuku.pingBinder(); } catch (Throwable ignored) { }
                o.put("running", running);
                if (running) TrustStore.autoGrantAsync(WebHomeActivity.this);
                if (running) {
                    try { o.put("version", Shizuku.getVersion()); o.put("uid", Shizuku.getUid()); } catch (Throwable ignored) { }
                }
                ContentResolver cr = getContentResolver();
                o.put("sdk", Build.VERSION.SDK_INT);
                if (hasSecure()) {
                    try { if (Settings.Global.getLong(cr, "adb_allowed_connection_time", -1L) != 0L) Settings.Global.putLong(cr, "adb_allowed_connection_time", 0L); } catch (Throwable ignored) { }
                }
                o.put("secure", hasSecure());
                o.put("devOptions", Settings.Global.getInt(cr, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1);
                o.put("usb", Settings.Global.getInt(cr, Settings.Global.ADB_ENABLED, 0) == 1);
                o.put("wifi", Settings.Global.getInt(cr, "adb_wifi_enabled", 0) == 1);
                o.put("pairPort", pairPort);
                o.put("pairHost", pairHost);
                o.put("pairBusy", pairBusy);
                o.put("paired", paired || getSharedPreferences("web", MODE_PRIVATE).getBoolean("paired", false));
                o.put("vendorTip", vendorTip());
                boolean intact = Integrity.ok(WebHomeActivity.this);
                o.put("blocked", !intact);
                if (!intact) note = "This copy was modified. Get the original from @sabir_owner on Telegram.";
                o.put("pairResult", pairResult);
                o.put("note", note);
                return o.toString();
            } catch (Throwable t) { return "{}"; }
        }

        private JSONObject appItem(PackageManager pm, String pkg, android.content.pm.ApplicationInfo ai, boolean allowed, boolean api) throws Exception {
            boolean locked = TrustStore.isFixed(WebHomeActivity.this, pkg);
            JSONObject o = new JSONObject();
            o.put("pkg", pkg);
            o.put("name", String.valueOf(pm.getApplicationLabel(ai)));
            o.put("uid", ai.uid);
            o.put("allowed", allowed || locked);
            o.put("locked", locked);
            o.put("api", api);
            return o;
        }

        /** Apps that use the Shizuku API + every normal installed app. Switch ON = allowed (commands + automatic API access). */
        @JavascriptInterface public String apps() {
            try {
                final PackageManager pm = getPackageManager();
                final Context ctx = WebHomeActivity.this;
                List<JSONObject> items = new ArrayList<>();
                java.util.HashSet<String> seen = new java.util.HashSet<>();
                boolean running = false;
                try { running = Shizuku.pingBinder(); } catch (Throwable ignored) { }
                if (running) {
                    try {
                        for (PackageInfo pi : AuthorizationManager.INSTANCE.getPackages()) {
                            if (pi.applicationInfo == null || !seen.add(pi.packageName)) continue;
                            boolean on = TrustStore.isTrusted(ctx, pi.packageName)
                                    || AuthorizationManager.INSTANCE.granted(pi.packageName, pi.applicationInfo.uid);
                            items.add(appItem(pm, pi.packageName, pi.applicationInfo, on, true));
                        }
                    } catch (Throwable ignored) { }
                }
                for (android.content.pm.ApplicationInfo ai : pm.getInstalledApplications(0)) {
                    if ((ai.flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0) continue;
                    if (ai.packageName.equals(getPackageName()) || !seen.add(ai.packageName)) continue;
                    items.add(appItem(pm, ai.packageName, ai, TrustStore.isTrusted(ctx, ai.packageName), TrustStore.declaresApi(ctx, ai.packageName)));
                }
                Collections.sort(items, (x, y) -> {
                    boolean ax = x.optBoolean("allowed"), ay = y.optBoolean("allowed");
                    if (ax != ay) return ax ? -1 : 1;
                    return x.optString("name").compareToIgnoreCase(y.optString("name"));
                });
                JSONArray out = new JSONArray();
                for (JSONObject o : items) out.put(o);
                return out.toString();
            } catch (Throwable t) { return "[]"; }
        }

        @JavascriptInterface public String setApp(String pkg, int uid, boolean allow) {
            try {
                if (pkg == null || pkg.isEmpty()) return "ERR: no package";
                Context ctx = WebHomeActivity.this;
                if (allow) {
                    if (!TrustStore.add(ctx, pkg)) return "ERR: cannot read the app signature";
                    if (TrustStore.declaresApi(ctx, pkg)) {
                        try { AuthorizationManager.INSTANCE.grant(pkg, uid); } catch (Throwable ignored) { }
                    }
                } else {
                    TrustStore.remove(ctx, pkg);
                    try { AuthorizationManager.INSTANCE.revoke(pkg, uid); }
                    catch (Throwable t) { return "Trust removed. Start the bridge to finish removing API access."; }
                }
                return "OK";
            } catch (Throwable t) { return "ERR: " + t.getMessage(); }
        }

        @JavascriptInterface public String pins() { return TrustStore.pinsJson(WebHomeActivity.this); }

        @JavascriptInterface public String addPin(String pkg, String fp) { return TrustStore.addPin(WebHomeActivity.this, pkg, fp); }

        @JavascriptInterface public void removePin(String pkg) { TrustStore.removePin(WebHomeActivity.this, pkg); }

        @JavascriptInterface public String addFromClipboard() {
            try {
                android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                android.content.ClipData cd = cm.getPrimaryClip();
                CharSequence t = (cd != null && cd.getItemCount() > 0) ? cd.getItemAt(0).coerceToText(WebHomeActivity.this) : null;
                return TrustStore.addFromText(WebHomeActivity.this, t == null ? null : t.toString());
            } catch (Throwable t) { return "Cannot read clipboard"; }
        }

        @JavascriptInterface public boolean runEnabled() { return TrustStore.runEnabled(WebHomeActivity.this); }

        @JavascriptInterface public void setRunEnabled(boolean on) { TrustStore.setRunEnabled(WebHomeActivity.this, on); }

        @JavascriptInterface public boolean openMode() { return TrustStore.openMode(WebHomeActivity.this); }

        @JavascriptInterface public void setOpenMode(boolean on) { TrustStore.setOpenMode(WebHomeActivity.this, on); }

        @JavascriptInterface public String runLog() { return TrustStore.logJson(WebHomeActivity.this); }

        @JavascriptInterface public void clearRunLog() { TrustStore.clearLog(WebHomeActivity.this); }

        @JavascriptInterface public void openAbout() {
            try { startActivity(new Intent(Settings.ACTION_DEVICE_INFO_SETTINGS)); } catch (Throwable ignored) { }
        }
        @JavascriptInterface public void openDev() { openDevSettings(false); }
        @JavascriptInterface public void openWireless() { openDevSettings(true); }

        /** Switch USB / Wireless debugging from inside the app. Needs WRITE_SECURE_SETTINGS (see grantSecure). */
        @JavascriptInterface public String setDebugging(boolean usb, boolean wifi) {
            if (!hasSecure()) return "NEEDS_SECURE";
            try {
                ContentResolver cr = getContentResolver();
                Settings.Global.putInt(cr, Settings.Global.ADB_ENABLED, usb ? 1 : 0);
                Settings.Global.putInt(cr, "adb_wifi_enabled", wifi ? 1 : 0);
                if (wifi) Settings.Global.putLong(cr, "adb_allowed_connection_time", 0L);
                return "OK";
            } catch (Throwable t) { return "ERR: " + t.getMessage(); }
        }

        /** While the bridge is running, give this app the secure-settings permission so it can toggle debugging itself. */
        @JavascriptInterface public String grantSecure() {
            boolean running = false;
            try { running = Shizuku.pingBinder(); } catch (Throwable ignored) { }
            if (!running) return "START_FIRST";
            new Thread(() -> {
                try {
                    String r = sh("pm grant " + getPackageName() + " android.permission.WRITE_SECURE_SETTINGS");
                    String tip = vendorTip();
                    note = hasSecure() ? "Auto debugging switch enabled" : "Grant failed: " + r + (tip.isEmpty() ? "" : "  Phone setting needed: " + tip);
                } catch (Throwable t) { note = "Grant failed: " + t; }
            }).start();
            return "WORKING";
        }

        @JavascriptInterface public void pairSearch(boolean on) {
            ui.post(() -> { if (on) startPairDiscovery(); else stopPairDiscovery(); });
        }

        /** Completes pairing. target = "" (auto), "32913" or "10.208.184.251:32913" as shown in the Pair with device dialog. */
        @JavascriptInterface public String pair(String code, String target) {
            final String c = code == null ? "" : code.trim();
            if (!c.matches("\\d{6}")) return "BAD_CODE";
            String[] t = parseTarget(target);
            if (t == null) return "BAD_PORT";
            String h = t[0];
            int p = Integer.parseInt(t[1]);
            if (p <= 0) { p = pairPort; h = pairHost; }
            if (p <= 0) return "NO_PORT";
            if (pairBusy) return "BUSY";
            final int port = p;
            final String host = h;
            pairBusy = true;
            pairResult = "";
            new Thread(() -> {
                LinkedHashSet<String> hosts = new LinkedHashSet<>();
                if (host != null && !host.isEmpty()) hosts.add(host);
                hosts.add("127.0.0.1");
                hosts.addAll(localAddrs());
                String last = "no host reachable";
                try {
                    AdbKey key = new AdbKey(new PreferenceAdbKeyStore(ShizukuSettings.getPreferences()), "shizuku");
                    for (String hst : hosts) {
                        AdbPairingClient client = null;
                        try {
                            client = new AdbPairingClient(hst, port, c, key);
                            boolean ok = client.start();
                            paired = ok;
                            pairResult = ok ? "OK" : "ERR: pairing failed";
                            return;
                        } catch (Throwable t2) {
                            if (t2 instanceof AdbInvalidPairingCodeException) { pairResult = "ERR: wrong pairing code"; return; }
                            last = hst + " -> " + t2.getClass().getSimpleName();
                        } finally {
                            try { if (client != null) client.close(); } catch (Throwable ignored) { }
                        }
                    }
                    pairResult = "ERR: could not reach the pairing port (" + last + "). Keep the Pair with device dialog open and check the port.";
                } catch (Throwable t3) {
                    pairResult = "ERR: " + t3;
                } finally {
                    pairBusy = false;
                }
            }).start();
            return "WORKING";
        }

        /** Notification with a text box: type "port code" while the Pair with device box stays open. */
        @JavascriptInterface public void pairNotify() {
            ui.post(() -> {
                try { PairNotification.show(WebHomeActivity.this, PairNotification.DEFAULT_TEXT, true, false); }
                catch (Throwable t) { note = "Notification failed: " + t; }
            });
        }

        @JavascriptInterface public void start() {
            ui.post(() -> {
                if (!Integrity.ok(WebHomeActivity.this)) { note = "This copy was modified. Get the original from @sabir_owner on Telegram."; return; }
                try {
                    if (hasSecure()) {
                        ContentResolver cr = getContentResolver();
                        Settings.Global.putInt(cr, "adb_wifi_enabled", 1);
                        Settings.Global.putInt(cr, Settings.Global.ADB_ENABLED, 1);
                        Settings.Global.putLong(cr, "adb_allowed_connection_time", 0L);
                    }
                    int tcp = EnvironmentUtils.INSTANCE.getAdbTcpPort();
                    if (tcp > 0) { launchStarter(tcp); return; }
                    int tls = tlsPortFromProp();
                    if (tls > 0) { launchStarter(tls); return; }
                    if (Build.VERSION.SDK_INT < 30) { note = "Android 11+ needed for wireless start"; return; }
                    if (connectMdns != null) connectMdns.stop();
                    note = "Looking for wireless debugging... (turn it ON in developer options)";
                    connectMdns = new AdbMdns(WebHomeActivity.this, AdbMdns.TLS_CONNECT, (Observer<Integer>) port -> {
                        if (port == null || port < 1 || port > 65535) return;
                        ui.post(() -> {
                            if (connectMdns != null) { connectMdns.stop(); connectMdns = null; }
                            note = "";
                            launchStarter(port);
                        });
                    });
                    connectMdns.start();
                } catch (Throwable t) { note = "Start failed: " + t; }
            });
        }

        /** Start with a port typed by hand: "44871" or "10.208.184.251:44871" (Wireless debugging main screen). */
        @JavascriptInterface public String startPort(String target) {
            if (!Integrity.ok(WebHomeActivity.this)) return "BLOCKED";
            String[] t = parseTarget(target);
            if (t == null) return "BAD_PORT";
            final int port = Integer.parseInt(t[1]);
            if (port <= 0) return "NO_PORT";
            ui.post(() -> launchStarter(port));
            return "OK";
        }

        @JavascriptInterface public void stop() {
            new Thread(() -> { try { Shizuku.exit(); } catch (Throwable ignored) { } }).start();
        }

        // ---------- Original Shizuku (separate app) controlled through this bridge ----------
        private static final String ORIG = "moe.shizuku.privileged.api";

        private boolean pids(String out) { return out != null && out.matches("\\d+(\\s+\\d+)*"); }

        private boolean bridgeRunning() {
            try { return Shizuku.pingBinder(); } catch (Throwable t) { return false; }
        }

        @JavascriptInterface public String orig() {
            try {
                JSONObject o = new JSONObject();
                try {
                    android.content.pm.PackageInfo pi = getPackageManager().getPackageInfo(ORIG, 0);
                    o.put("installed", true);
                    o.put("version", pi.versionName);
                } catch (PackageManager.NameNotFoundException e) { o.put("installed", false); }
                boolean running = bridgeRunning();
                long now = System.currentTimeMillis();
                if (running && now - origTs > 2500) {
                    origTs = now;
                    try {
                        origRun = pids(sh("pidof shizuku_server"));
                        bridgeNamed = pids(sh("pidof sabir_bridge"));
                    } catch (Throwable ignored) { }
                }
                o.put("bridge", running);
                o.put("running", running && origRun);
                o.put("bridgeNamed", bridgeNamed);
                o.put("out", origOut);
                o.put("auto", getSharedPreferences("web", MODE_PRIVATE).getBoolean("auto_orig", true));
                return o.toString();
            } catch (Throwable t) { return "{}"; }
        }

        @JavascriptInterface public String origStart() {
            if (!Integrity.ok(WebHomeActivity.this)) return "BLOCKED";
            if (!bridgeRunning()) return "START_BRIDGE";
            if (!bridgeNamed) {
                try { bridgeNamed = pids(sh("pidof sabir_bridge")); } catch (Throwable ignored) { }
                if (!bridgeNamed) return "RESTART_BRIDGE";
            }
            new Thread(() -> {
                try {
                    String cmd = "apk=$(pm path " + ORIG + " | grep base.apk | head -n1 | sed 's/package://'); "
                            + "if [ -z \"$apk\" ]; then echo NOT_INSTALLED; exit 3; fi; "
                            + "dir=$(dirname \"$apk\"); lib=$(ls -d \"$dir\"/lib/*/libshizuku.so 2>/dev/null | head -n1); "
                            + "if [ -z \"$lib\" ]; then echo NO_NATIVE_LIB; exit 4; fi; "
                            + "\"$lib\" --apk=\"$apk\" > /data/local/tmp/sabir_orig.log 2>&1; sleep 1; tail -n 12 /data/local/tmp/sabir_orig.log";
                    origOut = sh(cmd);
                    origTs = 0;
                } catch (Throwable t) { origOut = "Failed: " + t; }
            }).start();
            return "WORKING";
        }

        @JavascriptInterface public String origStop() {
            if (!bridgeRunning()) return "START_BRIDGE";
            try {
                if (!pids(sh("pidof sabir_bridge"))) return "RESTART_BRIDGE";
                origOut = sh("kill $(pidof shizuku_server) 2>&1; echo stopped");
                origTs = 0;
                return "OK";
            } catch (Throwable t) { return "ERR: " + t; }
        }

        @JavascriptInterface public void origOpen() {
            ui.post(() -> {
                Intent i = getPackageManager().getLaunchIntentForPackage(ORIG);
                if (i != null) startActivity(i);
            });
        }

        @JavascriptInterface public boolean lite() { return WebHomeActivity.this.lite(); }

        @JavascriptInterface public void setLite(boolean on) {
            getSharedPreferences("web", MODE_PRIVATE).edit().putBoolean("lite", on).apply();
        }

        @JavascriptInterface public void openOwner() {
            try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://t.me/sabir_owner")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Throwable ignored) { }
        }

        @JavascriptInterface public void openChannel() {
            try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://t.me/+nXep_90WtNM2MzU1")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Throwable ignored) { }
        }

        @JavascriptInterface public void setAuto(boolean on) {
            getSharedPreferences("web", MODE_PRIVATE).edit().putBoolean("auto_orig", on).apply();
        }

        @JavascriptInterface public void classic() {
            ui.post(() -> startActivity(new Intent(WebHomeActivity.this, MainActivity.class)));
        }

        @JavascriptInterface public void copy(String t) {
            ui.post(() -> ((ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("bridge", t)));
        }
    }
}
