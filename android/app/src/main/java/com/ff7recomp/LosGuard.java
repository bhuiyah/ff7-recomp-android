package com.ff7recomp;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileWriter;
import java.io.IOException;
import java.util.ArrayList;

/**
 * Keeps ART's large objects out of ff7_en.exe (docs/LOS_GUARD.md).
 *
 * The game's process inherits ART's free-list large object space (LOS): on the AYN Thor
 * [0x00010000, 0x30010000), where every primitive array of 12 KB or more is placed and never moved.
 * The runtime maps ff7_en.exe at its fixed address 0x00400000 with MAP_FIXED, in the middle of that
 * space, and ART is not told. Once about 3.9 MB of large arrays are alive (the second screen's
 * sprite sheets, maps, fonts, mod portraits), ART hands out arrays inside the exe's .data/.bss: the
 * game and Java overwrite each other (DsView's arrays read length 0, the game calls a null function
 * pointer, Scudo finds corrupted headers).
 *
 * The cure: before the exe is mapped and before anything large is allocated, take one byte[] big
 * enough to cover the exe's whole range and keep it for the life of the process. ART then sees that
 * range as in use and never places or frees anything there. The guard's contents become the exe once
 * it is mapped over them; nothing reads them, and its header lies below 0x00400000.
 *
 * files/env.txt (pushed with adb), read here: FF7_LOS_GUARD=0 leaves the guard out (to compare);
 * FF7_TEST_LOS_FILL_MB=N takes N MB of large arrays 15 s after the game
 * starts and reports how many landed inside the exe. FF7_TEST_LOS_AT_BOTTOM=1: for a device whose LOS
 * is elsewhere, the checks pretend the exe sits 0x3F0000 above the LOS's start, where it lies when the
 * LOS starts at 0x10000 (#155's and #158's Thors), so the guard and the fill can be tried there.
 */
final class LosGuard {
    private static final String TAG = "FF7LosGuard";
    /** ff7_en.exe 1.02: mapped at 0x00400000, span 0xB6F000 (ff7.log "[pe] ... mapped at"). */
    static long EXE_LO = 0x00400000L, EXE_HI = 0x00F6F000L;
    /** The guard: from the LOS's current top (at most EXE_LO when it matters) past EXE_HI, rounded up. */
    private static final int GUARD_BYTES = 0x01000000;

    private static byte[] guard;   // held for the life of the process, never released
    private static String status;  // null until install() ran
    private static String losText = "?";
    private static final ArrayList<byte[]> fill = new ArrayList<>();

    private static boolean libLoaded, libTried;

    private static native long nativeAddress(byte[] a);

    private LosGuard() {}

    /** Once per process, first thing in GameActivity.onCreate (and CompanionHostActivity's): before
     *  libff7 loads, before nativeStart maps the exe, before any large array. */
    static synchronized void install(Context ctx) {
        if (status != null) return;
        try {
            installOrThrow(ctx);
        } catch (Throwable t) {   // runs before Reports.keepJavaCrashes: it must never stop the game
            status = "FAILED: " + t;
            Log.w(TAG, status, t);
        }
    }

    private static void installOrThrow(Context ctx) {
        String env = readSmall(new File(Storage.root(ctx), "env.txt"));
        long[] los = losRange();
        losText = los == null ? "none" : hex(los[0]) + "-" + hex(los[1]);
        if (los != null && env.contains("FF7_TEST_LOS_AT_BOTTOM=1")) {
            EXE_LO = los[0] + 0x3F0000L;
            EXE_HI = EXE_LO + 0xB6F000L;
            losText += ", test: exe taken as at the LOS's bottom";
        }
        if (env.contains("FF7_LOS_GUARD=0")) {
            status = "off (FF7_LOS_GUARD=0 in env.txt)";
        } else if (los == null || los[1] <= EXE_LO || los[0] >= EXE_HI) {
            status = "not needed";   // no free-list LOS around the exe: a mmap per object cannot land on it
        } else {
            byte[] g;
            try {
                g = new byte[GUARD_BYTES];
            } catch (OutOfMemoryError e) {
                g = null;
            }
            if (g == null) {
                status = "FAILED: out of memory";
            } else {
                guard = g;           // kept in every case: harmless, and it may cover the exe even if unseen
                long at = addressOf(g);
                status = at < 0 ? "held, address unknown"
                       : at <= EXE_LO && at + g.length >= EXE_HI ? "ok at " + hex(at) + "-" + hex(at + g.length)
                       : "MISSED at " + hex(at) + "-" + hex(at + g.length) + " (Java arrays may already be inside the exe range)";
            }
        }
        String line = status + "  [LOS " + losText + ", exe " + hex(EXE_LO) + "-" + hex(EXE_HI) + "]";
        if (status.startsWith("ok") || status.startsWith("not needed")) Log.i(TAG, line); else Log.w(TAG, line);
        write(ctx, line, false);
    }

