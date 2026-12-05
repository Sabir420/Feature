package moe.shizuku.manager.gfx;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Toast;

/**
 * Crosshair overlay as a FOREGROUND service.
 * Because it is a foreground service, Android keeps it alive while a game is running,
 * so the crosshair stays on top of the game screen.
 * Notification buttons: Move / Lock and Stop (work from the notification shade, over the game).
 *
 * NEW: the HTML sends the finished crosshair picture (extra "png"), and this service
 * draws that picture as it is. So all 20 styles look exactly like the preview.
 * The old style 0-4 drawing is only used if no picture arrives.
 */
public class CrosshairService extends Service {

    public static volatile boolean running = false;
    public static volatile boolean move = false;

    private static int posX = 0;
    private static int posY = 0;

    private static final String CHANNEL = "crosshair_channel";
    private static final int NOTIF_ID = 7001;
    private static final boolean DEBUG = false;   // true karoge to "PNG mila" toast aayega (sirf jaanch ke liye)

    private WindowManager wm;
    private WindowManager.LayoutParams lp;
    private CrossView view;
    private int style = 4;
    private int color = 0xFF00E676;
    private int size = 48;
    private Bitmap bmp = null;   // crosshair picture from the HTML

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        boolean gotPng = false;

        if (intent != null) {
            if (intent.hasExtra("style")) style = intent.getIntExtra("style", style);
            if (intent.hasExtra("color")) color = intent.getIntExtra("color", color);
            if (intent.hasExtra("size")) size = intent.getIntExtra("size", size);
            if (intent.hasExtra("png")) {
                try {
                    byte[] png = intent.getByteArrayExtra("png");
                    if (png != null && png.length > 0) {
                        Bitmap nb = BitmapFactory.decodeByteArray(png, 0, png.length);
                        if (nb != null) { bmp = nb; gotPng = true; }
                    }
                } catch (Exception e) {}
            }
            if (DEBUG && !"move".equals(action) && !"stop".equals(action)) {
                toast(gotPng ? "PNG mila (style " + style + ")" : "PNG nahi aaya - Activity/HTML check karo");
            }
            if ("move".equals(action)) {
                move = intent.hasExtra("on") ? intent.getBooleanExtra("on", false) : !move;
            }
        }

        startForeground(NOTIF_ID, buildNotification());

        if ("stop".equals(action)) {
            shutdown();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }

