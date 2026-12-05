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
import java.util.List;
import moe.shizuku.manager.authorization.AuthorizationManager;
import org.json.JSONArray;
import org.json.JSONObject;
import rikka.shizuku.Shizuku;

/**
 * Apps the owner switched ON in the Apps tab.
 * Each trusted app is pinned to its signing certificate, so another app cannot pretend to be it by using the same package name.
 * An app is allowed WITHOUT any box when:
 *   1. it is signed with the same key as Sabir Bridge (sign your own apps with sabir-signing.jks), or
 *   2. it is one of the owner's pinned packages (PINNED_PKGS) with a matching key (see PINNED_KEYS), or
 *   3. the owner switched it ON in the Apps tab (or tapped "Allow all the time" once), or
 *   4. "Auto-allow every app" is ON in the More tab (risky, OFF by default).
 * Allowed apps can run commands (BRIDGE_RUN) and, if they use the Shizuku API, get access automatically when the bridge starts.
 */
public final class TrustStore {
    private static final String PREF = "trust";
    private static final String K_PKGS = "pkgs";
    private static final String K_LOG = "log";
    private static final String K_RUN = "run_enabled";
    private static final String K_OPEN = "open_mode";
    private static final String K_OWNER = "owner_keys";
    private static long lastAuto;

    /**
     * Owner's own apps that are always allowed. Two rules, both keyed on the signing certificate:
     *   - a package in PINNED_PKGS signed with any key in PINNED_KEYS is allowed straight away;
     *   - any other package in PINNED_PKGS is allowed once and its own key is then saved (one key per
     *     package, kept in prefs under K_OWNER), so every listed app gets access without a dialog.
     * New package? Add one line to PINNED_PKGS. New key? Add one line to PINNED_KEYS
     * (sha256, no colons, lowercase).
     */
    private static final String[] PINNED_KEYS = {
            "a40da80a59d170caa950cf15c18c454d47a39b26989d8b640ecd745ba71bf5dc",
    };
    private static final String[] PINNED_PKGS = {
            "com.login.sabir",
            "com.sabir.gfx",
            "com.sabir.gfx.pro",
            "com.sabir.gfxtool",
            "com.sabir.gfx.in",
            "com.sabir.in",
    };

    private TrustStore() { }

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    private static JSONObject load(Context c) {
        try { return new JSONObject(sp(c).getString(K_PKGS, "{}")); } catch (Throwable t) { return new JSONObject(); }
    }

    private static JSONObject ownerKeys(Context c) {
        try { return new JSONObject(sp(c).getString(K_OWNER, "{}")); } catch (Throwable t) { return new JSONObject(); }
    }

    private static boolean isPinnedPkg(String pkg) {
        for (String p : PINNED_PKGS) if (p.equals(pkg)) return true;
        return false;
    }

    /** True if any of the app's signing hashes (comma separated) equals key. */
    private static boolean hasKey(String certs, String key) {
        if (certs == null || key == null || key.isEmpty()) return false;
        for (String h : certs.split(",")) if (h.equalsIgnoreCase(key.trim())) return true;
        return false;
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

    /** True if the app is signed with the same key as Sabir Bridge itself. */
    public static boolean sameKey(Context c, String pkg) {
        String mine = cert(c, c.getPackageName());
        return mine != null && mine.equals(cert(c, pkg));
    }

    /**
     * Always allowed and not switchable: signed with our key, or one of the owner's pinned packages.
     * A pinned package matches PINNED_KEYS, or has its own saved key (saved the first time it is seen),
     * so all PINNED_PKGS apps are allowed even when they are signed with different keys.
     */
    public static boolean isFixed(Context c, String pkg) {
        if (pkg == null) return false;
        if (sameKey(c, pkg)) return true;
        if (!isPinnedPkg(pkg)) return false;
        String now = cert(c, pkg);
        if (now == null) return false;
        for (String k : PINNED_KEYS) if (hasKey(now, k)) return true;
        synchronized (TrustStore.class) {
            String saved = ownerKeys(c).optString(pkg, "");
            if (saved.isEmpty()) {
                try {
                    JSONObject o = ownerKeys(c);
                    o.put(pkg, now);
                    sp(c).edit().putString(K_OWNER, o.toString()).apply();
                } catch (Throwable ignored) { }
                return true;
            }
            return hasKey(now, saved);
        }
    }

    /** Allowed right now (no side effects): pinned in the Apps tab, or fixed (see isFixed). */
    public static boolean isAllowedNow(Context c, String pkg) {
        return pkg != null && (isTrusted(c, pkg) || isFixed(c, pkg));
    }

    /** Used when an app actually asks. In auto-allow mode the app is added to the Apps tab list (so it can be revoked). */
    public static boolean isAllowed(Context c, String pkg) {
        if (pkg == null) return false;
        if (isAllowedNow(c, pkg)) return true;
        if (openMode(c)) return add(c, pkg);
        return false;
    }

    public static boolean openMode(Context c) { return sp(c).getBoolean(K_OPEN, false); }

    public static void setOpenMode(Context c, boolean on) {
        sp(c).edit().putBoolean(K_OPEN, on).apply();
        if (on) autoGrantAsync(c, true);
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

    /** Gives the Shizuku API access to every allowed app that uses it, without any permission dialog. */
    public static void autoGrant(Context c) {
        try {
            if (!Shizuku.pingBinder()) return;
            PackageManager pm = c.getPackageManager();
            for (PackageInfo pi : pm.getInstalledPackages(PackageManager.GET_PERMISSIONS)) {
                try {
                    if (pi.requestedPermissions == null || pi.applicationInfo == null) continue;
                    if (pi.packageName.equals(c.getPackageName())) continue;
                    boolean api = false;
                    for (String p : pi.requestedPermissions)
                        if (moe.shizuku.manager.Manifest.permission.API_V23.equals(p)) { api = true; break; }
                    if (!api) continue;
                    int uid = pi.applicationInfo.uid;
                    if (AuthorizationManager.INSTANCE.granted(pi.packageName, uid)) continue;
                    if (isAllowed(c, pi.packageName)) AuthorizationManager.INSTANCE.grant(pi.packageName, uid);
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
