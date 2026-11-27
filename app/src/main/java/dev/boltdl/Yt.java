package dev.boltdl;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;

// Which yt-dlp runs: the one built into the app (files/py/yt), or one Settings installed
// (files/yt/<version>, chosen by the file files/yt/current). The newer one wins, so an app
// update carrying a newer yt-dlp beats an older download. Every copy's folder has a VERSION.
final class Yt {
    static File bundled(File files) { return new File(files, "py/yt"); }

    static File updates(File files) { return new File(files, "yt"); }

    static File current(File files) {
        File b = bundled(files);
        String chosen = read(new File(updates(files), "current"));
        File d = chosen != null ? new File(updates(files), chosen) : null;
        String dv = d != null ? version(d) : null;
        return dv != null && newer(dv, version(b)) ? d : b;
    }

    static String version(File dir) { return read(new File(dir, "VERSION")); }

    // yt-dlp's versions are dates, maybe with a build number: 2026.10.26, 2026.10.26.232901.
    static boolean newer(String a, String b) {
        if (b == null) return a != null;
        if (a == null) return false;
        String[] x = a.split("\\."), y = b.split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            long p = i < x.length ? num(x[i]) : 0, q = i < y.length ? num(y[i]) : 0;
            if (p != q) return p > q;
        }
        return false;
    }

    // Makes files/yt/<version> the copy to run, atomically (written aside, then renamed).
    static void select(File files, String version) throws IOException {
        File tmp = new File(updates(files), "current.tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) { out.write(version.getBytes()); }
        if (!tmp.renameTo(new File(updates(files), "current"))) throw new IOException("couldn't switch to " + version);
    }

    // Deletes downloaded copies other than keep (a running app may still use the one before).
    static void prune(File files, File... keep) {
        File[] all = updates(files).listFiles();
        if (all == null) return;
        outer:
        for (File f : all) {
            if (!f.isDirectory()) continue;
            for (File k : keep) if (f.equals(k)) continue outer;
            delete(f);
        }
    }

    static void delete(File f) {
        File[] in = f.listFiles();
        if (in != null) for (File g : in) delete(g);
        f.delete();
    }

    private static long num(String s) {
        try { return Long.parseLong(s); } catch (NumberFormatException e) { return 0; }
    }

    private static String read(File f) {
        try { return new String(Files.readAllBytes(f.toPath())).trim(); } catch (IOException e) { return null; }
    }
}
