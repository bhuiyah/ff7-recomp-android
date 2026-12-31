package com.ff7recomp;

import android.util.Log;

import java.util.function.BooleanSupplier;

import in.dragonbra.javasteam.enums.EResult;

/**
 * Steam play time (Achievements > Steam play time; GitHub #178): a signed-in Steam connection that
 * says this account is playing FF7 while the game is on the screen, as the Steam client does; Steam
 * counts the hours itself. It never pushes another device aside: while the account plays there it
 * waits, and when a game started there ends our session, it is over until the next start.
 */
final class SteamPlayTime {
    private static final String TAG = "FF7Steam";

    /** A signed-in session of its own (SteamLink.openForPlayTime). */
    interface Source { SteamLink.Session open() throws Exception; }

    // Steam says right after the log-on whether another device is playing: wait for that first
    static long SETTLE_MS = 3000, AWAY_MS = 60_000, RETRY_MS = 30_000, RETRY_MAX_MS = 600_000;

    private final Source source;
    private final BooleanSupplier onScreen;
    private volatile boolean running = true;
    private Thread thread;

    private SteamPlayTime(Source s, BooleanSupplier on) { source = s; onScreen = on; }

    static SteamPlayTime start(Source s, BooleanSupplier onScreen) {
        SteamPlayTime p = new SteamPlayTime(s, onScreen);
        p.thread = new Thread(p::run, "steam-playtime");
        p.thread.setDaemon(true);
        p.thread.start();
        return p;
    }

    void stop() { running = false; thread.interrupt(); }

    private static long now() { return System.nanoTime() / 1_000_000; }

    private void run() {
        SteamLink.Session s = null;
        boolean told = false;
        long opened = 0, seen = now(), next = now(), retry = RETRY_MS;
        try {
            while (running) {
                long t = now();
                boolean here = onScreen.getAsBoolean();
                if (here) seen = t;
                if (s != null && (s.loggedOff == EResult.LoggedInElsewhere || s.loggedOff == EResult.LogonSessionReplaced)) {
                    Log.i(TAG, "play time: this account plays on another device (" + s.loggedOff + "), stopped");
                    return;
                }
                if (s != null && (s.lastDown != 0 || s.loggedOff != null)) {      // connection lost
                    Log.i(TAG, "play time: connection lost, trying again later");
                    s.close();
                    s = null;
                    next = t + retry;
                    retry = Math.min(retry * 2, RETRY_MAX_MS);
                }
                if (s == null) {
                    if (here && t >= next) {
                        try {
                            s = source.open();
                            opened = now();
                            told = false;
                        } catch (SteamLink.TokenRejected e) {
                            Log.w(TAG, "play time: " + e.getMessage());
                            return;
                        } catch (InterruptedException e) {
                            return;
                        } catch (Exception e) {
                            Log.w(TAG, "play time: waits for the next try: " + SteamLink.message(e));
                            next = now() + retry;
                            retry = Math.min(retry * 2, RETRY_MAX_MS);
                        }
                    }
                } else if (!here && t - seen >= AWAY_MS) {                        // left in the background
                    s.close();
                    s = null;
                    next = t;
                } else if (t - opened >= SETTLE_MS) {
                    boolean want = here && !s.playingBlocked;
                    if (want != told) {
                        SteamLink.playing(s, want);
                        told = want;
                        Log.i(TAG, "play time: " + (want ? "counting (app " + s.app + ")"
                                : s.playingBlocked ? "another device is playing, waiting" : "paused"));
                    }
                    if (t - opened >= RETRY_MAX_MS) retry = RETRY_MS;             // a connection that held
                }
                Thread.sleep(500);
            }
        } catch (InterruptedException ignored) {
        } finally {
            if (s != null) {
                if (told) try { SteamLink.playing(s, false); } catch (Throwable ignored) { }
                s.close();
            }
        }
    }
}