    /** FF7_TEST_LOS_FILL_MB=N in env.txt, debuggable builds: the stress test of docs/LOS_GUARD.md §4.2. */
    static void scheduleTestFill(Context ctx, android.os.Handler h) {
        String env = readSmall(new File(Storage.root(ctx), "env.txt"));   // env.txt is only written with adb
        int i = env.indexOf("FF7_TEST_LOS_FILL_MB=");
        if (i < 0) return;
        int mb = 0;
        for (int j = i + "FF7_TEST_LOS_FILL_MB=".length(); j < env.length() && Character.isDigit(env.charAt(j)); j++)
            mb = mb * 10 + (env.charAt(j) - '0');
        final int n = mb * 4;   // 256 KB arrays
        final Context app = ctx.getApplicationContext();
        h.postDelayed(() -> {
            int inside = 0, known = 0;
            synchronized (fill) {
                try {
                    for (int k = 0; k < n; k++) fill.add(new byte[256 * 1024]);
                } catch (OutOfMemoryError e) {
                    Log.w(TAG, "test fill stopped at " + fill.size() / 4 + " MB: Java heap full");
                }
                for (byte[] a : fill) {
                    long at = addressOf(a);
                    if (at < 0) continue;
                    known++;
                    if (at + a.length > EXE_LO && at < EXE_HI) inside++;
                }
            }
            String line = "test fill " + fill.size() / 4 + " MB: " + inside + " of " + known + " arrays inside the exe range";
            Log.w(TAG, line);
            write(app, line, true);
            // (debuggable builds wrote 0x55 over them here, as DsView's pixels would over the game; not
            // in a release build, which is also what a test with FF7_TEST_LOS_AT_BOTTOM runs on)
        }, 15000);
    }

    private static long addressOf(byte[] a) {
        if (!libTried) {   // after the guard's allocation: loading code takes no large Java arrays, but keep it after
            libTried = true;
            try {
                System.loadLibrary("ff7launcher");
                libLoaded = true;
            } catch (Throwable t) {
                Log.w(TAG, "libff7launcher: " + t);
            }
        }
        if (!libLoaded) return -1;
        try {
            return nativeAddress(a);
        } catch (Throwable t) {
            return -1;
        }
    }

    /** The span of ART's free-list large object space in /proc/self/maps (it is split in two once the
     *  exe is mapped over it), or null. Read in small pieces: nothing of 12 KB or more before the guard. */
    private static long[] losRange() {
        long lo = Long.MAX_VALUE, hi = -1;
        try (FileInputStream in = new FileInputStream("/proc/self/maps")) {
            byte[] buf = new byte[4096];
            StringBuilder line = new StringBuilder(160);
            for (int r; (r = in.read(buf)) > 0; ) {
                for (int k = 0; k < r; k++) {
                    char c = (char) (buf[k] & 0xff);
                    if (c != '\n') { line.append(c); continue; }
                    // "00010000-00400000 rw-p 00000000 00:00 0   [anon:dalvik-free list large object space]"
                    if (line.indexOf("free list large object space") >= 0) {
                        int dash = line.indexOf("-"), sp = line.indexOf(" ");
                        if (dash > 0 && sp > dash) {
                            long a = Long.parseLong(line.substring(0, dash), 16), b = Long.parseLong(line.substring(dash + 1, sp), 16);
                            lo = Math.min(lo, a);
                            hi = Math.max(hi, b);
                        }
                    }
                    line.setLength(0);
                }
            }
        } catch (IOException | NumberFormatException e) {
            Log.w(TAG, "/proc/self/maps: " + e);
        }
        return hi < 0 ? null : new long[] { lo, hi };
    }

    private static String readSmall(File f) {
        if (!f.isFile()) return "";
        StringBuilder s = new StringBuilder();
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[2048];
            for (int r; (r = in.read(buf)) > 0 && s.length() < 65536; ) s.append(new String(buf, 0, r, java.nio.charset.StandardCharsets.UTF_8));
        } catch (IOException ignored) {
        }
        return s.toString();
    }

    /** files/losguard.txt, which Report a problem includes. */
    private static void write(Context ctx, String line, boolean append) {
        try (FileWriter w = new FileWriter(new File(Storage.root(ctx), "losguard.txt"), append)) {
            w.write(new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(new java.util.Date()) + " " + line + "\n");
        } catch (IOException e) {
            Log.w(TAG, "losguard.txt: " + e);
        }
    }

    private static String hex(long v) { return "0x" + Long.toHexString(v); }
}
