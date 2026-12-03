package com.sabir.bridge.test;

import android.app.Activity;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import rikka.shizuku.Shizuku;

/** Minimal test client for Sabir Bridge: shows status, asks permission, runs shell commands as the shell user. */
public class MainActivity extends Activity implements Shizuku.OnBinderReceivedListener,
        Shizuku.OnBinderDeadListener, Shizuku.OnRequestPermissionResultListener {
    private static final int REQ = 101;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView status, out;
    private EditText cmd;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        int p = (int) (16 * getResources().getDisplayMetrics().density);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(p, p, p, p);

        status = new TextView(this);
        status.setTextSize(16);
        root.addView(status);

        root.addView(button("Refresh status", v -> refresh()));
        root.addView(button("Request permission", v -> requestPerm()));
        root.addView(button("Run:  id", v -> run("id")));
        root.addView(button("Run:  ls /sdcard/Android/data", v -> run("ls /sdcard/Android/data")));

        cmd = new EditText(this);
        cmd.setHint("custom shell command");
        cmd.setSingleLine(true);
        root.addView(cmd);
        root.addView(button("Run custom command", v -> run(cmd.getText().toString().trim())));

        out = new TextView(this);
        out.setTypeface(Typeface.MONOSPACE);
        out.setTextSize(12);
        out.setTextIsSelectable(true);
        root.addView(out);

        ScrollView sv = new ScrollView(this);
        sv.addView(root);
        setContentView(sv);

        Shizuku.addBinderReceivedListenerSticky(this);
        Shizuku.addBinderDeadListener(this);
        Shizuku.addRequestPermissionResultListener(this);
        refresh();
    }

    private Button button(String t, View.OnClickListener l) {
        Button x = new Button(this);
        x.setText(t);
        x.setAllCaps(false);
        x.setOnClickListener(l);
        return x;
    }

    @Override protected void onDestroy() {
        Shizuku.removeBinderReceivedListener(this);
        Shizuku.removeBinderDeadListener(this);
        Shizuku.removeRequestPermissionResultListener(this);
        super.onDestroy();
    }

    @Override public void onBinderReceived() { ui.post(this::refresh); }
    @Override public void onBinderDead() { ui.post(this::refresh); }
    @Override public void onRequestPermissionResult(int code, int result) { ui.post(this::refresh); }

    private boolean granted() {
        try { return Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED; } catch (Throwable t) { return false; }
    }

    private void refresh() {
        if (!Shizuku.pingBinder()) {
            status.setText("Sabir Bridge: NOT running\n(open Sabir Bridge and press Start)");
            return;
        }
        status.setText("Sabir Bridge: RUNNING\nuid " + Shizuku.getUid() + "  ·  version " + Shizuku.getVersion()
                + "\nPermission for this app: " + (granted() ? "GRANTED" : "not granted"));
    }

    private void requestPerm() {
        if (!Shizuku.pingBinder()) { toast("Sabir Bridge is not running"); return; }
        if (granted()) { toast("Already granted"); return; }
        if (Shizuku.shouldShowRequestPermissionRationale()) {
            toast("Denied earlier: open Sabir Bridge > Authorized applications and allow this app");
            return;
        }
        Shizuku.requestPermission(REQ);
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

    private static String read(InputStream in) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] b = new byte[4096];
        int n;
        while ((n = in.read(b)) > 0) o.write(b, 0, n);
        return new String(o.toByteArray(), StandardCharsets.UTF_8);
    }

    private void run(final String command) {
        if (command.isEmpty()) { toast("Type a command first"); return; }
        if (!Shizuku.pingBinder()) { toast("Sabir Bridge is not running"); return; }
        if (!granted()) { toast("Request permission first"); return; }
        out.setText("running...");
        new Thread(() -> {
            String r;
            try {
                // Shizuku.newProcess is private in API 13, so call it by reflection
                Method m = Shizuku.class.getDeclaredMethod("newProcess", String[].class, String[].class, String.class);
                m.setAccessible(true);
                Process pr = (Process) m.invoke(null, new Object[]{new String[]{"sh", "-c", command}, null, null});
                String o = read(pr.getInputStream());
                String e = read(pr.getErrorStream());
                int code = pr.waitFor();
                r = "$ " + command + "\n" + o + (e.isEmpty() ? "" : "\n[stderr]\n" + e) + "\n(exit " + code + ")";
            } catch (Throwable t) {
                Throwable c = t.getCause() != null ? t.getCause() : t;
                r = "Error: " + c;
            }
            final String fr = r;
            ui.post(() -> out.setText(fr));
        }).start();
    }
}
