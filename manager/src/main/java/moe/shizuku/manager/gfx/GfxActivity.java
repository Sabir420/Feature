package moe.shizuku.manager.gfx;

import android.app.Activity;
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
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.FileReader;
import java.util.Locale;

/**
 * Gfx tool ka main screen.
 * - login.html (assets) sirf LOGIC hai, usme UI nahi hoti -> wo ek chhote chhupe WebView me chalti hai.
 * - Login screen native hai (EditText + LOGIN button), bilkul purane Sketchware app jaisa.
 * - Login success hone par pubg.html wale bade WebView me app khul jata hai.
 */
public class GfxActivity extends Activity {

    private static final int REQ_VPN = 1001;

    private WebView wv;          // bada WebView (pubg.html)
    private WebView loginWv;     // chhupa WebView (login.html logic)
    private LinearLayout loginBox;
    private EditText keyInput;
    private TextView statusText;

    private boolean appLoaded = false;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private Intent pendingVpn;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        buildUi();
        loginWv.loadUrl("file:///android_asset/web/login.html");
    }

    private void buildUi() {
        float d = getResources().getDisplayMetrics().density;
        int pad = (int) (22 * d);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.parseColor("#050818"));

        // bada WebView — app
        wv = new WebView(this);
        wv.setBackgroundColor(Color.parseColor("#050818"));
        WebSettings s = wv.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        s.setMediaPlaybackRequiresUserGesture(false);
        wv.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, String url) {
                if (url != null && (url.startsWith("http://") || url.startsWith("https://"))) {
                    try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); return true; }
                    catch (Throwable ignored) { }
                }
                return false;
            }
        });
        wv.addJavascriptInterface(new Api(), "Android");
        wv.setVisibility(View.GONE);
        root.addView(wv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // chhupa WebView — sirf login logic
        loginWv = new WebView(this);
        WebSettings ls = loginWv.getSettings();
        ls.setJavaScriptEnabled(true);
        ls.setDomStorageEnabled(true);
        ls.setAllowFileAccess(true);
        ls.setAllowContentAccess(true);
        ls.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        loginWv.addJavascriptInterface(new Api(), "Android");
        root.addView(loginWv, new FrameLayout.LayoutParams(1, 1));

        // native login screen
        loginBox = new LinearLayout(this);
        loginBox.setOrientation(LinearLayout.VERTICAL);
        loginBox.setBackgroundColor(Color.parseColor("#050818"));
        loginBox.setPadding(pad, pad * 3, pad, pad);
        loginBox.setGravity(Gravity.CENTER_HORIZONTAL);

        TextView title = new TextView(this);
        title.setText("Sabir Vision Mods");
        title.setTextColor(Color.WHITE);
        title.setTextSize(24);
        title.setGravity(Gravity.CENTER);
        loginBox.addView(title, lp());

        TextView sub = new TextView(this);
        sub.setText("Licence key dalo aur LOGIN dabao");
        sub.setTextColor(Color.parseColor("#9aa4d6"));
        sub.setTextSize(13);
        sub.setGravity(Gravity.CENTER);
        loginBox.addView(sub, lp());

        keyInput = new EditText(this);
        keyInput.setHint("Licence key");
        keyInput.setSingleLine(true);
        keyInput.setInputType(InputType.TYPE_CLASS_TEXT);
        keyInput.setTextColor(Color.WHITE);
        keyInput.setHintTextColor(Color.parseColor("#9aa4d6"));
        loginBox.addView(keyInput, lp());

        Button btn = new Button(this);
        btn.setText("LOGIN");
        btn.setAllCaps(false);
        btn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { doLogin(); }
        });
        loginBox.addView(btn, lp());

        statusText = new TextView(this);
        statusText.setTextColor(Color.parseColor("#9aa4d6"));
        statusText.setTextSize(13);
        statusText.setGravity(Gravity.CENTER);
        loginBox.addView(statusText, lp());

        root.addView(loginBox, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        setContentView(root);
    }

    private LinearLayout.LayoutParams lp() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = (int) (10 * getResources().getDisplayMetrics().density);
        return p;
    }

    private String serial() {
        try { return Build.ID.replace(".", "a"); } catch (Throwable t) { return "unknown"; }
    }

    private void doLogin() {
        final String key = keyInput.getText().toString().trim();
        if (key.isEmpty()) { statusText.setText("Pehle licence key dalo"); return; }
        statusText.setText("Checking...");
        String safe = key.replace("\\", "\\\\").replace("'", "\\'");
        loginWv.evaluateJavascript("doLogin('" + safe + "','" + serial() + "')", null);
    }

    private void showApp() {
        ui.post(new Runnable() {
            @Override public void run() {
                loginBox.setVisibility(View.GONE);
                wv.setVisibility(View.VISIBLE);
                if (!appLoaded) {
                    appLoaded = true;
                    wv.loadUrl("file:///android_asset/web/pubg.html");
                }
            }
        });
    }

    private void showLogin() {
        ui.post(new Runnable() {
            @Override public void run() {
                appLoaded = false;
                wv.setVisibility(View.GONE);
                loginBox.setVisibility(View.VISIBLE);
                statusText.setText("");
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

    private void startDns(final String dns, final String name) {
        ui.post(new Runnable() {
            @Override public void run() {
                try {
                    Intent i = new Intent(GfxActivity.this, DnsVpnService.class)
                            .putExtra("dns", dns).putExtra("name", name);
                    Intent prep = VpnService.prepare(GfxActivity.this);
                    if (prep != null) { pendingVpn = i; startActivityForResult(prep, REQ_VPN); }
                    else startService(i);
                } catch (Throwable t) { toast("DNS start fail"); }
            }
        });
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
        if (wv != null && wv.getVisibility() == View.VISIBLE && wv.canGoBack()) wv.goBack();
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
        public String getRam() {
            long total = 0, avail = 0;
            try {
                BufferedReader r = new BufferedReader(new FileReader("/proc/meminfo"));
                String l;
                while ((l = r.readLine()) != null) {
                    if (l.startsWith("MemTotal:")) total = parseKb(l);
                    else if (l.startsWith("MemAvailable:")) { avail = parseKb(l); break; }
                }
                r.close();
            } catch (Throwable ignored) { }
            if (total <= 0) return "";
            return String.format(Locale.US, "%.1f,%.1f", total / 1048576.0, (total - avail) / 1048576.0);
        }

        @JavascriptInterface
        public String getInfo() {
            JSONObject o = new JSONObject();
            try {
                o.put("brand", Build.BRAND);
                o.put("model", Build.MODEL);
                o.put("android", Build.VERSION.RELEASE);
                o.put("api", String.valueOf(Build.VERSION.SDK_INT));
                o.put("arch", Build.SUPPORTED_ABIS.length > 0 ? Build.SUPPORTED_ABIS[0] : "");
                o.put("cores", String.valueOf(Runtime.getRuntime().availableProcessors()));
                o.put("dpi", String.valueOf(getResources().getDisplayMetrics().densityDpi));
                o.put("res", getResources().getDisplayMetrics().widthPixels + "x"
                        + getResources().getDisplayMetrics().heightPixels);
                try {
                    StatFs sf = new StatFs(Environment.getDataDirectory().getPath());
                    long total = sf.getBlockCountLong() * sf.getBlockSizeLong();
                    long free = sf.getAvailableBlocksLong() * sf.getBlockSizeLong();
                    o.put("storTotal", String.valueOf(total / (1024L * 1024L * 1024L)));
                    o.put("storFree", String.valueOf(free / (1024L * 1024L * 1024L)));
                } catch (Throwable ignored) { }
                o.put("root", "false");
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
        public void goToLogin() { showLogin(); }

        @JavascriptInterface
        public void onLoginResult(String status, String key, String expiry, String mod) {
            if ("success".equals(status)) {
                showApp();
            } else {
                final String m = (expiry == null || expiry.isEmpty()) ? "Login fail" : expiry;
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (statusText != null) statusText.setText(m);
                    }
                });
                toast(m);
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
                String dns = p.optString("ip", p.optString("dns", ""));
                String nm = p.optString("name", dns);
                if (!dns.isEmpty()) startDns(dns, nm);
            } else if ("dns_stop".equals(name) || "dns_off".equals(name)) {
                try { startService(new Intent(GfxActivity.this, DnsVpnService.class).putExtra("dns", "")); }
                catch (Throwable ignored) { }
            } else if ("crosshair".equals(name)) {
                startCrosshair(p);
            } else if ("crosshair_move".equals(name)) {
                try { startService(new Intent(GfxActivity.this, CrosshairService.class).setAction("move")); }
                catch (Throwable ignored) { }
            } else if ("copy_text".equals(name)) {
                copyText(p.optString("text", p.optString("value", "")));
            } else if (name.startsWith("firewall")) {
                firewall(name);
            }
        }
    }

    private void startCrosshair(JSONObject p) {
        try {
            Intent i = new Intent(this, CrosshairService.class);
            if (!p.optBoolean("on", true)) {
                i.setAction("stop");
            } else {
                i.putExtra("style", p.optInt("style", 0));
                i.putExtra("color", p.optInt("color", 0xFF00FF00));
                i.putExtra("size", p.optInt("size", 40));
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

    private void firewall(String action) {
        try {
            Intent i = new Intent();
            i.setClassName("com.sabir.firewall", "com.sabir.firewall.ControlActivity");
            i.setAction(action.toUpperCase(Locale.US));
            i.putExtra("key", FIREWALL_KEY);
            startActivity(i);
        } catch (Throwable ignored) { }
    }

    /** com.sabir.firewall app ki key (wahi jo Sketchware project me thi). */
    private static final String FIREWALL_KEY = "RuIuGF22lotpawIXVPCK";
}
