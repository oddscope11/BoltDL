package dev.boltdl;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.view.Gravity;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

// The download screen. Opened: the link from a share, or else the clipboard, is downloaded at
// once. Its button: cancel (or close); settings is the small gear in the corner.
public final class Main extends Activity {
    private static final Pattern LINK = Pattern.compile("https?://\\S+");
    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView status, detail;
    private Button button;
    private Job job;          // the download running, or null
    private String seen;      // the last link acted on, so a refocus doesn't repeat it
    private boolean again;
    private boolean fromSettings;  // back from our Settings: not a new visit, the clipboard isn't read

    private final class Job {
        final String url;
        final long start = Mark.now();
        volatile Fetch fetch;
        volatile boolean cancelled;
        Job(String url) { this.url = url; }
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Mark.log("create");
        Py.start(getApplicationContext(), "boltdl");
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        int pad = (int) (24 * getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad, pad, pad);
        status = new TextView(this);
        status.setTextSize(24);
        status.setTypeface(Typeface.DEFAULT_BOLD);
        status.setGravity(Gravity.CENTER);
        detail = new TextView(this);
        detail.setTextSize(15);
        detail.setGravity(Gravity.CENTER);
        detail.setPadding(0, pad / 2, 0, pad);
        button = new Button(this);
        button.setOnClickListener(v -> { if (job != null) job.cancelled = true; if (job != null && job.fetch != null) job.fetch.cancelled = true; finish(); });
        root.addView(status);
        root.addView(detail);
        root.addView(button);
        ImageButton settings = new ImageButton(this);
        settings.setImageResource(R.drawable.ic_settings);
        settings.setContentDescription("Settings");
        android.util.TypedValue ripple = new android.util.TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, ripple, true);
        settings.setBackgroundResource(ripple.resourceId);
        settings.setOnClickListener(v -> { fromSettings = true; startActivity(new Intent(this, Settings.class)); });
        FrameLayout frame = new FrameLayout(this);
        frame.addView(root);
        int size = pad * 2;
        FrameLayout.LayoutParams corner = new FrameLayout.LayoutParams(size, size, Gravity.TOP | Gravity.END);
        corner.setMargins(0, pad / 2, pad / 2, 0);
        frame.addView(settings, corner);
        // Android 15 draws apps under the status and navigation bars: keep clear of them.
        frame.setOnApplyWindowInsetsListener((v, in) -> {
            android.graphics.Insets bars = in.getInsets(android.view.WindowInsets.Type.systemBars());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return in;
        });
        setContentView(frame);
        idle("", "");
        fromIntent(getIntent());
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        fromIntent(i);
    }

    private void fromIntent(Intent i) {
        // bolt.again: download even if done before (./m run, measuring the same link).
        again = i.getBooleanExtra("bolt.again", false);
        if (Intent.ACTION_SEND.equals(i.getAction())) handle(i.getStringExtra(Intent.EXTRA_TEXT), "share");
    }

    // Out of sight, nothing downloading, and Settings has installed another yt-dlp since this
    // process loaded its own: end the process, so the next open starts with the new one.
    @Override protected void onStop() {
        super.onStop();
        if (job == null && Py.stale(this)) {
            Mark.log("yt-dlp updated: restarting");
            Process.killProcess(Process.myPid());
        }
    }

    // Android lets an app read the clipboard only while its window has focus: this is the first moment.
    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (!focus || job != null) return;
        if (fromSettings) { fromSettings = false; return; }
        ClipData clip = getSystemService(ClipboardManager.class).getPrimaryClip();
        CharSequence text = clip != null && clip.getItemCount() > 0 ? clip.getItemAt(0).getText() : null;
        handle(text != null ? text.toString() : null, "clipboard");
    }

    private void handle(String text, String from) {
        Matcher m = LINK.matcher(text != null ? text : "");
        if (!m.find()) {
            if (seen == null) idle("No link", "Copy a video's link, then open BoltDL.");
            return;
        }
        String url = m.group().replaceAll("[.,;:!?\"')\\]>]+$", "");
        if (url.equals(seen) || job != null) return;
        seen = url;
        Mark.log("link from " + from);
        SharedPreferences p = getSharedPreferences("done", MODE_PRIVATE);
        String before = p.getString(url, null);
        if (before != null && !again) { idle("Already downloaded", before); return; }
        Job j = job = new Job(url);
        show("Finding the video…", url, "Cancel");
        new Thread(() -> run(j, p), "job").start();
    }

    private void run(Job j, SharedPreferences p) {
        try {
            JSONObject r = new JSONObject(Py.extract(Short.resolve(j.url)));
            Mark.log("extracted, fast=" + r.optBoolean("fast") + " (python " + r.optLong("ms") + " ms, requests [start, took, host]: " + r.optJSONArray("reqs") + ")");
            if (r.has("error")) throw new Exception(r.getString("error"));
            JSONArray items = r.getJSONArray("items");
            StringBuilder names = new StringBuilder();
            for (int i = 0; i < items.length() && !j.cancelled; i++) {
                JSONObject it = items.getJSONObject(i);
                Map<String, String> h = new HashMap<>();
                JSONObject hj = it.getJSONObject("headers");
                for (java.util.Iterator<String> k = hj.keys(); k.hasNext(); ) { String n = k.next(); h.put(n, hj.getString(n)); }
                Fetch f = j.fetch = new Fetch();
                String name = it.getString("name");
                ui.post(() -> progress(j));
                Mark.log("saved " + f.download(getContentResolver(), it.getString("url"), h, name, it.getString("ext")));
                names.append(names.length() > 0 ? "\n" : "").append(name).append('.').append(it.getString("ext"));
            }
            if (j.cancelled) return;
            long ms = Mark.now() - j.start;
            Mark.log("done");
            String saved = "Download/" + names + "\n" + String.format("%.1f s", ms / 1000.0);
            p.edit().putString(j.url, saved).apply();
            ui.post(() -> { job = null; idle("Saved", saved); });
        } catch (Exception e) {
            Mark.log("failed: " + e);
            if (j.cancelled) return;
            ui.post(() -> { job = null; idle("Couldn't download", String.valueOf(e.getMessage())); });
        }
    }

    // While a file downloads: its progress, ~5 times a second; nothing once it's done.
    private void progress(Job j) {
        Fetch f = j.fetch;
        if (job != j || f == null) return;
        long got = f.got.get(), total = f.total;
        status.setText(total > 0 ? (100 * got / total) + " %" : "Downloading…");
        detail.setText(String.format("%.1f / %s MB", got / 1e6, total > 0 ? String.format("%.1f", total / 1e6) : "?"));
        ui.postDelayed(() -> progress(j), 200);
    }

    private void show(String s, String d, String b) { status.setText(s); detail.setText(d); button.setText(b); }

    private void idle(String s, String d) { show(s, d, "Close"); }
}
