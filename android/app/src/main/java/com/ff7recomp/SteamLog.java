package com.ff7recomp;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

import in.dragonbra.javasteam.util.log.LogListener;
import in.dragonbra.javasteam.util.log.LogManager;

/**
 * files/steam/steam.log: what happened on the way to Steam (which server, and the real reason a
 * connection dropped). JavaSteam only says "disconnected"; the cause (a TLS or socket error) goes
 * to its logger, which this records. Problem reports include it (GitHub #102/#104).
 *
 * Only connection-level lines are kept: no message contents, account names or tokens.
 */
final class SteamLog {
    private static final long MAX = 256 * 1024;
    private static volatile File file;
    private static volatile String lastError;

    private SteamLog() {}

    static synchronized void start(File f) {
        if (file != null) return;
        file = f;
        LogManager.addListener(new LogListener() {
            @Override public void onLog(Class<?> c, String m, Throwable t) {
                // Connection lifecycle only (not every message sent or received).
                String n = c.getSimpleName();
                if (!(n.contains("WebSocket") || n.contains("ServerList") || n.contains("SteamDirectory"))) return;
                if (t == null && m != null && m.contains("Received pong")) return;
                line(n + ": " + (m == null ? "" : m) + (t == null ? "" : " - " + describe(t)));
            }

            @Override public void onError(Class<?> c, String m, Throwable t) {
                String n = c.getSimpleName();
                if (t != null) lastError = describe(t);
                else if (m != null) lastError = m;
                line("ERROR " + n + ": " + (m == null ? "" : m) + (t == null ? "" : " - " + describe(t)));
            }
        });
    }

    static void clearError() { lastError = null; }

    /** The last connection error JavaSteam reported, or null. */
    static String lastError() { return lastError; }

    /** An exception and its causes, one line. */
    static String describe(Throwable t) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; t != null && i < 4; i++, t = t.getCause()) {
            if (t instanceof java.util.concurrent.ExecutionException && t.getCause() != null) continue;
            if (b.length() > 0) b.append(" <- ");
            b.append(t.getClass().getSimpleName());
            if (t.getMessage() != null) b.append(": ").append(t.getMessage());
            if (t.getCause() == t) break;
        }
        return b.toString();
    }

    static synchronized void line(String s) {
        File f = file;
        if (f == null) return;
        try {
            f.getParentFile().mkdirs();
            if (f.length() > MAX) {
                File prev = new File(f.getParentFile(), "steam.prev.log");
                prev.delete();
                f.renameTo(prev);
            }
            String stamp = new SimpleDateFormat("MM-dd HH:mm:ss.SSS Z", Locale.US).format(new Date());
            try (OutputStream o = new FileOutputStream(f, true)) {
                o.write((stamp + "  " + s + "\n").getBytes(StandardCharsets.UTF_8));
            }
        } catch (Throwable ignored) {}
    }
}
