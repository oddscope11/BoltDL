package dev.boltdl;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.webkit.MimeTypeMap;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

// One file from a URL straight into Download: no temporary copy. The first request
// learns the size; past PART bytes, the rest comes over up to WAYS connections at once,
// each writing at its own offset.
final class Fetch {
    static final int WAYS = 4;
    static final long PART = 512 << 10;

    final AtomicLong got = new AtomicLong();
    volatile long total = -1;
    volatile boolean cancelled;

    Uri download(ContentResolver cr, String url, Map<String, String> headers, String name, String ext) throws Exception {
        ContentValues v = new ContentValues();
        v.put(MediaStore.Downloads.DISPLAY_NAME, name + "." + ext);
        String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
        v.put(MediaStore.Downloads.MIME_TYPE, mime != null ? mime : "video/mp4");
        v.put(MediaStore.Downloads.RELATIVE_PATH, "Download/");
        v.put(MediaStore.Downloads.IS_PENDING, 1);  // hidden from other apps until complete
        Uri uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
        if (uri == null) throw new IOException("couldn't create file in Download/");
        boolean ok = false;
        try (ParcelFileDescriptor fd = cr.openFileDescriptor(uri, "rw")) {
            if (fd == null) throw new IOException("couldn't open file in Download/");
            try (FileChannel out = new FileOutputStream(fd.getFileDescriptor()).getChannel()) {
            long t = Mark.now();
            HttpURLConnection first = open(url, headers, 0, -1);
            int code = first.getResponseCode();
            if (code != 200 && code != 206) throw new IOException("HTTP " + code);
            long size = code == 206 ? rangeTotal(first.getHeaderField("Content-Range")) : first.getContentLengthLong();
            total = size;
            Mark.log("first response " + code + ", " + size + " B", t);
            int ways = code == 206 && size > 0 ? (int) Math.max(1, Math.min(WAYS, size / PART)) : 1;
            long[] at = new long[ways + 1];
            for (int i = 0; i <= ways; i++) at[i] = size > 0 ? size * i / ways : (i == 0 ? 0 : Long.MAX_VALUE);
            List<Thread> others = new ArrayList<>();
            Exception[] err = new Exception[ways];
            for (int i = 1; i < ways; i++) {
                int k = i;
                Thread th = new Thread(() -> {
                    try { copy(open(url, headers, at[k], at[k + 1] - 1), out, at[k], at[k + 1]); }
                    catch (Exception e) { err[k] = e; }
                }, "fetch" + i);
                th.start();
                others.add(th);
            }
            try { copy(first, out, 0, at[1]); } catch (Exception e) { err[0] = e; }
            for (Thread th : others) th.join();
            for (Exception e : err) if (e != null) throw e;
            if (cancelled) throw new InterruptedException("cancelled");
            Mark.log("downloaded " + got.get() + " B over " + ways, t);
            ok = true;
            }
        } finally {
            if (ok) {
                v.clear();
                v.put(MediaStore.Downloads.IS_PENDING, 0);
                cr.update(uri, v, null, null);
            } else {
                cr.delete(uri, null, null);
            }
        }
        return uri;
    }

    private static HttpURLConnection open(String url, Map<String, String> headers, long from, long to) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        for (Map.Entry<String, String> h : headers.entrySet()) c.setRequestProperty(h.getKey(), h.getValue());
        c.setRequestProperty("Accept-Encoding", "identity");  // byte offsets must be the file's
        c.setRequestProperty("Range", "bytes=" + from + "-" + (to >= 0 ? to : ""));
        c.setConnectTimeout(15000);
        c.setReadTimeout(20000);
        return c;
    }

    // Reads the response into out at [from, to), then closes it.
    private void copy(HttpURLConnection c, FileChannel out, long from, long to) throws IOException {
        byte[] buf = new byte[1 << 16];
        ByteBuffer bb = ByteBuffer.wrap(buf);
        long pos = from;
        try (InputStream in = c.getInputStream()) {
            while (pos < to && !cancelled) {
                int n = in.read(buf, 0, (int) Math.min(buf.length, to - pos));
                if (n < 0) break;
                bb.clear().limit(n);
                while (bb.hasRemaining()) pos += out.write(bb, pos);
                got.addAndGet(n);
            }
        } finally {
            c.disconnect();
        }
        if (to != Long.MAX_VALUE && pos < to && !cancelled) throw new IOException("connection ended at " + pos + " of " + to);
    }

    private static long rangeTotal(String contentRange) {  // "bytes 0-99/1234" -> 1234
        int slash = contentRange == null ? -1 : contentRange.lastIndexOf('/');
        try { return slash < 0 ? -1 : Long.parseLong(contentRange.substring(slash + 1).trim()); }
        catch (NumberFormatException e) { return -1; }
    }
}
