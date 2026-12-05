package moe.shizuku.manager.gfx;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.util.Log;
import android.provider.Settings;
import android.view.View;
import android.webkit.ConsoleMessage;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import org.json.JSONObject;

import moe.shizuku.manager.ShizukuSettings;
import moe.shizuku.manager.adb.AdbInvalidPairingCodeException;
import moe.shizuku.manager.adb.AdbKey;
import moe.shizuku.manager.adb.AdbPairingClient;
import moe.shizuku.manager.adb.PreferenceAdbKeyStore;

import java.io.BufferedReader;
import java.io.FileReader;
import java.util.Locale;

/**
 * Gfx tool ka main screen.
 * login_ui.html = login screen (design + server check), pubg.html = poora gfx UI.
 * file:// se https par fetch chalti hai, isliye AllowUniversalAccessFromFileURLs on hai.
 */
public class GfxActivity extends Activity {

    private static final int REQ_VPN = 1001;

    private WebView wv;
    private boolean appLoaded = false;
    private long lastLoginCall = 0;

    private static volatile boolean pairBusy = false;
    private static volatile String pairResult = "";
    private final Handler ui = new Handler(Looper.getMainLooper());
    private Intent pendingVpn;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);

        wv = new WebView(this);
        wv.setBackgroundColor(Color.parseColor("#04060f"));

        WebSettings s = wv.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(true);
        s.setAllowFileAccessFromFileURLs(true);
        s.setAllowUniversalAccessFromFileURLs(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);

        wv.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, String url) {
                if (url != null && (url.startsWith("http://") || url.startsWith("https://"))) {
                    try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); return true; }
                    catch (Throwable ignored) { }
                }
                return false;
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                Log.i("GFXJS", "loaded: " + url);
                // page khali hai to user ko batao
                v.evaluateJavascript("(document.body?document.body.innerText.length:0)", value -> {
                    try {
                        if (value != null && (value.equals("0") || value.equals("\"0\""))) {
                            Log.w("GFXJS", "blank page: " + url);
                        }
                    } catch (Throwable ignored) { }
                });
            }

            @Override
            public void onReceivedError(WebView v, int code, String desc, String failingUrl) {
                Log.e("GFXJS", "error " + code + " " + desc + " @ " + failingUrl);
                toast("Page load error: " + desc);
            }
        });

        wv.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(ConsoleMessage m) {
                Log.i("GFXJS", m.message() + " (" + m.lineNumber() + ")");
                return true;
            }
        });

        wv.addJavascriptInterface(new Api(), "Android");
        setContentView(wv);
        wv.loadUrl("file:///android_asset/web/login_ui.html");
    }

    private void open(String page) {
        ui.post(new Runnable() {
            @Override public void run() {
                try { wv.loadUrl("file:///android_asset/web/" + page); } catch (Throwable ignored) { }
            }
        });
    }

    private void toast(final String msg) {
        ui.post(new Runnable() {
            @Override public void run() {
                try { Toast.makeText(getApplicationContext(), msg, Toast.LENGTH_SHORT).show(); }
                catch (Throwable ignored) { }
            }
        });
    }

    private String serial() {
        try { return Build.ID.replace(".", "a"); } catch (Throwable t) { return "unknown"; }
    }

    /**
     * DNS on/off. ip khali = OFF (service ko bina extra ke start karte hain, wo khud band ho jati hai
     * aur VPN icon hat jata hai). Baaki Sketchware wale flow jaisa hi hai.
     */
    private void applyDns(final String dns, final String name) {
        ui.post(new Runnable() {
            @Override public void run() {
                try {
                    if (dns == null || dns.isEmpty()) {
                        // OFF: status reset + service ko stop karne ka signal
                        DnsVpnService.status = "IDLE";
                        DnsVpnService.statusMsg = "";
                        startService(new Intent(GfxActivity.this, DnsVpnService.class));
                        return;
                    }
                    final String nm = (name == null || name.isEmpty()) ? dns : name;
                    DnsVpnService.status = "CONNECTING";
                    DnsVpnService.statusMsg = "Permission check...";

                    Intent si = new Intent(GfxActivity.this, DnsVpnService.class)
                            .putExtra("dns", dns).putExtra("name", nm);

                    Intent perm = VpnService.prepare(GfxActivity.this);
                    if (perm == null) {
                        startService(si);
                    } else {
                        pendingVpn = si;
                        startActivityForResult(perm, REQ_VPN);
                        waitVpnPermission(dns, nm);
                    }
                } catch (Throwable t) {
                    DnsVpnService.status = "PROBLEM";
                    DnsVpnService.statusMsg = "Error: " + t;
                }
            }
        });
    }

    /** Permission dialog band hone ka intezaar, phir service start (Sketchware jaisa). */
    private void waitVpnPermission(final String dns, final String name) {
        new Thread(new Runnable() {
            @Override public void run() {
                for (int i = 0; i < 60; i++) {
                    try { Thread.sleep(500); } catch (InterruptedException e) { break; }
                    try {
                        if (VpnService.prepare(GfxActivity.this) == null) {
                            startService(new Intent(GfxActivity.this, DnsVpnService.class)
                                    .putExtra("dns", dns).putExtra("name", name));
                            return;
                        }
                    } catch (Throwable ignored) { }
                }
                DnsVpnService.status = "PROBLEM";
                DnsVpnService.statusMsg = "Permission nahi mili. Apply dabao aur Allow karo.";
            }
        }).start();
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_VPN) {
            if (res == RESULT_OK && pendingVpn != null) {
                try { startService(pendingVpn); } catch (Throwable ignored) { }
            } else {
                toast("VPN allow nahi kiya");
            }
            pendingVpn = null;
        }
    }

    @Override
    public void onBackPressed() {
        if (wv != null && wv.canGoBack()) wv.goBack();
        else super.onBackPressed();
    }

    private static long parseKb(String line) {
        try {
            String d = line.replaceAll("[^0-9]", "");
            return d.isEmpty() ? 0 : Long.parseLong(d);
        } catch (Throwable t) { return 0; }
    }

    /** JS interface: window.Android */
    public class Api {

        @JavascriptInterface
        public String getSerial() { return serial(); }

        @JavascriptInterface
        public boolean hasOverlay() {
            try { return Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(GfxActivity.this); }
            catch (Throwable t) { return false; }
        }

        @JavascriptInterface
        public void requestOverlay() {
            ui.post(new Runnable() {
                @Override public void run() {
                    try {
                        startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:" + getPackageName())));
                    } catch (Throwable ignored) { }
                }
            });
        }

        @JavascriptInterface
        public void pairNotify() {
            ui.post(new Runnable() {
                @Override public void run() {
                    try {
                        if (Build.VERSION.SDK_INT >= 33
                                && checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 91);
                        }
                        moe.shizuku.manager.web.PairBridge.showNotification(GfxActivity.this);
                    } catch (Throwable t) { toast("Pair notification fail"); }
                }
            });
        }

        @JavascriptInterface
        public String pair(final String code, final String portStr) {
            final String c = code == null ? "" : code.trim();
            if (!c.matches("\\d{6}")) return "BAD_CODE";
            int port;
            try { port = Integer.parseInt(portStr == null ? "" : portStr.trim()); }
            catch (Throwable t) { return "BAD_PORT"; }
            if (port < 1 || port > 65535) return "BAD_PORT";
            if (pairBusy) return "BUSY";
            pairBusy = true;
            pairResult = "";
            final int p = port;
            new Thread(new Runnable() {
                @Override public void run() {
                    try {
                        AdbKey key = new AdbKey(new PreferenceAdbKeyStore(ShizukuSettings.getPreferences()), "shizuku");
                        String last = "";
                        for (String h : new String[]{"127.0.0.1", "localhost"}) {
                            AdbPairingClient client = null;
                            try {
                                client = new AdbPairingClient(h, p, c, key);
                                boolean ok = client.start();
                                pairResult = ok ? "OK" : "ERR: pairing failed";
                                if (ok) getSharedPreferences("web", MODE_PRIVATE).edit().putBoolean("paired", true).apply();
                                return;
                            } catch (Throwable t2) {
                                if (t2 instanceof AdbInvalidPairingCodeException) { pairResult = "ERR: galat pairing code"; return; }
                                last = t2.getClass().getSimpleName();
                            } finally {
                                try { if (client != null) client.close(); } catch (Throwable ignored) { }
                            }
                        }
                        pairResult = "ERR: pairing port tak nahi pahuncha (" + last + ")";
                    } catch (Throwable t) {
                        pairResult = "ERR: " + t;
                    } finally {
                        pairBusy = false;
                    }
                }
            }).start();
            return "WORKING";
        }

        @JavascriptInterface
        public String getPair() {
            JSONObject o = new JSONObject();
            try {
                o.put("busy", pairBusy);
                o.put("result", pairResult);
            } catch (Throwable ignored) { }
            return o.toString();
        }

        @JavascriptInterface
        public String getBridge() {
            JSONObject o = new JSONObject();
            try {
                boolean run = false;
                int ver = 0;
                try {
                    run = rikka.shizuku.Shizuku.pingBinder();
                    if (run) ver = rikka.shizuku.Shizuku.getVersion();
                } catch (Throwable ignored) { }
                o.put("running", run);
                o.put("version", ver);
                o.put("paired", moe.shizuku.manager.web.PairBridge.isPaired(GfxActivity.this));
            } catch (Throwable ignored) { }
            return o.toString();
        }

        @JavascriptInterface
        public void startBridge() {
            ui.post(new Runnable() {
                @Override public void run() {
                    try {
                        Intent i = new Intent(GfxActivity.this,
                                moe.shizuku.manager.web.BridgeControlActivity.class);
                        i.setAction("BRIDGE_START");
                        startActivity(i);
                    } catch (Throwable t) { toast("Bridge start fail"); }
                }
            });
        }

        @JavascriptInterface
        public void openBridge() {
            ui.post(new Runnable() {
                @Override public void run() {
                    try {
                        startActivity(new Intent(GfxActivity.this,
                                moe.shizuku.manager.web.WebHomeActivity.class));
                    } catch (Throwable t) { toast("Bridge screen open nahi hua"); }
                }
            });
        }

        @JavascriptInterface
        public String getClipboard() {
            try {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm == null || !cm.hasPrimaryClip() || cm.getPrimaryClip() == null) return "";
                ClipData.Item it = cm.getPrimaryClip().getItemAt(0);
                return it == null ? "" : String.valueOf(it.coerceToText(GfxActivity.this));
            } catch (Throwable t) { return ""; }
        }

        @JavascriptInterface
        public String getRam() {
            // MB me: "total,used" (UI "MB" likhta hai)
            try {
                ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
                ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                long total = mi.totalMem / (1024L * 1024L);
                long used = total - (mi.availMem / (1024L * 1024L));
                if (total <= 0) return "";
                return total + "," + used;
            } catch (Throwable t) { return ""; }
        }

        @JavascriptInterface
        public String getInfo() {
            JSONObject o = new JSONObject();
            try {
                o.put("brand", Build.BRAND);
                o.put("model", Build.MODEL);
                o.put("android", Build.VERSION.RELEASE);
                o.put("api", Build.VERSION.SDK_INT);
                o.put("arch", Build.SUPPORTED_ABIS.length > 0 ? Build.SUPPORTED_ABIS[0] : "");
                o.put("processor", Build.HARDWARE);
                o.put("cores", Runtime.getRuntime().availableProcessors());

                // RAM (MB) — UI "Total Ram" / "Used Ram" / ring yahi se bharta hai
                ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
                ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                long rt = mi.totalMem / 1048576L;
                o.put("ramTotal", rt);
                o.put("ramUsed", rt - (mi.availMem / 1048576L));

                // battery
                Intent bat = registerReceiver(null, new android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED));
                if (bat != null) {
                    int level = bat.getIntExtra("level", -1);
                    int scale = bat.getIntExtra("scale", 100);
                    if (level >= 0 && scale > 0) o.put("percent", level * 100 / scale);
                    o.put("temp", bat.getIntExtra("temperature", 0) / 10.0);
                    o.put("health", bat.getIntExtra("health", 1));
                    o.put("status", bat.getIntExtra("status", 1));
                    o.put("voltage", bat.getIntExtra("voltage", 0));
                }

                // storage (MB)
                StatFs sf = new StatFs(Environment.getDataDirectory().getPath());
                o.put("storTotal", sf.getTotalBytes() / 1048576L);
                o.put("storFree", sf.getAvailableBytes() / 1048576L);

                // display
                android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
                o.put("res", dm.widthPixels + " x " + dm.heightPixels);
                o.put("dpi", dm.densityDpi);
                try { o.put("refresh", getWindowManager().getDefaultDisplay().getRefreshRate()); }
                catch (Throwable ignored) { }

                // root
                boolean root = false;
                String[] su = {"/system/bin/su", "/system/xbin/su", "/sbin/su", "/su/bin/su"};
                for (String sp : su) { if (new java.io.File(sp).exists()) root = true; }
                o.put("root", root);

                // network
                try {
                    android.net.ConnectivityManager cm = (android.net.ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
                    android.net.NetworkInfo ni = cm.getActiveNetworkInfo();
                    boolean wifi = ni != null && ni.isConnected() && ni.getType() == android.net.ConnectivityManager.TYPE_WIFI;
                    o.put("net", (ni == null || !ni.isConnected()) ? "No connection" : (wifi ? "Wi-Fi" : "Mobile data"));
                    o.put("wifi", wifi);
                    if (wifi) {
                        android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                        android.net.wifi.WifiInfo wi = wm.getConnectionInfo();
                        int ip = wi.getIpAddress();
                        o.put("ip", (ip & 0xff) + "." + ((ip >> 8) & 0xff) + "." + ((ip >> 16) & 0xff) + "." + ((ip >> 24) & 0xff));
                        o.put("freq", wi.getFrequency());
                        o.put("speed", wi.getLinkSpeed());
                    }
                } catch (Throwable ignored) { }
            } catch (Throwable ignored) { }
            return o.toString();
        }

        @JavascriptInterface
        public String getGfx() {
            JSONObject o = new JSONObject();
            try {
                o.put("dns", DnsVpnService.running ? DnsVpnService.active : "");
                o.put("dnsStatus", DnsVpnService.status);
                o.put("dnsMsg", DnsVpnService.statusMsg);
                o.put("ch", CrosshairService.running);
                o.put("mv", CrosshairService.move);
            } catch (Throwable ignored) { }
            return o.toString();
        }

        @JavascriptInterface
        public void openUrl(final String url) {
            if (url == null) return;
            ui.post(new Runnable() {
                @Override public void run() {
                    try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); }
                    catch (Throwable ignored) { }
                }
            });
        }

        @JavascriptInterface
        public void setBars(final String bg, final boolean light) {
            ui.post(new Runnable() {
                @Override public void run() {
                    try {
                        int c = Color.parseColor(bg);
                        getWindow().setStatusBarColor(c);
                        getWindow().setNavigationBarColor(c);
                        int f = getWindow().getDecorView().getSystemUiVisibility();
                        if (light) f |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                        else f &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                        getWindow().getDecorView().setSystemUiVisibility(f);
                    } catch (Throwable ignored) { }
                }
            });
        }

        @JavascriptInterface
        public void goToLogin() {
            // pubg.html license fail hone par baar-baar toLogin bhejta hai ->
            // pehli baar session clear karo, warna login page khud login kar ke
            // wapas pubg kholta rehta hai (blank/flash loop).
            long now = System.currentTimeMillis();
            if (now - lastLoginCall < 8000) {
                try { wv.evaluateJavascript("try{localStorage.removeItem('sp_key');localStorage.removeItem('sp_expiry');localStorage.removeItem('sp_mod');}catch(e){}", null); } catch (Throwable ignored) { }
            }
            lastLoginCall = now;
            appLoaded = false;
            open("login_ui.html");
        }

        @JavascriptInterface
        public void onLoginResult(String status, String key, String expiry, String mod) {
            if ("success".equals(status)) {
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (!appLoaded) { appLoaded = true; open("pubg.html"); }
                    }
                });
            } else {
                toast(expiry == null || expiry.isEmpty() ? "Login fail" : expiry);
            }
        }

        @JavascriptInterface
        public void showKeyInfo(String key, String date) {
            try {
                getSharedPreferences("gfx", MODE_PRIVATE).edit()
                        .putString("key", key).putString("expiry", date).apply();
            } catch (Throwable ignored) { }
        }

        @JavascriptInterface
        public void copyText(String text) {
            try {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                cm.setPrimaryClip(ClipData.newPlainText("sabir", text));
            } catch (Throwable ignored) { }
        }

        @JavascriptInterface
        public void onEvent(final String name, final String data) {
            if (name == null) return;
            JSONObject p;
            try { p = new JSONObject(data == null || data.isEmpty() ? "{}" : data); }
            catch (Throwable t) { p = new JSONObject(); }

            if ("dns_apply".equals(name)) {
                applyDns(p.optString("ip", p.optString("dns", "")), p.optString("name", ""));
            } else if ("dns_stop".equals(name) || "dns_off".equals(name)) {
                applyDns("", "");
            } else if ("crosshair".equals(name)) {
                startCrosshair(p);
            } else if ("crosshair_move".equals(name)) {
                try { startService(new Intent(GfxActivity.this, CrosshairService.class).setAction("move")); }
                catch (Throwable ignored) { }
            } else if ("copy_text".equals(name)) {
                copyText(p.optString("text", p.optString("value", "")));
            } else if ("feature_toggled".equals(name) || "toggle".equals(name)) {
                String id = p.optString("id", "");
                boolean on = p.optBoolean("on", false);
                if ("textview".equals(id)) {
                    // Safety Bypass switch = firewall on/off
                    firewall(on ? "FIREWALL_ON" : "FIREWALL_OFF");
                } else if (id.matches("s\\d{1,2}")) {
                    int n = Integer.parseInt(id.substring(1));
                    if (on) unzipMod(n);
                }
            } else if (name.startsWith("firewall")) {
                firewall(name);
            }
        }
    }

    private void startCrosshair(final JSONObject p) {
        ui.post(new Runnable() {
            @Override public void run() {
                try {
                    final boolean on = p.optBoolean("on", true);

                    // overlay permission zaroori hai (warna crosshair dikhega nahi)
                    if (on && Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(GfxActivity.this)) {
                        toast("'Display over other apps' permission do");
                        try {
                            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    Uri.parse("package:" + getPackageName())));
                        } catch (Throwable ignored) { }
                        return;
                    }

                    Intent i = new Intent(GfxActivity.this, CrosshairService.class);
                    if (!on) {
                        i.setAction("stop");
                    } else {
                        int color = 0xFF00FF00;
                        try { color = Color.parseColor(p.optString("color", "#00ff00")); }
                        catch (Throwable ignored) { }
                        i.putExtra("style", p.optInt("style", 0));
                        i.putExtra("color", color);
                        i.putExtra("size", p.optInt("size", 48));
                        String b64 = p.optString("png", "");
                        if (b64.startsWith("data:")) b64 = b64.substring(b64.indexOf(',') + 1);
                        if (!b64.isEmpty()) {
                            try { i.putExtra("png", android.util.Base64.decode(b64, android.util.Base64.DEFAULT)); }
                            catch (Throwable ignored) { }
                        }
                    }
                    if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
                    else startService(i);
                } catch (Throwable t) { toast("Crosshair start fail"); }
            }
        });
    }

    private void firewall(String action) {
        try {
            Intent i = new Intent();
            i.setClassName("com.sabir.firewall", "com.sabir.firewall.ControlActivity");
            i.setAction(action.toUpperCase(Locale.US));
            i.putExtra("key", FIREWALL_KEY);
            startActivity(i);
        } catch (Throwable ignored) { }
    }

    // ====== MODS UNZIP ======
    /** Yahan unzip hoke files jayengi. Game ka folder badalna ho to yahi line badlo. */
    private static final String[] MOD_DEST = {
            "/sdcard/Android/data/com.game/files/",                                  // s1
            "/sdcard/Android/data/com.game/files/sabir/",                            // s2
            "/sdcard/Android/data/com.game/files/sabir/pro/",                        // s3
            "/sdcard/Android/data/com.game/files/sabir/pro/s4/",                 // s4
            "/sdcard/Android/data/com.game/files/sabir/pro/s5/",                 // s5
            "/sdcard/Android/data/com.game/files/sabir/pro/s6/",                 // s6
            "/sdcard/Android/data/com.game/files/sabir/pro/s7/",                 // s7
            "/sdcard/Android/data/com.game/files/sabir/pro/s8/",                 // s8
            "/sdcard/Android/data/com.game/files/sabir/pro/s9/",                 // s9
            "/sdcard/Android/data/com.game/files/sabir/pro/s10/",                // s10
            "/sdcard/Android/data/com.game/files/sabir/pro/s11/",                // s11
            "/sdcard/Android/data/com.game/files/sabir/pro/s12/",                // s12
            "/sdcard/Android/data/com.game/files/sabir/pro/s13/",                // s13
            "/sdcard/Android/data/com.game/files/sabir/pro/s14/",                // s14
            "/sdcard/Android/data/com.game/files/sabir/pro/s15/",                // s15
            "/sdcard/Android/data/com.game/files/sabir/pro/s16/",                // s16
            "/sdcard/Android/data/com.game/files/sabir/pro/s17/",                // s17
            "/sdcard/Android/data/com.game/files/sabir/pro/s18/",                // s18
            "/sdcard/Android/data/com.game/files/sabir/pro/s19/",                // s19
            "/sdcard/Android/data/com.game/files/sabir/pro/s20/",                // s20
            "/sdcard/Android/data/com.game/files/sabir/pro/s21/",                // s21
            "/sdcard/Android/data/com.game/files/sabir/pro/s22/",                // s22
            "/sdcard/Android/data/com.game/files/sabir/pro/s23/",                // s23
            "/sdcard/Android/data/com.game/files/sabir/pro/s24/",                // s24
            "/sdcard/Android/data/com.game/files/sabir/pro/s25/",                // s25
            "/sdcard/Android/data/com.game/files/sabir/pro/s26/",                // s26
            "/sdcard/Android/data/com.game/files/sabir/pro/s27/",                // s27
            "/sdcard/Android/data/com.game/files/sabir/pro/s28/",                // s28
            "/sdcard/Android/data/com.game/files/sabir/pro/s29/",                // s29
            "/sdcard/Android/data/com.game/files/sabir/pro/s30/",                // s30
            "/sdcard/Android/data/com.game/files/sabir/pro/s31/",                // s31
    };

    /** Switch number n (s1..s31) ka destination path. */
    private static String destFor(int n) {
        if (n >= 1 && n <= MOD_DEST.length) return MOD_DEST[n - 1];
        return MOD_DEST[0];
    }

    /**
     * Switch ON: <own files dir>/N.zip  (yaani /sdcard/Android/data/<pkg>/files/N.zip)
     * ko seedha shell se DEST_DIR me unzip karta hai. Ek hi pass, koi extra copy nahi -> max speed.
     * Background (detach) + turbo, isliye UI par koi asar nahi.
     */
    private void unzipMod(final int n) {
        final String src = new java.io.File(getExternalFilesDir(null), n + ".zip").getAbsolutePath();
        final String st = new java.io.File(getExternalFilesDir(null), "unzip.status").getAbsolutePath();

        final String dest = destFor(n);
        final String cmd = "Z='" + src + "'; D='" + dest + "'; S='" + st + "'; "
                + "echo RUNNING > \"$S\"; "
                + "[ -f \"$Z\" ] || { echo \"FAIL 2\" > \"$S\"; exit 2; }; "
                + "mkdir -p \"$D\"; "
                + "if command -v unzip >/dev/null 2>&1; then unzip -o -q -DD \"$Z\" -d \"$D\"; r=$?; "
                + "elif command -v bsdtar >/dev/null 2>&1; then bsdtar -xf \"$Z\" -C \"$D\"; r=$?; "
                + "else echo \"FAIL 127\" > \"$S\"; exit 127; fi; "
                + "if [ $r -eq 0 ]; then echo OK > \"$S\"; else echo \"FAIL $r\" > \"$S\"; fi";

        ui.post(new Runnable() {
            @Override public void run() {
                try {
                    Intent i = new Intent(GfxActivity.this, moe.shizuku.manager.web.BridgeControlActivity.class);
                    i.setAction("BRIDGE_RUN");
                    i.putExtra("cmd", cmd);
                    i.putExtra("timeout", 0);
                    i.putExtra("detach", true);
                    i.putExtra("turbo", true);
                    startActivityForResult(i, 77);
                } catch (Throwable t) {
                    toast("s" + n + ": bridge start karo (Shizuku tab)");
                }
            }
        });
    }

    /** com.sabir.firewall app ki key (wahi jo Sketchware project me thi). */
    private static final String FIREWALL_KEY = "RuIuGF22lotpawIXVPCK";
}
