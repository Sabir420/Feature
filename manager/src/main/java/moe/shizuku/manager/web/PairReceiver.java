package moe.shizuku.manager.web;

import android.app.RemoteInput;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;

public class PairReceiver extends BroadcastReceiver {
    static final String ACT_INPUT = "com.sabir.bridge.action.PAIR_INPUT";
    static final String ACT_RESHOW = "com.sabir.bridge.action.PAIR_RESHOW";

    @Override public void onReceive(final Context c, Intent i) {
        final boolean paired = c.getSharedPreferences("web", Context.MODE_PRIVATE).getBoolean("paired", false);
        if (ACT_RESHOW.equals(i.getAction())) {
            if (!paired) PairNotification.show(c, PairNotification.DEFAULT_TEXT, true, false);
            return;
        }
        Bundle r = RemoteInput.getResultsFromIntent(i);
        CharSequence t = r == null ? null : r.getCharSequence(PairNotification.KEY);
        final String[] pc = PairHelper.parse(t == null ? "" : t.toString());
        if (pc == null) {
            PairNotification.show(c, "That is not a 6 digit code. Tap \"Enter pairing code\" and type the code shown in Pair device with pairing code.", true, false);
            return;
        }
        PairNotification.show(c, "Pairing...", false, false);
        final PendingResult pr = goAsync();
        new Thread(() -> {
            try {
                String res = pc[0] != null ? PairHelper.pair("", Integer.parseInt(pc[0]), pc[1]) : PairHelper.pairAuto(c, pc[1]);
                if ("OK".equals(res)) {
                    c.getSharedPreferences("web", Context.MODE_PRIVATE).edit().putBoolean("paired", true).apply();
                    PairNotification.show(c, "Done. Now open Sabir Bridge and press Start bridge.", false, true);
                } else {
                    PairNotification.show(c, res + "\nOpen Pair device with pairing code again, then enter the new code.", true, false);
                }
            } finally { pr.finish(); }
        }).start();
    }
}
