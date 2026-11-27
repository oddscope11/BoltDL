package dev.boltdl;

import android.app.Activity;
import android.graphics.Typeface;
import android.os.Bundle;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import org.json.JSONObject;

// Settings, in a process of its own (":settings"): nothing here is loaded, or slows, the download
// screen's start. Today: updating yt-dlp. A new option is one more section in onCreate.
public final class Settings extends Activity {
    private static final String RELEASES = "https://github.com/yt-dlp/yt-dlp-nightly-builds/releases/";
    private TextView version, status;
    private Button update;
    private LinearLayout list;
    private int pad;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        pad = (int) (20 * getResources().getDisplayMetrics().density);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(pad, pad, pad, pad);
        TextView title = text("Settings", 26);
        title.setTypeface(Typeface.DEFAULT_BOLD);

        section("yt-dlp");
        version = text("", 16);
        update = new Button(this);
        update.setText("Check for updates");
        // bolt.force (from adb): install the latest even if it isn't newer, to test the install path.
        boolean force = getIntent().getBooleanExtra("bolt.force", false);
        update.setOnClickListener(v -> {
            update.setEnabled(false);
            new Thread(() -> update(force), "update").start();
        });
        list.addView(update);
        status = text("", 15);

        section("About");
        String app;
        try { app = getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception e) { app = "?"; }
        text("BoltDL " + app, 15);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(list);
        // Android 15 draws apps under the status and navigation bars: keep clear of them.
        scroll.setOnApplyWindowInsetsListener((v, in) -> {
            android.graphics.Insets bars = in.getInsets(android.view.WindowInsets.Type.systemBars());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return in;
        });
        setContentView(scroll);
        version.setText("Version …");
        update.setEnabled(false);
        // The built-in copy's version is known once this install's files are unpacked (the
        // first open after an install does it, ~1 s). Then: downloaded copies no newer than
        // it are never used again, nor in use (an app update ends the app's processes).
        new Thread(() -> {
            File files = getFilesDir();
            try { Py.prepare(getApplicationContext()); } catch (IOException e) { Mark.log("unpack failed: " + e); }
            if (Yt.current(files).equals(Yt.bundled(files))) Yt.prune(files);
            runOnUiThread(() -> { showVersion(); update.setEnabled(true); });
        }, "prepare").start();
    }

    private TextView text(String s, int size) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setPadding(0, pad / 4, 0, pad / 4);
        list.addView(t);
        return t;
    }

    private void section(String name) {
        TextView t = text(name.toUpperCase(), 13);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setAlpha(0.6f);
        t.setPadding(0, pad * 3 / 2, 0, pad / 4);
    }

    private void showVersion() {
        File files = getFilesDir(), cur = Yt.current(files);
        String v = Yt.version(cur);
        version.setText("Version " + (v != null ? v : "?") + (cur.equals(Yt.bundled(files)) ? " · built in" : " · downloaded"));
    }

    private void say(String s) { runOnUiThread(() -> status.setText(s)); }

    // Checks first with one small request (the latest release's tag is in a redirect); only
    // if it's newer: download, check against the release's SHA-256 list, compile and test it
    // in Python, then switch. A failure at any step leaves the current copy in use.
    private void update(boolean force) {
        File files = getFilesDir(), cache = getCacheDir();
        File zip = new File(cache, "yt-dlp.zip");
        try {
            say("Checking…");
            File before = Yt.current(files);
            String now = Yt.version(before), latest = latestTag();
            if (!force && !Yt.newer(latest, now)) { say("Up to date (latest is " + latest + ")."); return; }
            say("Downloading yt-dlp " + latest + "…");
            String got = download(RELEASES + "download/" + latest + "/yt-dlp", zip);
            String sums = new String(get(RELEASES + "download/" + latest + "/SHA2-256SUMS"));
            String want = null;
            for (String line : sums.split("\n")) if (line.trim().endsWith("  yt-dlp")) want = line.trim().split("\\s+")[0];
            if (!got.equalsIgnoreCase(want)) throw new IOException("the download doesn't match the release's checksum");
            say("Installing yt-dlp " + latest + "…");
            Py.start(getApplicationContext(), "update");
            File dest = new File(Yt.updates(files), latest);
            dest.getParentFile().mkdirs();
            JSONObject a = new JSONObject().put("zip", zip.getPath()).put("dest", dest.getPath()).put("version", latest);
            JSONObject r = new JSONObject(Py.run("install", a.toString()));
            if (r.has("error")) throw new IOException(r.getString("error"));
            Yt.select(files, latest);
            Yt.prune(files, dest, before);
            Mark.log("yt-dlp " + latest + " installed: " + r);
            boolean used = Yt.current(files).equals(dest);
            say(used ? "Updated to " + latest + ". Used from the next download on."
                     : "Installed " + latest + ", but the built-in copy is as new: that one stays in use.");
        } catch (Exception e) {
            Mark.log("update failed: " + e);
            say("Couldn't update: " + e.getMessage());
        } finally {
            zip.delete();
            runOnUiThread(() -> { update.setEnabled(true); showVersion(); });
        }
    }

    private static String latestTag() throws IOException {
        HttpURLConnection c = open(RELEASES + "latest");
        c.setInstanceFollowRedirects(false);
        c.setRequestMethod("HEAD");
        int code = c.getResponseCode();
        String loc = c.getHeaderField("Location");
        c.disconnect();
        int at = loc != null ? loc.lastIndexOf("/tag/") : -1;
        if (code / 100 != 3 || at < 0) throw new IOException("GitHub answered " + code + " without a release");
        return loc.substring(at + 5);
    }

    // To file; returns its SHA-256 (hex).
    private static String download(String url, File to) throws Exception {
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        HttpURLConnection c = open(url);
        try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(to)) {
            byte[] buf = new byte[1 << 16];
            for (int n; (n = in.read(buf)) > 0; ) { out.write(buf, 0, n); sha.update(buf, 0, n); }
        } finally {
            c.disconnect();
        }
        StringBuilder hex = new StringBuilder();
        for (byte x : sha.digest()) hex.append(String.format("%02x", x));
        return hex.toString();
    }

    private static byte[] get(String url) throws IOException {
        HttpURLConnection c = open(url);
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[1 << 14];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            return out.toByteArray();
        } finally {
            c.disconnect();
        }
    }

    private static HttpURLConnection open(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        return c;
    }
}
