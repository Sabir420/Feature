package moe.shizuku.manager.web;

import android.content.Context;

/**
 * Public entry point so other screens (gfx) can start the notification based pairing.
 * User taps "Enter pairing code" in the notification and types the 6 digit code.
 */
public final class PairBridge {
    private PairBridge() { }

    public static void showNotification(Context c) {
        PairNotification.show(c, PairNotification.DEFAULT_TEXT, true, false);
    }

    public static boolean isPaired(Context c) {
        return c.getSharedPreferences("web", Context.MODE_PRIVATE).getBoolean("paired", false);
    }
}
