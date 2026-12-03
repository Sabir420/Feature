package moe.shizuku.manager.web;

import android.content.Context;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** The bridge only runs while the owner's Telegram contact buttons are still present in the app screen. */
final class Integrity {
    private static Boolean cache;
    private Integrity() { }

    static synchronized boolean ok(Context c) {
        if (cache != null) return cache;
        boolean r = false;
        try (InputStream in = c.getAssets().open("web/app.js")) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) o.write(b, 0, n);
            String s = new String(o.toByteArray(), StandardCharsets.UTF_8);
            r = s.contains("openOwner") && s.contains("openChannel") && s.contains("@sabir_owner") && s.contains("Join Telegram");
        } catch (Throwable ignored) { }
        cache = r;
        return r;
    }
}
