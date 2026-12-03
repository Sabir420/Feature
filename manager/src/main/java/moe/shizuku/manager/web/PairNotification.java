package moe.shizuku.manager.web;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Icon;
import moe.shizuku.manager.R;

/** Notification with a text box for the 6 digit pairing code. Stays on screen until pairing is done. */
final class PairNotification {
    static final String CHANNEL = "sabir_pair";
    static final String KEY = "pair_text";
    static final int ID = 7731;
    static final String DEFAULT_TEXT = "Settings > Wireless debugging > Pair device with pairing code.\nThen tap \"Enter pairing code\" below and type the 6 digit code shown there.";

    private PairNotification() { }

    static void show(Context c, String text, boolean withInput, boolean done) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Pairing", NotificationManager.IMPORTANCE_HIGH));
        Notification.Builder b = new Notification.Builder(c, CHANNEL)
                .setSmallIcon(R.drawable.ic_system_icon)
                .setContentTitle(done ? "Sabir Bridge paired" : "Enter the pairing code")
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setCategory(Notification.CATEGORY_STATUS)
                .setOngoing(!done)
                .setAutoCancel(done);
        if (!done) {
            PendingIntent del = PendingIntent.getBroadcast(c, 2,
                    new Intent(c, PairReceiver.class).setAction(PairReceiver.ACT_RESHOW),
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            b.setDeleteIntent(del); // if the user swipes it away, it comes back until pairing is done
        }
        if (withInput) {
            RemoteInput ri = new RemoteInput.Builder(KEY).setLabel("6 digit pairing code").build();
            PendingIntent pi = PendingIntent.getBroadcast(c, 1,
                    new Intent(c, PairReceiver.class).setAction(PairReceiver.ACT_INPUT),
                    PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            Notification.Action a = new Notification.Action.Builder(
                    Icon.createWithResource(c, R.drawable.ic_system_icon), "Enter pairing code", pi)
                    .addRemoteInput(ri).build();
            b.addAction(a);
        }
        nm.notify(ID, b.build());
    }
}
