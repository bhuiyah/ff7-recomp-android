package com.ff7recomp;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Build;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

/**
 * The guide apps the second screen's book can open (Settings > Second screen > Guide app).
 * Pixel Guide's free edition holds one game at a time since its 2.0; Game Twin is free (GitHub #168).
 * The setting can also be the package of any other installed app: a browser, a PDF or comic reader (#179).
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

    /** The setting is an app of the player's own choice (a package name), not one of ours. */
    static boolean own(String setting) { return setting != null && setting.indexOf('.') > 0; }

    /** What opens the player's own choice, or null: none chosen, or not installed (any more). */
    static Intent ownIntent(Context ctx, String setting) {
        if (!own(setting)) return null;
        try { return ctx.getPackageManager().getLaunchIntentForPackage(setting); }
        catch (RuntimeException e) { return null; }
    }

    /** An app's name, null when it is not installed. */
    static String name(Context ctx, String pkg) {
        PackageManager pm = ctx.getPackageManager();
        try { return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString(); }
        catch (PackageManager.NameNotFoundException e) { return null; }
    }

    /** Every app with an icon in the home screen, but this one: { name, package }, by name. */
    static List<String[]> installed(Context ctx) {
        TreeMap<String, String[]> byName = new TreeMap<>();
        for (ResolveInfo r : ctx.getPackageManager().queryIntentActivities(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)) {
            String pkg = r.activityInfo.packageName;
            if (pkg.equals(ctx.getPackageName())) continue;
            String n = name(ctx, pkg);
            if (n == null) n = pkg;
            byName.put(n.toLowerCase(java.util.Locale.ROOT) + "\n" + pkg, new String[] { n, pkg });
        }
        return new ArrayList<>(byName.values());
    }
}