        if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(this)) {
            toast("Allow 'Display over other apps' first");
            shutdown();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }

        if (view == null) {
            addView();
        } else {
            updateView();
        }
        running = (view != null);

        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        nm.notify(NOTIF_ID, buildNotification());
        return START_STICKY;
    }

    private void addView() {
        try {
            wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
            view = new CrossView(this);
            int type = Build.VERSION.SDK_INT >= 26
                    ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : WindowManager.LayoutParams.TYPE_PHONE;
            lp = new WindowManager.LayoutParams(dp(size), dp(size), type, flagsFor(move), PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.CENTER;
            lp.x = posX;
            lp.y = posY;

            view.setOnTouchListener(new View.OnTouchListener() {
                float lx, ly;

                @Override
                public boolean onTouch(View v, MotionEvent e) {
                    if (e.getAction() == MotionEvent.ACTION_DOWN) {
                        lx = e.getRawX();
                        ly = e.getRawY();
                        return true;
                    }
                    if (e.getAction() == MotionEvent.ACTION_MOVE) {
                        lp.x += (int) (e.getRawX() - lx);
                        lp.y += (int) (e.getRawY() - ly);
                        posX = lp.x;
                        posY = lp.y;
                        lx = e.getRawX();
                        ly = e.getRawY();
                        try { wm.updateViewLayout(v, lp); } catch (Exception ex) {}
                        return true;
                    }
                    return true;
                }
            });

            wm.addView(view, lp);
        } catch (Exception e) {
            view = null;
            toast("Crosshair error: " + e.getMessage());
        }
    }

    private void updateView() {
        try {
            lp.width = dp(size);
            lp.height = dp(size);
            lp.flags = flagsFor(move);
            wm.updateViewLayout(view, lp);
            view.invalidate();
        } catch (Exception e) {}
    }

    private int flagsFor(boolean m) {
        int f = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;
        return m ? f : (f | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
    }

    private Notification buildNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Crosshair", NotificationManager.IMPORTANCE_LOW);
            nm.createNotificationChannel(ch);
            b = new Notification.Builder(this, CHANNEL);
        } else {
            b = new Notification.Builder(this);
        }
        b.setSmallIcon(android.R.drawable.ic_menu_view);
        b.setContentTitle("Crosshair is on");
        b.setContentText(move ? "Drag the crosshair, then tap Lock" : "Tap Move to reposition it");
        b.setOngoing(true);
        b.addAction(android.R.drawable.ic_menu_mylocation, move ? "Lock" : "Move", actionIntent("move"));
        b.addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", actionIntent("stop"));
        return b.build();
    }

    private PendingIntent actionIntent(String action) {
        Intent i = new Intent(this, CrosshairService.class);
        i.setAction(action);
        int f = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) f |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getService(this, action.hashCode(), i, f);
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void toast(final String m) {
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override
            public void run() {
                Toast.makeText(getApplicationContext(), m, Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void shutdown() {
        try {
            if (view != null && wm != null) wm.removeView(view);
        } catch (Exception e) {}
        view = null;
        running = false;
        move = false;
    }

    @Override
    public void onDestroy() {
        shutdown();
        super.onDestroy();
    }

    /** Draws the picture from the HTML. Without a picture: old styles 0 Dot, 1 Cross, 2 Circle + Dot, 3 Sniper, 4 Tactical */
    private class CrossView extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bp = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        private final RectF dst = new RectF();

        CrossView(Context c) {
            super(c);
        }

        @Override
        protected void onDraw(Canvas c) {
            float d = getResources().getDisplayMetrics().density;
            float w = getWidth();
            float cx = w / 2f;
            float r = w / 2f - 4f * d;
            float gp = w * 0.12f;

            p.setColor(color);
            p.setStrokeCap(Paint.Cap.ROUND);

            if (move) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(1f * d);
                c.drawRect(1f, 1f, w - 1f, w - 1f, p);
            }

            // ===== picture from the HTML (all 20 styles, same as preview) =====
            if (bmp != null) {
                dst.set(0f, 0f, w, getHeight());
                c.drawBitmap(bmp, null, dst, bp);
                return;
            }

            p.setStrokeWidth(2.5f * d);

            switch (style) {
                case 0:
                    p.setStyle(Paint.Style.FILL);
                    c.drawCircle(cx, cx, w * 0.09f, p);
                    break;
                case 1:
                    p.setStyle(Paint.Style.STROKE);
                    c.drawLine(cx - r, cx, cx - gp, cx, p);
                    c.drawLine(cx + gp, cx, cx + r, cx, p);
                    c.drawLine(cx, cx - r, cx, cx - gp, p);
                    c.drawLine(cx, cx + gp, cx, cx + r, p);
                    break;
                case 2:
                    p.setStyle(Paint.Style.STROKE);
                    c.drawCircle(cx, cx, r * 0.7f, p);
                    p.setStyle(Paint.Style.FILL);
                    c.drawCircle(cx, cx, w * 0.06f, p);
                    break;
                case 3:
                    p.setStyle(Paint.Style.STROKE);
                    c.drawCircle(cx, cx, r, p);
                    c.drawLine(cx - r, cx, cx - gp, cx, p);
                    c.drawLine(cx + gp, cx, cx + r, cx, p);
                    c.drawLine(cx, cx - r, cx, cx - gp, p);
                    c.drawLine(cx, cx + gp, cx, cx + r, p);
                    p.setStyle(Paint.Style.FILL);
                    c.drawCircle(cx, cx, w * 0.04f, p);
                    break;
                default:
                    p.setStyle(Paint.Style.STROKE);
                    c.drawLine(cx - r * 0.6f, cx, cx - gp, cx, p);
                    c.drawLine(cx + gp, cx, cx + r * 0.6f, cx, p);
                    c.drawLine(cx, cx + gp, cx, cx + r * 0.6f, p);
                    p.setStyle(Paint.Style.FILL);
                    c.drawCircle(cx, cx, w * 0.05f, p);
                    break;
            }
        }
    }
}
