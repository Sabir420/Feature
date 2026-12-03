package com.sabir.bridge.sktest;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Plain Android code, no library: exactly what a Sketchware project does to use Sabir Bridge. */
public class MainActivity extends Activity {
    private static final int REQ = 55;
    private TextView out;
    private EditText cmd;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        int p = (int) (16 * getResources().getDisplayMetrics().density);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(p, p, p, p);

        TextView t = new TextView(this);
        t.setTextSize(15);
        t.setText("1. Start Sabir Bridge.\n2. Press a button below.\n3. The first time, an Allow box appears: tap Allow. After that it runs silently.");
        root.addView(t);

        root.addView(btn("Run:  id", () -> run("id")));
        root.addView(btn("Run:  ls /sdcard/Android/data", () -> run("ls /sdcard/Android/data")));
        cmd = new EditText(this);
        cmd.setHint("custom shell command");
        cmd.setSingleLine(true);
        root.addView(cmd);
        root.addView(btn("Run custom command", () -> run(cmd.getText().toString().trim())));
        root.addView(btn("Open Sabir Bridge", () -> {
            try {
                Intent i = getPackageManager().getLaunchIntentForPackage("com.sabir.bridge");
                if (i != null) startActivity(i); else out.setText("Sabir Bridge is not installed");
            } catch (Throwable e) { out.setText("Cannot open Sabir Bridge: " + e); }
        }));

        out = new TextView(this);
        out.setTypeface(Typeface.MONOSPACE);
        out.setTextSize(12);
        out.setTextIsSelectable(true);
        root.addView(out);

        ScrollView sv = new ScrollView(this);
        sv.addView(root);
        setContentView(sv);
    }

    private Button btn(String text, final Runnable r) {
        Button x = new Button(this);
        x.setText(text);
        x.setAllCaps(false);
        x.setOnClickListener(v -> r.run());
        return x;
    }

    private void run(String command) {
        if (command.isEmpty()) { out.setText("Type a command first"); return; }
        Intent i = new Intent();
        i.setClassName("com.sabir.bridge", "moe.shizuku.manager.web.BridgeControlActivity");
        i.setAction("BRIDGE_RUN");
        i.putExtra("cmd", command);
        out.setText("running...");
        try { startActivityForResult(i, REQ); }
        catch (ActivityNotFoundException e) { out.setText("Sabir Bridge is not installed (or not visible: add <queries> in the manifest)"); }
    }

    @Override protected void onActivityResult(int req, int res, Intent d) {
        super.onActivityResult(req, res, d);
        if (req != REQ) return;
        if (d == null) { out.setText("No answer (cancelled)"); return; }
        boolean ok = d.getBooleanExtra("success", false);
        String msg = String.valueOf(d.getStringExtra("message"));
        String o = d.getStringExtra("output");
        String hint = "";
        if (msg.equals("DENIED_BY_USER")) hint = "\n=> You tapped Deny. Run again and tap Allow.";
        else if (msg.equals("BRIDGE_NOT_RUNNING")) hint = "\n=> Start the bridge first.";
        else if (msg.equals("USE_START_ACTIVITY_FOR_RESULT")) hint = "\n=> Use startActivityForResult.";
        out.setText((ok ? "SUCCESS" : "FAILED") + "  [" + msg + "]" + hint + "\n\n" + (o == null ? "" : o));
    }
}
