package dev.boltdl;

import android.os.Process;
import android.os.SystemClock;
import android.util.Log;

// Timestamps in logcat (tag "bolt"), in ms since the process started: ./m reads them.
final class Mark {
    static long now() { return SystemClock.uptimeMillis(); }

    static void log(String what) {
        Log.i("bolt", "t=" + (now() - Process.getStartUptimeMillis()) + " " + what);
    }

    static void log(String what, long since) {
        Log.i("bolt", "t=" + (now() - Process.getStartUptimeMillis()) + " " + what + " (" + (now() - since) + " ms)");
    }
}
