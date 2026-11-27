package dev.boltdl;

import android.content.Context;
import android.system.Os;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

// The embedded Python, on a thread of its own, one per process: "boltdl" with yt-dlp (the
// download screen, started at its first moment so Python loads while the window opens and
// the link is read), or "update" without it (the settings process, only to install one).
final class Py {
    private static final ExecutorService thread = Executors.newSingleThreadExecutor(r -> new Thread(r, "py"));
    private static Future<String> ready;
    private static volatile File yt;  // the yt-dlp this process loaded (boltdl only)

    private static native String init(String home, String[] paths, String module, String files);
    private static native String call(String fn, String arg);

    static synchronized void start(Context c, String module) {
        if (ready != null) return;
        File files = c.getFilesDir();
        ready = thread.submit(() -> {
            long t = Mark.now();
            File py = new File(files, "py");
            Mark.log("python files " + (prepare(c) ? "unpacked" : "ready"), t);
            Os.setenv("SSL_CERT_FILE", new File(py, "ca.pem").getPath(), true);
            t = Mark.now();
            System.loadLibrary("boltdl");  // here, not on the main thread: libpython is 5.8 MB
            List<String> paths = new ArrayList<>();
            String lib = new File(py, "lib").getPath();
            paths.add(lib);
            paths.add(lib + "/lib-dynload");
            if (module.equals("boltdl")) {
                yt = Yt.current(files);
                paths.add(yt.getPath());
            }
            paths.add(new File(py, "app").getPath());
            String r = init(py.getPath(), paths.toArray(new String[0]), module, files.getPath());
            Mark.log("python ready " + r + (yt != null ? " from " + yt : ""), t);
            return r;
        });
    }

    // Blocks until Python is ready and fn(arg) returns. Returns its JSON.
    static String run(String fn, String arg) throws Exception {
        ready.get();
        return thread.submit(() -> call(fn, arg)).get();
    }

    static String extract(String url) throws Exception { return run("extract", url); }

    // This process runs a yt-dlp other than the one now chosen (Settings installed one since).
    static boolean stale(Context c) {
        File y = yt;
        return y != null && !y.equals(Yt.current(c.getFilesDir()));
    }

    // files/py matching this install. Two processes (downloads, settings) may ask at once:
    // one unpacks, the other waits. Returns whether it unpacked.
    static boolean prepare(Context c) throws IOException {
        File files = c.getFilesDir();
        try (FileChannel ch = new RandomAccessFile(new File(files, "py.lock"), "rw").getChannel();
             FileLock lock = ch.lock()) {
            return unpack(c, new File(files, "py"));
        }
    }

    // Once per install: py.zip from the APK into files/py, and the system's CA certificates
    // in one file (Python's OpenSSL doesn't read Android's certificate folder).
    private static boolean unpack(Context c, File py) throws IOException {
        String stamp;
        try (InputStream in = c.getAssets().open("py.stamp")) { stamp = new String(readAll(in)); }
        File done = new File(py, "stamp");
        if (done.exists() && stamp.equals(new String(java.nio.file.Files.readAllBytes(done.toPath())))) return false;
        Yt.delete(py);
        String root = py.getCanonicalPath() + File.separator;
        byte[] buf = new byte[1 << 16];
        try (ZipInputStream z = new ZipInputStream(new java.io.BufferedInputStream(c.getAssets().open("py.zip"), 1 << 16))) {
            for (ZipEntry e; (e = z.getNextEntry()) != null; ) {
                File f = new File(py, e.getName());
                if (!f.getCanonicalPath().startsWith(root)) throw new IOException("bad zip entry: " + e.getName());
                f.getParentFile().mkdirs();
                try (OutputStream out = new FileOutputStream(f)) {
                    for (int n; (n = z.read(buf)) > 0; ) out.write(buf, 0, n);
                }
            }
        }
        File certs = new File("/apex/com.android.conscrypt/cacerts");
        if (!certs.isDirectory()) certs = new File("/system/etc/security/cacerts");
        File[] list = certs.listFiles();
        try (OutputStream out = new FileOutputStream(new File(py, "ca.pem"))) {
            if (list != null) for (File f : list) out.write(java.nio.file.Files.readAllBytes(f.toPath()));
        }
        try (OutputStream out = new FileOutputStream(done)) { out.write(stamp.getBytes()); }
        return true;
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[1 << 12];
        for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
        return out.toByteArray();
    }
}
