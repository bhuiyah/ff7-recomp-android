package com.ff7recomp;

import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * The guide apps the second screen's book can open (Settings > Second screen > Guide app).
 * Pixel Guide's free edition holds one game at a time since its 2.0; Game Twin is free (GitHub #168).
 */
enum GuideApp {
    GAME_TWIN("gametwin", "Game Twin", "com.twinlore.app", "alpha-minus/game-twin", 33),
    PIXEL_GUIDE("pixelguide", "Pixel Guide", "app.nanostack.pixelguide", "rexmont/Pixel-Guide-Android", 0);

    final String key;       // the "guide_app" setting ("" = automatic)
    final String label;
    final String pkg;
    final String repo;      // its GitHub repository, where the book downloads it from
    final int minSdk;

    GuideApp(String key, String label, String pkg, String repo, int minSdk) {
        this.key = key;
        this.label = label;
        this.pkg = pkg;
        this.repo = repo;
        this.minSdk = minSdk;
    }

    /** What opens it (its launcher entry), or null: not installed. */
    Intent launchIntent(Context ctx) {
        try { return ctx.getPackageManager().getLaunchIntentForPackage(pkg); }
        catch (RuntimeException e) { return null; }
    }

    /** The app the book stands for: the chosen one, else the installed one (Game Twin when both
     *  are), else the one to offer: Game Twin where it runs. */
    static GuideApp pick(Context ctx, String setting) {
        for (GuideApp a : values()) if (a.key.equals(setting)) return a;
        for (GuideApp a : values()) if (a.launchIntent(ctx) != null) return a;
        return Build.VERSION.SDK_INT >= GAME_TWIN.minSdk ? GAME_TWIN : PIXEL_GUIDE;
    }
}
