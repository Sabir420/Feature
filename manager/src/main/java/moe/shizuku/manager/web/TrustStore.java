package moe.shizuku.manager.web;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;
import android.os.SystemClock;
import android.text.TextUtils;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import moe.shizuku.manager.authorization.AuthorizationManager;
import org.json.JSONArray;
import org.json.JSONObject;
import rikka.shizuku.Shizuku;

/**
 * Apps the owner switched ON in the Apps tab.
 * Each trusted app is pinned to its signing certificate, so another app cannot pretend to be it by using the same package name.
 * - BRIDGE_RUN (shell commands) is allowed only for trusted apps.
 * - Trusted apps that use the Shizuku API are allowed automatically as soon as the bridge runs (no permission dialog).
 */
public final class TrustStore {
    private static final String PREF = "trust";
    private static final String K_PKGS = "pkgs";
    private static final String K_LOG = "log";
    private static final String K_RUN = "run_enabled";
    private static long lastAuto;

    private TrustStore() { }

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    private static JSONObject load(Context c) {
        try { return new JSONObject(sp(c).getString(K_PKGS, "{}")); } catch (Throwable t) { return new JSONObject(); }
    }

    private static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format("%02x", x));
        return s.toString();
    }

    /** SHA-256 of the app's signing certificate(s), or null if it cannot be read. */
    @SuppressWarnings("deprecation")
    static String cert(Context c, String pkg) {
        try {
            PackageManager pm = c.getPackageManager();
            Signature[] sigs;
            if (Build.VERSION.SDK_INT >= 28) {
                PackageInfo pi = pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES);
                if (pi.signingInfo == null) return null;
                sigs = pi.signingInfo.getApkContentsSigners();
            } else {
                PackageInfo pi = pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES);
                sigs = pi.signatures;
            }
            if (sigs == null || sigs.length == 0) return null;
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            List<String> hs = new ArrayList<>();
            for (Signature s : sigs) { md.reset(); hs.add(hex(md.digest(s.toByteArray()))); }
            Collections.sort(hs);
            return TextUtils.join(",", hs);
        } catch (Throwable t) { return null; }
    }

    public static synchronized boolean isTrusted(Context c, String pkg) {
        if (pkg == null) return false;
        String pinned = load(c).optString(pkg, "");
        if (pinned.isEmpty()) return false;
        String now = cert(c, pkg);
        return now != null && now.equals(pinned);
    }

    /** Trust this app now and pin its current signing certificate. */
    public static synchronized boolean add(Context c, String pkg) {
        String cert = cert(c, pkg);
        if (cert == null) return false;
        try {
            JSONObject o = load(c);
            o.put(pkg, cert);
            sp(c).edit().putString(K_PKGS, o.toString()).apply();
            return true;
        } catch (Throwable t) { return false; }
    }

    public static synchronized void remove(Context c, String pkg) {
        try {
            JSONObject o = load(c);
            o.remove(pkg);
            sp(c).edit().putString(K_PKGS, o.toString()).apply();
        } catch (Throwable ignored) { }
    }

    /** True if the app asks for the Sabir Bridge Shizuku API permission in its manifest. */
    public static boolean declaresApi(Context c, String pkg) {
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(pkg, PackageManager.GET_PERMISSIONS);
            if (pi.requestedPermissions == null) return false;
            for (String p : pi.requestedPermissions)
                if (moe.shizuku.manager.Manifest.permission.API_V23.equals(p)) return true;
        } catch (Throwable ignored) { }
        return false;
    }

    // ---------- auto allow ----------

    public static void autoGrantAsync(Context c) { autoGrantAsync(c, false); }

    public static void autoGrantAsync(Context c, boolean force) {
        final Context app = c.getApplicationContext();
        long now = SystemClock.elapsedRealtime();
        synchronized (TrustStore.class) {
            if (!force && now - lastAuto < 3000) return;
            lastAuto = now;
        }
        new Thread(() -> autoGrant(app)).start();
    }

    /** Gives the Shizuku API access to every trusted app that uses it, without any permission dialog. */
    public static void autoGrant(Context c) {
        try {
            if (!Shizuku.pingBinder()) return;
            PackageManager pm = c.getPackageManager();
            Iterator<String> it = load(c).keys();
            while (it.hasNext()) {
                String pkg = it.next();
                try {
                    if (!isTrusted(c, pkg) || !declaresApi(c, pkg)) continue;
                    int uid = pm.getApplicationInfo(pkg, 0).uid;
                    if (!AuthorizationManager.INSTANCE.granted(pkg, uid)) AuthorizationManager.INSTANCE.grant(pkg, uid);
                } catch (Throwable ignored) { }
            }
        } catch (Throwable ignored) { }
    }

    // ---------- master switch + command log ----------

    public static boolean runEnabled(Context c) { return sp(c).getBoolean(K_RUN, true); }

    public static void setRunEnabled(Context c, boolean on) { sp(c).edit().putBoolean(K_RUN, on).apply(); }

    public static synchronized void log(Context c, String pkg, String cmd, String result) {
        try {
            JSONArray old = new JSONArray(sp(c).getString(K_LOG, "[]"));
            JSONObject e = new JSONObject();
            e.put("t", System.currentTimeMillis());
            e.put("pkg", pkg == null ? "?" : pkg);
            e.put("cmd", cmd.length() > 200 ? cmd.substring(0, 200) + "..." : cmd);
            e.put("res", result);
            JSONArray n = new JSONArray();
            n.put(e);
            for (int i = 0; i < old.length() && i < 29; i++) n.put(old.get(i));
            sp(c).edit().putString(K_LOG, n.toString()).apply();
        } catch (Throwable ignored) { }
    }

    public static String logJson(Context c) { return sp(c).getString(K_LOG, "[]"); }

    public static void clearLog(Context c) { sp(c).edit().remove(K_LOG).apply(); }
}
