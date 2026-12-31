package com.ff7recomp;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.File;

/**
 * The app's entry point (7th Heaven's role): game files, mods (order, on/off, options),
 * settings, Play. Driven by the Thor's pad (D-pad moves focus, A confirms, B goes back,
 * Start plays) or by touch. The game runs in its own process (GameActivity, ":game"), so
 * quitting it lands back here and Play can start a fresh one.
 */
public class LauncherActivity extends Activity {
    private static final int PICK_GAME = 1, PICK_IRO = 2, PICK_FOLDER = 3, PICK_PSX = 4, PICK_STORAGE = 5, PICK_LOSSLESS = 6, PICK_SHORTCUT_ICON = 7, PICK_MODS_FOLDER = 8;
    /** Settings > Storage > Custom folder sent the player to grant All files access: pick the folder when they are back. */
    private boolean wantStorageFolder;
    /** What the All files access detour was for: PICK_STORAGE (Custom folder) or PICK_MODS_FOLDER (#120). */
    private int accessFor = PICK_STORAGE;

    /** Back with All files access: a custom folder that only lacked it is usable again (restart
     *  into it), else pick the folder. */
    private void storageAccessBack() {
        wantStorageFolder = false;
        if (!Storage.allFilesAccess(this)) return;
        if (accessFor == PICK_MODS_FOLDER) {
            if (Storage.modsCustom(this) != null && Storage.modsProblem(this) == null) restartLauncher();
            else pick(PICK_MODS_FOLDER);
            return;
        }
        if (Storage.place(this) == Storage.CUSTOM && Storage.customProblem(this) == null) restartLauncher();
        else pick(PICK_STORAGE);
    }
    // FF7-style menus: blue gradient windows with a light double border, white text with a drop
    // shadow, cyan labels, a pointing-glove cursor (HandCursor.java) on the menu.
    private static final int BG = 0xFF03050C, ACCENT = 0xFF7FD8FF, TEXT = 0xFFF4F6FF, DIM = 0xFFB4C0E4;
    private static final int WIN_TOP = 0xFF3B5CB4, WIN_BOTTOM = 0xFF0E1C64;          // windows
    private static final int BTN_TOP = 0xFF2C4594, BTN_BOTTOM = 0xFF101E5E;          // buttons
    private static final int HOT_TOP = 0xFF6286E6, HOT_BOTTOM = 0xFF2A43A0;          // focused / on
    private final java.util.Map<String, Button> nav = new java.util.HashMap<>();

    private GameInstall install;
    private ModLibrary library;
    private SaveStates states;
    private ModCatalog catalog;
    private ModDownloader downloader;
    private DownloadQueue queue;
    // one catalog / downloader / queue per process: downloads outlive a recreated activity
    private static ModCatalog sCatalog;
    /** #153: the game was started from a home shortcut or Quick Launch with Settings > "Close the app too"
     *  on: when it ends (not when it crashes), the app closes instead of showing this launcher. */
    private static boolean sCloseAfterGame, sGameStarted;
    private static long sGameStartedAt;
    private static boolean sQuickLaunched;   // #118: Quick Launch already started the game in this app process
    private static ModDownloader sDownloader;
    private static DownloadQueue sQueue;
    private Button downloadsButton;
    private Button settingsButton;                 // shows a dot when an FF7Recomp update is out
    /** Settings opens as a page of its own: its window takes the menu's place, with Back and a
     *  table of contents (one entry per heading; the section in view is highlighted as the page
     *  scrolls, a tap scrolls to its heading). */
    private LinearLayout settingsToc, settingsSide, mainMenu, tabBar;
    private TextView helpLine;
    private ScrollView sideScroll;
    // #117: portrait launcher (Settings > Display > Launcher rotation): the menu across the top
    private LinearLayout launcherRoot, launcherSide, launcherRight;
    private android.widget.HorizontalScrollView sideScrollH;
    private boolean launcherPortrait;
    private Button settingsBack;
    private String pageBeforeSettings = "mods";    // where Back from Settings goes
    private java.util.List<TextView> tocHeadings;  // heading() adds to it while settingsPage() runs
    private final java.util.List<Button> tocEntries = new java.util.ArrayList<>();
    private int tocCurrent = -1;
    private String queueSig = "";                            // ids+states the page was built with
    private final java.util.Map<String, LinearLayout> actionSlots = new java.util.HashMap<>();   // Get mods rows
    private final java.util.Map<DownloadQueue.Item, Object[]> progressViews = new java.util.HashMap<>(); // Downloads page
    private String catQuery = "", catCategory = null;      // the Get mods page's filters
    private boolean catInstalledOnly;
    private boolean catLatest, catUpdates;                 // Get mods > Latest / Updates (GitHub #94)
    private boolean catSetups;                             // Get mods > Setups: ready-made setups (2.0)
    private Setups setups;
    private Community community;                           // Get mods > Community: setups players shared (2.0)
    private boolean catCommunity, communityNewest;
    private final java.util.Map<String, android.graphics.Bitmap> previews = new java.util.HashMap<>();
    private SharedPreferences prefs;
    private FrameLayout content;
    private TextView status;
    private Button playButton;
    private String page = "mods";
    private boolean busy;
    private GameBuild build;

    /** A small screen (under 600dp wide, such as a 640x480 handheld): the launcher is drawn a
     *  little smaller and its button rows wrap, so nothing is cut off on the right (GitHub #47). */
    private boolean smallScreen;
    private static final int SMALL_WIDTH_DP = 600, COMPACT_WIDTH_DP = 560;
    /** TestControl SCREEN: the launcher laid out as on another screen, in a corner of this one. */
    private int testW, testH;

    @Override
    protected void attachBaseContext(android.content.Context base) {
        super.attachBaseContext(base);
        android.util.DisplayMetrics dm = base.getResources().getDisplayMetrics();
        int wPx = Math.max(dm.widthPixels, dm.heightPixels), dpi = dm.densityDpi;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d+)x(\\d+)@(\\d+)")
                .matcher(base.getSharedPreferences("launcher", MODE_PRIVATE).getString(TestControl.TEST_SCREEN, ""));
        if (m.matches()) {
            testW = Integer.parseInt(m.group(1));
            testH = Integer.parseInt(m.group(2));
            wPx = Math.max(testW, testH);
            dpi = Integer.parseInt(m.group(3));
        }
        if (wPx * 160f / dpi >= SMALL_WIDTH_DP) {
            if (testW == 0) return;
        } else smallScreen = true;
        // a little more room: the screen as about 560dp wide (text 13sp is then still 15 pixels or more)
        int want = smallScreen ? Math.max(120, Math.round(wPx * 160f / COMPACT_WIDTH_DP)) : dpi;
        if (want < dpi || testW > 0) {
            android.content.res.Configuration o = new android.content.res.Configuration();
            o.densityDpi = Math.min(want, dpi);
            applyOverrideConfiguration(o);
        }
    }

    // ---- FF7's menu sounds (Sfx.java, from the player's game files)
    private Sfx sfx;
    private long lastNavKey;
    /** On every click of a view theme() passed: the game's confirm sound. Android calls a view's
     *  accessibility delegate on each performClick, with accessibility on or off. */
    private final View.AccessibilityDelegate clickSound = new View.AccessibilityDelegate() {
        @Override public void sendAccessibilityEvent(View host, int type) {
            if (type == android.view.accessibility.AccessibilityEvent.TYPE_VIEW_CLICKED) sound(Sfx.OK);
            super.sendAccessibilityEvent(host, type);
        }
    };

    // ---- updates (Updater.java)
    private TextView updateLine;                   // Settings page: the updater's status
    private Button updateGo;                       // and its button: Update to N, or Install N once downloaded
    private String updateShown = "";

    /** Check GitHub for a newer release: when the launcher opens (every 6 hours at most) or on
     *  "Check now". A newer one is offered once per version; Settings keeps the button. */
    private void checkUpdates(boolean asked) {
        if (Updater.busy) return;
        if (!asked && System.currentTimeMillis() - prefs.getLong("update_checked", 0) < 6 * 3600_000L) {
            if (Updater.available != null) offerUpdate(false);
            return;
        }
        Updater.busy = true;
        Updater.status = "Checking for updates";
        new Thread(() -> {
            String msg;
            try {
                Updater.Release r = Updater.check(this);
                prefs.edit().putLong("update_checked", System.currentTimeMillis()).apply();
                msg = r != null ? "Version " + r.version + " is available" : "You have the latest version";
            } catch (Exception e) {
                msg = "Could not check for updates: " + e.getMessage();
            }
            final String m = msg;
            Updater.status = m;
            Updater.busy = false;
            runOnUiThread(() -> {
                updateStatus();
                if (updateLine != null) updateLine.setText(m);
                if (Updater.available != null) offerUpdate(asked);
                else if (asked) refresh();
            });
        }, "update-check").start();
    }

    private void offerUpdate(boolean asked) {
        Updater.Release r = Updater.available;
        if (r == null || isFinishing()) return;
        if (!asked && (r.version.equals(prefs.getString("update_skipped", "")) || r.version.equals(updateShown))) return;
        updateShown = r.version;
        String notes = r.notes.replaceAll("(?m)^#+\\s*", "").replaceAll("\\*\\*", "").trim();
        if (notes.length() > 900) notes = notes.substring(0, 900) + "…";
        ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Update available: " + r.version)
                .setMessage("You have " + Updater.installedVersion(this) + ". Your game files, mods and saves stay.\n\n" + notes)
                .setPositiveButton(Updater.downloaded(this, r) ? "Install" : "Update now", (d, w) -> installUpdate())
                .setNegativeButton("Later", null)
                .setNeutralButton("Skip this version", (d, w) -> prefs.edit().putString("update_skipped", r.version).apply())
                .show());
    }

    private void installUpdate() {
        Updater.Release r = Updater.available;
        if (r == null || Updater.busy) return;
        if (GameBuild.running || JobService.running != null) { toastDialog("Not now: the game is being built or downloaded. Update when it is done."); return; }
        Updater.busy = true;
        new Thread(() -> {
            try {
                Updater.install(this, r);           // the system then asks to confirm
            } catch (Exception e) {
                Updater.busy = false;
                Updater.percent = -1;
                Updater.status = "Update failed: " + e.getMessage();
                runOnUiThread(() -> toastDialog(Updater.status));
            }
        }, "update").start();
        showTab("settings", 5);          // Start: the status and Install are there
    }

    private void sound(int id) {
        if (sfx != null) sfx.play(id);
    }

    /** The cursor sound when the D-pad moves focus (not when a page rebuild moves it). */
    private void cursorOnFocus(View decor) {
        decor.getViewTreeObserver().addOnGlobalFocusChangeListener((was, now) -> {
            if (was != null && now != null && was != now && System.currentTimeMillis() - lastNavKey < 400) sound(Sfx.CURSOR);
        });
    }

    private void loadSounds() {
        if (sfx != null && sfx.isReady() && sfx.profileStamp == library.profile.lastModified()) {
            sfx.enabled = prefs.getBoolean("menu_sounds", true);
            return;
        }
        if (sfx != null) sfx.release();
        sfx = new Sfx(this, install.game, library.profile);   // the mods' sounds win, as in the game
        sfx.enabled = prefs.getBoolean("menu_sounds", true);
    }
    private android.widget.ProgressBar buildBar;   // Game files page, while building
    private TextView buildLine;
    private TextView jobLine;                      // Game files page, while JobService works
    private final android.os.Handler ticker = new android.os.Handler(android.os.Looper.getMainLooper());
    private boolean wasBuilding, wasJob;
    private final Runnable buildTick = new Runnable() {
        @Override public void run() {
            if (updateLine != null && !updateLine.getText().toString().equals(updateText())) updateLine.setText(updateText());
            if (updateGo != null && Updater.available != null && !updateGo.getText().toString().equals(updateLabel())) updateGo.setText(updateLabel());
            if (JobService.running != null) {
                if (jobLine != null && JobService.status != null && !jobLine.getText().toString().equals(JobService.status)
                        && !jobLine.getText().toString().equals("Pausing…")) jobLine.setText(JobService.status);
                if (!wasJob) { wasJob = true; refresh(); }
            } else if (wasJob) {
                wasJob = false;
                refresh();
                // how it ended, when it did not go on to the build and is not waiting for Continue
                String m = JobService.status;
                if (!GameBuild.running && JobService.pending(LauncherActivity.this) == null && m != null && !m.isEmpty()) {
                    toastDialog(m + ((m.contains("no ff7_en") || m.contains("was not found")) ? "\n\n" + GAMENATIVE_HINT : ""));
                    JobService.status = "";
                }
            }
            if (GameBuild.running) {
                if (buildBar != null) { buildBar.setIndeterminate(GameBuild.percent <= 0); buildBar.setProgress(GameBuild.percent); }
                if (buildLine != null) buildLine.setText(GameBuild.stage + " · " + GameBuild.percent + "%");
                updateStatus();
                wasBuilding = true;
            } else if (wasBuilding) {
                wasBuilding = false;
                refresh();
            }
            ticker.postDelayed(this, 500);
        }
    };

    private String updateLabel() {
        Updater.Release r = Updater.available;
        return (Updater.downloaded(this, r) ? "Install " : "Update to ") + r.version;
    }

    private String updateText() {
        return Updater.percent >= 0 ? Updater.status + " · " + Updater.percent + "%" : Updater.status;
    }

    /** The game can start: files imported and libff7.so built for this device. */
    private boolean ready() {
        return install.hasGame() && build.built() && !GameBuild.running && JobService.running == null;
    }

    /** The process's catalog, downloader and download queue (made once; also by QueueService
     *  when its notification's Continue runs without the launcher). */
    static synchronized DownloadQueue queueFor(android.content.Context c) {
        if (sQueue == null) {
            final File files = new GameInstall(c).files, modsRoot = Storage.modsRoot(c);   // #120: may be its own folder
            sCatalog = new ModCatalog(files, modsRoot);
            sCatalog.rebuild();
            sDownloader = new ModDownloader(modsRoot, new ModLibrary(modsRoot).dir);
            sQueue = new DownloadQueue(c, sCatalog, sDownloader, new File(modsRoot, "downloads"), (m, file, wasUpdate) -> {
                // a new mod is switched on (the library lists new files last, off); an update
                // keeps its place, state and options
                if (wasUpdate) return;
                ModLibrary l = new ModLibrary(modsRoot);
                l.load();
                // a ready-made setup waiting for it: its place, state and options in that profile (2.0)
                try { if (l.placeDownloaded(m.id, file)) return; } catch (Exception e) { android.util.Log.w("FF7Recomp", "setup placement: " + e); }
                for (ModLibrary.Mod lm : l.mods) if (lm.file.equalsIgnoreCase(file)) lm.enabled = true;
                try { l.save(); } catch (Exception ignored) { }
            });
            sQueue.restore();
        }
        return sQueue;
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        Reports.keepJavaCrashes(this);
        install = new GameInstall(this);
        build = new GameBuild(this);
        Storage.exportEnv(this);                       // the conflict check and trimmer read mods natively
        library = new ModLibrary(Storage.modsRoot(this));
        queueFor(this);
        catalog = sCatalog;
        setups = new Setups(this, install.files);
        community = new Community(getSharedPreferences("launcher", MODE_PRIVATE), install.files);
        downloader = sDownloader;
        queue = sQueue;
        prefs = getSharedPreferences("launcher", MODE_PRIVATE);
        if (Storage.sdMissing(this))
            new android.os.Handler(getMainLooper()).post(() -> toastDialog("Your game files are on the SD card, which is "
                    + "not inserted. Insert it and open FF7Recomp again (Settings > Storage moves them back to internal "
                    + "storage)."));
        String customProblem = Storage.customProblem(this);
        if (customProblem != null)
            new android.os.Handler(getMainLooper()).post(() -> toastDialog(customProblem + ". Until that is fixed the "
                    + "launcher uses the app's own folder in internal storage, so your game files, mods and saves are "
                    + "missing. Settings > Storage > Custom folder asks for the access again."));
        String modsProblem = customProblem == null ? Storage.modsProblem(this) : null;
        if (modsProblem != null)
            new android.os.Handler(getMainLooper()).post(() -> toastDialog(modsProblem + ". Until that is fixed your mods "
                    + "are missing and the game starts without them. Settings > Storage > Mods folder asks for the access "
                    + "again, or moves the mods back."));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setBackgroundColor(BG);
        int pad = smallScreen ? dp(8) : dp(24);
        root.setPadding(pad, pad, pad, pad);

        LinearLayout side = new LinearLayout(this);
        launcherSide = side;
        side.setOrientation(LinearLayout.VERTICAL);
        side.setPadding(0, 0, 0, 0);
        TextView title = text("FINAL FANTASY VII", smallScreen ? 13 : 17, TEXT);
        title.setTypeface(Typeface.create("serif", Typeface.BOLD));
        title.setLetterSpacing(0.04f);
        title.setSingleLine(true);
        side.addView(title);
        side.addView(text("native ARM64 · FFNx · Vulkan", smallScreen ? 10 : 11, ACCENT));
        side.addView(space(smallScreen ? 4 : 10));
        // the command window, Play first (the cursor starts there)
        LinearLayout menu = column();
        menu.setBackground(window(WIN_TOP, WIN_BOTTOM, 8));
        menu.setPadding(dp(smallScreen ? 4 : 8), dp(6), dp(smallScreen ? 4 : 8), dp(6));
        playButton = menuItem("Play", "play");
        playButton.setTextSize(smallScreen ? 16 : 19);
        playButton.setTypeface(Typeface.DEFAULT_BOLD);
        menu.addView(playButton);
        menu.addView(menuItem("Mods", "mods"));
        menu.addView(menuItem("Saves", "saves"));
        settingsButton = menuItem("Settings", "settings");
        menu.addView(settingsButton);
        menu.addView(menuItem("Controls", "controls"));
        menu.addView(menuItem("Game", "game"));
        menu.addView(menuItem("Help", "help"));
        downloadsButton = new Button(this);       // the Downloads tab shows the count now
        side.addView(menu, new LinearLayout.LayoutParams(dp(smallScreen ? 152 : 200), ViewGroup.LayoutParams.WRAP_CONTENT));
        mainMenu = menu;
        // Settings opens as a page of its own: this window takes the menu's place, a Back entry
        // (B / Back too) and the page's sections, the table of contents
        settingsSide = column();
        settingsSide.setBackground(window(WIN_TOP, WIN_BOTTOM, 8));
        settingsSide.setPadding(dp(smallScreen ? 4 : 8), dp(6), dp(smallScreen ? 4 : 8), dp(6));
        settingsBack = menuItem("‹  Back", null);
        settingsBack.setTextSize(smallScreen ? 15 : 18);
        settingsBack.setTypeface(Typeface.DEFAULT_BOLD);
        settingsBack.setOnClickListener(v -> leaveSettings());
        settingsSide.addView(settingsBack);
        TextView sTitle = text("Settings", smallScreen ? 12 : 13, ACCENT);
        sTitle.setPadding(dp(8), dp(2), 0, dp(2));
        settingsSide.addView(sTitle);
        settingsToc = column();
        settingsSide.addView(settingsToc);
        settingsSide.setVisibility(View.GONE);
        side.addView(settingsSide, new LinearLayout.LayoutParams(dp(smallScreen ? 152 : 200), ViewGroup.LayoutParams.WRAP_CONTENT));
        // under the menu, as FF7's Time / Gil window: how the game will start
        status = text("", smallScreen ? 11 : 13, TEXT);
        status.setBackground(window(WIN_TOP, WIN_BOTTOM, 8));
        status.setPadding(dp(10), dp(6), dp(10), dp(6));
        status.setLineSpacing(0, 1.1f);
        side.addView(space(smallScreen ? 4 : 8));
        side.addView(status, new LinearLayout.LayoutParams(dp(smallScreen ? 152 : 200), ViewGroup.LayoutParams.WRAP_CONTENT));
        // the menu scrolls when it is taller than the screen
        sideScroll = new ScrollView(this);
        sideScroll.setVerticalScrollBarEnabled(false);
        sideScroll.addView(side);
        launcherPortrait = false;                // as built: landscape (arrangeLauncher turns it for portrait)

        // right: the info bar (FF7's one-line help window) over the page's window
        LinearLayout right = column();
        launcherRight = right;
        launcherRoot = root;
        // the help line (FF7's one-line help window): what the hand is on, explained
        helpLine = text("", smallScreen ? 12 : 15, TEXT);
        helpLine.setBackground(window(WIN_TOP, WIN_BOTTOM, 8));
        helpLine.setPadding(dp(smallScreen ? 10 : 16), dp(smallScreen ? 4 : 8), dp(smallScreen ? 10 : 16), dp(smallScreen ? 4 : 8));
        helpLine.setMinLines(2);
        helpLine.setMaxLines(2);
        helpLine.setEllipsize(android.text.TextUtils.TruncateAt.END);
        right.addView(helpLine, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        right.addView(space(smallScreen ? 6 : 10));
        tabBar = new LinearLayout(this);
        tabBar.setGravity(Gravity.CENTER_VERTICAL);
        right.addView(tabBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        content = new FrameLayout(this);
        content.setBackground(window(WIN_TOP, WIN_BOTTOM, 10));
        if (smallScreen) content.setPadding(dp(10), dp(8), dp(10), dp(8));
        else content.setPadding(dp(22), dp(18), dp(22), dp(18));
        right.addView(content, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        root.addView(right, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
        root.addView(sideScroll, new LinearLayout.LayoutParams(dp(smallScreen ? 160 : 214), ViewGroup.LayoutParams.MATCH_PARENT));
        sideScroll.setPadding(smallScreen ? dp(8) : dp(14), 0, 0, 0);
        getWindow().getDecorView().getViewTreeObserver().addOnGlobalFocusChangeListener((was, now) -> showHelp(now));
        if (testW > 0) {   // TestControl SCREEN: that screen's size, in the top-left corner
            FrameLayout outer = new FrameLayout(this);
            outer.setBackgroundColor(0xFF303030);
            outer.addView(root, new FrameLayout.LayoutParams(Math.max(testW, testH), Math.min(testW, testH)));
            setContentView(outer);
        } else setContentView(root);
        theme(root);
        cursorOnFocus(getWindow().getDecorView());
        hideSystemBars();
        applyLauncherRotation();
        arrangeLauncher(getResources().getConfiguration().orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT);
        show(ready() ? "play" : "game");
        // #118 Quick Launch: Play once when the app is opened from the home screen (not when the
        // launcher is rebuilt, or the game is left back to it)
        Intent li = getIntent();
        if (state == null) openProfileShortcut(li);   // #119
        if (state == null && !sQuickLaunched && prefs.getBoolean("quick_launch", false) && li != null
                && Intent.ACTION_MAIN.equals(li.getAction()) && !li.getBooleanExtra(TestControl.EXTRA_PLAY, false)) {
            sQuickLaunched = true;
            sCloseAfterGame = prefs.getBoolean("close_after_game", false);
            ticker.postDelayed(() -> { if (!busy && install.hasGame() && ready() && TestControl.gamePid(this) <= 0) play(); }, 300);
        }
        // catalogs older than a day are fetched quietly in the background (as 7th Heaven does)
        new Thread(() -> { catalog.refresh(false); setups.refresh(); runOnUiThread(this::refresh); }).start();
        playButton.requestFocus();
    }

    @Override
    protected void onResume() {
        super.onResume();
        hideSystemBars();
        if (wantStorageFolder) storageAccessBack();   // back from Android's All files access screen
        queue.setListener(this::queueChanged);
        loadSounds();
        refresh();
        checkUpdates(false);
        ticker.removeCallbacks(buildTick);
        ticker.post(buildTick);
        testPlay(getIntent(), 0);
        closeAfterGame(0);
        front = true;
        clearTries = 0;
        clearModCacheAfterGame();
        if (cloudAfterGame && !busy && cloudSaves() && TestControl.gamePid(this) <= 0) {
            cloudAfterGame = false;
            new Thread(() -> {
                String m = syncCloudSaves();
                runOnUiThread(() -> { refresh(); if (m != null) toastDialog(m); });
            }, "cloud-saves").start();
        }
        crashTip();
        Intent ti = getIntent();
        if (ti != null && ti.getBooleanExtra(TestControl.EXTRA_STEAM_QR, false)) {
            ti.removeExtra(TestControl.EXTRA_STEAM_QR);
            steamSignIn();   // layout check; Cancel leaves the current sign-in untouched
        }
        String sp = ti == null ? null : ti.getStringExtra(TestControl.EXTRA_STEAM_PASSWORD);
        if (sp != null) {
            ti.removeExtra(TestControl.EXTRA_STEAM_PASSWORD);
            if (sp.equals("code")) steamCode(null, false, new java.util.concurrent.CompletableFuture<>());
            else steamPasswordSignIn(null);
        }
    }

    /** Once after each crash (or close for memory) of the game in the last day: what helps, and Report a
     *  problem (GitHub #90: Mali's shader compiler failing on a phone low on free memory). */
    private void crashTip() {
        long t = Reports.lastGameCrash(this);
        if (t <= prefs.getLong("crash_tip_seen", 0) || System.currentTimeMillis() - t > 24 * 3600_000L
                || TestControl.gamePid(this) > 0) return;
        prefs.edit().putLong("crash_tip_seen", t).apply();
        String exit = Reports.lastGameExit(this);
        sound(Sfx.ERROR);
        ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("The game closed unexpectedly")
                .setMessage((exit != null ? "It " + exit + ".\n\n" : "") + "Crashes like this are most often a device "
                        + "running low on memory, for example while a scene's graphics are prepared for the first time.\n\n"
                        + Reports.RECOMMENDED + "\n\nIf it keeps happening, Report a problem (before you play again) makes a "
                        + "zip with the crash record to attach to a GitHub issue.")
                .setPositiveButton("OK", null)
                .setNeutralButton("Report a problem", (d, w) -> show("report")).show());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        openProfileShortcut(intent);   // #119
    }

    /** TestControl's PLAY (adb): press Play once the launcher is ready, with its Start override. */
    private void testPlay(Intent i, int tries) {
        if (i == null || !i.getBooleanExtra(TestControl.EXTRA_PLAY, false)) return;
        if (busy || !install.hasGame() || !ready()) {
            if (tries < 40) ticker.postDelayed(() -> testPlay(i, tries + 1), 250);
            return;
        }
        i.removeExtra(TestControl.EXTRA_PLAY);
        String start = i.getStringExtra(TestControl.EXTRA_START);
        play(start == null ? null : start.equals("normal") ? "" : start);
    }

    @Override
    protected void onPause() {
        super.onPause();
        front = false;
        queue.setListener(null);
        ticker.removeCallbacks(buildTick);
    }

    // ------------------------------------------------------------------- pages
    private void show(String which) {
        String[] to = OLD_PAGES.get(which);             // the pages before the redesign, now tabs
        if (to != null) { which = to[0]; tabs.put(which, Integer.parseInt(to[1])); }
        if (!which.equals(page)) search = "";
        page = which;
        refresh();
    }

    /** A page and its tab, then the first thing on it. */
    private void showTab(String which, int tab) {
        tabs.put(which, tab);
        show(which);
        focusFirst();
    }

    private void focusFirst() {
        View f = content.focusSearch(View.FOCUS_DOWN);
        View first = firstFocusable(content);
        if (first != null) first.requestFocus(); else if (f != null) f.requestFocus();
    }

    private static View firstFocusable(View v) {
        if (v.getVisibility() != View.VISIBLE) return null;
        if (v.isFocusable() && v.isEnabled() && !(v instanceof ScrollView)) return v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) { View f = firstFocusable(g.getChildAt(i)); if (f != null) return f; }
        }
        return null;
    }

    /** Back from the Settings page to the launcher's menu and the page before it. */
    private void leaveSettings() {
        Button b = nav.get(page);
        if (b != null) b.requestFocus();
    }

    /** B in a page: back to its entry in the menu; B in the menu: as before (leaves the app). */
    @Override
    public void onBackPressed() {
        View f = getCurrentFocus();
        if (f != null && isIn(f, content) || f != null && isIn(f, tabBar)) { leaveSettings(); return; }
        super.onBackPressed();
    }

    private static boolean isIn(View v, View parent) {
        for (View c = v; c != null; c = c.getParent() instanceof View ? (View) c.getParent() : null) if (c == parent) return true;
        return false;
    }

    private void refresh() {
        // only the cached mod info here: opening every archive (a large library on an SD card)
        // took longer than Android lets the UI thread wait (GitHub #57); the rest is read in
        // the background, then the page is rebuilt
        long t0 = android.os.SystemClock.uptimeMillis();
        if (!library.load(true)) warmMods();
        long ms = android.os.SystemClock.uptimeMillis() - t0;
        if (ms > 100) android.util.Log.w("FF7Recomp", "mod list took " + ms + " ms on the UI thread");
        catalog.prune(library.dir);
        updateStatus();
        buildTabs();
        // the same page rebuilt (a mod switched on or off, moved, a setting changed): the focused
        // view goes away with it, and Android put the controller cursor back on Play (GitHub #47)
        final String keepFocus = page.equals(shownPage) ? focusKey() : null;
        // and where it was on the screen: lines above it can change height (a conflict note
        // comes or goes), which moved the list under the cursor (GitHub #47)
        final int focusOffset = keepFocus == null ? Integer.MIN_VALUE : focusOffset();
        content.removeAllViews();
        actionSlots.clear();
        progressViews.clear();
        updateLine = null;
        updateGo = null;
        queueSig = queueSignature();
        // the same page again (a mod switched on or off, a setting changed): keep its scroll
        // position, not back to the top (GitHub #32)
        final int keepY = page.equals(shownPage) ? scrollY : 0;
        shownPage = page;
        helps.clear();
        int tab = tabs.containsKey(page) ? tabs.get(page) : 0;
        switch (page) {
            case "play": content.addView(compact(playPage())); break;
            case "mods": content.addView(tab == 1 ? catalogPage() : tab == 2 ? downloadsPage() : tab == 3 ? sections("Mod catalogs", "Mod cache") : modsPage()); break;
            case "saves": content.addView(compact(statesPage())); break;
            case "settings": content.addView(search.isEmpty() ? sections(SETTING_GROUPS[tab]) : searchPage()); break;
            case "controls": content.addView(tab == 0 ? compact(shortcutsPage()) : sections(tab == 1 ? "Controller" : "On-screen controls")); break;
            case "game": content.addView(tab == 1 ? compact(achievementsPage()) : compact(gamePage())); break;
            case "help": content.addView(tab == 1 ? compact(aboutPage()) : compact(reportPage())); break;
            default: content.addView(modsPage()); break;
        }
        for (java.util.Map.Entry<String, Button> e : nav.entrySet()) e.getValue().setSelected(e.getKey().equals(page));
        theme(content);
        final View refocused = keepFocus == null ? null : restoreFocus(keepFocus);
        scrollY = keepY;
        final boolean toc = false;   // Settings is in tabs now (L1 / R1), not one page with a table of contents
        if (toc) buildSettingsToc((ScrollView) content.getChildAt(0));
        else { settingsToc.removeAllViews(); tocEntries.clear(); }
        boolean wasToc = settingsSide.getVisibility() == View.VISIBLE;
        settingsSide.setVisibility(toc ? View.VISIBLE : View.GONE);
        mainMenu.setVisibility(toc ? View.GONE : View.VISIBLE);
        // the contents list scrolled the left side down; the menu comes back with the title in view
        if (wasToc != toc) sideScroll.post(() -> sideScroll.scrollTo(0, 0));
        tocHeadings = null;
        View f0 = getCurrentFocus();
        showHelp(f0);
        if (content.getChildCount() > 0 && content.getChildAt(0) instanceof ScrollView) {
            ScrollView sv = (ScrollView) content.getChildAt(0);
            sv.setOnScrollChangeListener((v, x, y, ox, oy) -> { scrollY = y; if (toc) markSettingsToc(sv, y); });
            // before the rebuilt page's first frame: a post() ran after it, so the list showed a
            // frame at the top and jumped back (a mod switched on or off, #32)
            if (keepY > 0 || refocused != null && focusOffset != Integer.MIN_VALUE) sv.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
                @Override public boolean onPreDraw() {
                    sv.getViewTreeObserver().removeOnPreDrawListener(this);
                    int y = refocused != null && focusOffset != Integer.MIN_VALUE ? topIn(refocused, sv) : Integer.MIN_VALUE;
                    sv.scrollTo(0, y != Integer.MIN_VALUE ? Math.max(0, y - focusOffset) : keepY);
                    if (refocused != null && refocused.getWidth() > 0)   // a moved mod stays in view
                        refocused.requestRectangleOnScreen(new android.graphics.Rect(0, 0, refocused.getWidth(), refocused.getHeight()), true);
                    return true;
                }
            });
        }
    }

    private String shownPage;
    private int scrollY;

    /** The focused view's top, from the top of the page's visible part (refresh() keeps it). */
    private int focusOffset() {
        View f = getCurrentFocus();
        if (f == null || content.getChildCount() == 0 || !(content.getChildAt(0) instanceof ScrollView)) return Integer.MIN_VALUE;
        ScrollView sv = (ScrollView) content.getChildAt(0);
        int y = topIn(f, sv);
        return y == Integer.MIN_VALUE ? y : y - sv.getScrollY();
    }

    /** v's top inside the scroll view's content, or MIN_VALUE when v is not in it. */
    private static int topIn(View v, ScrollView sv) {
        int y = 0;
        for (View c = v; c != sv; ) {
            y += c.getTop();
            if (!(c.getParent() instanceof View)) return Integer.MIN_VALUE;
            c = (View) c.getParent();
        }
        return y;
    }

    /** Where the focus is inside the page: a view's "focus:" tag, else its child-index path. */
    private String focusKey() {
        View f = getCurrentFocus();
        if (f == null) return null;
        StringBuilder path = new StringBuilder();
        for (View v = f; v != content; ) {
            if (v.getTag() instanceof String && ((String) v.getTag()).startsWith("focus:") && path.length() == 0)
                return (String) v.getTag();
            if (!(v.getParent() instanceof ViewGroup)) return null;   // not in the page
            ViewGroup g = (ViewGroup) v.getParent();
            path.insert(0, "/" + g.indexOfChild(v));
            v = g;
        }
        return path.toString();
    }

    /** Focus the rebuilt page's view for a focusKey(); else its first focusable, not Play. */
    private View restoreFocus(String key) {
        View t = null;
        if (key.startsWith("focus:")) t = content.findViewWithTag(key);
        else {
            t = content;
            for (String part : key.substring(1).split("/")) {
                int i;
                try { i = Integer.parseInt(part); } catch (NumberFormatException e) { t = null; break; }
                if (!(t instanceof ViewGroup) || i >= ((ViewGroup) t).getChildCount()) { t = null; break; }
                t = ((ViewGroup) t).getChildAt(i);
            }
        }
        if (t != null && t.isFocusable() && t.isEnabled() && t.requestFocus()) return t;
        content.requestFocus();
        return null;
    }

    /** Mods, laid out like FF9Recomp's (the user's wish): a note, one row of buttons, then a row
     *  per mod with its on/off box, its place in the load order and small buttons. The mods that
     *  are on come first, in load order, then the ones that are off. */
    private View modsPage() {
        LinearLayout col = column();
        col.addView(heading("Mods"));
        col.addView(profileBar());
        TextView how = text("FF7Recomp loads the mods that are on, top first: when two change the same file, the higher one wins. "
                + "▲▼ change the order. Get mods finds more; Add a mod file takes a .iro, .zip or .7z from Nexus Mods or another site.", 13, DIM);
        how.setPadding(0, dp(2), 0, dp(4));
        col.addView(how);
        ViewGroup actions = buttonRow();
        actions.addView(button("Get mods…", v -> show("catalog")));
        actions.addView(button("Add a mod file", v -> pick(PICK_IRO)));
        actions.addView(button("Add folder", v -> pick(PICK_FOLDER)));
        if (!library.mods.isEmpty()) {
            // every mod on or off in one go (GitHub #47)
            actions.addView(button("All on", v -> allMods(true)));
            actions.addView(button("All off", v -> allMods(false)));
        }
        // 7th Heaven's Auto-sort: category order, then the mods' own load-order rules (requested in the comments)
        if (library.mods.size() > 1) {
            Button sort = button("Auto-sort", v -> {
                boolean changed = library.autoSort(m -> {
                    ModCatalog.Mod c = m.id == null || m.id.isEmpty() ? null : catalog.byId(m.id);
                    return c != null ? c.category : null;
                });
                if (changed) { saveProfile(); ensureConflicts(); refresh(); }
                android.widget.Toast.makeText(this, changed ? "Sorted like 7th Heaven: by category, then each mod's own load order"
                        : "Already in 7th Heaven's order", android.widget.Toast.LENGTH_LONG).show();
            });
            sort.setSingleLine(true);   // one line: "Auto-" / "sort" read badly
            actions.addView(sort);
        }
        java.util.List<ModCatalog.Mod> ups = catalog.updates();
        if (!ups.isEmpty()) actions.addView(button("Update all (" + ups.size() + ")", v -> installMods(ups, true)));
        col.addView(actions);
        // what the enabled mods share (computed in the background: archives are read)
        ensureConflicts();
        if (library.enabledCount() > 1) {
            LinearLayout box = column();
            box.setPadding(0, dp(6), 0, dp(4));
            ConflictChecker.Report r = conflictReport;
            // while it is checked again the last answer stays, so the list below does not move
            // up and down (GitHub #47)
            if (r == null || r.lines.isEmpty() && conflictBusy) box.addView(text("Checking which files the enabled mods share…", 14, DIM));
            if (r != null && r.lines.isEmpty() && !conflictBusy) box.addView(text("✓ No conflicts: the enabled mods replace different game files.", 14, 0xFF80D090));
            if (r != null && !r.lines.isEmpty()) {
                String head = (r.problems > 0 ? "⚠ " + r.problems + (r.problems == 1 ? " problem" : " problems") : "")
                        + (r.problems > 0 && r.overlaps > 0 ? ", " : "")
                        + (r.overlaps > 0 ? r.overlaps + (r.overlaps == 1 ? " overlap" : " overlaps") + " between mods" : "")
                        + (conflictBusy ? "  (checking…)" : "");
                box.addView(text(head, 15, r.problems > 0 ? 0xFFFFC060 : 0xFFE0C080));
                for (int i = 0; i < Math.min(2, r.lines.size()); i++) box.addView(text(r.lines.get(i).text, 13, DIM));
                ViewGroup b = buttonRow();
                b.addView(small("All details", v -> showConflicts()));
                if (r.interfaceBelow) b.addView(small("Put interface mods first", v -> {
                    if (library.interfaceFirst()) { saveProfile(); ensureConflicts(); refresh(); }
                }));
                box.addView(b);
            }
            col.addView(box);
        }
        if (library.mods.isEmpty()) col.addView(text("No mods installed yet. Get mods lists 7th Heaven's catalogs; Add a mod file takes one you downloaded.", 16, DIM));
        java.util.List<ModLibrary.Mod> on = new java.util.ArrayList<>(), off = new java.util.ArrayList<>();
        for (ModLibrary.Mod m : library.mods) (m.enabled && m.error == null ? on : off).add(m);
        for (int i = 0; i < on.size(); i++) col.addView(modRow(on.get(i), i, on.size()));
        for (ModLibrary.Mod m : off) col.addView(modRow(m, -1, on.size()));
        return scroll(col);
    }

    /** A mod: its on/off box (load-order number, name, a dim note), ▲▼ while it is on, then
     *  Options, Update, Info and Remove; warnings, if any, on a line under it (which files it
     *  shares with other mods is under All details). */
    private View modRow(ModLibrary.Mod m, int pos, int onCount) {
        ModCatalog.Installed fromCat = catalog.installedByFile(m.file);
        ModCatalog.Mod catMod = fromCat == null ? null : catalog.byId(fromCat.id);
        boolean update = catMod != null && catalog.updateAvailable(catMod);
        StringBuilder note = new StringBuilder();
        String ver = fromCat != null && !fromCat.versionText.isEmpty() ? fromCat.versionText : m.version;
        if (ver != null && !ver.isEmpty()) note.append(ver.matches("(?i)v.*") ? ver : "v" + ver);
        if (update) note.append(note.length() > 0 ? ", " : "").append("update ").append(catMod.versionText);
        if (!m.options.isEmpty()) note.append(note.length() > 0 ? ", " : "").append(m.options.size()).append(m.options.size() == 1 ? " option" : " options");
        if (catMod == null) note.append(note.length() > 0 ? ", " : "").append("added from a file");
        if (m.locked != null) note.append(note.length() > 0 ? ", " : "").append("✂ trimmed");

        LinearLayout whole = column();
        whole.setPadding(0, dp(2), 0, dp(2));
        // the buttons wrap onto a second line if even their own line is too narrow
        ViewGroup r = new FlowRow(this);
        CheckBox cb = new CheckBox(this);
        cb.setTextColor(TEXT);
        cb.setTextSize(smallScreen ? 15 : 17);
        cb.setText(withNote((pos >= 0 ? (pos + 1) + ".  " : "") + m.title(), note.toString()));
        cb.setChecked(pos >= 0);
        cb.setEnabled(m.error == null);
        cb.setOnCheckedChangeListener((b, isOn) -> { m.enabled = isOn; saveProfile(); ensureConflicts(); refresh(); });
        cb.setTag("focus:mod:" + m.file);   // the cursor stays on it when the page is rebuilt (#47)
        if (pos >= 0) {
            Button up = rowButton("▲", v -> moveOn(m, -1));
            up.setTag("focus:up:" + m.file);     // follows the mod to its new place (#47)
            up.setEnabled(pos > 0);
            r.addView(up);
            Button down = rowButton("▼", v -> moveOn(m, +1));
            down.setTag("focus:down:" + m.file);
            down.setEnabled(pos < onCount - 1);
            r.addView(down);
        }
        if (!m.options.isEmpty()) r.addView(rowButton("Options", v -> options(m)));
        if (update && queue.pending(catMod) == null) r.addView(rowButton("Update", v -> installMods(java.util.Collections.singletonList(catMod), true)));
        if (catMod != null) {
            Button info = rowButton("Info", v -> modPage(catMod));
            info.setTag("focus:info:" + m.file);
            r.addView(info);
        }
        // any mod can be removed here, also one added from a file or folder (asked on Reddit)
        Button rm = rowButton("Remove", v -> removeMod(m, fromCat, catMod));
        rm.setTag("focus:remove:" + m.file);
        r.addView(rm);
        // the name, then its buttons beside it; under it when they would leave the name too
        // little width (a 1240x1080 screen gave it a few pixels, GitHub #58)
        View line = new NameAndButtons(this, cb, r, dp(200), dp(8));
        line.setTag("modrow:" + m.file);
        whole.addView(line, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // only what needs attention goes under the row
        StringBuilder warn = new StringBuilder();
        if (m.error != null) warn.append("Cannot read: ").append(m.error);
        else {
            for (String u : m.unsupported) warn.append(warn.length() > 0 ? "\n" : "").append("⚠ ").append(u).append(" (Windows code, skipped)");
            String[] inside = new File(library.dir, m.file).list();
            if (inside != null && inside.length == 0) warn.append(warn.length() > 0 ? "\n" : "").append("⚠ This folder is empty, so it changes nothing. Remove it.");
            if (m.hext != null && m.hextProblem) warn.append(warn.length() > 0 ? "\n" : "").append("⚠ ").append(m.hext);
        }
        if (warn.length() > 0) {
            TextView w = text(warn.toString(), 13, m.error != null ? 0xFFFF8080 : 0xFFE0C080);
            w.setPadding(dp(smallScreen ? 32 : 40), 0, 0, dp(4));
            whole.addView(w);
        }
        whole.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return whole;
    }

    /** ▲▼ on the Mods page: m trades places with the mod that is on above or below it. */
    private void moveOn(ModLibrary.Mod m, int dir) {
        java.util.List<ModLibrary.Mod> mods = library.mods;
        int i = mods.indexOf(m);
        if (i < 0) return;
        for (int j = i + dir; j >= 0 && j < mods.size(); j += dir) {
            ModLibrary.Mod o = mods.get(j);
            if (!o.enabled || o.error != null) continue;
            mods.set(j, m);
            mods.set(i, o);
            saveProfile();
            ensureConflicts();
            refresh();
            return;
        }
    }

    /** A small button only as wide as its label (FF9Recomp's size): five of them share a mod's
     *  row with its name. */
    private Button rowButton(String label, View.OnClickListener l) {
        Button b = button(label, l);
        b.setTextSize(14);
        b.setPadding(dp(10), 0, dp(10), 0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(dp(34));
        b.setMinimumHeight(dp(34));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36));
        lp.setMarginStart(dp(6));
        b.setLayoutParams(lp);
        return b;
    }

    /** A label with a smaller, dim note after it (as in FF9Recomp). */
    private CharSequence withNote(String label, String note) {
        if (note == null || note.isEmpty()) return label;
        android.text.SpannableStringBuilder b = new android.text.SpannableStringBuilder(label).append("   ");
        int at = b.length();
        b.append(note);
        b.setSpan(new android.text.style.ForegroundColorSpan(DIM), at, b.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        b.setSpan(new android.text.style.RelativeSizeSpan(0.82f), at, b.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return b;
    }

    /** Remove a mod from the Mods page: the launcher's copy (its file or folder in the mods
     *  folder) and its cache are deleted; the file or folder it was added from is not touched. */
    private void removeMod(ModLibrary.Mod m, ModCatalog.Installed fromCat, ModCatalog.Mod catMod) {
        if (m.file == null || m.file.isEmpty() || m.file.contains("/") || m.file.equals(".") || m.file.equals("..")) return;
        if (catMod != null && queue.pending(catMod) != null) { toastDialog(m.title() + " is in Downloads; cancel it there first."); return; }
        ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setMessage("Remove " + m.title() + "?\n\nThe launcher's copy (" + m.file + ") is deleted from the device. "
                        + "A file or folder you added it from is not touched.")
                .setPositiveButton("Remove", (x, w) -> {
                    ModDownloader.deleteTree(new File(library.dir, m.file));
                    ModDownloader.deleteTree(new File(modCache(), cacheName(m.file)));
                    ModTrimmer.forget(library.dir, m.file);
                    if (fromCat != null) catalog.forget(fromCat.id);
                    library.load();
                    saveProfile();
                    ensureConflicts();
                    refresh();
                })
                .setNegativeButton("Cancel", null)
                .show());
    }

    /** All on / All off (GitHub #47): every mod that can be read. */
    private void allMods(boolean on) {
        boolean changed = false;
        for (ModLibrary.Mod m : library.mods)
            if (m.error == null && m.enabled != on) { m.enabled = on; changed = true; }
        if (changed) { saveProfile(); ensureConflicts(); refresh(); }
    }

    // ---- conflicts between the enabled mods (ConflictChecker.report, src/mods) ------------------
    private ConflictChecker.Report conflictReport;
    private String conflictKey = "", conflictWanted = "";
    private boolean conflictBusy;

    /** Recompute when the profile or a mod file changed (a background thread; then refresh). */
    private void ensureConflicts() {
        StringBuilder k = new StringBuilder().append(library.profile.lastModified());
        for (ModLibrary.Mod m : library.mods) {
            if (!m.enabled) continue;
            File f = new File(library.dir, m.file);
            k.append('|').append(m.file).append(':').append(f.length()).append(':').append(f.lastModified());
        }
        final String key = k.toString();
        conflictWanted = key;
        if (key.equals(conflictKey) || conflictBusy) return;
        conflictBusy = true;
        new Thread(() -> {
            org.json.JSONObject j = library.conflicts();
            ConflictChecker.Report r = ConflictChecker.report(j, catalog);
            ConflictChecker.optionNeeds(r, library, catalog);
            ConflictChecker.interfaceOrder(r, library);
            runOnUiThread(() -> {
                int before = conflictReport == null ? -1 : conflictReport.overlaps + conflictReport.problems;
                conflictReport = r;
                conflictKey = key;
                conflictBusy = false;
                if (!conflictWanted.equals(key)) { ensureConflicts(); return; }   // changed meanwhile
                if (before >= 0 && r.overlaps + r.problems > before && !"mods".equals(page))
                    android.widget.Toast.makeText(this, "Some mods now share files: see Mods", android.widget.Toast.LENGTH_LONG).show();
                if ("mods".equals(page)) refresh();
            });
        }, "mod-conflicts").start();
    }

    private void showConflicts() {
        ConflictChecker.Report r = conflictReport;
        if (r == null) return;
        ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Mod conflicts")
                .setView(scroll(warningList(r.lines, "Where two mods replace the same game file, the one higher in the Mods list is used "
                        + "(use ▲ ▼ to change it). Overlaps are often fine, such as a texture pack over a model pack; "
                        + "a ⚠ means a mod itself says something is wrong.")))
                .setPositiveButton("OK", null)
                .show());
    }

    private void options(ModLibrary.Mod m) {
        LinearLayout col = column();
        col.setPadding(dp(24), dp(8), dp(24), dp(8));
        final boolean locked = m.locked != null;
        if (locked) {
            col.addView(text("✂ Trimmed: the files for the other choices were deleted to save space, so these options "
                    + "can't be changed. To change them, remove the mod and install it again.", 14, 0xFFE0C080));
            col.addView(space(10));
        }
        for (ModLibrary.Option o : m.options) {
            col.addView(text(o.name, 17, TEXT));
            if (o.description != null && !o.description.isEmpty()) col.addView(text(o.description, 13, DIM));
            // GitHub #94: the mod's picture for the chosen value, as in 7th Heaven
            ImageView pic = null;
            if (o.hasPreviews()) {
                pic = new ImageView(this);
                pic.setAdjustViewBounds(true);
                pic.setScaleType(ImageView.ScaleType.FIT_START);
                pic.setMaxHeight(dp(smallScreen ? 160 : 240));
            }
            final ImageView fpic = pic;
            if (o.valueIds.isEmpty() || "Bool".equalsIgnoreCase(o.type)) {
                CheckBox cb = new CheckBox(this);
                cb.setText("On");
                cb.setTextColor(TEXT);
                cb.setChecked(m.value(o) != 0);
                cb.setEnabled(!locked);
                cb.setOnCheckedChangeListener((b, on) -> {
                    m.chosen.put(o.id.toLowerCase(java.util.Locale.ROOT), on ? 1 : 0);
                    if (fpic != null) loadOptionPreview(m, o.previewFor(on ? 1 : 0), fpic);
                });
                col.addView(cb);
            } else {
                RadioGroup g = new RadioGroup(this);
                for (int k = 0; k < o.valueIds.size(); k++) {
                    RadioButton rb = new RadioButton(this);
                    rb.setText(o.valueNames.get(k));
                    rb.setTextColor(TEXT);
                    rb.setId(View.generateViewId());
                    final int val = o.valueIds.get(k);
                    rb.setOnClickListener(v -> {
                        m.chosen.put(o.id.toLowerCase(java.util.Locale.ROOT), val);
                        if (fpic != null) loadOptionPreview(m, o.previewFor(val), fpic);
                    });
                    rb.setEnabled(!locked);
                    g.addView(rb);
                    if (val == m.value(o)) rb.setChecked(true);
                }
                col.addView(g);
            }
            if (pic != null) {
                col.addView(pic, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                loadOptionPreview(m, o.previewFor(m.value(o)), pic);
            }
            col.addView(space(12));
        }
        AlertDialog.Builder b = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(m.title())
                .setView(scroll(col))
                .setPositiveButton("Done", (d, w) -> { saveProfile(); refresh(); });
        if (!locked) b.setNeutralButton("Trim…", (d, w) -> { saveProfile(); refresh(); trimMod(m); });
        ff(b.show());
    }

    /** Mod Trimmer (GitHub #106): delete, for good, the mod's files its chosen options never use.
     *  First what it would remove, then a confirmation, then the trim with a progress bar. */
    private void trimMod(ModLibrary.Mod m) {
        if (m.file == null || m.file.isEmpty() || m.file.contains("/")) return;
        ModCatalog.Installed fromCat = catalog.installedByFile(m.file);
        ModCatalog.Mod catMod = fromCat == null ? null : catalog.byId(fromCat.id);
        if (catMod != null && queue.pending(catMod) != null) { toastDialog(m.title() + " is in Downloads; wait for it to finish first."); return; }
        if (GameBuild.running) { toastDialog("Not now: the game is being built. Wait for the build to finish."); return; }
        final File modFile = new File(library.dir, m.file);
        final java.util.Map<String, Integer> values = new java.util.LinkedHashMap<>();
        for (ModLibrary.Option o : m.options) values.put(o.id.toLowerCase(java.util.Locale.ROOT), m.value(o));
        AlertDialog wait = ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setMessage("Checking which of " + m.title() + "'s files your options use…")
                .setCancelable(false)
                .show());
        new Thread(() -> {
            org.json.JSONObject plan = ModTrimmer.trim(modFile, values, false);
            runOnUiThread(() -> {
                wait.dismiss();
                String err = plan.optString("error", "");
                long files = plan.optLong("files"), bytes = plan.optLong("bytes");
                if (!err.isEmpty()) { toastDialog("Nothing to trim: " + err + "."); return; }
                if (files == 0) {
                    toastDialog("Nothing to trim: with these options " + m.title() + " uses all of its files"
                            + " (files that other settings or mods can switch on are always kept).");
                    return;
                }
                StringBuilder msg = new StringBuilder();
                msg.append("This deletes ").append(files).append(files == 1 ? " file" : " files").append(" (")
                        .append(ModTrimmer.size(bytes)).append(") from ").append(m.title())
                        .append(" for good: the files for the option choices you are not using.\n\n");
                org.json.JSONArray dropped = plan.optJSONArray("dropped");
                if (dropped != null && dropped.length() > 0) {
                    msg.append("Folders removed: ");
                    for (int i = 0; i < dropped.length() && i < 12; i++) msg.append(i > 0 ? ", " : "").append(dropped.optString(i));
                    if (dropped.length() > 12) msg.append(", and ").append(dropped.length() - 12).append(" more");
                    msg.append("\n\n");
                }
                msg.append("Its options are then locked to what they are now, in every profile. To change them later, "
                        + "remove the mod and install it again.");
                if ("iro".equals(plan.optString("kind")))
                    msg.append("\n\nThe kept part (").append(ModTrimmer.size(plan.optLong("keptBytes")))
                            .append(") is written as a new file and checked before the old one is replaced, so that much free space is needed for a moment.");
                ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setTitle("Trim " + m.title() + "?")
                        .setMessage(msg.toString())
                        .setPositiveButton("Trim for good", (d, w) -> runTrim(m, modFile, values))
                        .setNegativeButton("Cancel", null)
                        .show());
            });
        }, "mod-trim-plan").start();
    }

    private void runTrim(ModLibrary.Mod m, File modFile, java.util.Map<String, Integer> values) {
        LinearLayout col = column();
        col.setPadding(dp(24), dp(16), dp(24), dp(8));
        TextView label = text("Trimming " + m.title() + "…", 15, TEXT);
        col.addView(label);
        android.widget.ProgressBar bar = new android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        col.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        AlertDialog prog = ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setView(col)
                .setCancelable(false)
                .setNegativeButton("Cancel", null)
                .show());
        prog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v -> { ModTrimmer.nativeCancel(); label.setText("Stopping…"); });
        final boolean[] finished = { false };
        Runnable tick = new Runnable() {
            @Override public void run() {
                if (finished[0]) return;
                long[] p = ModTrimmer.progress();
                if (p != null && p[1] > 0) bar.setProgress((int) Math.min(1000, p[0] * 1000 / p[1]));
                bar.postDelayed(this, 250);
            }
        };
        bar.post(tick);
        new Thread(() -> {
            org.json.JSONObject r = ModTrimmer.trim(modFile, values, true);
            String err = r.optString("error", "");
            boolean folder = "folder".equals(r.optString("kind"));
            long removed = r.optLong("files");      // a stopped folder trim counts the files it did remove
            String markErr = null;
            if ((err.isEmpty() || folder) && removed > 0) {
                try { ModTrimmer.mark(library.dir, m.file, values, r.optLong("bytes")); }
                catch (Exception e) { markErr = String.valueOf(e); }
                ModDownloader.deleteTree(new File(modCache(), cacheName(m.file)));
            }
            final String me = markErr;
            runOnUiThread(() -> {
                finished[0] = true;
                prog.dismiss();
                library.load();
                saveProfile();
                ensureConflicts();
                refresh();
                if (!err.isEmpty()) toastDialog("Trimming " + m.title() + " stopped: " + err + "."
                        + (folder && removed > 0 ? " " + removed + " files were already removed (" + ModTrimmer.size(r.optLong("bytes"))
                           + "), so its options are locked." : " The mod is as it was."));
                else if (me != null) toastDialog("Trimmed " + m.title() + ", but its options could not be locked: " + me);
                else toastDialog("Trimmed " + m.title() + ": " + r.optLong("files") + " files removed, "
                        + ModTrimmer.size(r.optLong("bytes")) + " freed. Its options are locked (✂ on the Mods page).");
            });
        }, "mod-trim").start();
    }

    /** An option value's picture from inside the mod (GitHub #94), read off the UI thread and
     *  kept for the session; hidden when the value has none or it can't be read. */
    private void loadOptionPreview(ModLibrary.Mod m, String name, ImageView img) {
        img.setTag(name);
        if (name == null || name.isEmpty()) { img.setImageDrawable(null); img.setVisibility(View.GONE); return; }
        String key = "mod:" + m.file + ":" + name;
        android.graphics.Bitmap cached = previews.get(key);
        if (cached != null) { img.setImageBitmap(cached); img.setVisibility(View.VISIBLE); return; }
        new Thread(() -> {
            android.graphics.Bitmap bm = null;
            byte[] b = library.modFile(m, name);
            if (b != null) {
                android.graphics.BitmapFactory.Options op = new android.graphics.BitmapFactory.Options();
                op.inJustDecodeBounds = true;
                android.graphics.BitmapFactory.decodeByteArray(b, 0, b.length, op);
                int sample = 1;
                while (op.outWidth / (sample * 2) >= 1024 || op.outHeight / (sample * 2) >= 1024) sample *= 2;
                op = new android.graphics.BitmapFactory.Options();
                op.inSampleSize = sample;
                bm = android.graphics.BitmapFactory.decodeByteArray(b, 0, b.length, op);   // png, jpg, webp, bmp
            }
            final android.graphics.Bitmap fbm = bm;
            runOnUiThread(() -> {
                if (fbm != null) previews.put(key, fbm);
                if (!name.equals(img.getTag())) return;   // another value was picked meanwhile
                if (fbm != null) { img.setImageBitmap(fbm); img.setVisibility(View.VISIBLE); }
                else { img.setImageDrawable(null); img.setVisibility(View.GONE); }
            });
        }, "option-preview").start();
    }

    // ------------------------------------------------------------------- Get mods (catalogs)
    /** Get mods, laid out like a store: header (count, refresh, update all), search, then the
     *  categories on the left and the matching mods on the right. A row opens the mod's page;
     *  its one button installs or updates it. */
    private View catalogPage() {
        LinearLayout page = column();
        int total = catalog.mods.size();

        LinearLayout head = row();
        TextView h = heading("Get mods");
        h.setPadding(0, 0, dp(12), 0);
        head.addView(h);
        head.addView(text(total + (total == 1 ? " mod" : " mods"), 15, ACCENT));
        View gap = new View(this);
        head.addView(gap, new LinearLayout.LayoutParams(0, 1, 1));
        java.util.List<ModCatalog.Mod> ups = catalog.updates();
        if (!ups.isEmpty()) head.addView(compact(small("Update all (" + ups.size() + ")", v -> installMods(ups, true))));
        head.addView(compact(small("⟳ Refresh", v -> background(() -> {
            progress("Checking the mod catalogs");
            String err = catalog.refresh(true);
            setups.refresh();
            return err == null ? null : "Some catalogs could not be checked:\n" + err;
        }))));
        page.addView(head);

        EditText q = new EditText(this);
        q.setHint("🔍  Search by name, author or tag");
        q.setText(catQuery);
        q.setSingleLine(true);
        q.setTextSize(16);
        q.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        q.setTag("focus:search");     // a rebuilt page keeps the cursor in the box
        q.setSelection(catQuery.length());
        // the list follows what is typed: some keyboards have no Enter key (GitHub #47)
        q.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence c, int a, int b, int n) { }
            @Override public void onTextChanged(CharSequence c, int a, int b, int n) { }
            @Override public void afterTextChanged(android.text.Editable e) {
                catQuery = e.toString();
                ticker.removeCallbacks(searchNow);
                ticker.postDelayed(searchNow, 300);
            }
        });
        q.setOnEditorActionListener((v, id, ev) -> {
            catQuery = v.getText().toString();
            ticker.removeCallbacks(searchNow);
            searchNow.run();
            ((android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(v.getWindowToken(), 0);
            return true;
        });
        page.addView(q, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        page.addView(space(6));

        LinearLayout split = row();
        split.setGravity(Gravity.TOP);
        // categories: All, Installed, then 7th Heaven's that have mods, each with its count
        LinearLayout cats = column();
        java.util.Map<String, Integer> counts = new java.util.HashMap<>();
        int installed = 0;
        for (ModCatalog.Mod m : catalog.mods) {
            counts.merge(m.category.toLowerCase(java.util.Locale.ROOT), 1, Integer::sum);
            if (catalog.installedOf(m) != null) installed++;
        }
        boolean special = catInstalledOnly || catLatest || catUpdates || catSetups || catCommunity;
        // 2.0: ready-made setups, above the catalog's own lists
        cats.addView(category("Setups", setups.list.size(), catSetups, v -> { catCategory = null; catInstalledOnly = catLatest = catUpdates = catCommunity = false; catSetups = true; refresh(); }));
        cats.addView(category("Community", community.loaded ? community.list.size() : 0, catCommunity, v -> {
            catCategory = null; catInstalledOnly = catLatest = catUpdates = catSetups = false; catCommunity = true; refresh(); }));
        cats.addView(category("All", total, catCategory == null && !special, v -> { catSetups = catCommunity = false; catCategory = null; catInstalledOnly = catLatest = catUpdates = false; refresh(); }));
        // GitHub #94: every mod, the most recently updated first
        cats.addView(category("Latest", total, catLatest, v -> { catSetups = catCommunity = false; catCategory = null; catInstalledOnly = catUpdates = false; catLatest = true; refresh(); }));
        cats.addView(category("Installed", installed, catInstalledOnly, v -> { catSetups = catCommunity = false; catCategory = null; catLatest = catUpdates = false; catInstalledOnly = true; refresh(); }));
        int upCount = catalog.updates().size();
        if (upCount > 0 || catUpdates)
            cats.addView(category("Updates", upCount, catUpdates, v -> { catSetups = catCommunity = false; catCategory = null; catInstalledOnly = catLatest = false; catUpdates = true; refresh(); }));
        View line = new View(this);
        line.setBackgroundColor(0x40FFFFFF);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
        lp.setMargins(dp(8), dp(6), dp(8), dp(6));
        cats.addView(line, lp);
        for (String c : ModCatalog.CATEGORIES) {
            Integer n = counts.get(c.toLowerCase(java.util.Locale.ROOT));
            if (n == null) continue;
            cats.addView(category(c, n, c.equals(catCategory) && !special, v -> { catSetups = catCommunity = false; catCategory = c; catInstalledOnly = catLatest = catUpdates = false; refresh(); }));
        }
        ScrollView catScroll = scroll(cats);
        catScroll.setVerticalScrollBarEnabled(false);
        // picking a category rebuilds the page: keep the category list where it was, not back
        // at the top (GitHub #54)
        final int keepCatY = catScrollY;
        catScroll.setOnScrollChangeListener((v, x, y, ox, oy) -> catScrollY = y);
        if (keepCatY > 0) catScroll.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                catScroll.getViewTreeObserver().removeOnPreDrawListener(this);
                catScroll.scrollTo(0, keepCatY);
                return true;
            }
        });
        split.addView(catScroll, new LinearLayout.LayoutParams(dp(smallScreen ? 104 : 132), ViewGroup.LayoutParams.MATCH_PARENT));
        View vline = new View(this);
        vline.setBackgroundColor(0x40FFFFFF);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(Math.max(1, dp(1)), ViewGroup.LayoutParams.MATCH_PARENT);
        vlp.setMargins(dp(smallScreen ? 4 : 8), 0, dp(smallScreen ? 6 : 12), 0);
        split.addView(vline, vlp);

        catList = column();
        fillCatalogList();
        split.addView(scroll(catList), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
        page.addView(split, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        return page;
    }

    /** Get mods: the list the search and the category pick out (filled again as you type). */
    private LinearLayout catList;
    private int catScrollY;   // the Get mods category list's scroll position (GitHub #54)
    private final Runnable searchNow = () -> {
        if (!"catalog".equals(page) || catList == null) return;
        fillCatalogList();
        theme(catList);
    };

    private void fillCatalogList() {
        LinearLayout list = catList;
        list.removeAllViews();
        actionSlots.clear();
        if (catSetups) { fillSetups(list); return; }
        if (catCommunity) { fillCommunity(list); return; }
        int total = catalog.mods.size();
        if (total == 0) {
            list.addView(text("No catalog loaded yet. Check the internet connection and press Refresh.", 16, DIM));
            for (ModCatalog.Subscription sc : catalog.subs) if (sc.error != null) list.addView(text(sc.name + ": " + sc.error, 13, 0xFFFF8080));
        }
        java.util.List<ModCatalog.Mod> found = catalog.search(catQuery, catCategory, catInstalledOnly || catUpdates);
        if (catUpdates) found.removeIf(m -> !catalog.updateAvailable(m));
        if (catLatest) ModCatalog.newestFirst(found);
        if (total > 0 && found.isEmpty()) list.addView(text("Nothing matches.", 16, DIM));
        for (int i = 0; i < found.size(); i++) {
            if (i > 0) {
                View d = new View(this);
                d.setBackgroundColor(0x30FFFFFF);
                list.addView(d, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1))));
            }
            list.addView(catalogRow(found.get(i), catCategory == null));
        }
        if (list.getParent() instanceof ScrollView) ((ScrollView) list.getParent()).scrollTo(0, 0);
    }

    /** A category in the Get mods list: its name and count; the one shown is lit. */
    private Button category(String label, int count, boolean on, View.OnClickListener l) {
        Button b = new Button(this);
        android.text.SpannableString t = new android.text.SpannableString(label + "  " + count);
        t.setSpan(new android.text.style.ForegroundColorSpan(on ? TEXT : DIM), label.length(), t.length(), 0);
        t.setSpan(new android.text.style.RelativeSizeSpan(0.8f), label.length(), t.length(), 0);
        b.setText(t);
        b.setAllCaps(false);
        b.setTextSize(14);
        b.setTextColor(TEXT);
        shadow(b);
        b.setSingleLine(true);
        b.setEllipsize(android.text.TextUtils.TruncateAt.END);
        b.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        b.setPadding(dp(8), 0, dp(4), 0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setStateListAnimator(null);
        android.graphics.drawable.StateListDrawable sl = new android.graphics.drawable.StateListDrawable();
        sl.addState(new int[] { android.R.attr.state_focused }, window(HOT_TOP, HOT_BOTTOM, 6));
        sl.addState(new int[] { android.R.attr.state_pressed }, window(HOT_TOP, HOT_BOTTOM, 6));
        if (on) sl.addState(new int[] {}, window(BTN_TOP, BTN_BOTTOM, 6));
        b.setBackground(sl);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34));
        lp.setMargins(0, dp(1), 0, dp(1));
        b.setLayoutParams(lp);
        return b;
    }

    private View catalogRow(ModCatalog.Mod m, boolean showCategory) {
        // the name and details: tap (or A) for the mod's page
        LinearLayout info = column();
        info.setPadding(dp(8), dp(6), dp(8), dp(6));
        TextView name = text(m.name, 16, TEXT);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        name.setMaxLines(2);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        info.addView(name);
        StringBuilder b = new StringBuilder();
        // Latest: the date first, so a long author or category line never cuts it off
        if (catLatest && !ModCatalog.dateKey(m).isEmpty()) b.append(ModCatalog.dateKey(m).substring(0, 10));
        if (!m.author.isEmpty()) b.append(b.length() > 0 ? "  ·  " : "").append(m.author);
        if (showCategory && !m.category.isEmpty()) b.append(b.length() > 0 ? "  ·  " : "").append(m.category);
        if (!m.sizeText().isEmpty()) b.append(b.length() > 0 ? "  ·  " : "").append(m.sizeText());
        TextView meta = text(b.toString(), 13, DIM);
        meta.setSingleLine(true);
        meta.setEllipsize(android.text.TextUtils.TruncateAt.END);
        info.addView(meta);
        info.setFocusable(true);
        info.setClickable(true);
        info.setOnClickListener(v -> modPage(m));
        GradientDrawable hot = new GradientDrawable();
        hot.setColor(0x33FFFFFF);
        hot.setCornerRadius(dp(6));
        android.graphics.drawable.StateListDrawable sl = new android.graphics.drawable.StateListDrawable();
        sl.addState(new int[] { android.R.attr.state_focused }, hot);
        sl.addState(new int[] { android.R.attr.state_pressed }, hot);
        info.setBackground(sl);
        LinearLayout slot = row();
        slot.setGravity(Gravity.CENTER_VERTICAL | (smallScreen ? Gravity.START : Gravity.END));
        if (smallScreen) slot.setPadding(dp(8), 0, 0, 0);
        fillAction(slot, m);
        actionSlots.put(m.id, slot);
        LinearLayout r = details(info, slot);
        r.setPadding(0, dp(smallScreen ? 4 : 6), 0, dp(smallScreen ? 4 : 6));
        return r;
    }

    /** A Get mods row's action: Install / Update / Installed, or its place in the queue. */
    private void fillAction(LinearLayout slot, ModCatalog.Mod m) {
        DownloadQueue.Item q = queue.pending(m);
        ModCatalog.Installed in = catalog.installedOf(m);
        String label = q != null ? queueLabel(q, false)
                : in == null ? "\u0001install" : catalog.updateAvailable(m) ? "\u0001update" : "\u0001installed";
        if (label.equals(slot.getTag())) return;                     // unchanged: keep the focus
        boolean hadFocus = slot.hasFocus();
        slot.setTag(label);
        slot.removeAllViews();
        if (q != null) {
            Button b = compact(small(label, v -> show("downloads")));
            slot.addView(b);
            if (hadFocus) b.requestFocus();
            return;
        }
        if (in == null) slot.addView(compact(small("Install", v -> installMods(java.util.Collections.singletonList(m), false))));
        else if (catalog.updateAvailable(m)) slot.addView(compact(small("Update", v -> installMods(java.util.Collections.singletonList(m), true))));
        else slot.addView(text("✓ Installed", 14, ACCENT));
    }

    /** "Queued", "Downloading 40%", "Installing"; long: with sizes. */
    private String queueLabel(DownloadQueue.Item q, boolean longForm) {
        switch (q.state) {
            case QUEUED: return "Queued";
            case RUNNING:
                if (!"Downloading".equals(q.phase)) return q.phase + "…";
                int pc = q.percent();
                if (!longForm) return pc >= 0 ? "Downloading " + pc + "%" : "Downloading…";
                return "Downloading " + ModDownloader.human(q.got)
                        + (q.total > 0 ? " of " + ModDownloader.human(q.total) : "") + (pc >= 0 ? "  (" + pc + "%)" : "");
            case DONE: return q.update ? "Updated to " + q.mod.versionText : "Installed";
            case CANCELLED: return "Cancelled";
            default: return "Failed: " + q.error;
        }
    }

    // ------------------------------------------------------------------- Downloads (the queue)
    private View downloadsPage() {
        LinearLayout col = column();
        col.addView(heading("Downloads"));
        col.addView(text("Mods download one at a time, top first. The launcher stays usable meanwhile, and Play works too: "
                + "a mod that finishes while the game runs is used from the next Play. Downloads go on with the "
                + "launcher in the background; Pause stops them and keeps what is downloaded.", 14, DIM));
        if (queue.paused() && queue.pendingCount() > 0)
            col.addView(text("Paused. Continue goes on where the downloads stopped.", 15, ACCENT));
        ViewGroup bar = buttonRow();
        bar.addView(small("Get mods…", v -> show("catalog")));
        // GitHub #53 (and FF9Recomp): stop for now, keeping the partial download
        if (queue.paused() && queue.pendingCount() > 0) bar.addView(small("Continue", v -> { askNotifications(); queue.resume(); refresh(); }));
        else if (queue.pendingCount() > 0) bar.addView(small("Pause", v -> { queue.pause(); refresh(); }));
        bar.addView(small("Clear finished", v -> { queue.clearFinished(); refresh(); }));
        col.addView(bar);
        java.util.List<DownloadQueue.Item> items = queue.snapshot();
        if (items.isEmpty()) col.addView(text("\nNothing downloading. Pick mods under Get mods.", 16, DIM));
        for (DownloadQueue.Item q : items) col.addView(downloadRow(q));
        return scroll(col);
    }

    private View downloadRow(DownloadQueue.Item q) {
        LinearLayout whole = column();
        whole.setPadding(0, dp(10), 0, dp(10));
        ViewGroup bs = buttonRow();
        LinearLayout info = column();
        TextView name = text(q.mod.name + (q.update ? "  (update to " + q.mod.versionText + ")" : ""), smallScreen ? 16 : 18, TEXT);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        info.addView(name);
        boolean bad = q.state == DownloadQueue.State.FAILED;
        TextView line = text(queueLabel(q, true) + (q.state == DownloadQueue.State.QUEUED && !q.mod.sizeText().isEmpty() ? "  ·  " + q.mod.sizeText() : ""),
                14, bad ? 0xFFFF8080 : q.state == DownloadQueue.State.DONE ? ACCENT : DIM);
        info.addView(line);
        switch (q.state) {
            case QUEUED:
                bs.addView(small("▲", v -> queue.move(q, -1)));
                bs.addView(small("▼", v -> queue.move(q, +1)));
                bs.addView(small("Cancel", v -> queue.cancel(q)));
                break;
            case RUNNING:
                bs.addView(small("Cancel", v -> queue.cancel(q)));
                break;
            case FAILED: case CANCELLED:
                bs.addView(small("Retry", v -> queue.retry(q)));
                break;
            default:
                break;
        }
        whole.addView(details(info, bs));
        android.widget.ProgressBar bar = null;
        if (q.state == DownloadQueue.State.RUNNING) {
            bar = new android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
            bar.setMax(100);
            int pc = q.percent();
            bar.setIndeterminate(pc < 0 || !"Downloading".equals(q.phase));
            if (pc >= 0) bar.setProgress(pc);
            whole.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(8)));
        }
        progressViews.put(q, new Object[] { line, bar });
        return whole;
    }

    private String queueSignature() {
        StringBuilder b = new StringBuilder();
        for (DownloadQueue.Item q : queue.snapshot()) b.append(q.mod.id).append(':').append(q.state).append(':').append(q.phase).append(';');
        return b.toString();
    }

    /** The queue moved: the status line always; the page in place when only progress changed. */
    private void queueChanged() {
        String sig = queueSignature();
        boolean structural = !sig.equals(queueSig);
        boolean installedOne = structural && countDone(sig) > countDone(queueSig);
        queueSig = sig;
        if (installedOne) { library.load(); catalog.prune(library.dir); ensureConflicts(); }
        updateStatus();
        switch (page) {
            case "downloads":
                if (structural) { refresh(); return; }
                for (java.util.Map.Entry<DownloadQueue.Item, Object[]> e : progressViews.entrySet()) {
                    DownloadQueue.Item q = e.getKey();
                    ((TextView) e.getValue()[0]).setText(queueLabel(q, true));
                    android.widget.ProgressBar bar = (android.widget.ProgressBar) e.getValue()[1];
                    if (bar != null && q.percent() >= 0 && "Downloading".equals(q.phase)) { bar.setIndeterminate(false); bar.setProgress(q.percent()); }
                }
                break;
            case "catalog":
                for (ModCatalog.Mod m : catalog.mods) { LinearLayout s = actionSlots.get(m.id); if (s != null) fillAction(s, m); }
                break;
            case "mods":
                if (installedOne) refresh();
                break;
            default:
                break;
        }
    }

    private static int countDone(String sig) {
        int n = 0, i = 0;
        while ((i = sig.indexOf(":DONE:", i)) >= 0) { n++; i++; }
        return n;
    }

    private void updateStatus() {
        StringBuilder s = new StringBuilder();
        s.append(!install.hasGame() ? "Game: not imported"
                : GameBuild.running ? "Game: building for this device, " + GameBuild.percent + "%"
                : build.built() ? "Game: ready" : "Game: not built yet")
                .append("\nMods: ").append(library.enabledCount()).append(" of ").append(library.mods.size()).append(" on");
        if (!catalog.updates().isEmpty()) s.append("\nMod updates: ").append(catalog.updates().size());
        if (Updater.available != null) s.append("\nFF7Recomp ").append(Updater.available.version).append(" available (Settings)");
        DownloadQueue.Item run = queue.running();
        int waiting = queue.pendingCount() - (run != null ? 1 : 0);
        if (run != null) s.append("\n").append(run.mod.name).append(": ").append(queueLabel(run, false));
        if (waiting > 0) s.append("\n").append(waiting).append(" more queued");
        s.append("\nFrame rate: ").append(fpsName(prefs.getInt("fps", 3))).append(boosterSpeed10() > 10 ? ", " + speedText(boosterSpeed10()) + "× speed" : "");
        if (prefs.getBoolean("no_encounters", false) || prefs.getBoolean("battle_plus", false))
            s.append("\nBoosters: ").append(prefs.getBoolean("no_encounters", false) ? "no random battles" : "")
                    .append(prefs.getBoolean("no_encounters", false) && prefs.getBoolean("battle_plus", false) ? ", " : "")
                    .append(prefs.getBoolean("battle_plus", false) ? "battle enhancement" : "");
        status.setText(s.toString().replace("Game: ", "").replace(": ", "  "));
        int n = queue.pendingCount();
        downloadsButton.setText(n > 0 ? "Downloads (" + n + ")" : "Downloads");
        buildTabs();
        // mod updates are out (GitHub #94): the same gold dot beside Mods and Get mods
        int modUps = catalog.updates().size();
        for (String which : new String[] { "mods" }) {
            Button nb = nav.get(which);
            if (nb == null) continue;
            String label = "Mods";
            if (modUps > 0) {
                android.text.SpannableString t = new android.text.SpannableString(label + "  ●");
                t.setSpan(new android.text.style.ForegroundColorSpan(0xFFFFD24A), t.length() - 1, t.length(), 0);
                nb.setText(t);
                nb.setContentDescription(label + ", " + modUps + (modUps == 1 ? " mod update" : " mod updates"));
            } else {
                nb.setText(label);
                nb.setContentDescription(null);
            }
        }
        // an FF7Recomp update is out: a gold dot beside Settings, where the update button is
        if (Updater.available != null) {
            android.text.SpannableString t = new android.text.SpannableString("Settings  ●");
            t.setSpan(new android.text.style.ForegroundColorSpan(0xFFFFD24A), t.length() - 1, t.length(), 0);
            settingsButton.setText(t);
            settingsButton.setContentDescription("Settings, FF7Recomp " + Updater.available.version + " available");
        } else {
            settingsButton.setText("Settings");
            settingsButton.setContentDescription("Settings");
        }
    }


    /** One mod's page: preview, description, notes, links, install / update / remove. */
    private void modPage(ModCatalog.Mod m) {
        LinearLayout col = column();
        col.setPadding(dp(24), dp(8), dp(24), dp(8));
        ImageView img = new ImageView(this);
        img.setAdjustViewBounds(true);
        img.setMaxHeight(dp(260));
        col.addView(img);
        loadPreview(m, img);
        StringBuilder head = new StringBuilder();
        if (!m.author.isEmpty()) head.append("by ").append(m.author).append('\n');
        head.append(m.category.isEmpty() ? "" : m.category + "  ·  ").append("version ").append(m.versionText.isEmpty() ? "?" : m.versionText);
        if (!m.releaseDate.isEmpty()) head.append("  ·  ").append(m.releaseDate.length() > 10 ? m.releaseDate.substring(0, 10) : m.releaseDate);
        if (!m.sizeText().isEmpty()) head.append("  ·  ").append(m.sizeText());
        head.append("\nfrom ").append(m.catalog);
        col.addView(text(head.toString(), 14, DIM));
        ModCatalog.Installed in = catalog.installedOf(m);
        if (in != null) col.addView(text("Installed: version " + in.versionText + " (" + in.file + ")", 14, ACCENT));
        col.addView(space(8));
        if (!m.description.isEmpty()) col.addView(text(m.description, 15, TEXT));
        if (!m.releaseNotes.isEmpty()) { col.addView(space(8)); col.addView(text("Release notes", 16, TEXT)); col.addView(text(m.releaseNotes, 14, DIM)); }
        if (!m.tags.isEmpty()) col.addView(text("\nTags: " + String.join(", ", m.tags), 13, DIM));
        for (String[] req : m.requirements) {
            ModCatalog.Mod rm = catalog.byId(req[0]);
            String what = rm != null ? rm.name : (req[1].isEmpty() ? req[0] : req[1]);
            boolean have = rm != null && catalog.installedOf(rm) != null;
            col.addView(text("Needs: " + what + (have ? " (installed)" : rm != null ? " (installed with it)" : " (not in your catalogs)"), 14, have ? DIM : 0xFFFFC060));
        }
        if (in == null) {
            java.util.List<ModCatalog.Mod> batch = new java.util.ArrayList<>();
            addWithRequirements(m, batch, 0);
            for (ConflictChecker.Warning w : ConflictChecker.beforeInstall(catalog, library, batch))
                col.addView(text((w.serious ? "⚠ " : "Possible conflict: ") + w.text, 14, w.serious ? 0xFFFFC060 : 0xFFE0C080));
        } else {
            java.util.List<String> notes = conflictReport == null ? null : conflictReport.perMod.get(in.file.toLowerCase(java.util.Locale.ROOT));
            if (notes != null) for (String s : notes) col.addView(text("↕ " + s, 14, 0xFFE0C080));
        }
        boolean browserOnly = !m.links.isEmpty();
        for (String l : m.links) if (ModDownloader.resolve(l) != null) browserOnly = false;
        if (browserOnly) col.addView(text("\nThis mod is downloaded from a web page: open it, download, then add the file under Mods.", 14, 0xFFFFC060));
        AlertDialog.Builder d = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(m.name)
                .setView(scroll(col))
                .setNegativeButton("Close", null);
        DownloadQueue.Item q = queue.pending(m);
        if (q != null) d.setPositiveButton(queueLabel(q, false) + " (Downloads)", (x, w) -> show("downloads"));
        else if (in == null && !browserOnly) d.setPositiveButton("Install", (x, w) -> installMods(java.util.Collections.singletonList(m), false));
        else if (in != null && catalog.updateAvailable(m)) d.setPositiveButton("Update to " + m.versionText, (x, w) -> installMods(java.util.Collections.singletonList(m), true));
        else if (in != null) d.setPositiveButton("Remove", (x, w) -> uninstall(m));
        String web = !m.infoLink.isEmpty() ? m.infoLink : null;
        if (browserOnly) for (String l : m.links) { String u = ModDownloader.browserUrl(l); if (u != null) web = u; }
        if (web != null) {
            final String url = web;
            d.setNeutralButton(browserOnly ? "Open download page" : "Mod's web page", (x, w) -> {
                try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); } catch (Exception e) { toastDialog("No browser to open " + url); }
            });
        }
        ff(d.show());
    }

    private void loadPreview(ModCatalog.Mod m, ImageView img) {
        if (m.preview.isEmpty()) { img.setVisibility(View.GONE); return; }
        android.graphics.Bitmap cached = previews.get(m.preview);
        if (cached != null) { img.setImageBitmap(cached); return; }
        new Thread(() -> {
            try {
                File dir = new File(catalog.dir, "previews");
                dir.mkdirs();
                File f = new File(dir, Integer.toHexString(m.preview.hashCode()) + ".img");
                if (!f.isFile()) {
                    byte[] b = ModDownloader.get(ModDownloader.resolve(m.preview) != null ? ModDownloader.resolve(m.preview) : m.preview);
                    try (java.io.FileOutputStream o = new java.io.FileOutputStream(f)) { o.write(b); }
                }
                android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
                o.inSampleSize = 1;
                android.graphics.BitmapFactory.Options bounds = new android.graphics.BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                android.graphics.BitmapFactory.decodeFile(f.getPath(), bounds);
                while (bounds.outWidth / o.inSampleSize > 1600) o.inSampleSize *= 2;
                android.graphics.Bitmap bm = android.graphics.BitmapFactory.decodeFile(f.getPath(), o);
                if (bm == null) return;
                runOnUiThread(() -> { previews.put(m.preview, bm); img.setImageBitmap(bm); });
            } catch (Exception e) {
                runOnUiThread(() -> img.setVisibility(View.GONE));
            }
        }).start();
    }

    /** Install (or update) mods from the catalog, with the catalog mods they need first. */
    /** Queue mods (installs or updates) from the catalog, with the catalog mods they need first. */
    private void installMods(java.util.List<ModCatalog.Mod> wanted, boolean update) {
        java.util.List<ModCatalog.Mod> order = new java.util.ArrayList<>();
        for (ModCatalog.Mod m : wanted) addWithRequirements(m, order, 0);
        java.util.List<ModCatalog.Mod> todo = new java.util.ArrayList<>();
        for (ModCatalog.Mod m : order) {
            ModCatalog.Installed in = catalog.installedOf(m);
            if (in != null && !catalog.updateAvailable(m)) continue;
            if (queue.pending(m) == null) todo.add(m);
        }
        if (todo.isEmpty()) return;
        // conflicts with the mods already enabled (and within this batch): ask first
        java.util.List<ConflictChecker.Warning> warn = ConflictChecker.beforeInstall(catalog, library, todo);
        if (warn.isEmpty()) { enqueue(todo); return; }
        ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Possible conflicts")
                .setView(scroll(warningList(warn, "Catalogs do not list the files inside a mod, so this is a guess from what the mods are. "
                        + "After the download, the Mods page shows the exact files they share.")))
                .setPositiveButton(todo.size() == 1 ? "Install anyway" : "Install all anyway", (d, w) -> enqueue(todo))
                .setNegativeButton("Cancel", null)
                .show());
    }

    private LinearLayout warningList(java.util.List<ConflictChecker.Warning> warn, String footer) {
        LinearLayout col = column();
        col.setPadding(dp(24), dp(8), dp(24), dp(8));
        for (ConflictChecker.Warning w : warn) {
            col.addView(text((w.serious ? "⚠ " : "• ") + w.text, 15, w.serious ? 0xFFFFC060 : TEXT));
            col.addView(space(8));
        }
        if (footer != null) col.addView(text(footer, 13, DIM));
        return col;
    }

    private void enqueue(java.util.List<ModCatalog.Mod> todo) {
        int added = 0;
        for (ModCatalog.Mod m : todo) if (queue.add(m, catalog.installedOf(m) != null)) added++;
        if (added > 0) {
            android.widget.Toast.makeText(this, added == 1 ? "Added to Downloads" : added + " mods added to Downloads",
                    android.widget.Toast.LENGTH_SHORT).show();
        }
        queueChanged();
    }

    private void addWithRequirements(ModCatalog.Mod m, java.util.List<ModCatalog.Mod> order, int depth) {
        if (order.contains(m) || depth > 8) return;
        for (String[] req : m.requirements) {
            ModCatalog.Mod rm = catalog.byId(req[0]);
            if (rm != null && catalog.installedOf(rm) == null) addWithRequirements(rm, order, depth + 1);
        }
        order.add(m);
    }

    /** A newly installed mod is switched on (the library lists new files last, off). */
    private void enableNew(String file) {
        library.load();
        for (ModLibrary.Mod lm : library.mods) if (lm.file.equalsIgnoreCase(file)) lm.enabled = true;
        try { library.save(); } catch (Exception ignored) { }
    }

    private void uninstall(ModCatalog.Mod m) {
        ModCatalog.Installed in = catalog.installedOf(m);
        if (in == null) return;
        if (queue.pending(m) != null) { toastDialog(m.name + " is in Downloads; cancel it there first."); return; }
        ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setMessage("Remove " + m.name + "? Its file is deleted from the device.")
                .setPositiveButton("Remove", (x, w) -> {
                    ModDownloader.deleteTree(new File(library.dir, in.file));
                    ModDownloader.deleteTree(new File(modCache(), cacheName(in.file)));
                    catalog.forget(m.id);
                    library.load();
                    saveProfile();
                    refresh();
                })
                .setNegativeButton("Cancel", null)
                .show());
    }

    /** Settings: the catalogs subscribed to. */
    private View catalogSettings() {
        LinearLayout col = column();
        col.addView(heading("Mod catalogs"));
        col.addView(text("Catalogs list mods to install and update, as in 7th Heaven. Checked once a day when the launcher opens.", 14, DIM));
        java.text.DateFormat df = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT);
        for (ModCatalog.Subscription sc : catalog.subs) {
            ViewGroup bs = buttonRow();
            LinearLayout info = column();
            info.addView(text(sc.name, 16, TEXT));
            String st = sc.count + " mods" + (sc.lastCheck > 0 ? ", checked " + df.format(new java.util.Date(sc.lastCheck)) : ", not checked yet");
            info.addView(text(st + (sc.error != null ? "\n⚠ " + sc.error : ""), 13, sc.error != null ? 0xFFFFC060 : DIM));
            if (!catalog.isDefault(sc)) bs.addView(small("Remove", v -> { catalog.removeSubscription(sc); catalog.rebuild(); refresh(); }));
            col.addView(details(info, bs));
        }
        col.addView(button("Add a catalog…", v -> {
            LinearLayout f = column();
            f.setPadding(dp(24), dp(8), dp(24), dp(8));
            EditText name = new EditText(this);
            name.setHint("Name (optional)");
            EditText url = new EditText(this);
            url.setHint("iros://Url/https$... or https://...catalog.xml");
            f.addView(name);
            f.addView(url);
            ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle("Add a mod catalog")
                    .setView(f)
                    .setPositiveButton("Add", (x, w) -> {
                        String err = catalog.addSubscription(name.getText().toString(), url.getText().toString());
                        if (err != null) { toastDialog(err); return; }
                        background(() -> { progress("Checking the new catalog"); String e = catalog.refresh(false); return e; });
                    })
                    .setNegativeButton("Cancel", null)
                    .show());
        }));
        return col;
    }

    private View settingsPage() {
        LinearLayout col = column();
        col.addView(heading("Updates"));
        Updater.Release up = Updater.available;
        if (Updater.status.isEmpty()) Updater.status = "FF7Recomp " + Updater.installedVersion(this);
        updateLine = text(updateText(), 15, up != null ? ACCENT : DIM);
        col.addView(updateLine);
        col.addView(space(8));
        LinearLayout ub = new LinearLayout(this);
        ub.addView(button("Check now", v -> checkUpdates(true)));
        if (up != null) {
            Button go = button(updateLabel(), v -> installUpdate());
            updateGo = go;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.leftMargin = dp(12);
            ub.addView(go, lp);
        }
        col.addView(ub);
        col.addView(text("Installed: " + Updater.installedVersion(this) + "   ·   from github.com/" + Updater.REPO, 13, DIM));
        col.addView(space(18));
        CheckBox ms = new CheckBox(this);
        ms.setText("Menu sounds (FF7's own, from your game files)");
        ms.setTextSize(16);
        ms.setChecked(prefs.getBoolean("menu_sounds", true));
        ms.setOnCheckedChangeListener((b, on) -> { prefs.edit().putBoolean("menu_sounds", on).apply(); loadSounds(); });
        col.addView(ms);
        col.addView(space(10));
        col.addView(heading("Language"));
        col.addView(text("The game's text and menus. Mods that replace text (field scripts, battle commands) keep their own language.", 14, DIM));
        RadioGroup lg = new RadioGroup(this);
        int curLang = prefs.getInt("game_language", 1);
        for (String[] l : GameInstall.LANGUAGES) {
            RadioButton rb = new RadioButton(this);
            rb.setId(View.generateViewId());
            final int v = Integer.parseInt(l[0]);
            boolean have = !install.hasGame() || install.hasLanguage(v);
            rb.setText(have ? l[1] : l[1] + "\nImport your game files again (Game files) to add it");
            rb.setTextColor(TEXT);
            rb.setTextSize(16);
            rb.setOnClickListener(x -> prefs.edit().putInt("game_language", v).apply());
            lg.addView(rb);
            if (v == curLang) rb.setChecked(true);
        }
        col.addView(lg);
        File sd = Storage.sdRoot(this);
        {
            col.addView(space(10));
            col.addView(heading("Storage"));
            col.addView(text("Where your game files, mods, saves and save states are kept. Moving them takes a few "
                    + "minutes; the built game itself always stays in internal storage. A custom folder (for example "
                    + "/sdcard/FF7Recomp) is easy to back up or sync, and needs Android's \"All files access\".", 14, DIM));
            RadioGroup sg = new RadioGroup(this);
            int place = Storage.place(this);
            File custom = Storage.customRoot(this);
            java.util.List<String[]> places = new java.util.ArrayList<>();
            places.add(new String[] { "0", "Internal storage", ModDownloader.human(Storage.internalRoot(this).getUsableSpace()) + " free" });
            if (sd != null || place == Storage.SD)
                places.add(new String[] { "1", "SD card", sd != null ? ModDownloader.human(sd.getUsableSpace()) + " free" : "not inserted" });
            places.add(new String[] { "2", "Custom folder", custom != null
                    ? custom.getAbsolutePath() + (custom.isDirectory() ? ", " + ModDownloader.human(custom.getUsableSpace()) + " free" : ", not there")
                    : "A folder you choose on the device or the SD card" });
            for (String[] pl : places) {
                RadioButton rb = new RadioButton(this);
                rb.setId(View.generateViewId());
                rb.setText(pl[1] + "\n" + pl[2]);
                rb.setTextColor(TEXT);
                rb.setTextSize(16);
                final int to = Integer.parseInt(pl[0]);
                rb.setChecked(to == place);
                rb.setEnabled(to != Storage.SD || sd != null);
                rb.setOnClickListener(x -> {
                    if (to == Storage.CUSTOM) customStorage();
                    else if (to != Storage.place(this)) moveStorage(to, null);
                    refresh();                               // the radio shows the real place until moved
                });
                sg.addView(rb);
            }
            col.addView(sg);
            if (place == Storage.CUSTOM) col.addView(small("Choose another folder", v -> customStorage()));
            // GitHub #120: the mods (with their lists and downloads) in a folder of their own
            File mc = Storage.modsCustom(this);
            col.addView(space(6));
            col.addView(text("Mods folder", 16, TEXT));
            col.addView(text(mc == null
                    ? "Your mods are kept with the files above. You can keep them in a folder of their own instead, for "
                      + "example on the SD card while the game stays in internal storage. Needs Android's \"All files access\"."
                    : "Your mods, mod lists and mod downloads are in " + mc.getAbsolutePath()
                      + (mc.isDirectory() ? " (" + ModDownloader.human(mc.getUsableSpace()) + " free)." : " (not there now)."), 14, DIM));
            col.addView(small(mc == null ? "Choose a mods folder" : "Choose another mods folder", v -> modsFolder()));
            if (mc != null) col.addView(small("Move the mods back", v -> moveMods(null)));
        }
        col.addView(space(10));
        col.addView(heading("Frame rate"));
        RadioGroup g = new RadioGroup(this);
        int cur = prefs.getInt("fps", 3);
        for (int mode : new int[] { 0, 1, 2, 5, 3, 4 }) {   // 5: 60 FPS with battles at 30 (#64)
            RadioButton rb = new RadioButton(this);
            rb.setId(View.generateViewId());
            // one line: the name, then a short dim note
            android.text.SpannableString label = new android.text.SpannableString(fpsName(mode) + "   " + fpsDetail(mode));
            int at = fpsName(mode).length();
            label.setSpan(new android.text.style.ForegroundColorSpan(DIM), at, label.length(), 0);
            label.setSpan(new android.text.style.RelativeSizeSpan(0.85f), at, label.length(), 0);
            rb.setText(label);
            rb.setTextColor(TEXT);
            rb.setTextSize(16);
            final int m = mode;
            rb.setOnClickListener(v -> { prefs.edit().putInt("fps", m).apply(); refresh(); });
            g.addView(rb);
            if (mode == cur) rb.setChecked(true);
        }
        col.addView(g);
        // Performance: render scale and frame skipping (heat and battery on smaller devices)
        col.addView(space(16));
        col.addView(heading("Performance"));
        col.addView(text("How hard the GPU works. Balanced renders at the screen's resolution and, when the game is "
                + "sped up, draws only the frames normal speed would. 120 FPS above doubles the work at normal speed.", 14, DIM));
        RadioGroup pg = new RadioGroup(this);
        String[] perfNames = {
            "Cooler: a lower resolution, for weaker devices or long sessions",
            "Balanced: the screen's resolution (recommended)",
            "Best quality: the resolution mods ask for, every frame drawn when sped up",
        };
        int curPerf = prefs.getInt("perf", 1);
        for (int p = 0; p < perfNames.length; p++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(View.generateViewId());
            rb.setText(perfNames[p]);
            rb.setTextColor(TEXT);
            rb.setTextSize(16);
            final int pv = p;
            rb.setOnClickListener(v -> prefs.edit().putInt("perf", pv).apply());
            pg.addView(rb);
            if (p == curPerf) rb.setChecked(true);
        }
        col.addView(pg);
        // catch-up frame skipping at normal speed (GitHub #123, #124): its own switch since 2.0.26
        CheckBox catchUp = new CheckBox(this);
        catchUp.setText("Skip frames to keep normal speed\nWhen the device can't draw every frame, some are left undrawn so the game "
                + "keeps its speed. Off: every frame is drawn, and heavy scenes play slower.");
        catchUp.setTextColor(TEXT);
        catchUp.setTextSize(16);
        catchUp.setChecked(prefs.getBoolean("catch_up", true));
        catchUp.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("catch_up", on).apply());
        col.addView(catchUp);
        // Game boosters (docs/ROADMAP.md M8): how each game starts; in game the bottom screen's
        // Speed / Battles / Battle+ buttons and FFNx's L3 shortcuts change them.
        col.addView(space(16));
        col.addView(heading("Game boosters"));
        col.addView(text("How the game starts. In game: the bottom screen's Speed, Slow (slow motion, for the minigames), Battles and Battle+ buttons, or L3 then "
                + "R1/L1 (speed), A (random battles), B (battle enhancement). Icons in the top-right corner show what is on.", 14, DIM));
        RadioGroup sg = new RadioGroup(this);
        sg.setOrientation(smallScreen ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        int curSpeed = boosterSpeed10();
        for (int t : new int[] { 10, 15, 20, 30 }) {
            RadioButton rb = new RadioButton(this);
            rb.setText(speedText(t) + "× speed   ");
            rb.setTextColor(TEXT);
            rb.setTextSize(16);
            rb.setId(View.generateViewId());
            rb.setOnClickListener(x -> {
                prefs.edit().putInt("speed10", t).putInt("speed", (t + 5) / 10).putBoolean("turbo", t > 10).apply();
                refresh();
            });
            sg.addView(rb);
            if (t == curSpeed) rb.setChecked(true);
        }
        col.addView(sg);
        // what the Speed button steps through in game (FF8Recomp #18, all ports)
        TextView stepsLabel = text("Speed button", 15, TEXT);
        stepsLabel.setPadding(0, dp(8), 0, 0);
        col.addView(stepsLabel);
        RadioGroup stg = new RadioGroup(this);
        // one per line on every screen: five in a row ran past the right edge below ~800dp wide,
        // where the on/off choices were cut off (GitHub #149)
        stg.setOrientation(LinearLayout.VERTICAL);
        String[] stepNames = { "1× 2× 3×", "1× 1.5× 2× 3×", "1.5× on / off", "2× on / off", "3× on / off" };
        int curSteps = prefs.getInt("speed_steps", 0);
        for (int i = 0; i < stepNames.length; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setText(stepNames[i] + "   ");
            rb.setTextColor(TEXT);
            rb.setTextSize(16);
            rb.setId(View.generateViewId());
            final int v = i;
            rb.setOnClickListener(x -> prefs.edit().putInt("speed_steps", v).apply());
            stg.addView(rb);
            if (i == curSteps) rb.setChecked(true);
        }
        col.addView(stg);
        // its button is set in Controls > Shortcuts, which was hard to find from here, and the search did not (#149)
        Integer speedKey = Hotkeys.keyOf(Hotkeys.read(prefs), Hotkeys.SPEED);
        col.addView(valueRow("Speed hotkey", speedKey == null ? "none" : Hotkeys.keyName(speedKey),
                "One button of your own that changes the speed in the game, in the steps of Speed button. The game no longer gets that button.",
                v -> askHotkey(Hotkeys.SPEED, "Speed up / down", this::refresh)));
        col.addView(valueRow("All hotkeys and shortcuts", "Controls > Shortcuts",
                "A button of your own for slow motion, random battles, Battle+, auto battle, auto escape, save and load state, the panels and the DS view.",
                v -> showTab("controls", 0)));
        CheckBox noBattles = new CheckBox(this);
        noBattles.setText("No random battles\nScripted battles and bosses still happen.");
        noBattles.setTextColor(TEXT);
        noBattles.setTextSize(16);
        noBattles.setChecked(prefs.getBoolean("no_encounters", false));
        noBattles.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("no_encounters", on).apply());
        col.addView(noBattles);
        CheckBox bplus = new CheckBox(this);
        bplus.setText("Battle enhancement\nThe party's HP and MP stay full in battle, and the Limit gauge is full.");
        bplus.setTextColor(TEXT);
        bplus.setTextSize(16);
        bplus.setChecked(prefs.getBoolean("battle_plus", false));
        bplus.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("battle_plus", on).apply());
        col.addView(bplus);
        CheckBox saveAny = new CheckBox(this);
        saveAny.setText("Save anywhere" + "\n" + "Save from the menu outside save points too. Keep a second save file: a save made in the "
                + "middle of an event can leave you stuck.");
        saveAny.setTextColor(TEXT);
        saveAny.setTextSize(16);
        saveAny.setChecked(prefs.getBoolean("save_anywhere", false));
        saveAny.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("save_anywhere", on).apply());
        col.addView(saveAny);
        multiplierRow(col, "Gil from battles", "gil");
        multiplierRow(col, "EXP from battles", "exp");    // GitHub #32
        CheckBox bench = new CheckBox(this);              // GitHub #171
        bench.setText("Full EXP for everyone\nCharacters in the PHS who aren't in the party get all of a battle's EXP. The game gives them half.");
        bench.setTextColor(TEXT);
        bench.setTextSize(16);
        bench.setChecked(prefs.getBoolean("bench_exp", false));
        bench.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("bench_exp", on).apply());
        col.addView(bench);
        multiplierRow(col, "AP from battles (materia growth)", "ap");
        CheckBox benchAp = new CheckBox(this);            // GitHub #177
        benchAp.setText("AP for everyone\nMateria on characters who aren't in the party gain a battle's AP too. In the game only the party's do.");
        benchAp.setTextColor(TEXT);
        benchAp.setTextSize(16);
        benchAp.setChecked(prefs.getBoolean("bench_ap", false));
        benchAp.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("bench_ap", on).apply());
        col.addView(benchAp);
        CheckBox swap = new CheckBox(this);
        swap.setText("Swap members in battle\nOn a member's turn, Swap member (Controls > Shortcuts, BOOST, or the second screen) shows who is in the PHS, and you pick who takes their place.");
        swap.setTextColor(TEXT);
        swap.setTextSize(16);
        swap.setChecked(prefs.getBoolean("party_swap", false));
        swap.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("party_swap", on).apply());
        col.addView(swap);
        col.addView(space(16));
        col.addView(heading("Display"));
        RadioGroup ar = new RadioGroup(this);
        String[][] aspects = {
            { "0", "4:3, original", "Black bars at the sides of a 16:9 screen" },
            { "2", "16:9 widescreen", "3D scenes and menus use the whole screen; fields without widescreen backgrounds keep side bars" },
            { "3", "16:9, stretched to fill", "For screens wider than 16:9 (most phones): the 16:9 picture is stretched sideways to the screen's edges, no black bars" },
            { "1", "Everything stretched to fill", "The whole 4:3 picture stretched to the screen's edges, fields and movies too: no side bars, but people and things look wider" },
        };
        int curAr = prefs.getInt("aspect", 2);
        for (String[] a : aspects) {
            RadioButton rb = new RadioButton(this);
            rb.setId(View.generateViewId());
            rb.setText(a[1] + "\n" + a[2]);
            rb.setTextColor(TEXT);
            rb.setTextSize(16);
            final int v = Integer.parseInt(a[0]);
            rb.setOnClickListener(x -> prefs.edit().putInt("aspect", v).apply());
            ar.addView(rb);
            if (v == curAr) rb.setChecked(true);
        }
        col.addView(ar);
        CheckBox fps = new CheckBox(this);
        fps.setText("Show the frame-rate counter");
        fps.setTextColor(TEXT);
        fps.setTextSize(16);
        fps.setChecked(prefs.getBoolean("show_fps", false));
        fps.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("show_fps", on).apply());
        col.addView(fps);
        CheckBox hpBox = new CheckBox(this);              // FF8Recomp #40
        hpBox.setText("Enemy HP over the game\nIn battle, each enemy's name, HP and an HP bar at the top of the game's screen. For playing on one screen; "
                + "no Sense materia needed.");
        hpBox.setTextColor(TEXT);
        hpBox.setTextSize(16);
        hpBox.setChecked(prefs.getBoolean("hp_over_game", false));
        hpBox.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("hp_over_game", on).apply());
        col.addView(hpBox);
        col.addView(text("Resolution", 16, TEXT));
        col.addView(text("What the game is drawn at before it is fitted to the screen. Above the screen's own "
                + "resolution it is sharper (supersampling), but the GPU works harder: 4× draws about 3 times "
                + "the pixels of a 1080p screen.", 14, DIM));
        RadioGroup resg = new RadioGroup(this);
        String[][] resolutions = {
            { "0", "Automatic (recommended)", "As Performance sets it: the screen's resolution on Balanced" },
            { "1", "Original", "640×480 (854×480 in 16:9)" },
            { "2", "2×", "1280×960 (1708×960 in 16:9), about 1080p" },
            { "3", "3×", "1920×1440 (2562×1440 in 16:9), 1440p" },
            { "4", "4×", "2560×1920 (3416×1920 in 16:9), close to 4K" },
        };
        int curRes = prefs.getInt("resolution", 0);
        for (String[] r : resolutions) {
            RadioButton rb = new RadioButton(this);
            rb.setId(View.generateViewId());
            rb.setText(r[1] + "\n" + r[2]);
            rb.setTextColor(TEXT);
            rb.setTextSize(16);
            final int v = Integer.parseInt(r[0]);
            rb.setOnClickListener(x -> prefs.edit().putInt("resolution", v).apply());
            resg.addView(rb);
            if (v == curRes) rb.setChecked(true);
        }
        col.addView(resg);
        col.addView(text("Renderer", 16, TEXT));
        RadioGroup rg = new RadioGroup(this);
        String[][] renderers = {
            { "0", "Vulkan (recommended)", "Fastest on most devices" },
            { "1", "OpenGL ES", "Recommended on Mali GPUs (most MediaTek and Exynos phones). Try it if the game is slow, crashes, shows graphics errors or does not start with Vulkan" },
        };
        int curR = prefs.getInt("renderer", 0);
        for (String[] a : renderers) {
            RadioButton rb = new RadioButton(this);
            rb.setId(View.generateViewId());
            rb.setText(a[1] + "\n" + a[2]);
            rb.setTextColor(TEXT);
            rb.setTextSize(16);
            final int v = Integer.parseInt(a[0]);
            rb.setOnClickListener(x -> prefs.edit().putInt("renderer", v).apply());
            rg.addView(rb);
            if (v == curR) rb.setChecked(true);
        }
        col.addView(rg);
        // #132: contrast-adaptive sharpening (FFNx's post shaders, tools/ffnx_edit_android.py)
        TextView sharpText = text("", 16, TEXT);
        android.widget.SeekBar sharp = new android.widget.SeekBar(this);
        sharp.setMax(10);
        sharp.setProgress(prefs.getInt("sharpen", 0));
        Runnable sharpLabel = () -> sharpText.setText("Sharpen: " + (sharp.getProgress() == 0 ? "off" : sharp.getProgress() * 10 + "%")
                + "\nMakes small details crisper, with hardly any work for the device. Works with Vulkan and OpenGL ES; the TV, Sharp monitor and Soft TV styles below don't use it");
        sharp.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(android.widget.SeekBar b, int p, boolean user) {
                if (user) prefs.edit().putInt("sharpen", p).apply();
                sharpLabel.run();
            }
            @Override public void onStartTrackingTouch(android.widget.SeekBar b) { }
            @Override public void onStopTrackingTouch(android.widget.SeekBar b) { }
        });
        sharpLabel.run();
        col.addView(sharpText);
        col.addView(sharp);
        col.addView(space(16));
        CheckBox crt = new CheckBox(this);
        crt.setText("CRT filter\nScanlines and a phosphor mask, like an old TV (on the second screen too)");
        crt.setTextColor(TEXT);
        crt.setTextSize(16);
        crt.setChecked(prefs.getBoolean("crt_filter", false));
        col.addView(crt);
        // #114: the CRT filter's style (FFNx crt_style; the post shaders in tools/ffnx_edit_android.py)
        RadioGroup crtStyles = new RadioGroup(this);
        crtStyles.setPadding(dp(32), 0, 0, 0);
        String[][] styles = {
            { "0", "Classic", "Light scanlines and a stripe mask over the sharp picture" },
            { "1", "TV", "Soft beams on 240 lines and a shadow mask" },
            { "2", "Sharp monitor", "A studio monitor: crisp, dark scanlines and an aperture grille" },
            { "3", "Soft TV", "A blurrier home TV: wide beams and a gentle mask" },
        };
        int curStyle = prefs.getInt("crt_style", 0);
        for (String[] a : styles) {
            RadioButton rb = new RadioButton(this);
            rb.setId(View.generateViewId());
            rb.setText(a[1] + "\n" + a[2]);
            rb.setTextColor(TEXT);
            rb.setTextSize(15);
            final int v = Integer.parseInt(a[0]);
            rb.setOnClickListener(x -> prefs.edit().putInt("crt_style", v).apply());
            crtStyles.addView(rb);
            if (v == curStyle) rb.setChecked(true);
        }
        // #114 follow-up: curvature and vignette are switches of their own, for every style
        LinearLayout crtOpts = new LinearLayout(this);
        crtOpts.setOrientation(LinearLayout.VERTICAL);
        crtOpts.setPadding(dp(32), dp(4), 0, 0);
        crtOpts.addView(crtStyles);
        CheckBox curve = new CheckBox(this);
        curve.setText("Curvature\nA rounded tube: the picture bulges towards its corners");
        curve.setTextColor(TEXT);
        curve.setTextSize(15);
        curve.setChecked(crtCurvature(prefs));
        curve.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("crt_curvature", on).apply());
        crtOpts.addView(curve);
        CheckBox vignette = new CheckBox(this);
        vignette.setText("Vignette\nDarker edges and corners");
        vignette.setTextColor(TEXT);
        vignette.setTextSize(15);
        vignette.setChecked(crtVignette(prefs));
        vignette.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("crt_vignette", on).apply());
        crtOpts.addView(vignette);
        crtStyles.setPadding(0, 0, 0, 0);
        crtOpts.setVisibility(crt.isChecked() ? View.VISIBLE : View.GONE);
        crt.setOnCheckedChangeListener((b, on) -> {
            prefs.edit().putBoolean("crt_filter", on).apply();
            crtOpts.setVisibility(on ? View.VISIBLE : View.GONE);
        });
        col.addView(crtOpts);
        col.addView(space(16));
        slangSection(col);
        col.addView(space(16));
        frameGenSection(col);
        col.addView(space(16));
        ffnxSections(col);
        col.addView(heading("Screen"));
        CheckBox second = new CheckBox(this);
        second.setText("Use the second screen\nOn dual-screen devices such as the AYN Thor: party, enemy HP and the touch deck. Off: the second screen is free for other apps, such as a guide (tap the game screen to give the controller back to the game)");
        second.setTextColor(TEXT);
        second.setTextSize(16);
        second.setChecked(prefs.getBoolean("bottom_screen", true));
        second.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("bottom_screen", on).apply());
        col.addView(second);
        CheckBox deckBox = new CheckBox(this);
        deckBox.setText("Second screen buttons\nMenu, Save, Load, Speed, Slow, Battles and Battle+ along the bottom of the panels, "
                + "also where they are on the only screen. "
                + "Off: the panels fill the screen and the controller does everything");
        deckBox.setTextColor(TEXT);
        deckBox.setTextSize(16);
        deckBox.setChecked(prefs.getBoolean("bottom_buttons", true));
        deckBox.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("bottom_buttons", on).apply());
        col.addView(deckBox);
        col.addView(text("Second screen style", 16, TEXT));
        RadioGroup styleGroup = new RadioGroup(this);
        final String[] styleNames = { "DS view", "Panels" };
        final String[] styleNotes = { "one big thing at a time, drawn with the game's own menu art; the rest is behind More",
                                      "everything at once: tabs, the party, the touch buttons" };
        for (int k = 0; k < 2; k++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(View.generateViewId());
            android.text.SpannableString label = new android.text.SpannableString(styleNames[k] + "   " + styleNotes[k]);
            label.setSpan(new android.text.style.ForegroundColorSpan(DIM), styleNames[k].length(), label.length(), 0);
            label.setSpan(new android.text.style.RelativeSizeSpan(0.85f), styleNames[k].length(), label.length(), 0);
            rb.setText(label);
            rb.setTextColor(TEXT);
            rb.setTextSize(16);
            final boolean dsStyle = k == 0;
            rb.setOnClickListener(x -> prefs.edit().putBoolean("ds_view", dsStyle).apply());
            styleGroup.addView(rb);
            if (prefs.getBoolean("ds_view", true) == dsStyle) rb.setChecked(true);
        }
        col.addView(styleGroup);
        CheckBox dsFill = new CheckBox(this);   // #160
        dsFill.setText("Stretch the DS view to fill the second screen\nFor second screens of another shape than the AYN Thor's, such as 4:3: "
                + "no black bars, the picture a little wider or taller. The panels always fill it");
        dsFill.setTextColor(TEXT);
        dsFill.setTextSize(16);
        dsFill.setChecked(prefs.getBoolean("ds_fill", false));
        dsFill.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("ds_fill", on).apply());
        col.addView(dsFill);
        CheckBox dsBelow = new CheckBox(this);   // #145
        dsBelow.setText("DS view on one screen too\nIn the Portrait and Split layouts, the area below the game shows the DS view instead of the panels. "
                + "Side by side keeps the panels, except held upright");
        dsBelow.setTextColor(TEXT);
        dsBelow.setTextSize(16);
        dsBelow.setChecked(prefs.getBoolean("ds_view_below", false));
        dsBelow.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("ds_view_below", on).apply());
        col.addView(dsBelow);
        CheckBox artBox = new CheckBox(this);   // #79
        artBox.setText("Game pictures on the panels\nPortraits and the world map as the game itself shows them, with your mods' versions "
                + "(menu avatars, a labelled map...). Off: the original portraits and the panels' own map");
        artBox.setTextColor(TEXT);
        artBox.setTextSize(16);
        artBox.setChecked(prefs.getBoolean("game_art", false));
        artBox.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("game_art", on).apply());
        col.addView(artBox);
        CheckBox dimBox = new CheckBox(this);   // #141, FF9Recomp parity
        dimBox.setText("Dim the panels in cutscenes\nThe panels darken while a movie or a scene plays and you have no control, "
                + "and brighten when you have it again. Off: they stay lit");
        dimBox.setTextColor(TEXT);
        dimBox.setTextSize(16);
        dimBox.setChecked(prefs.getBoolean("panel_dim", true));
        dimBox.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("panel_dim", on).apply());
        col.addView(dimBox);
        CheckBox guideBox = new CheckBox(this);   // FF9Recomp #123
        guideBox.setText("Guide button\nThe book on the second screen, which opens a guide app (or offers to install it). "
                + "Off: no book, in the DS view and on the panels");
        guideBox.setTextColor(TEXT);
        guideBox.setTextSize(16);
        guideBox.setChecked(prefs.getBoolean("guide_button", true));
        guideBox.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("guide_button", on).apply());
        col.addView(guideBox);
        // #168: which guide app the book opens (GuideApp)
        col.addView(text("Guide app", 16, TEXT));
        RadioGroup gag = new RadioGroup(this);
        String gaCur = prefs.getString("guide_app", "");
        java.util.List<String[]> gaOpts = new java.util.ArrayList<>();   // key, name, note
        gaOpts.add(new String[] { "", "Automatic", "the one you have installed; Game Twin when you have both or neither" });
        gaOpts.add(new String[] { GuideApp.GAME_TWIN.key, GuideApp.GAME_TWIN.label, "free; Android 13 or newer" });
        gaOpts.add(new String[] { GuideApp.PIXEL_GUIDE.key, GuideApp.PIXEL_GUIDE.label, "the free edition holds one game at a time" });
        if (GuideApp.own(gaCur)) {   // #179: any installed app
            String n = GuideApp.name(this, gaCur);
            gaOpts.add(new String[] { gaCur, n != null ? n : gaCur, n != null ? "your own choice" : "not installed any more: works as Automatic" });
        }
        gaOpts.add(new String[] { null, "Another app…", "pick any app you have: a browser, a PDF or comic reader" });
        for (int k = 0; k < gaOpts.size(); k++) {
            final String choice = gaOpts.get(k)[0], name = gaOpts.get(k)[1];
            RadioButton rb = new RadioButton(this);
            rb.setId(View.generateViewId());
            android.text.SpannableString label = new android.text.SpannableString(name + "   " + gaOpts.get(k)[2]);
            label.setSpan(new android.text.style.ForegroundColorSpan(DIM), name.length(), label.length(), 0);
            label.setSpan(new android.text.style.RelativeSizeSpan(0.85f), name.length(), label.length(), 0);
            rb.setText(label);
            rb.setTextColor(TEXT);
            rb.setTextSize(16);
            rb.setOnClickListener(v -> {
                if (choice == null) pickGuideApp(); else prefs.edit().putString("guide_app", choice).apply();
            });
            gag.addView(rb);
            if (gaCur.equals(choice)) rb.setChecked(true);
        }
        col.addView(gag);
        CheckBox missBox = new CheckBox(this);   // 2.0, FF9Recomp parity
        missBox.setText("Missable warnings\nThe second screen lists what can only be found in the stretch of the story you're in, "
                + "before it's gone for good. Spoiler-free: only places you've reached, never why");
        missBox.setTextColor(TEXT);
        missBox.setTextSize(16);
        missBox.setChecked(prefs.getBoolean("missables", true));
        missBox.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("missables", on).apply());
        col.addView(missBox);
        // The battle menu (2.0.1 touch menu; 2.0.2 where): both screens, the second only, or the main only.
        // Two settings underneath: battle_menu (the touch menu on the second screen) and battle_menu_hide
        // (the game's own windows left off the main screen while the touch menu shows).
        col.addView(text("Battle menu", 16, TEXT));
        col.addView(text("Where you choose commands in battle. The touch menu shows the game's commands, spells, items and "
                + "targets as big buttons, with the enemies' HP and weaknesses; the buttons work the same everywhere", 14, DIM));
        RadioGroup bmg = new RadioGroup(this);
        final String[] bmNames = { "Second screen only", "Both screens", "Main screen only" };
        final String[] bmNotes = { "the touch menu; the game's own battle windows are left off the main screen",
                                   "the touch menu, and the game's own windows on the main screen",
                                   "the game's own battle windows, as in the original; the second screen shows the Auto panel" };
        int bmCur = !prefs.getBoolean("battle_menu", true) ? 2 : prefs.getBoolean("battle_menu_hide", true) ? 0 : 1;
        for (int k = 0; k < 3; k++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(View.generateViewId());
            android.text.SpannableString label = new android.text.SpannableString(bmNames[k] + "   " + bmNotes[k]);
            label.setSpan(new android.text.style.ForegroundColorSpan(DIM), bmNames[k].length(), label.length(), 0);
            label.setSpan(new android.text.style.RelativeSizeSpan(0.85f), bmNames[k].length(), label.length(), 0);
            rb.setText(label);
            rb.setTextColor(TEXT);
            rb.setTextSize(16);
            final int choice = k;
            rb.setOnClickListener(v -> prefs.edit().putBoolean("battle_menu", choice != 2).putBoolean("battle_menu_hide", choice == 0).apply());
            bmg.addView(rb);
            if (k == bmCur) rb.setChecked(true);
        }
        col.addView(bmg);
        CheckBox fullBox = new CheckBox(this);   // Reddit: stay in the view with all the buttons
        fullBox.setText("Always the full view\nBattles start with the party, tabs and touch buttons around the commands "
                + "(as after More), not the commands on their own");
        fullBox.setTextColor(TEXT);
        fullBox.setTextSize(16);
        fullBox.setChecked(prefs.getBoolean("battle_menu_full", false));
        fullBox.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("battle_menu_full", on).apply());
        col.addView(fullBox);
        CheckBox swapBox = new CheckBox(this);
        swapBox.setText("Swap screens\nThe game on the second screen and the panels on the main one. "
                + "For devices whose main screen is the small one, such as the Ayaneo Pocket DS");
        swapBox.setTextColor(TEXT);
        swapBox.setTextSize(16);
        swapBox.setChecked(prefs.getBoolean("swap_screens", false));
        swapBox.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("swap_screens", on).apply());
        col.addView(swapBox);
        CheckBox pipBox = new CheckBox(this);   // #106
        pipBox.setText("Picture-in-picture\nWhen you switch to another app (Home or Recents), the game keeps playing in a small "
                + "window on top instead of going to the background, where Android may close it when memory runs low. "
                + "Tap the window to bring the game back");
        pipBox.setTextColor(TEXT);
        pipBox.setTextSize(16);
        pipBox.setChecked(prefs.getBoolean("pip", false));
        pipBox.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("pip", on).apply());
        col.addView(pipBox);
        RadioGroup or = new RadioGroup(this);
        String[][] orientations = {
            { "0", "Landscape", "The game fills the screen" },
            { "1", "Portrait (phones)", "The game on top; below it the party, location and enemy HP, a touch deck "
                    + "(menu, save/load state, speed) and the on-screen controls" },
            { "2", "Split (foldables, tablets)", "Held either way: the game on top and the second screen's panels below it, "
                    + "with the on-screen controls at their sides when they show. Screens without room below the game "
                    + "(a foldable's cover screen) play in landscape" },
            { "3", "Side by side (wide screens)", "The game at the left and the second screen's panels (party, menu, save/load "
                    + "state, speed) at its right, on one screen. Best with the 4:3 picture, which leaves the most room; "
                    + "held upright it is like Split" },
        };
        int curLayout = prefs.getBoolean("side", false) ? 3 : prefs.getBoolean("split", false) ? 2 : prefs.getBoolean("portrait", false) ? 1 : 0;
        for (String[] o : orientations) {
            RadioButton rb = new RadioButton(this);
            rb.setId(View.generateViewId());
            rb.setText(o[1] + "\n" + o[2]);
            rb.setTextColor(TEXT);
            rb.setTextSize(16);
            final int v = Integer.parseInt(o[0]);
            rb.setOnClickListener(x -> prefs.edit().putBoolean("portrait", v == 1).putBoolean("split", v == 2).putBoolean("side", v == 3).apply());
            or.addView(rb);
            if (v == curLayout) rb.setChecked(true);
        }
        col.addView(or);
        CheckBox sideLeftBox = new CheckBox(this);
        sideLeftBox.setText("Side by side: panels on the left\nThe panels at the game's left instead of its right. "
                + "In the game, the button at the top of the panels hides them; the tab at the screen's edge brings them back");
        sideLeftBox.setTextColor(TEXT);
        sideLeftBox.setTextSize(16);
        sideLeftBox.setChecked(prefs.getBoolean("side_left", false));
        sideLeftBox.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("side_left", on).apply());
        col.addView(sideLeftBox);
        CheckBox panelBox = new CheckBox(this);   // #87
        panelBox.setText("Button for the panels (one screen)\nA small button over the game, in the Landscape layout, opens the second screen's "
                + "panels (party, map, items, save/load state, speed) and closes them again (or tap the game beside them). Drag it to move it. "
                + "A controller button can do it too: Controller > Open the panels with");
        panelBox.setTextColor(TEXT);
        panelBox.setTextSize(16);
        panelBox.setChecked(prefs.getBoolean("panel_button", false));
        panelBox.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("panel_button", on).apply());
        col.addView(panelBox);
        // Lock rotation (#73): a phone held flat can turn the game by itself
        TextView lockLabel = new TextView(this);
        lockLabel.setText("Lock rotation\nKeeps the game the way it is set here when the phone is turned or held flat. "
                + "Portrait applies to Portrait, Split and Side by side");
        lockLabel.setTextColor(TEXT);
        lockLabel.setTextSize(16);
        lockLabel.setPadding(0, Math.round(8 * getResources().getDisplayMetrics().density), 0, 0);
        col.addView(lockLabel);
        RadioGroup lockGroup = new RadioGroup(this);
        lockGroup.setOrientation(RadioGroup.HORIZONTAL);
        String[] locks = { "Off", "Landscape", "Portrait" };
        int curLock = prefs.getInt("rotation_lock", 0);
        for (int i = 0; i < locks.length; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(View.generateViewId());
            rb.setText(locks[i]);
            rb.setTextColor(TEXT);
            rb.setTextSize(16);
            final int v = i;
            rb.setOnClickListener(x -> prefs.edit().putInt("rotation_lock", v).apply());
            lockGroup.addView(rb);
            if (v == curLock) rb.setChecked(true);
        }
        col.addView(lockGroup);
        // GitHub #117: the launcher itself in portrait too (tablets held upright)
        TextView lrLabel = text("Launcher rotation", 16, TEXT);
        lrLabel.setPadding(0, Math.round(8 * getResources().getDisplayMetrics().density), 0, 0);
        col.addView(lrLabel);
        col.addView(text("Follow the device: this launcher turns with the device, in portrait as well (the menu goes "
                + "across the top). It follows Android's own rotation lock.", 13, DIM));
        RadioGroup lrGroup = new RadioGroup(this);
        lrGroup.setOrientation(RadioGroup.HORIZONTAL);
        String[] lrs = { "Landscape", "Follow the device" };
        boolean lrCur = prefs.getBoolean("launcher_rotate", false);
        for (int i = 0; i < lrs.length; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(View.generateViewId());
            rb.setText(lrs[i]);
            rb.setTextColor(TEXT);
            rb.setTextSize(16);
            final boolean v = i == 1;
            rb.setOnClickListener(x -> { prefs.edit().putBoolean("launcher_rotate", v).apply(); applyLauncherRotation(); });
            lrGroup.addView(rb);
            if (v == lrCur) rb.setChecked(true);
        }
        col.addView(lrGroup);
        col.addView(space(16));
        col.addView(heading("On-screen controls"));
        RadioGroup tc = new RadioGroup(this);
        String[][] touchModes = {
            { "0", "Automatic", "Shown on devices with one screen when no controller is connected; hidden as soon as one is used. If they are missing, tap the game" },
            { "1", "Always", "Shown over the game, also with a controller" },
            { "2", "Off", "Never shown" },
        };
        int curTc = prefs.getInt("touch_controls", 0);
        for (String[] t : touchModes) {
            RadioButton rb = new RadioButton(this);
            rb.setId(View.generateViewId());
            rb.setText(t[1] + "\n" + t[2]);
            rb.setTextColor(TEXT);
            rb.setTextSize(16);
            final int v = Integer.parseInt(t[0]);
            rb.setOnClickListener(x -> prefs.edit().putInt("touch_controls", v).apply());
            tc.addView(rb);
            if (v == curTc) rb.setChecked(true);
        }
        col.addView(tc);
        col.addView(button("Size and layout…", v -> startActivity(new Intent(this, TouchLayoutActivity.class))));
        col.addView(space(8));
        col.addView(button("Buttons shown…", v -> TouchLayoutActivity.buttonsShown(this, prefs, () -> { })));   // #88
        col.addView(choiceRow("D-pad style\nWhat the on-screen D-pad looks like. All of them press diagonals too",
                TouchControls.PAD_STYLES, new int[] { 0, 1, 2 }, "touch_dpad", 0));   // #147
        // GitHub #98: vibration on presses (on-screen buttons and the panels' buttons), and hiding
        // the on-screen controls after a while without a touch
        col.addView(choiceRow("Vibrate when pressed\nThe on-screen buttons and the panels' buttons. System follows "
                        + "Android's touch vibration setting, which many phones have off",
                new String[] { "System", "Always", "Off" }, new int[] { 0, 1, 2 }, "touch_haptic", 0));
        col.addView(choiceRow("Vibration strength\nHow hard a press vibrates",
                new String[] { "Light", "Medium", "Firm", "Strong" }, new int[] { 0, 1, 3, 2 }, "touch_haptic_strength", 1));   // Firm = 3 (#99, 2.0.6)
        col.addView(choiceRow("Hide them after\nWith no touch for that long the on-screen controls fade out (for "
                        + "movies or a clean screenshot); touch the screen to bring them back",
                new String[] { "Never", "3 s", "5 s", "10 s" }, new int[] { 0, 3, 5, 10 }, "touch_autohide", 0));
        col.addView(space(16));
        col.addView(heading("Controller"));
        CheckBox analog = new CheckBox(this);
        analog.setText("Analog stick\nTilt the left stick a little to walk, all the way to run. In battles the right stick turns "
                + "the camera and L2/R2 zoom it (FFNx's analogue controls)");
        analog.setTextColor(TEXT);
        analog.setTextSize(16);
        analog.setChecked(prefs.getBoolean("analog_controls", false));
        analog.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("analog_controls", on).apply());
        col.addView(analog);
        CheckBox run = new CheckBox(this);   // GitHub #72
        run.setText("Always run\nMoving runs on its own; hold the run button to walk instead. "
                + "With the analog stick, a slight tilt still walks");
        run.setTextColor(TEXT);
        run.setTextSize(16);
        run.setChecked(prefs.getBoolean("always_run", false));
        run.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("always_run", on).apply());
        col.addView(run);
        CheckBox fire = new CheckBox(this);   // GitHub #33
        fire.setText("Hold confirm to repeat in battles\nHolding the confirm button keeps picking, about five times a "
                + "second, like auto-fire. Outside battles it presses once, as in the original");
        fire.setTextColor(TEXT);
        fire.setTextSize(16);
        fire.setChecked(prefs.getBoolean("autofire", false));
        fire.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("autofire", on).apply());
        col.addView(fire);
        TextView keyLabel = new TextView(this);   // #87
        keyLabel.setText("Open the panels with\nOn one screen this button opens and closes the panels over the game (Landscape layout), or hides and "
                + "shows Side by side's. The game then does not get it; Start pauses battles and minigames");
        keyLabel.setTextColor(TEXT);
        keyLabel.setTextSize(16);
        keyLabel.setPadding(0, Math.round(8 * getResources().getDisplayMetrics().density), 0, 0);
        col.addView(keyLabel);
        RadioGroup keyGroup = new RadioGroup(this);
        keyGroup.setOrientation(RadioGroup.HORIZONTAL);
        String[] panelKeys = { "Off", "Start", "L3", "R3" };
        for (int i = 0; i < panelKeys.length; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(View.generateViewId());
            rb.setText(panelKeys[i]);
            rb.setTextColor(TEXT);
            rb.setTextSize(16);
            final int v = i;
            rb.setOnClickListener(x -> prefs.edit().putInt("panel_key", v).apply());
            keyGroup.addView(rb);
            if (v == prefs.getInt("panel_key", 0)) rb.setChecked(true);
        }
        col.addView(keyGroup);
        col.addView(text("What each button of a controller or keyboard does. Choosing one that is in use swaps the two.", 14, DIM));
        final LinearLayout maps = new LinearLayout(this);
        maps.setOrientation(LinearLayout.VERTICAL);
        fillButtonMap(maps);
        col.addView(maps);
        col.addView(space(10));
        col.addView(text("Hotkeys", 16, TEXT));   // #149
        col.addView(text("One button for each of these, without holding L3 first. Good for a handheld's extra buttons; "
                + "the game no longer gets a button used here.", 14, DIM));
        final LinearLayout keys = new LinearLayout(this);
        keys.setOrientation(LinearLayout.VERTICAL);
        fillHotkeys(keys);
        col.addView(keys);
        CheckBox hkNote = new CheckBox(this);   // #149: the speed badge already shows it
        hkNote.setText("Show a note when a hotkey is used");
        hkNote.setTextSize(16);
        hkNote.setTextColor(TEXT);
        hkNote.setChecked(prefs.getBoolean("hotkey_note", true));
        hkNote.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("hotkey_note", on).apply());
        col.addView(hkNote);
        col.addView(space(16));
        // Rumble (src/ffnx_port/rumble.cpp): FF7 has none of its own, so it follows the game
        RadioGroup rumbleGroup = new RadioGroup(this);
        String[][] rumbles = {
            { "0", "No rumble", "As the original: the game never vibrates" },
            { "1", "Light rumble", "Field quakes and explosions, and in battles every hit: the ones you land and the ones you take" },
            { "2", "Strong rumble", "The same, at full strength" },
        };
        int curRumble = prefs.getInt("rumble", 0);
        for (String[] t : rumbles) {
            RadioButton rb = new RadioButton(this);
            rb.setId(View.generateViewId());
            rb.setText(t[1] + "\n" + t[2]);
            rb.setTextColor(TEXT);
            rb.setTextSize(16);
            final int v = Integer.parseInt(t[0]);
            rb.setOnClickListener(x -> prefs.edit().putInt("rumble", v).apply());
            rumbleGroup.addView(rb);
            if (v == curRumble) rb.setChecked(true);
        }
        col.addView(rumbleGroup);
        col.addView(space(16));
        col.addView(heading("Start"));
        RadioGroup st = new RadioGroup(this);
        String[][] starts = {
            { "", "Normal", "Credits, title screen and opening movie, as the game plays them" },
            { "newgame", "Straight into a new game", "Skips the credits, picks New Game and skips the opening movie" },
            { "continue", "Continue straight away", "Skips the credits and loads the first save of the first save file" },
            { "resume", "Resume the current save-state slot", "Starts the game at the moment saved in the current slot (see Save states)" },
        };
        String curStart = prefs.getString("quickboot", "");
        for (String[] s : starts) {
            RadioButton rb = new RadioButton(this);
            rb.setId(View.generateViewId());
            rb.setText(s[1] + "\n" + s[2]);
            rb.setTextColor(TEXT);
            rb.setTextSize(16);
            final String v = s[0];
            rb.setOnClickListener(x -> prefs.edit().putString("quickboot", v).apply());
            st.addView(rb);
            if (v.equals(curStart)) rb.setChecked(true);
        }
        col.addView(st);
        col.addView(text("Any button stops the automatic start.", 14, DIM));
        col.addView(space(10));
        // GitHub #118: open the game itself, not this launcher
        CheckBox ql = new CheckBox(this);
        ql.setText("Quick Launch: opening FF7Recomp starts the game right away");
        ql.setTextSize(16);
        ql.setTextColor(TEXT);
        ql.setChecked(prefs.getBoolean("quick_launch", false));
        ql.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("quick_launch", on).apply());
        col.addView(ql);
        col.addView(text("From the next time you open the app. Hold Select+Start in the game and choose Leave to get "
                + "to this launcher; it doesn't start the game again until the app is opened anew.", 14, DIM));
        CheckBox ca = new CheckBox(this);   // GitHub #153
        // its explanation on its second line: the help line takes it from there (compactGroup)
        ca.setText("Close the app too when you leave a game started by Quick Launch or a home shortcut\n"
                + "Like a game of its own: leaving goes back to your home screen, not to this launcher.");
        ca.setTextSize(16);
        ca.setTextColor(TEXT);
        ca.setChecked(prefs.getBoolean("close_after_game", false));
        ca.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("close_after_game", on).apply());
        col.addView(ca);
        col.addView(space(16));
        col.addView(text("In game: press Start during a movie to skip it. Select+L1 / Select+R1 save and load the game's whole state, "
                + "Select+Left / Right change the slot. Hold Select+Start to leave the game.", 14, DIM));
        col.addView(space(16));
        col.addView(catalogSettings());
        col.addView(space(16));
        col.addView(modCacheSettings());
        return scroll(col);
    }

    /** The mod cache: the game extracts the files it uses from .iro mods there (src/mods/mods.cpp).
     *  files/modcache, or the app's internal folder when the files are on an SD card (#136). */
    private File modCache() { return Storage.modCacheDir(this); }

    /** A mod's folder in the mod cache, as mods.cpp names it: its file name in ASCII lower case. */
    static String cacheName(String file) {
        StringBuilder b = new StringBuilder(file.length());
        for (char c : file.toCharArray()) {
            if (c >= 'A' && c <= 'Z') c = (char) (c + 32);
            else if (c == '/' || c == '\\' || c == ':') c = '_';
            b.append(c);
        }
        String n = b.toString();
        return n.isEmpty() || n.equals(".") || n.equals("..") ? "_" : n;
    }

    /** Settings: the mod cache's size and a button that empties it (issue #51). */
    private View modCacheSettings() {
        LinearLayout col = column();
        col.addView(heading("Mod cache"));
        col.addView(text("The game unpacks the files it uses from .iro mods here, so they load fast the next time. "
                + "Folders of mods you remove are deleted when the game starts. Clearing it is safe: the files are unpacked again as the game needs them.", 14, DIM));
        TextView size = text("Size: counting…", 15, TEXT);
        col.addView(size);
        Runnable count = () -> new Thread(() -> {   // modCache(): the setting below can move it (#136)
            File dir = modCache();
            long n = dir.exists() ? Storage.size(dir) : 0;
            runOnUiThread(() -> size.setText("Size: " + ModDownloader.human(n)));
        }, "modcache-size").start();
        count.run();
        col.addView(space(8));
        col.addView(button("Clear the mod cache", v -> {
            if (TestControl.gamePid(this) > 0) { toastDialog("Close the game first: it is using the mod cache."); return; }
            ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setMessage("Clear the mod cache? Your mods stay installed. The first time you play afterwards, places may load a little slower while their files are unpacked again.")
                    .setPositiveButton("Clear", (x, w) -> {
                        size.setText("Size: clearing…");
                        new Thread(() -> {
                            ModDownloader.deleteTree(modCache());
                            runOnUiThread(count);
                        }, "modcache-clear").start();
                    })
                    .setNegativeButton("Cancel", null)
                    .show());
        }));
        // Issue #75: keep it small on phones low on storage
        col.addView(space(12));
        col.addView(text("Size limit", 16, TEXT));
        col.addView(text("While you play, the files used longest ago are deleted to stay under it.", 14, DIM));
        RadioGroup limits = new RadioGroup(this);
        int curLimit = prefs.getInt("modcache_limit_mb", 0);
        for (int mb : new int[] { 0, 500, 1024, 2048, 4096 }) {
            RadioButton rb = new RadioButton(this);
            rb.setId(View.generateViewId());
            rb.setText(mb == 0 ? "No limit" : mb < 1024 ? mb + " MB" : (mb / 1024) + " GB");
            rb.setTextColor(TEXT);
            rb.setTextSize(16);
            rb.setOnClickListener(x -> prefs.edit().putInt("modcache_limit_mb", mb).apply());
            limits.addView(rb);
            if (mb == curLimit) rb.setChecked(true);
        }
        col.addView(limits);
        CheckBox onClose = new CheckBox(this);
        onClose.setText("Clear it when the game closes\nEach time you leave the game, the mod cache is emptied. "
                + "Places load a little slower the first time in each session");
        onClose.setTextColor(TEXT);
        onClose.setTextSize(16);
        onClose.setChecked(prefs.getBoolean("modcache_clear_on_close", false));
        onClose.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("modcache_clear_on_close", on).apply());
        col.addView(onClose);
        CheckBox refresh = new CheckBox(this);   // #106
        refresh.setText("Clear it after updates\nAfter an app update the mod cache and the app's cache are emptied, "
                + "and a mod's unpacked files are deleted when the mod is updated or replaced");
        refresh.setTextColor(TEXT);
        refresh.setTextSize(16);
        refresh.setChecked(prefs.getBoolean("cache_refresh", true));
        refresh.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("cache_refresh", on).apply());
        col.addView(refresh);
        if (Storage.modCacheInternal(this) != null) {   // #136: the files are on an SD card or in a folder of their own
            CheckBox internal = new CheckBox(this);
            internal.setText("Keep it in internal storage\nYour game files are on an SD card or in a folder of their own. Places load "
                    + "much faster with the mod cache in the device's internal storage, which is much quicker to write. "
                    + "With no size limit chosen above it stays under " + (Storage.CACHE_INTERNAL_LIMIT_MB / 1024) + " GB there");
            internal.setTextColor(TEXT);
            internal.setTextSize(16);
            internal.setChecked(prefs.getBoolean(Storage.KEY_CACHE_INTERNAL, true));
            internal.setOnCheckedChangeListener((b, on) -> {
                prefs.edit().putBoolean(Storage.KEY_CACHE_INTERNAL, on).commit();
                count.run();
            });
            col.addView(internal);
        }
        return col;
    }

    /** Issue #106: caches made by an older app or from an older copy of a mod are not reused.
     *  After an app update the mod cache and the app's cache folder (unpacked mod files, menu
     *  sounds, guide and report files) are emptied; when a mod's file changes (updated from the
     *  catalog, replaced or added by hand) its own unpacked files are deleted. The pipeline cache
     *  is kept: its entries are keyed by the shaders' contents and checked by the driver, so a
     *  changed shader never reuses an old one. Runs at Play, before the game opens the cache. */
    private void refreshCaches() {
        if (TestControl.gamePid(this) > 0) return;
        placeModCache();
        if (!prefs.getBoolean("cache_refresh", true)) return;
        File cache = modCache(), stampsFile = new File(install.files, "modcache.stamps");
        long ver = 0;
        try { ver = appVersionCode(); } catch (Exception ignored) { }
        if (prefs.getLong("cache_app_version", -1) != ver) {
            long n = (cache.exists() ? Storage.size(cache) : 0);
            ModDownloader.deleteTree(cache);
            File[] kids = getCacheDir().listFiles();
            if (kids != null) for (File k : kids)
                if (!k.getName().equals("update")) { n += Storage.size(k); ModDownloader.deleteTree(k); }   // update: Updater's download
            prefs.edit().putLong("cache_app_version", ver).apply();
            android.util.Log.i("FF7Launcher", "app updated: caches cleared (" + ModDownloader.human(n) + ")");
        }
        java.util.Map<String, String> old = new java.util.HashMap<>();
        if (stampsFile.isFile()) {
            try {
                for (String line : new String(java.nio.file.Files.readAllBytes(stampsFile.toPath()), java.nio.charset.StandardCharsets.UTF_8).split("\n")) {
                    int t = line.indexOf('\t');
                    if (t > 0) old.put(line.substring(0, t), line.substring(t + 1));
                }
            } catch (Exception ignored) { }
        }
        StringBuilder now = new StringBuilder();
        File modFiles = new File(getCacheDir(), "modfiles");
        for (ModLibrary.Mod m : library.mods) {
            File f = new File(library.dir, m.file);
            if (!f.exists()) continue;
            String key = cacheName(m.file), st = ModLibrary.stamp(f), was = old.get(key);
            now.append(key).append('\t').append(st).append('\n');
            if (was != null && !was.equals(st)) {
                ModDownloader.deleteTree(new File(cache, key));
                ModDownloader.deleteTree(new File(modFiles, key));
                android.util.Log.i("FF7Launcher", "mod changed: " + m.file + ", its cached files cleared");
            } else if (was == null && stampsFile.isFile()) {
                ModDownloader.deleteTree(new File(cache, key));   // new here: nothing older under its name
                ModDownloader.deleteTree(new File(modFiles, key));
            }
        }
        try (java.io.OutputStream o = new java.io.FileOutputStream(stampsFile)) {
            o.write(now.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (Exception e) { android.util.Log.w("FF7Launcher", "modcache.stamps: " + e); }
    }

    /** #136: the mod cache's folder is made at Play, so the game (Storage.exportEnv in its process)
     *  picks the same one; a cache no longer used (the files moved, or the setting changed) is
     *  deleted in the background: on an SD card that takes a while. */
    private void placeModCache() {
        File cache = modCache();
        if (!cache.isDirectory() && !cache.mkdirs()) android.util.Log.w("FF7Launcher", "cannot create " + cache);
        File old = Storage.modCacheUnused(this);
        if (old == null) return;
        new Thread(() -> {
            long n = Storage.size(old);
            ModDownloader.deleteTree(old);
            android.util.Log.i("FF7Launcher", "unused mod cache " + old + " deleted (" + ModDownloader.human(n) + ")");
        }, "modcache-move").start();
    }

    private long appVersionCode() throws Exception {
        android.content.pm.PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
        return android.os.Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
    }

    private static long sPlayPressed = -15000;   // elapsedRealtime of the last Play
    private boolean front;                       // between onResume and onPause
    private int clearTries;
    private final Runnable clearModCacheLater = () -> { if (front) clearModCacheAfterGame(); };

    /** Issue #75: empties the mod cache after a game, when "Clear it when the game closes" is on.
     *  The flag is saved, so a launcher restarted while the game ran still clears it. */
    private void clearModCacheAfterGame() {
        if (!prefs.getBoolean("modcache_used", false)) return;
        // #131: a profile shortcut presses Play before the launcher's own first onResume, which took the
        // game about to start for one that had ended: the cache was cleared then, not when it closed.
        // And a game on its way out can still be listed for a moment: looked at again then.
        boolean starting = busy || android.os.SystemClock.elapsedRealtime() - sPlayPressed < 15000;
        if (starting || TestControl.gamePid(this) > 0) {
            ticker.removeCallbacks(clearModCacheLater);
            if (clearTries++ < 20) ticker.postDelayed(clearModCacheLater, 2000);
            return;
        }
        prefs.edit().putBoolean("modcache_used", false).apply();
        if (!prefs.getBoolean("modcache_clear_on_close", false) || install == null) return;
        File dir = modCache();
        new Thread(() -> {
            long n = dir.exists() ? Storage.size(dir) : 0;
            if (TestControl.gamePid(this) > 0) return;     // started again meanwhile
            ModDownloader.deleteTree(dir);
            android.util.Log.i("FF7Launcher", "mod cache cleared after the game (" + ModDownloader.human(n) + ")");
        }, "modcache-clear").start();
    }

    private static String fpsName(int mode) {
        switch (mode) {
            case 0: return "Original";
            case 1: return "Original, fixed";
            case 2: return "30 FPS battles";
            case 4: return "120 FPS (experimental)";
            case 5: return "60 FPS, battles at 30";
            default: return "60 FPS";
        }
    }

    private static String fpsDetail(int mode) {
        switch (mode) {
            case 0: return "As shipped";
            case 1: return "As shipped, smoother pacing";
            case 2: return "Battles at 30, the rest as shipped";
            case 4: return "Field at 120; world map and battles at 60";
            case 5: return "Everything at 60 but battles, for devices that slow down in battle";
            default: return "Everything at 60";
        }
    }

    private static final String GAMENATIVE_HINT = "Downloaded FF7 with GameNative? Its internal storage is private to "
            + "GameNative, so other apps cannot read it. Use GameNative's external storage (SD card) option, then pick "
            + "GameNative/Steam/steamapps/common/FINAL FANTASY VII on the card. Or copy the folder from a PC.";

    /** #127: Android's folder picker will not open Android/data, so a copy made there is found here. */
    private static final String APP_FOLDER_HINT = "Copying from a PC over USB? Put the \"FINAL FANTASY VII\" folder in "
            + "Android/data/com.ff7recomp/files/game: FF7Recomp finds it there by itself (Android does not let the "
            + "folder picker open Android/data, so don't pick it there).";

    private View gamePage() {
        LinearLayout col = column();
        buildBar = null;
        buildLine = null;
        jobLine = null;
        col.addView(heading("Your FINAL FANTASY VII"));
        // the Steam download or the import (JobService, GitHub #53): running, or stopped part way
        String pendingJob = JobService.pending(this);
        if (JobService.running != null) {
            col.addView(text(JobService.title(JobService.running) + ". It goes on with the launcher in the background; "
                    + "if the game needs building for this device, that starts right after.", 15, TEXT));
            col.addView(space(10));
            jobLine = text(JobService.status, 15, ACCENT);
            col.addView(jobLine);
            col.addView(space(14));
            col.addView(button("Pause", v -> { JobService.pause(); if (jobLine != null) jobLine.setText("Pausing…"); }));
            col.addView(space(14));
            col.addView(text("Game files: " + install.game.getAbsolutePath(), 12, DIM));
            return scroll(col);
        }
        if (pendingJob != null && !GameBuild.running) {
            String why = JobService.paused ? "Paused." : JobService.status != null && JobService.status.startsWith("Stopped")
                    ? JobService.status : "It was interrupted before it finished.";
            col.addView(text(JobService.title(pendingJob) + ": " + why
                    + (why.contains("Continue") ? "" : " Continue goes on where it stopped; nothing done so far is lost."), 15, TEXT));
            col.addView(space(14));
            ViewGroup b = buttonRow();
            b.addView(button("Continue", v -> { askNotifications(); if (JobService.resume(this)) refresh(); }));
            b.addView(button("Cancel", v -> { JobService.forget(this); refresh(); }));
            col.addView(b);
            col.addView(space(14));
        }
        if (!install.hasGame()) {
            col.addView(text("FF7Recomp needs your copy of FINAL FANTASY VII from Steam. Download it here with your "
                    + "Steam account (about 3.3 GB), or pick the game's folder if you already have it on this device "
                    + "(the folder that holds \"ff7\"). FF7Recomp then turns the game into a native Android app "
                    + "on this device.", 15, TEXT));
            col.addView(space(14));
            String copied = install.copiedIntoAppFolder();
            if (copied != null) {
                col.addView(text("Game files were found in FF7Recomp's own folder ("
                        + android.net.Uri.parse(copied).getPath() + ").", 15, ACCENT));
                col.addView(space(8));
                col.addView(button("Use the copied game files", v -> startJob(JobService.IMPORT, copied)));
                col.addView(space(14));
            }
            col.addView(button(install.steamDownloading().exists() ? "Go on downloading from Steam" : "Download from Steam…",
                    v -> steamDownload()));
            col.addView(text("Sign in once with the Steam app on your phone (a QR code), or with your password and a Steam Guard code. "
                    + "It goes on with the launcher in the background, with Pause; if it stops, it goes on "
                    + "where it was.", 13, DIM));
            col.addView(space(14));
            col.addView(button("Find my FF7 folder…", v -> pick(PICK_GAME)));
            col.addView(space(8));
            col.addView(text(APP_FOLDER_HINT, 13, DIM));
            col.addView(space(8));
            col.addView(text(GAMENATIVE_HINT, 13, DIM));
            col.addView(space(8));
            col.addView(text(Reports.RECOMMENDED, 13, DIM));
        } else if (GameBuild.running) {
            col.addView(text("Building the game for this device. This happens once: about 8 minutes on an AYN "
                    + "Thor, longer on slower phones (the bar can stay at 4% for several minutes while the "
                    + "game's code is read). You can leave the launcher; it keeps going in the background. "
                    + "If it is paused or stopped, Continue building goes on where it was.", 15, TEXT));
            col.addView(space(14));
            buildLine = text(GameBuild.stage + " · " + GameBuild.percent + "%", 15, ACCENT);
            col.addView(buildLine);
            col.addView(space(6));
            buildBar = new android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
            buildBar.setMax(100);
            buildBar.setIndeterminate(GameBuild.percent <= 0);
            buildBar.setProgress(GameBuild.percent);
            buildBar.setProgressTintList(android.content.res.ColorStateList.valueOf(ACCENT));
            col.addView(buildBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(10)));
            col.addView(space(14));
            // GitHub #53: stop for now, keeping what is done
            col.addView(button("Pause", v -> {
                BuildService.pause();
                if (buildLine != null) buildLine.setText("Pausing…");
            }));
        } else if (GameBuild.error == null && build.resumable()) {
            // paused, or stopped by the system or a restart (#53): the work done so far is kept
            col.addView(text((GameBuild.paused
                    ? "Building is paused at " + GameBuild.percent + "%. Continue building goes on where it stopped."
                    : "The last build was interrupted before it finished. Continue building goes on where it "
                      + "stopped; nothing done so far is lost.")
                    + (build.built() ? " Until then, Play starts the game built before." : ""), 15, TEXT));
            col.addView(space(14));
            col.addView(button("Continue building", v -> startBuild()));
            col.addView(space(8));
            col.addView(button("Import again from another folder…", v -> pick(PICK_GAME)));
        } else if (build.built()) {
            col.addView(text("Ready. The game is built for this device: press Play.", 15, TEXT));
            col.addView(space(14));
            col.addView(button("Import again from another folder…", v -> pick(PICK_GAME)));
            col.addView(space(8));
            col.addView(button("Build again", v -> { new File(build.work, "stamp").delete(); startBuild(); }));
        } else {
            col.addView(text(GameBuild.error != null
                    ? "The last build stopped: " + GameBuild.error
                    + (build.resumable() ? "\nTry again goes on where it stopped." : "")
                    : build.relinkOnly()
                    ? "The app was updated: link the game with the new engine (a few seconds)."
                    : "Your game files are here. One more step: build the game for this device (once: about 8 "
                      + "minutes on an AYN Thor).", 15, GameBuild.error != null ? DIM : TEXT));
            col.addView(space(14));
            col.addView(button(GameBuild.error != null ? "Try again" : build.relinkOnly() ? "Update the game" : "Build for this device",
                    v -> startBuild()));
            col.addView(space(8));
            col.addView(button("Import again from another folder…", v -> pick(PICK_GAME)));
        }
        if (install.hasGame() && !GameBuild.running) {
            col.addView(space(8));
            col.addView(button("Repair from Steam", v -> steamDownload()));
            col.addView(text("Checks every game file against Steam's copy and downloads only the missing or damaged ones.", 13, DIM));
        }
        if (install.hasGame() && !GameBuild.running) {
            col.addView(space(14));
            android.widget.CheckBox q = new android.widget.CheckBox(this);
            q.setText("Quiet build: about 14 minutes instead of 8, about 12 °C cooler");
            q.setChecked(prefs.getBoolean("quiet_build", false));
            q.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("quiet_build", on).apply());
            col.addView(q);
        }
        col.addView(space(14));
        col.addView(text("Game files: " + install.game.getAbsolutePath() + "\nBuild log: "
                + build.log.getAbsolutePath(), 12, DIM));
        return scroll(col);
    }

    private void startBuild() {
        if (GameBuild.running || !install.hasGame()) return;
        GameBuild.quiet = prefs.getBoolean("quiet_build", false);
        askNotifications();
        BuildService.start(this);
        show("game");
    }

    /** Background work shows its progress, Pause and Continue in a notification (API 33+ asks). */
    private void askNotifications() {
        if (android.os.Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[] { android.Manifest.permission.POST_NOTIFICATIONS }, 9);
    }

    /** The Steam download or the import, in JobService (GitHub #53: goes on in the background). */
    private void startJob(String kind, String arg) {
        if (busy || JobService.running != null || GameBuild.running) return;
        askNotifications();
        if (!JobService.start(this, kind, arg)) return;
        show("game");
    }

    // ------------------------------------------------------------------- actions
    /** Settings > Display: frame generation with the player's own Lossless Scaling (FF8Recomp #8). */
    // ---- #114: RetroArch shader presets (SlangShaders, src/ffnx_port/slang.cpp) ----

    private String slangPreset() { return prefs.getString("slang_preset", ""); }

    private void slangSection(LinearLayout col) {
        col.addView(heading("RetroArch shaders"));
        col.addView(text("Any RetroArch shader preset (.slangp): CRT-Royale, Guest's CRT shaders, handheld LCDs, upscalers and more, "
                + "with their own settings. It takes the place of the CRT filter above on the main screen.", 14, DIM));
        String cur = slangPreset();
        boolean have = !cur.isEmpty() && new File(SlangShaders.root(install.files), cur).isFile();
        col.addView(text("Shader: " + (have ? SlangShaders.label(cur) : "none"), 16, TEXT));
        String[] st = SlangShaders.lastStatus(install.files);
        if (have && st != null && !"on".equals(st[0]))
            col.addView(text("Last time it did not run (" + st[0] + (st[2].isEmpty() ? "" : ": " + st[2]) + "). The game used its own picture instead.", 14, DIM));
        boolean pack = SlangShaders.havePack(install.files);
        col.addView(button(pack || !SlangShaders.presets(install.files).isEmpty() ? "Choose a shader…" : "Download RetroArch shaders (about 40 MB)",
            v -> { if (pack || !SlangShaders.presets(install.files).isEmpty()) slangChooser(); else slangDownload(); }));
        if (have) col.addView(small("Shader settings…", v -> slangParams(cur)));
        if (have) col.addView(small("Turn the shader off", v -> { prefs.edit().putString("slang_preset", "").apply(); show("settings"); }));
        if (pack) col.addView(small("Download RetroArch shaders again", v -> slangDownload()));
        col.addView(text("Your own presets work too: copy their folder into Android/data/com.ff7recomp/files/shaders.", 13, DIM));
    }

    private void slangDownload() {
        if (busy) return;
        background(() -> {
            progress("Downloading RetroArch shaders");
            String err = SlangShaders.download(install.files, this::progress);
            runOnUiThread(() -> show("settings"));
            return err != null ? "Not downloaded: " + err : "RetroArch shaders downloaded. Choose one with Choose a shader.";
        });
    }

    private void slangChooser() {
        final java.util.List<String> all = SlangShaders.presets(install.files);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(8), dp(16), 0);
        android.widget.EditText search = new android.widget.EditText(this);
        search.setHint("Search (crt, royale, guest, lcd...)");
        search.setSingleLine(true);
        box.addView(search);
        final java.util.List<String> shown = new java.util.ArrayList<>(all);
        final android.widget.ArrayAdapter<String> ad = new android.widget.ArrayAdapter<>(this, android.R.layout.simple_list_item_1);
        Runnable fill = () -> {
            String q = search.getText().toString().trim().toLowerCase(java.util.Locale.ROOT);
            shown.clear();
            ad.clear();
            // every word typed must be in the shown name ("crt royale", "crt / crt-royale")
            String[] words = q.isEmpty() ? new String[0] : q.split("[\\s/]+");
            for (String p : all) {
                String l = SlangShaders.label(p);
                String ll = l.toLowerCase(java.util.Locale.ROOT);
                boolean ok = true;
                for (String w : words) if (!w.isEmpty() && !ll.contains(w)) { ok = false; break; }
                if (ok) { shown.add(p); ad.add(l); }
            }
        };
        fill.run();
        android.widget.ListView list = new android.widget.ListView(this);
        list.setAdapter(ad);
        box.addView(list, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(360)));
        search.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence c, int a, int b, int d) {}
            public void onTextChanged(CharSequence c, int a, int b, int d) {}
            public void afterTextChanged(android.text.Editable e) { fill.run(); }
        });
        final AlertDialog[] dlg = new AlertDialog[1];
        list.setOnItemClickListener((parent, view, pos, id) -> {
            if (pos < 0 || pos >= shown.size()) return;
            prefs.edit().putString("slang_preset", shown.get(pos)).apply();
            if (dlg[0] != null) dlg[0].dismiss();
            show("settings");
        });
        dlg[0] = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Choose a shader (" + all.size() + ")")
            .setView(box)
            .setNegativeButton("Cancel", null)
            .show();
        ff(dlg[0]);
    }

    private void slangParams(String preset) {
        final java.util.List<SlangShaders.Param> ps = SlangShaders.params(new File(SlangShaders.root(install.files), preset));
        final java.util.Map<String, Float> changed = SlangShaders.decode(prefs.getString("slang_params:" + preset, ""));
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(8), dp(16), dp(8));
        if (ps.isEmpty()) box.addView(text("This shader has no settings.", 15, TEXT));
        for (SlangShaders.Param p : ps) {
            final float step = p.step > 0 ? p.step : (p.max - p.min) / 100f;
            final int steps = step > 0 ? Math.max(1, Math.round((p.max - p.min) / step)) : 1;
            Float v0 = changed.get(p.name);
            final float start = v0 != null ? v0 : p.initial;
            final TextView label = text("", 14, TEXT);
            final java.util.function.Consumer<Float> show = v -> label.setText((p.desc.isEmpty() ? p.name : p.desc) + ": " + fmt(v));
            show.accept(start);
            box.addView(label);
            android.widget.SeekBar bar = new android.widget.SeekBar(this);
            bar.setMax(steps);
            bar.setProgress(Math.round((start - p.min) / (step > 0 ? step : 1)));
            bar.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
                public void onProgressChanged(android.widget.SeekBar b, int x, boolean user) {
                    if (!user) return;
                    float v = Math.min(p.max, p.min + x * step);
                    if (Math.abs(v - p.initial) < step / 2) changed.remove(p.name); else changed.put(p.name, v);
                    show.accept(v);
                }
                public void onStartTrackingTouch(android.widget.SeekBar b) {}
                public void onStopTrackingTouch(android.widget.SeekBar b) {}
            });
            box.addView(bar);
        }
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.addView(box);
        ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(SlangShaders.label(preset))
            .setView(sv)
            .setPositiveButton("Save", (d, w) -> prefs.edit().putString("slang_params:" + preset, SlangShaders.encode(changed)).apply())
            .setNeutralButton("Defaults", (d, w) -> prefs.edit().remove("slang_params:" + preset).apply())
            .setNegativeButton("Cancel", null)
            .show());
    }

    private static String fmt(float v) {
        if (v == Math.rint(v)) return String.valueOf((int) v);
        return String.format(java.util.Locale.ROOT, "%.3f", v).replaceAll("0+$", "");
    }

    private void frameGenSection(LinearLayout col) {
        col.addView(heading("Frame generation"));
        boolean have = FrameGen.dll(install.files).isFile();
        CheckBox on = new CheckBox(this);
        on.setText("Frame generation (Lossless Scaling)\nShows up to 60 frames a second by making frames between the game's own, "
                + "which keeps its normal speed. Needs Lossless Scaling (bought on Steam) and Vulkan 1.3. It adds a little "
                + "delay and uses more battery; fast scenes can look smeared");
        on.setTextColor(have ? TEXT : DIM);
        on.setTextSize(16);
        on.setEnabled(have);
        on.setChecked(have && prefs.getBoolean("framegen", false));
        on.setOnCheckedChangeListener((b, x) -> prefs.edit().putBoolean("framegen", x).apply());
        col.addView(on);
        if (have && prefs.getInt("renderer", 0) == 1) col.addView(text("It works with the Vulkan renderer only: choose Vulkan above.", 14, DIM));
        if (have && !FrameGen.useful(prefs.getInt("fps", 3))) col.addView(text("Frame rate is set to " + fpsName(prefs.getInt("fps", 3))
                + ": there is nothing to make. Choose a lower frame rate above to use it.", 14, DIM));
        if (!have) col.addView(text("FF7Recomp does not include it: it uses Lossless.dll (7 MB) from your own copy, "
                + "downloaded from your Steam account or chosen here.", 14, DIM));
        if (steam().signedIn()) col.addView(button(have ? "Get Lossless.dll from Steam again" : "Get Lossless.dll from your Steam", v -> background(() -> {
            String err = FrameGen.fromSteam(steam(), install.files, this::progress, FrameGen.BRANCHES);
            if (err != null) return "Not added: " + err;
            return frameGenAdded();
        })));
        else col.addView(button("Sign in to Steam to get Lossless.dll…", v -> steamSignIn()));
        col.addView(small("Choose a Lossless.dll on this device…", v -> pick(PICK_LOSSLESS)));
    }

    private String frameGenAdded() {
        prefs.edit().putBoolean("framegen", true).apply();
        runOnUiThread(() -> show("settings"));
        return "Lossless.dll added. Frame generation is on.";
    }

    private void pick(int what) {
        if (busy) return;
        Intent i;
        if (what == PICK_LOSSLESS) {
            i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
        } else if (what == PICK_IRO || what == PICK_PSX) {
            i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        } else {
            i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        }
        startActivityForResult(i, what);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null) return;
        if (req == PICK_STORAGE) { pickedStorageFolder(data.getData()); return; }
        if (req == PICK_MODS_FOLDER) { pickedModsFolder(data.getData()); return; }
        if (req == PICK_SHORTCUT_ICON) { pinShortcut(shortcutProfile, data.getData()); return; }
        if (req == PICK_GAME) {
            // JobService (#53): the import goes on in the background, and Continue after a stop
            // needs the folder again, so the permission is kept until the import ends
            try { getContentResolver().takePersistableUriPermission(data.getData(), Intent.FLAG_GRANT_READ_URI_PERMISSION); }
            catch (Exception e) { android.util.Log.w("FF7Jobs", "folder permission not kept: " + e); }
            startJob(JobService.IMPORT, data.getData().toString());
            return;
        }
        background(() -> {
            if (req == PICK_LOSSLESS) {
                try (java.io.InputStream in = getContentResolver().openInputStream(data.getData())) {
                    if (in == null) return "Not added: the file cannot be read";
                    String err = FrameGen.install(in, install.files);
                    return err != null ? "Not added: " + err : frameGenAdded();
                }
            }
            if (req == PICK_PSX) return importPsx(data);
            if (req == PICK_IRO) {
                // .iro, .zip or .7z: Nexus Mods and other sites' downloads (unpacked like Get mods')
                java.util.List<Uri> picked = new java.util.ArrayList<>();
                if (data.getClipData() != null)
                    for (int k = 0; k < data.getClipData().getItemCount(); k++) picked.add(data.getClipData().getItemAt(k).getUri());
                else if (data.getData() != null) picked.add(data.getData());
                File inbox = new File(Storage.modsRoot(this), "downloads");
                inbox.mkdirs();
                java.util.List<String> added = new java.util.ArrayList<>(), failed = new java.util.ArrayList<>();
                for (int k = 0; k < picked.size(); k++) {
                    String tag = picked.size() > 1 ? " " + (k + 1) + " of " + picked.size() : "";
                    progress("Copying mod" + tag);
                    File copy = null;
                    try {
                        copy = install.importFile(picked.get(k), inbox);
                        final String name = copy.getName();
                        progress("Adding " + name);
                        added.add(downloader.installLocal(copy, (what, done, total) ->
                                progress("Unpacking " + name + (total > 0 ? " " + (done * 100 / total) + "%" : ""))));
                    } catch (java.io.IOException e) {
                        if (copy != null) copy.delete();
                        failed.add((copy != null ? copy.getName() : "a file") + ": " + e.getMessage());
                    }
                }
                StringBuilder msg = new StringBuilder();
                if (!added.isEmpty()) msg.append("Added: ").append(String.join(", ", added)).append(". Enable them in the list.");
                if (!failed.isEmpty()) msg.append(msg.length() > 0 ? "\n\n" : "").append("Not added:\n").append(String.join("\n", failed));
                return msg.length() > 0 ? msg.toString() : "No file was picked.";
            }
            File f = install.importFolder(data.getData(), library.dir, this::progress);
            return "Mod folder " + f.getName() + " added. Enable it in the list.";
        });
    }

    // ------------------------------------------------------------------- Steam achievements
    private SteamLink steam;
    /** Play synced the saves with Steam Cloud: sync again when the launcher is back and the game has closed. */
    private boolean cloudAfterGame;

    private SteamLink steam() {
        if (steam == null) steam = new SteamLink(this);
        return steam;
    }

    /** Settings > Second screen > Guide app > Another app (#179): any installed app. */
    private void pickGuideApp() {
        java.util.List<String[]> apps = GuideApp.installed(this);
        String[] names = new String[apps.size()];
        String cur = prefs.getString("guide_app", "");
        int at = -1;
        for (int i = 0; i < names.length; i++) {
            names[i] = apps.get(i)[0];
            if (apps.get(i)[1].equals(cur)) at = i;
        }
        AlertDialog d = ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("The book opens")
                .setSingleChoiceItems(names, at, (x, w) -> {
                    prefs.edit().putString("guide_app", apps.get(w)[1]).apply();
                    x.dismiss();
                })
                .setNegativeButton("Cancel", null)
                .show());
        d.setOnDismissListener(x -> refresh());   // cancelled too: the mark goes back to the setting
    }

    private void steamSection(LinearLayout col) {
        SteamLink s = steam();
        if (!s.signedIn()) {
            col.addView(text("Earn FINAL FANTASY VII's Steam achievements here, on your Steam account (the Steam "
                    + "release you built the game from). Sign in once by scanning a QR code with the Steam app on your "
                    + "phone, or with your password and a Steam Guard code. Unlocks made offline are sent the next "
                    + "time you are online.", 14, DIM));
            col.addView(space(10));
            col.addView(button("Sign in with the Steam app…", v -> steamSignIn()));
            col.addView(space(8));
            col.addView(button("Sign in with a password…", v -> steamPasswordSignIn(null)));
            return;
        }
        int[] c = s.counts();
        col.addView(text("Signed in as " + s.account() + (c != null ? "  ·  " + c[0] + " of " + c[1] + " unlocked on Steam" : ""), 16, ACCENT));
        int w = s.waiting();
        if (w > 0) col.addView(text(w + " unlock(s) waiting to be sent to Steam", 13, DIM));
        if (c == null) col.addView(text("Your achievements have not been read from Steam yet: press Sync achievements while online.", 13, DIM));
        col.addView(space(8));
        ViewGroup r = buttonRow();
        r.addView(small("Sync achievements", v -> background(() -> {
            progress("Talking to Steam");
            java.util.List<String> got = steam().sync();
            return got.isEmpty() ? "Steam achievements are up to date." : "Sent to Steam: " + String.join(", ", got);
        })));
        r.addView(small("Sign out", v -> ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setMessage("Sign out of Steam? Steam achievements and cloud saves stop until you sign in again.")
                .setPositiveButton("Sign out", (d, x) -> { steam().signOut(); refresh(); })
                .setNegativeButton("Cancel", null)
                .show())));
        col.addView(r);

        col.addView(space(16));
        col.addView(heading("Steam play time"));
        CheckBox pt = new CheckBox(this);   // #178
        pt.setText("Count my play time on Steam" + "\n" + "While you play here, Steam sees your account playing FINAL FANTASY VII: "
                + "the time is added to the game's hours and friends can see you in it. It needs to be online, and it stops when "
                + "you play a game on another device with this account.");
        pt.setChecked(prefs.getBoolean("steam_playtime", false));
        pt.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("steam_playtime", on).apply());
        col.addView(pt);

        col.addView(space(16));
        col.addView(heading("Steam Cloud saves"));
        CheckBox cs = new CheckBox(this);
        cs.setText("Sync my saves with Steam Cloud" + "\n" + "Your save files go to FINAL FANTASY VII's Steam Cloud before "
                + "and after you play, so you pick up where you left off on another device signed in to this Steam "
                + "account. A save about to be replaced is backed up first.");
        cs.setChecked(prefs.getBoolean("cloud_saves", false));
        cs.setOnCheckedChangeListener((b, on) -> {
            prefs.edit().putBoolean("cloud_saves", on).apply();
            if (on) background(() -> {
                progress("Syncing saves with Steam Cloud");
                String m = syncCloudSaves();
                return m != null ? m : "Last sync " + prefs.getString("cloud_last", "");
            });
            else refresh();
        });
        col.addView(cs);
        // where: the PC game's own saves (the same files: SteamFiles.PC_FOLDER) or FF7Recomp's folder
        RadioGroup where = new RadioGroup(this);
        String[][] whereOpts = {
            { "With the PC game too", "Save 1 to Save 10 are the same files as the PC version's (FINAL FANTASY VII on Steam)" },
            { "Android devices only", "Kept in their own FF7Recomp folder in Steam Cloud; the PC game's saves are left alone" } };
        boolean withPc = prefs.getBoolean("cloud_with_pc", true);
        for (int k = 0; k < 2; k++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(View.generateViewId());
            android.text.SpannableString label = new android.text.SpannableString(whereOpts[k][0] + "   " + whereOpts[k][1]);
            int at = whereOpts[k][0].length();
            label.setSpan(new android.text.style.ForegroundColorSpan(DIM), at, label.length(), 0);
            label.setSpan(new android.text.style.RelativeSizeSpan(0.85f), at, label.length(), 0);
            rb.setText(label);
            rb.setTextColor(TEXT);
            rb.setTextSize(16);
            final boolean pc = k == 0;
            rb.setOnClickListener(v -> {
                if (pc == prefs.getBoolean("cloud_with_pc", true)) return;
                prefs.edit().putBoolean("cloud_with_pc", pc).remove("cloud_last").apply();
                if (prefs.getBoolean("cloud_saves", false)) background(() -> {
                    progress("Syncing saves with Steam Cloud");
                    String m = syncCloudSaves();
                    return m != null ? m : "Last sync " + prefs.getString("cloud_last", "");
                });
                else refresh();
            });
            where.addView(rb);
            if (pc == withPc) rb.setChecked(true);
        }
        col.addView(where);
        col.addView(text("With the PC game: a save changed on only one side goes to the other. The first time, a save file "
                + "that differs on both sides keeps the newer one, and the other copy is backed up in "
                + new File(install.files, "steam/cloud-backup").getAbsolutePath() + ". The PC picks the saves up the next time FINAL "
                + "FANTASY VII starts there (with Steam Cloud on).", 13, DIM));
        if (prefs.getBoolean("cloud_saves", false)) {
            String last = prefs.getString("cloud_last", null);
            if (last != null) col.addView(text("Last sync " + last, 13, DIM));
            col.addView(space(6));
            col.addView(small("Sync saves now", v -> background(() -> {
                progress("Syncing saves with Steam Cloud");
                String m = syncCloudSaves();
                return m != null ? m : "Last sync " + prefs.getString("cloud_last", "");
            })));
        }
    }

    /** Download (or repair) the game from Steam: GameInstall.downloadFromSteam. */
    private void steamDownload() {
        if (busy) return;
        if (!steam().signedIn()) { steamSignIn(this::steamDownload); return; }
        startJob(JobService.STEAM, null);
    }

    /** Cloud saves (the Steam page): before Play and after the game. */
    private boolean cloudSaves() { return steam().signedIn() && prefs.getBoolean("cloud_saves", false); }

    /** Syncs the saves with Steam Cloud; returns what changed (for a message) or null when nothing did. */
    private String syncCloudSaves() {
        try {
            SteamFiles.SyncResult r = new SteamFiles(steam()).syncSaves(new File(install.game, "save"), prefs.getBoolean("cloud_with_pc", true));
            prefs.edit().putString("cloud_last", new java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale.getDefault())
                    .format(new java.util.Date()) + ": " + r).apply();
            return r.up.isEmpty() && r.down.isEmpty() ? null : r.toString();
        } catch (Exception e) {
            android.util.Log.w("FF7SteamFiles", "cloud saves: " + SteamLink.message(e));
            prefs.edit().putString("cloud_last", "not synced: " + SteamLink.message(e)).apply();
            return null;
        }
    }

    private void steamSignIn() { steamSignIn(null); }

    /** then: runs after a successful sign-in (instead of the "signed in" message). */
    private void steamSignIn(Runnable then) {
        LinearLayout box = column();
        box.setPadding(dp(16), dp(12), dp(16), dp(4));
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView how = text("On your phone: open the Steam app, tap the Steam Guard shield, then \"Scan a QR code\", "
                + "and approve the sign-in.", 15, TEXT);
        box.addView(how);
        ImageView qr = new ImageView(this);
        qr.setBackgroundColor(Color.WHITE);
        // The dialog's title, text, status line and Cancel button take about 220 dp. On a short
        // landscape screen (a 1080p handheld is 360-450 dp tall) a fixed 260 dp code pushed the
        // bottom of the code off the dialog (#19), so the code shrinks to fit the screen's height.
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        int size = Math.max(dp(150), Math.min(dp(260), Math.min(dm.widthPixels, dm.heightPixels) - dp(220)));
        box.addView(qr, new LinearLayout.LayoutParams(size, size));
        TextView st = text("Connecting to Steam…", 13, DIM);
        box.addView(st);
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);   // never cut off
        scroll.addView(box);
        final java.util.concurrent.Future<?>[] cancel = new java.util.concurrent.Future<?>[1];
        final boolean[] open = { true };
        AlertDialog dlg = ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Sign in to Steam")
                .setView(scroll)
                .setNegativeButton("Cancel", null)
                .setNeutralButton("Use a password", (d, w) -> steamPasswordSignIn(then))
                .show());
        dlg.setOnDismissListener(d -> {
            open[0] = false;
            if (cancel[0] != null) cancel[0].cancel(true);
        });
        new Thread(() -> steam().signInQr(new SteamLink.QrListener() {
            @Override public void qr(String url) {
                android.graphics.Bitmap bm = qrBitmap(url, size);
                runOnUiThread(() -> { qr.setImageBitmap(bm); st.setText("Waiting for the Steam app…"); });
            }
            @Override public void done(String error) {
                runOnUiThread(() -> {
                    if (open[0]) dlg.dismiss();
                    steamSignInDone(error, then);
                });
            }
        }, cancel), "steam-sign-in").start();
    }

    private void steamSignInDone(String error, Runnable then) {
        refresh();
        if (error == null && then != null) {
            then.run();
        } else if (error == null) {
            int[] c = steam().counts();
            toastDialog("Signed in to Steam as " + steam().account() + "."
                    + (c != null ? " " + c[0] + " of " + c[1] + " FINAL FANTASY VII achievements unlocked." : ""));
        } else if (then != null && error.startsWith("signed in") && steam().signedIn()) {
            then.run();   // signed in; only the achievements could not be read yet
        } else if (!error.equals("cancelled")) {
            toastDialog(error.startsWith("signed in") ? "S" + error.substring(1) : "Not signed in: " + error);
        }
    }

    /** GitHub #162: the account name, the password and a Steam Guard code, for players whose codes come
     *  from a password manager (or by email) instead of the Steam app. */
    private void steamPasswordSignIn(Runnable then) {
        LinearLayout f = column();
        f.setPadding(dp(24), dp(8), dp(24), dp(8));
        EditText user = new EditText(this);
        user.setHint("Steam account name");
        user.setSingleLine(true);
        user.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        user.setAutofillHints(View.AUTOFILL_HINT_USERNAME);
        EditText pass = new EditText(this);
        pass.setHint("Password");
        pass.setSingleLine(true);
        pass.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        pass.setAutofillHints(View.AUTOFILL_HINT_PASSWORD);
        f.addView(user);
        f.addView(pass);
        TextView st = text("Your password goes to Steam only, encrypted, and is not kept. Steam then asks for your "
                + "Steam Guard code.", 13, DIM);
        f.addView(st);
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.addView(f);
        final java.util.concurrent.Future<?>[][] cancel = { null };   // the running try's, or null
        final AlertDialog[] codeDlg = { null };
        final boolean[] open = { true };
        AlertDialog dlg = ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Sign in to Steam")
                .setView(scroll)
                .setPositiveButton("Sign in", null)
                .setNegativeButton("Cancel", null)
                .show());
        dlg.setCanceledOnTouchOutside(false);
        dlg.setOnDismissListener(d -> {
            open[0] = false;
            if (codeDlg[0] != null) codeDlg[0].dismiss();
            if (cancel[0] == null) return;
            if (cancel[0][0] != null) cancel[0][0].cancel(true);
            else cancel[0][0] = new java.util.concurrent.CompletableFuture<Void>();   // still connecting: stop there
        });
        Button go = dlg.getButton(AlertDialog.BUTTON_POSITIVE);
        go.setOnClickListener(v -> {
            String u = user.getText().toString().trim(), p = pass.getText().toString();
            if (u.isEmpty() || p.isEmpty()) { st.setText("Type your account name and password first."); return; }
            go.setEnabled(false);
            st.setText("Talking to Steam…");
            final java.util.concurrent.Future<?>[] c = new java.util.concurrent.Future<?>[1];
            cancel[0] = c;
            new Thread(() -> steam().signInPassword(u, p, new SteamLink.CodeListener() {
                @Override public void code(String email, boolean wrong, java.util.concurrent.CompletableFuture<String> answer) {
                    runOnUiThread(() -> {
                        if (!open[0]) { answer.cancel(true); return; }
                        codeDlg[0] = steamCode(email, wrong, answer);
                    });
                }
                @Override public void done(String error) {
                    runOnUiThread(() -> {
                        cancel[0] = null;
                        if (codeDlg[0] != null) codeDlg[0].dismiss();   // approved in the Steam app, or it failed
                        if (!open[0]) { refresh(); return; }
                        if (error == null || error.startsWith("signed in")) {
                            dlg.dismiss();
                            steamSignInDone(error, then);
                            return;
                        }
                        go.setEnabled(true);   // the form stays, to correct it
                        st.setText(error.equals("cancelled") ? "Not signed in." : "Not signed in: " + error);
                        if (!error.equals("cancelled")) sound(Sfx.ERROR);
                    });
                }
            }, c), "steam-sign-in").start();
        });
    }

    /** Asks for the Steam Guard code: email null for the authenticator's, else where Steam sent it. */
    private AlertDialog steamCode(String email, boolean wrong, java.util.concurrent.CompletableFuture<String> answer) {
        LinearLayout f = column();
        f.setPadding(dp(24), dp(8), dp(24), dp(8));
        f.addView(text((wrong ? "Steam did not accept that code. " : "")
                + (email == null ? "Type the current code from your authenticator (a password manager such as Bitwarden, or the Steam app), or approve the sign-in in the Steam app."
                : "Type the code Steam sent to your email address" + (email.isEmpty() ? "" : " (" + email + ")") + "."), 15, TEXT));
        EditText code = new EditText(this);
        code.setHint("Steam Guard code");
        code.setSingleLine(true);
        code.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
                | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        f.addView(code);
        AlertDialog d = ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Steam Guard")
                .setView(f)
                .setPositiveButton("Continue", null)
                .setNegativeButton("Cancel", null)
                .show());
        d.setCanceledOnTouchOutside(false);          // switching to the password manager and back keeps it
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String c = code.getText().toString().trim().toUpperCase(java.util.Locale.ROOT);
            if (c.isEmpty()) return;
            answer.complete(c);
            d.dismiss();
        });
        d.setOnDismissListener(x -> answer.cancel(true));   // no effect once answered
        return d;
    }

    private static android.graphics.Bitmap qrBitmap(String text, int size) {
        try {
            com.google.zxing.common.BitMatrix m = new com.google.zxing.qrcode.QRCodeWriter()
                    .encode(text, com.google.zxing.BarcodeFormat.QR_CODE, size, size);
            int[] px = new int[size * size];
            for (int y = 0; y < size; y++)
                for (int x = 0; x < size; x++) px[y * size + x] = m.get(x, y) ? Color.BLACK : Color.WHITE;
            return android.graphics.Bitmap.createBitmap(px, size, size, android.graphics.Bitmap.Config.ARGB_8888);
        } catch (Exception e) {
            return null;
        }
    }

    /** PlayStation memory cards picked on the Save states page, each into its own GAME file. */
    private String importPsx(Intent data) throws java.io.IOException {
        java.util.List<Uri> uris = new java.util.ArrayList<>();
        if (data.getClipData() != null)
            for (int k = 0; k < data.getClipData().getItemCount(); k++) uris.add(data.getClipData().getItemAt(k).getUri());
        else if (data.getData() != null) uris.add(data.getData());
        StringBuilder msg = new StringBuilder();
        File saveDir = new File(install.game, "save");
        for (Uri u : uris) {
            String label = uris.size() > 1 ? displayName(u) + ": " : "";
            progress("Reading the saves");
            byte[] b;
            try (java.io.InputStream in = getContentResolver().openInputStream(u)) {
                if (in == null) throw new java.io.IOException("cannot open the file");
                java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[65536];
                for (int n; (n = in.read(buf)) > 0; ) {
                    o.write(buf, 0, n);
                    if (o.size() > PsxSaves.MAX_ZIP) break;
                }
                b = o.toByteArray();
            } catch (java.io.IOException e) {
                msg.append(label).append("Not imported: ").append(e.getMessage()).append("\n");
                continue;
            }
            if (PsxSaves.isZip(b)) {
                // a zip (Export saves', a problem report, a pack from a website): each save in it
                if (b.length > PsxSaves.MAX_ZIP) { msg.append(label).append("Not imported: this zip is too big for a pack of saves\n"); continue; }
                java.util.List<PsxSaves.Entry> es;
                try { es = PsxSaves.unzip(b); }
                catch (java.io.IOException e) { msg.append(label).append("Not imported: ").append(e.getMessage()).append("\n"); continue; }
                int found = 0;
                for (PsxSaves.Entry e : es) {
                    boolean likely = PsxSaves.saveName(e.name);
                    if (e.data == null) {
                        if (likely) msg.append(e.name).append(": Not imported: too big to be a save\n");
                        continue;
                    }
                    if (!likely && !PsxSaves.isPcSave(e.data)) continue;   // a readme, a log...
                    found++;
                    msg.append(e.name).append(": ").append(importOne(e.data, saveDir)).append("\n");
                }
                if (found == 0) msg.append(label).append("Not imported: there are no FINAL FANTASY VII saves in this zip\n");
                continue;
            }
            if (b.length > PsxSaves.MAX_FILE) { msg.append(label).append("Not imported: this file is too big to be a save or a memory card\n"); continue; }
            msg.append(label).append(importOne(b, saveDir)).append("\n");
        }
        return msg.toString().trim();
    }

    /** One save file or memory card into the first free save file; a line saying where it went. */
    private static String importOne(byte[] b, File saveDir) {
        try {
            PsxSaves.Result r = PsxSaves.importAny(b, saveDir);
            String game = "Save " + r.gameNumber;
            return r.saves + (r.saves == 1 ? " save" : " saves") + " imported into " + game
                    + ". In game: Continue, then pick " + game + ".";
        } catch (java.io.IOException e) {
            return "Not imported: " + e.getMessage();
        }
    }

    private String displayName(Uri u) {
        try (android.database.Cursor c = getContentResolver().query(u, new String[] { android.provider.OpenableColumns.DISPLAY_NAME }, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) return c.getString(0);
        } catch (Exception ignored) {}
        String p = u.getLastPathSegment();
        return p == null ? "file" : p.substring(p.lastIndexOf('/') + 1);
    }

    /** Export saves (FF9 parity): game/save/*.ff7 in one zip, saved to Downloads, then the share sheet. */
    private void exportSaves() {
        if (busy) return;
        background(() -> {
            progress("Packing the saves");
            File zip = PsxSaves.exportZip(new File(install.game, "save"), new File(getCacheDir(), "export"));
            Uri uri = Reports.toDownloads(this, zip);
            int n = 0;
            try (java.util.zip.ZipFile z = new java.util.zip.ZipFile(zip)) { n = z.size(); }
            final String name = zip.getName();
            runOnUiThread(() -> {
                Intent send = new Intent(Intent.ACTION_SEND).setType("application/zip")
                        .putExtra(Intent.EXTRA_STREAM, uri)
                        .putExtra(Intent.EXTRA_SUBJECT, "FF7Recomp saves")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                send.setClipData(android.content.ClipData.newRawUri(name, uri));
                try { startActivity(Intent.createChooser(send, "Send the saves")); } catch (Exception ignored) {}
            });
            return "Saved to Downloads: " + name + " (" + n + (n == 1 ? " save file" : " save files")
                    + "). Import saves takes this zip back, here or on another device.";
        });
    }

    // ------------------------------------------------------------------- save states
    private RetroAchievementsLink ra() { return new RetroAchievementsLink(this, install.files); }

    /** The achievements the game tracks (src/ffnx_port/achievements.cpp): RetroAchievements'
     *  set when signed in (#128, Casual), else the local set. */
    private View achievementsPage() {
        RetroAchievementsLink link = ra();
        boolean raOn = link.signedIn();
        Achievements ach = new Achievements(install.files, raOn);
        LinearLayout col = column();
        col.addView(heading("Steam"));
        steamSection(col);
        col.addView(space(18));
        col.addView(heading("RetroAchievements"));
        if (!raOn) {
            col.addView(text("Sign in with your RetroAchievements account to earn FINAL FANTASY VII's RetroAchievements set "
                    + "here. RetroAchievements allows recompiled ports like this one in Casual mode only, so unlocks count as "
                    + "Casual, never Hardcore. Your password is sent to RetroAchievements once and is not kept on this device.", 14, DIM));
            col.addView(button("Sign in to RetroAchievements…", v -> raSignIn()));
        } else {
            int waiting = link.waiting();
            col.addView(text("Signed in as " + link.user() + "  ·  Casual mode"
                    + (waiting > 0 ? "  ·  " + waiting + " unlock" + (waiting == 1 ? "" : "s") + " waiting to be sent" : ""), 16, ACCENT));
            if (link.signInExpired()) {
                col.addView(text("RetroAchievements no longer accepts this sign-in (it expired, or the password changed). Sign in again: "
                        + "you can keep playing, and your unlocks wait here until then.", 16, TEXT));
                col.addView(button("Sign in again…", v -> raSignIn()));
            }
            col.addView(text("This is RetroAchievements' own FINAL FANTASY VII set, made for the PlayStation version. "
                    + "Achievements that read your save data (story, party, items, materia, gil, time), where you are, the music and which battle you're in work here; "
                    + "the ones that read other PlayStation memory are marked \"not in this port yet\" and can't unlock "
                    + "until that memory is mirrored. The set is updated each time you press Play.", 14, DIM));
            LinearLayout r = row();
            r.addView(small("Update now", v -> background(() -> {
                progress("Getting RetroAchievements");
                String got = ra().prepare();
                return got == null ? null : got + " achievements can unlock in this port.";
            })));
            r.addView(small("Sign out", v -> ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setMessage("Sign out of RetroAchievements? The game goes back to the local set until you sign in again."
                            + (link.waiting() > 0 ? " Unlocks not sent yet are sent if you sign in again." : ""))
                    .setPositiveButton("Sign out", (d, w) -> { ra().signOut(); refresh(); })
                    .setNegativeButton("Cancel", null)
                    .show())));
            col.addView(r);
        }
        col.addView(space(18));
        col.addView(heading(raOn ? "FINAL FANTASY VII (RetroAchievements)" : "Achievements"));
        if (!raOn) col.addView(text("Unlocked while you play; a notice shows in game. This is a local set, kept on this device.", 14, DIM));
        if (!ach.haveSet) {
            col.addView(text(raOn ? "\nPress Play (or Update now) to get the set." : "\nStart the game once to set them up.", 16, DIM));
            return scroll(col);
        }
        col.addView(text(ach.unlockedCount() + " of " + ach.list.size() + " unlocked  ·  " + ach.points(true) + " of "
                + ach.points(false) + " points" + (raOn ? "  ·  " + ach.runnable() + " can unlock in this port" : ""), 16, ACCENT));
        java.text.DateFormat df = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT);
        for (Achievements.Ach a : ach.list) {
            LinearLayout r = column();
            r.setPadding(0, dp(8), 0, dp(8));
            boolean on = a.unlockedAt != 0;
            r.addView(text((on ? "★ " : "☆ ") + a.title + "  (" + a.points + ")", 18, on ? TEXT : DIM));
            String when = on ? (a.unlockedAt > 1 ? "  ·  unlocked " + df.format(new java.util.Date(a.unlockedAt * 1000)) : "  ·  unlocked") : "";
            r.addView(text(a.description + when + (!on && !a.runsHere ? "  ·  not in this port yet" : ""), 13, DIM));
            col.addView(r);
        }
        return scroll(col);
    }

    /** #128: the player's own RetroAchievements username and password (the password only goes to RA). */
    private void raSignIn() {
        LinearLayout f = column();
        f.setPadding(dp(24), dp(8), dp(24), dp(8));
        EditText user = new EditText(this);
        user.setHint("RetroAchievements username");
        user.setSingleLine(true);
        EditText pass = new EditText(this);
        pass.setHint("Password");
        pass.setSingleLine(true);
        pass.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        f.addView(user);
        f.addView(pass);
        ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("RetroAchievements (Casual)")
                .setView(f)
                .setPositiveButton("Sign in", (d, w) -> {
                    String u = user.getText().toString(), p = pass.getText().toString();
                    if (u.trim().isEmpty() || p.isEmpty()) return;
                    background(() -> {
                        progress("Signing in to RetroAchievements");
                        String name = ra().signIn(u, p);
                        progress("Getting RetroAchievements");
                        String got;
                        try { got = ra().prepare(); } catch (Exception e) { return "Signed in as " + name + ". The set could not be downloaded yet: " + e.getMessage(); }
                        return "Signed in as " + name + ". " + got + " of FINAL FANTASY VII's achievements can unlock in this port (Casual mode).";
                    });
                })
                .setNegativeButton("Cancel", null)
                .show());
    }

    // ------------------------------------------------------------------ report a problem
    private boolean reportSaves = true, reportState = true, reportBusy;
    private String reportDone;   // the last zip's name and size, as saved to Downloads

    private View reportPage() {
        LinearLayout col = column();
        col.addView(heading("Report a problem"));
        col.addView(text("One zip with what it takes to look into a problem: the game's logs, how it last closed, your "
                + "device, settings and mod list. Not your game files, mods or Steam sign-in. Nothing is sent "
                + "anywhere until you share it.", 14, DIM));
        String exit = Reports.lastGameExit(this);
        if (exit != null) { col.addView(space(4)); col.addView(text("The game last closed: " + exit, 14, TEXT)); }
        col.addView(space(4));
        col.addView(text(Reports.RECOMMENDED, 13, DIM));
        col.addView(space(4));
        java.util.List<File> saves = Reports.saves(this);
        CheckBox s = new CheckBox(this);
        s.setText(saves.isEmpty() ? "Your saves (none yet)" : "Your saves (" + saves.size() + (saves.size() == 1 ? " file)" : " files)"));
        s.setEnabled(!saves.isEmpty());
        s.setChecked(reportSaves && !saves.isEmpty());
        s.setOnCheckedChangeListener((b, on) -> reportSaves = on);
        col.addView(s);
        File st = Reports.latestState(this);
        CheckBox t = new CheckBox(this);
        t.setText(st == null ? "Your newest save state (none yet)"
                : "Your newest save state: " + st.getName().replace(".ff7s", "") + ", "
                  + java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(new java.util.Date(st.lastModified()))
                  + " (" + Math.max(1, st.length() >> 20) + " MB)");
        t.setEnabled(st != null);
        t.setChecked(reportState && st != null);
        t.setOnCheckedChangeListener((b, on) -> reportState = on);
        col.addView(t);
        col.addView(text("Saves let the problem be replayed where it happens. A zip attached on GitHub is public: "
                + "untick them, or share the zip privately, if you'd rather.", 13, DIM));
        col.addView(space(6));
        ViewGroup row = buttonRow();
        Button save = button(reportBusy ? "Packing…" : "Save to Downloads", v -> makeReport(false));
        Button share = button("Share…", v -> makeReport(true));
        save.setEnabled(!reportBusy);
        share.setEnabled(!reportBusy);
        row.addView(save);
        row.addView(share);
        col.addView(row);
        if (reportDone != null) col.addView(text(reportDone, 15, ACCENT));
        col.addView(space(10));
        col.addView(text("Then open an issue on GitHub (the device lines are filled in) and drag the zip from Downloads "
                + "into the comment box. On another device, copy the zip over first.", 14, DIM));
        col.addView(button("Open a GitHub issue", v -> {
            try { startActivity(new Intent(Intent.ACTION_VIEW, Reports.issueUrl(this))); }
            catch (Exception e) { toastDialog("No browser to open " + Reports.ISSUES); }
        }));
        return scroll(col);
    }

    /** Builds the zip off the UI thread, saves it to Downloads, then shares it (share: true). */
    private void makeReport(boolean share) {
        if (reportBusy) return;
        reportBusy = true;
        reportDone = null;
        refresh();
        final boolean saves = reportSaves, state = reportState;
        new Thread(() -> {
            String done;
            Uri uri = null;
            File zip = null;
            try {
                zip = Reports.build(this, saves, state);
                uri = Reports.toDownloads(this, zip);
                done = "Saved to Downloads: " + zip.getName() + " (" + String.format(java.util.Locale.US, "%.1f MB", zip.length() / 1048576.0) + ")";
            } catch (Exception e) {
                done = "Could not make the report: " + e.getMessage();
            }
            final String msg = done;
            final Uri u = uri;
            final String name = zip == null ? "" : zip.getName();
            runOnUiThread(() -> {
                reportBusy = false;
                reportDone = msg;
                if (page.equals("report")) {
                    refresh();
                    if (content.getChildAt(0) instanceof ScrollView) {   // the result line in view
                        ScrollView sv = (ScrollView) content.getChildAt(0);
                        sv.post(() -> sv.smoothScrollTo(0, Math.max(0, sv.getChildAt(0).getHeight() - sv.getHeight())));
                    }
                }
                if (share && u != null) {
                    Intent send = new Intent(Intent.ACTION_SEND).setType("application/zip")
                            .putExtra(Intent.EXTRA_STREAM, u)
                            .putExtra(Intent.EXTRA_SUBJECT, "FF7Recomp problem report")
                            .putExtra(Intent.EXTRA_TEXT, "FF7Recomp " + Reports.version(this) + " on " + Reports.device())
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    send.setClipData(android.content.ClipData.newRawUri(name, u));
                    try { startActivity(Intent.createChooser(send, "Send the report")); }
                    catch (Exception e) { toastDialog("Nothing on this device can share a file"); }
                }
            });
        }).start();
    }

    private View statesPage() {
        if (states == null) states = new SaveStates(install.files);
        LinearLayout col = column();
        col.addView(heading("Save states"));
        col.addView(text("In game: Select+L1 saves to the current slot, Select+R1 loads it, Select+Left / Right "
                + "picks another slot. \"Play from here\" starts the game at that moment.", 14, DIM));
        col.addView(space(10));
        ViewGroup saveButtons = buttonRow();
        saveButtons.addView(small("Import saves…", v -> pick(PICK_PSX)));
        saveButtons.addView(small("Export saves", v -> exportSaves()));
        col.addView(saveButtons);
        col.addView(text("Export saves puts all your save files (Save 1-10) in one zip in Downloads, to keep or to "
                + "move to another device. Import saves takes several files at once, or a zip of them.", 13, DIM));
        col.addView(text("PC: a save file (save00.ff7…save09.ff7) from the current Steam release (in "
                + "%LOCALAPPDATA%\\FINAL FANTASY VII Steam Edition on the PC; Steam Cloud saves on the Achievements page "
                + "can also share them), the 2013 Steam release (Documents\\Square Enix\\FINAL FANTASY VII Steam\\user_…), "
                + "the original PC release or a 7th Heaven install. PlayStation: a memory card from DuckStation (.mcd), ePSXe (.mcr), "
                + "RetroArch (.srm), DexDrive (.gme) or PSP (.vmp); DuckStation keeps its cards in "
                + "Android/data/com.github.stenzek.duckstation/files/memcards. Copy the file somewhere you can pick it "
                + "(Download, for example) first. The saves go into a new save file (Save 2, Save 3… in the game), so "
                + "none of yours are overwritten.", 13, DIM));
        col.addView(space(10));
        saveFilesSection(col);
        col.addView(space(10));
        col.addView(heading("Save state slots"));
        int cur = states.current();
        for (int n = 1; n <= SaveStates.SLOTS; n++) {
            SaveStates.Slot sl = states.read(n);
            ViewGroup bs = buttonRow();
            LinearLayout info = column();
            info.addView(text("Slot " + n + (n == cur ? "  (current)" : ""), smallScreen ? 16 : 18, TEXT));
            String sub;
            if (!sl.exists) sub = "Empty";
            else if (!sl.readable) sub = "From an older version of the app (cannot be loaded)";
            else sub = (sl.location.isEmpty() ? "?" : sl.location) + "  ·  " + sl.playTime() + "  ·  saved " + sl.when;
            info.addView(text(sub, 13, DIM));
            final int k = n;
            if (sl.readable && install.hasGame()) bs.addView(small("Play from here", v -> playFrom(k)));
            if (n != cur) bs.addView(small("Make current", v -> {
                try { states.setCurrent(k); } catch (Exception e) { toastDialog("Could not set the slot: " + e); }
                refresh();
            }));
            if (sl.exists) bs.addView(small("Delete", v -> ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setMessage("Delete save state slot " + k + "? This cannot be undone.")
                    .setPositiveButton("Delete", (d, w) -> { states.delete(k); refresh(); })
                    .setNegativeButton("Cancel", null)
                    .show())));
            LinearLayout r = details(info, bs);
            r.setPadding(0, dp(6), 0, dp(6));
            col.addView(r);
        }
        return scroll(col);
    }

    /** The game's save files (Save 1-10 in Continue): move one to another number, or delete it. */
    private void saveFilesSection(LinearLayout col) {
        final File dir = new File(install.game, "save");
        col.addView(heading("Save files"));
        col.addView(text("The save files the game's Continue menu shows (each holds up to 15 saves). Move puts one "
                + "under another number, swapping the two when that number is in use; Delete removes one (its last "
                + "deleted copy is kept in save-trash).", 13, DIM));
        boolean any = false;
        for (int n = 1; n <= SaveFiles.FILES; n++) {
            String d = SaveFiles.describe(dir, n);
            if (d == null) continue;
            any = true;
            final int k = n;
            LinearLayout info = column();
            info.addView(text("Save " + n, smallScreen ? 16 : 18, TEXT));
            info.addView(text(d, 13, DIM));
            ViewGroup bs = buttonRow();
            bs.addView(small("Move…", v -> moveSaveFile(dir, k)));
            bs.addView(small("Delete", v -> ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setMessage("Delete Save " + k + " (" + d + ")?"
                            + (cloudSaves() ? " Steam Cloud saves are on: if the cloud has this file, the next sync brings it back." : ""))
                    .setPositiveButton("Delete", (dl, w) -> {
                        try { SaveFiles.delete(dir, k, new File(install.files, "save-trash")); }
                        catch (Exception e) { toastDialog("Could not delete Save " + k + ": " + e.getMessage()); }
                        refresh();
                    })
                    .setNegativeButton("Cancel", null)
                    .show())));
            LinearLayout r = details(info, bs);
            r.setPadding(0, dp(6), 0, dp(6));
            col.addView(r);
        }
        if (!any) col.addView(text("No save files yet.", 14, DIM));
    }

    private void moveSaveFile(File dir, int from) {
        String[] items = new String[SaveFiles.FILES - 1];
        int[] to = new int[items.length];
        for (int n = 1, i = 0; n <= SaveFiles.FILES; n++) {
            if (n == from) continue;
            to[i] = n;
            items[i++] = "Save " + n + (SaveFiles.file(dir, n).exists() ? "  (swap with it)" : "  (empty)");
        }
        ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Move Save " + from + " to")
                .setItems(items, (d, w) -> {
                    try { SaveFiles.move(dir, from, to[w]); }
                    catch (Exception e) { toastDialog("Could not move Save " + from + ": " + e.getMessage()); }
                    refresh();
                })
                .setNegativeButton("Cancel", null)
                .show());
    }

    /** Play, resuming save-state slot n (this launch only; the Start setting is unchanged). */
    private void playFrom(int n) {
        play("resume " + n);
    }

    private void play() { play(null); }

    private void play(String quickbootOverride) {
        if (busy || !install.hasGame()) return;
        if (!ready()) { show("game"); return; }
        sPlayPressed = android.os.SystemClock.elapsedRealtime();
        background(() -> {
            progress("Preparing");
            String missing = install.missingMessage();
            if (missing != null) return missing;
            library.load();
            install.gameLanguage = prefs.getInt("game_language", 1);
            library.language = install.hasLanguage(install.gameLanguage) ? GameInstall.languageCode(install.gameLanguage) : "en";
            library.save();
            install.installRuntime();
            install.fixFontWidths();   // the current release's narrow m/w widths (GameInstall)
            boolean steamOn = false;
            if (steam().signedIn()) {
                progress("Checking Steam achievements");
                try { steam().sync(); } catch (Exception e) { android.util.Log.w("FF7Steam", "offline: " + SteamLink.message(e)); }
                steamOn = steam().active();
            }
            install.steamAchievements = steamOn;
            if (ra().signedIn()) {   // #128: RetroAchievements' set and your unlocks (Casual)
                progress("Getting RetroAchievements");
                try { ra().prepare(); } catch (Exception e) { android.util.Log.w(RetroAchievementsLink.TAG, "offline: " + e.getMessage()); }
            } else {
                new File(install.files, "achievements/ra-set.txt").delete();
            }
            if (cloudSaves()) {
                progress("Syncing saves with Steam Cloud");
                syncCloudSaves();
                cloudAfterGame = true;
            }
            final int fps = playFps();
            FrameGen.write(install.files, prefs.getBoolean("framegen", false) && FrameGen.useful(fps) && FrameGen.dll(install.files).isFile());
            install.crtFilter = prefs.getBoolean("crt_filter", false);
            install.crtStyle = prefs.getInt("crt_style", 0);
            install.sharpen = prefs.getInt("sharpen", 0);   // #132
            install.crtCurvature = crtCurvature(prefs);
            install.crtVignette = crtVignette(prefs);
            {   // #114: the RetroArch shader preset (Vulkan; OpenGL ES since #125)
                String sp = slangPreset();
                SlangShaders.write(install.files, sp, SlangShaders.decode(prefs.getString("slang_params:" + sp, "")));
            }
            install.analogControls = prefs.getBoolean("analog_controls", false);
            install.resolutionScale = prefs.getInt("resolution", 0);
            install.openGl = prefs.getInt("renderer", 0) == 1;
            install.ffnxOptions = FfnxOptions.chosen(prefs);
            int aspect = prefs.getInt("aspect", 2);   // 3: 16:9 stretched by Android (GameActivity), FFNx renders 16:9
            install.writeFfnxToml(fps == 5 ? 3 : fps, boosterSpeed() > 1, aspect == 3 ? 2 : aspect, prefs.getBoolean("show_fps", false), library.mods,
                                  renderScaleCap());
            refreshCaches();                                                   // #106
            install.writeModCacheLimit(Storage.modCacheLimitMb(this, prefs.getInt("modcache_limit_mb", 0)));   // #75, #136
            prefs.edit().putBoolean("modcache_used", true).apply();
            install.writeQuickboot(quickbootOverride != null ? quickbootOverride : prefs.getString("quickboot", ""));
            install.writeBoosters(speedText(boosterSpeed10()), prefs.getInt("speed_steps", 0), prefs.getBoolean("no_encounters", false), prefs.getBoolean("battle_plus", false),
                                  prefs.getInt("perf", 1) != 2, prefs.getBoolean("save_anywhere", false),
                                  prefs.getInt("gil", 1), prefs.getInt("exp", 1), prefs.getInt("ap", 1),
                                  prefs.getBoolean("autofire", false), prefs.getInt("rumble", 0),
                                  prefs.getBoolean("always_run", false), prefs.getBoolean("catch_up", true), prefs.getBoolean("bench_exp", false),
                                  prefs.getBoolean("bench_ap", false), prefs.getBoolean("party_swap", false));
            install.writeCompanion("off");   // battle windows stay on the top screen
            runOnUiThread(() -> {
              sGameStarted = sCloseAfterGame;
              sGameStartedAt = System.currentTimeMillis();
              startActivity(new Intent(this, GameActivity.class)
                    .putExtra("close_after", sCloseAfterGame)   // #153
                    .putExtra("touch_controls", prefs.getInt("touch_controls", 0))
                    .putExtra("touch_layout", prefs.getString("touch_layout", ""))
                    .putExtra("touch_layout_square", TouchControls.savedLayout(prefs, "touch_layout_square"))   // #66
                    .putExtra("touch_hidden", prefs.getString("touch_hidden", ""))   // #88
                    .putExtra("touch_extra", prefs.getBoolean("touch_extra", false))
                    .putExtra("touch_lstick", prefs.getBoolean("touch_lstick", false))   // #95
                    .putExtra("touch_float", prefs.getBoolean("touch_float", false))
                    .putExtra("touch_float_l", prefs.getInt("touch_float_l", 100))
                    .putExtra("touch_float_r", prefs.getInt("touch_float_r", 100))
                    .putExtra("touch_haptic", prefs.getInt("touch_haptic", 0))       // #98
                    .putExtra("touch_haptic_strength", prefs.getInt("touch_haptic_strength", 1))   // #99
                    .putExtra("touch_dpad", prefs.getInt("touch_dpad", 0))   // #147
                    .putExtra("button_symbols", FfnxOptions.prompts(prefs))   // #174
                    .putExtra("touch_autohide", prefs.getInt("touch_autohide", 0))
                    .putExtra("portrait", prefs.getBoolean("portrait", false))
                    .putExtra("split", prefs.getBoolean("split", false))
                    .putExtra("side", prefs.getBoolean("side", false))
                    .putExtra("side_left", prefs.getBoolean("side_left", false))
                    .putExtra("panel_button", prefs.getBoolean("panel_button", false))
                    .putExtra("panel_key", prefs.getInt("panel_key", 0))   // #87
                    .putExtra("rotation_lock", prefs.getInt("rotation_lock", 0))
                    .putExtra("bottom_screen", prefs.getBoolean("bottom_screen", true))
                    .putExtra("bottom_buttons", prefs.getBoolean("bottom_buttons", true))
                    .putExtra("game_art", prefs.getBoolean("game_art", false))
                    .putExtra("missables", prefs.getBoolean("missables", true))
                    .putExtra("panel_dim", prefs.getBoolean("panel_dim", true))   // #141
                    .putExtra("guide_button", prefs.getBoolean("guide_button", true))
                    .putExtra("guide_app", prefs.getString("guide_app", ""))   // #168
                    .putExtra("steam_playtime", prefs.getBoolean("steam_playtime", false))   // #178
                    .putExtra("hp_over_game", prefs.getBoolean("hp_over_game", false))
                    .putExtra("battle_menu", prefs.getBoolean("battle_menu", true))
                    .putExtra("battle_menu_hide", prefs.getBoolean("battle_menu_hide", true))
                    .putExtra("ds_view", prefs.getBoolean("ds_view", true))
                    .putExtra("ds_fill", prefs.getBoolean("ds_fill", false))   // #160
                    .putExtra("ds_view_below", prefs.getBoolean("ds_view_below", false))   // #145
                    .putExtra("battle_menu_full", prefs.getBoolean("battle_menu_full", false))
                    .putExtra("crt_filter", prefs.getBoolean("crt_filter", false))
                    .putExtra("aspect", prefs.getInt("aspect", 2))
                    .putExtra("pip", prefs.getBoolean("pip", false))   // #106
                    .putExtra("fps", fps), gameDisplayOptions());
            });
            return null;
        });
    }

    /** The frame rate to play at: the setting, except 120 FPS on a screen held at 60 Hz (a refresh-rate
     *  setting, power saving), where the game would draw 60 frames a second of a 120-a-second game and
     *  run at half speed. Then it plays at 60 FPS, and says why. */
    /** CRT curvature switch (#114 follow-up); until it is set, what the style had in 2.0.16 (TV and Soft TV curved). */
    static boolean crtCurvature(SharedPreferences p) {
        if (p.contains("crt_curvature")) return p.getBoolean("crt_curvature", false);
        int s = p.getInt("crt_style", 0);
        return s == 1 || s == 3;
    }

    /** CRT vignette switch (#114 follow-up); until it is set, what the style had in 2.0.16 (Classic's soft vignette). */
    static boolean crtVignette(SharedPreferences p) {
        if (p.contains("crt_vignette")) return p.getBoolean("crt_vignette", false);
        return p.getInt("crt_style", 0) == 0;
    }

    private int playFps() {
        int fps = prefs.getInt("fps", 3);
        if (fps != 4) return fps;
        float peak = screenPeakHz();
        if (peak >= 90) return fps;
        android.util.Log.i("FF7Recomp", "120 FPS chosen, the screen is held at " + Math.round(peak) + " Hz: playing at 60 FPS");
        runOnUiThread(() -> android.widget.Toast.makeText(this, "Your screen is set to " + Math.round(peak) + " Hz, so the game plays at 60 FPS "
                + "(120 FPS would run at half speed). For 120 FPS, set the screen's refresh rate to 120 Hz and turn off power saving.",
                android.widget.Toast.LENGTH_LONG).show());
        return 3;
    }

    /** The highest refresh rate the system lets the screen use now. */
    private float screenPeakHz() {
        float max = 0;
        android.view.Display d = Compat.display(this);
        if (d != null) for (android.view.Display.Mode m : d.getSupportedModes()) max = Math.max(max, m.getRefreshRate());
        if (max <= 0) return 60;
        try {   // Android's Smooth display / refresh-rate setting (not public API: absent on some phones)
            float peak = android.provider.Settings.System.getFloat(getContentResolver(), "peak_refresh_rate", Float.POSITIVE_INFINITY);
            if (peak > 0) max = Math.min(max, peak);
        } catch (RuntimeException ignored) { }
        android.os.PowerManager pm = (android.os.PowerManager) getSystemService(android.content.Context.POWER_SERVICE);
        if (pm != null && pm.isPowerSaveMode()) max = Math.min(max, 60);
        return max;
    }

    /** Swap screens (Settings > Screen, GitHub #41): the game starts on the second display and
     *  GameActivity puts the panels on the main one. Null (this display) otherwise. */
    private android.os.Bundle gameDisplayOptions() {
        android.view.Display d = swapDisplay();
        if (d == null) return null;
        android.app.ActivityOptions o = android.app.ActivityOptions.makeBasic();
        o.setLaunchDisplayId(d.getDisplayId());
        return o.toBundle();
    }

    /** The display the game goes to when the screens are swapped, or null when they are not. */
    private android.view.Display swapDisplay() {
        if (!prefs.getBoolean("swap_screens", false) || !prefs.getBoolean("bottom_screen", true)) return null;
        android.hardware.display.DisplayManager dm = (android.hardware.display.DisplayManager) getSystemService(DISPLAY_SERVICE);
        android.view.Display[] ds = dm.getDisplays(android.hardware.display.DisplayManager.DISPLAY_CATEGORY_PRESENTATION);
        return ds.length > 0 ? ds[0] : null;
    }

    /** The start speed (1-3); older settings had only the 2x "turbo" switch. */
    /** Performance's render scale cap: the 640x480 multiple nearest the screen (Balanced; 2 on
     *  a 1080p Thor, 2 on a 720p device, 3 at 1440p), one less (Cooler), none (Best). Rounding
     *  up drew 2560x1440 for the Thor's 1080p screen: 1.8x the pixels it shows (GPU 71% busy
     *  in the field at 120 FPS with ChaOS). */
    private int renderScaleCap() {
        int perf = prefs.getInt("perf", 1);
        if (perf == 2) return 0;
        android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
        android.view.Display gd = swapDisplay();   // the screen the game will be on
        (gd != null ? gd : getWindowManager().getDefaultDisplay()).getRealMetrics(dm);
        int shortSide = Math.min(dm.widthPixels, dm.heightPixels);
        int match = Math.max(1, (shortSide + 240) / 480);
        return perf == 0 ? Math.max(1, match - 1) : match;
    }

    /** Settings > Controller: one row per button (ButtonMap), and a way back to the usual layout. */
    private void fillButtonMap(LinearLayout maps) {
        maps.removeAllViews();
        final int[] map = ButtonMap.read(prefs);
        for (int i = 0; i < ButtonMap.NAMES.length; i++) {
            final int b = i;
            maps.addView(valueRow(ButtonMap.NAMES[b], map[b] == b ? ButtonMap.NAMES[b] : "works as " + ButtonMap.NAMES[map[b]], "A: choose what this button does. Choosing one in use swaps the two.", v ->
                    new android.app.AlertDialog.Builder(this).setTitle(ButtonMap.NAMES[b] + " works as")
                            .setSingleChoiceItems(ButtonMap.NAMES, map[b], (d, which) -> {
                                ButtonMap.choose(prefs, b, which);
                                d.dismiss();
                                fillButtonMap(maps);
                            }).setNegativeButton("Cancel", null).show()));
        }
        maps.addView(valueRow("Reset the buttons", "", "Every button back to what it does in the game.", v -> { ButtonMap.reset(prefs); fillButtonMap(maps); }));
    }

    /** Settings > Controller > Hotkeys (#149): one row per action; choosing one waits for a button. */
    private void fillHotkeys(LinearLayout rows) {
        rows.removeAllViews();
        final java.util.Map<Integer, Integer> keys = Hotkeys.read(prefs);
        for (int i = 0; i < Hotkeys.ACTIONS.length; i++) {
            final int action = Hotkeys.ACTIONS[i];
            final String name = Hotkeys.NAMES[i];
            final Integer key = Hotkeys.keyOf(keys, action);
            rows.addView(button(name + ":  " + (key == null ? "none" : Hotkeys.keyName(key)), v -> askHotkey(action, name, () -> fillHotkeys(rows))));
        }
    }

    /** Waits for the button to give an action (#149); after: what to redraw. */
    private void askHotkey(int action, String name, Runnable after) {
        final Integer key = Hotkeys.keyOf(Hotkeys.read(prefs), action);
        final android.app.AlertDialog[] d = new android.app.AlertDialog[1];
        android.app.AlertDialog.Builder b = new android.app.AlertDialog.Builder(this).setTitle(name)
                .setMessage("Press the button to use for this.")
                .setNegativeButton("Cancel", null);
        android.content.DialogInterface.OnKeyListener press = (dlg, code, e) -> {
                    if (Hotkeys.reserved(e)) {
                        // the D-pad, A and B still work the dialog
                        if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0 && !Hotkeys.dialogKey(code))
                            d[0].setMessage("The game needs " + Hotkeys.keyName(Hotkeys.id(e)) + ". Press another button.");
                        return !Hotkeys.dialogKey(code);
                    }
                    // on release, so that the button's release does not reach the launcher
                    if (e.getAction() == KeyEvent.ACTION_UP) {
                        Hotkeys.set(prefs, action, Hotkeys.id(e));
                        dlg.dismiss();
                        after.run();
                    }
                    return true;
                };
        if (key != null) b.setNeutralButton("Remove", (dlg, w) -> { Hotkeys.set(prefs, action, 0); after.run(); });
        d[0] = ff(b.show());
        d[0].setOnKeyListener(press);   // after ff(), which sets a listener of its own: no button was taken here (#149)
    }

    private int boosterSpeed() {
        return prefs.getInt("speed", prefs.getBoolean("turbo", false) ? 2 : 1);
    }

    /** The start speed in tenths: 10, 15, 20 or 30 (1.5x: FF8Recomp #18, all ports). */
    private int boosterSpeed10() {
        int t = prefs.getInt("speed10", 0);
        return t == 10 || t == 15 || t == 20 || t == 30 ? t : boosterSpeed() * 10;
    }

    private static String speedText(int tenths) {
        return tenths % 10 == 0 ? String.valueOf(tenths / 10) : (tenths / 10) + "." + (tenths % 10);
    }

    // ------------------------------------------------------------- profiles and setups (2.0)
    /** The installed file of a catalog mod, if it is still there. */
    private String catalogFile(String id) {
        ModCatalog.Installed in = catalog.installed.get(id.toLowerCase(java.util.Locale.ROOT));
        if (in == null || in.file == null || !new File(library.dir, in.file).exists()) return null;
        return in.file;
    }

    /** Mods page: which profile is in use, switching and managing them, and the downloads a
     *  ready-made setup still waits for. */
    private View profileBar() {
        LinearLayout box = column();
        box.setPadding(0, 0, 0, dp(6));
        String active = library.activeProfile();
        java.util.List<String> names = library.profileNames();
        java.util.List<ModLibrary.Entry> wait = library.waitingFor(active);
        // one a setup waits for is installed now (it came while another profile was in use)
        boolean nowThere = false;
        for (ModLibrary.Entry e : wait) if (!e.id.isEmpty() && catalogFile(e.id) != null) nowThere = true;
        if (nowThere) {
            try { library.switchProfile(active, this::catalogFile); } catch (Exception e) { android.util.Log.w("FF7Recomp", "profile: " + e); }
            wait = library.waitingFor(active);
        }
        ViewGroup r = buttonRow();
        android.text.SpannableStringBuilder t = new android.text.SpannableStringBuilder("Profile  ");
        int from = t.length();
        t.append(active);
        t.setSpan(new android.text.style.ForegroundColorSpan(ACCENT), from, t.length(), 0);
        t.setSpan(new android.text.style.StyleSpan(Typeface.BOLD), from, t.length(), 0);
        TextView label = text("", 17, DIM);
        label.setText(t);
        label.setGravity(Gravity.CENTER_VERTICAL);
        label.setPadding(0, dp(6), dp(10), dp(6));
        r.addView(label);
        if (names.size() > 1) r.addView(small("Switch…", v -> switchProfileDialog()));
        r.addView(small("New…", v -> newProfileDialog()));
        r.addView(small("Rename…", v -> renameProfileDialog(active)));
        if (names.size() > 1) r.addView(small("Delete…", v -> deleteProfileDialog()));
        r.addView(small("Share…", v -> shareProfileDialog()));
        r.addView(small("Home shortcut…", v -> shortcutDialog(active)));   // #119
        r.addView(small("Ready-made setups…", v -> {
            catCategory = null;
            catInstalledOnly = catLatest = catUpdates = catCommunity = false;
            catSetups = true;
            show("catalog");
        }));
        box.addView(r);
        if (!wait.isEmpty()) {
            StringBuilder n = new StringBuilder();
            java.util.List<ModCatalog.Mod> missing = new java.util.ArrayList<>();
            boolean allQueued = true;
            for (ModLibrary.Entry e : wait) {
                ModCatalog.Mod cm = e.id.isEmpty() ? null : catalog.byId(e.id);
                n.append(n.length() > 0 ? ", " : "").append(cm != null ? cm.name : e.name.isEmpty() ? e.id : e.name);
                if (cm != null) {
                    missing.add(cm);
                    if (queue.pending(cm) == null) allQueued = false;
                }
            }
            box.addView(text("⬇ This profile waits for " + wait.size() + (wait.size() == 1 ? " download: " : " downloads: ") + n
                    + (allQueued ? ". Each mod switches on in its place when it finishes." : "."), 13, 0xFFE0C080));
            if (!allQueued && !missing.isEmpty()) {
                ViewGroup b = buttonRow();
                b.addView(small("Download them", v -> enqueueSetup(missing)));
                box.addView(b);
            }
        }
        return box;
    }

    // ---- #119: a home-screen shortcut per mod profile: it switches to that profile and plays ----
    private static final String EXTRA_PROFILE = "play_profile";
    private String shortcutProfile;

    private void shortcutDialog(String profile) {
        android.content.pm.ShortcutManager sm = getSystemService(android.content.pm.ShortcutManager.class);
        if (sm == null || !sm.isRequestPinShortcutSupported()) {
            toastDialog("Your home screen app doesn't take shortcuts from apps.");
            return;
        }
        shortcutProfile = profile;
        ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Home shortcut for “" + profile + "”")
                .setMessage("A shortcut on your home screen that switches to this profile and starts the game, "
                        + "without the launcher. Its icon:")
                .setPositiveButton("FF7Recomp's icon", (d, w) -> pinShortcut(profile, null))
                .setNeutralButton("Pick an image…", (d, w) -> {
                    Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*");
                    try { startActivityForResult(i, PICK_SHORTCUT_ICON); }
                    catch (Exception e) { toastDialog("No app here can pick an image."); }
                })
                .setNegativeButton("Cancel", null)
                .show());
    }

    private void pinShortcut(String profile, android.net.Uri image) {
        if (profile == null) return;
        android.content.pm.ShortcutManager sm = getSystemService(android.content.pm.ShortcutManager.class);
        if (sm == null) return;
        android.graphics.drawable.Icon icon = android.graphics.drawable.Icon.createWithResource(this, getApplicationInfo().icon);
        if (image != null) {
            try (java.io.InputStream in = getContentResolver().openInputStream(image)) {
                android.graphics.Bitmap b = android.graphics.BitmapFactory.decodeStream(in);
                if (b == null) throw new java.io.IOException("not an image");
                int side = Math.min(b.getWidth(), b.getHeight());     // the middle square, 256 px
                android.graphics.Bitmap sq = android.graphics.Bitmap.createBitmap(b, (b.getWidth() - side) / 2, (b.getHeight() - side) / 2, side, side);
                icon = android.graphics.drawable.Icon.createWithBitmap(android.graphics.Bitmap.createScaledBitmap(sq, 256, 256, true));
            } catch (Exception e) {
                toastDialog("Could not use that image: " + e.getMessage());
                return;
            }
        }
        Intent open = new Intent(this, LauncherActivity.class)
                .setAction(Intent.ACTION_VIEW)
                .putExtra(EXTRA_PROFILE, profile)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        android.content.pm.ShortcutInfo info = new android.content.pm.ShortcutInfo.Builder(this, "profile:" + profile.toLowerCase(java.util.Locale.ROOT))
                .setShortLabel(profile.length() > 25 ? profile.substring(0, 25) : profile)
                .setLongLabel("FF7: " + profile)
                .setIcon(icon)
                .setIntent(open)
                .build();
        try {
            if (!sm.requestPinShortcut(info, null)) toastDialog("Your home screen app refused the shortcut.");
        } catch (Exception e) {
            toastDialog("Could not add the shortcut: " + e.getMessage());
        }
    }

    /** #153: back from a game started by a home shortcut or Quick Launch: close the app, as a game
     *  would. Not after a crash (the launcher says what happened), and only once the game has gone. */
    private void closeAfterGame(int tries) {
        if (!sGameStarted) return;
        if (TestControl.gamePid(this) > 0) {   // still ending, or the game is on top again
            if (tries < 10) ticker.postDelayed(() -> closeAfterGame(tries + 1), 300);
            return;
        }
        sGameStarted = sCloseAfterGame = false;
        if (Reports.lastGameCrash(this) >= sGameStartedAt) return;
        finishAndRemoveTask();
    }

    /** Opened from a profile shortcut: switch to the profile and press Play once ready. */
    private void openProfileShortcut(Intent i) {
        if (i == null) return;
        String name = i.getStringExtra(EXTRA_PROFILE);
        if (name == null) return;
        i.removeExtra(EXTRA_PROFILE);
        sQuickLaunched = true;   // not again by Quick Launch
        String found = null;
        for (String n : library.profileNames()) if (n.equalsIgnoreCase(name)) found = n;
        if (found == null) { toastDialog("There is no profile called “" + name + "” any more. Delete the shortcut, or make a new one."); return; }
        if (!found.equalsIgnoreCase(library.activeProfile())) switchTo(found);
        sCloseAfterGame = prefs.getBoolean("close_after_game", false);
        playWhenReady(0);
    }

    private void playWhenReady(int tries) {
        if (TestControl.gamePid(this) > 0) return;          // already playing
        if (busy || !install.hasGame() || !ready()) {
            if (tries < 40) ticker.postDelayed(() -> playWhenReady(tries + 1), 250);
            return;
        }
        play();
    }

    private void switchProfileDialog() {
        java.util.List<String> names = library.profileNames();
        String active = library.activeProfile();
        String[] items = new String[names.size()];
        for (int i = 0; i < items.length; i++) items[i] = names.get(i) + (names.get(i).equalsIgnoreCase(active) ? "   ✓" : "");
        ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Switch profile")
                .setItems(items, (d, w) -> switchTo(names.get(w)))
                .setNegativeButton("Cancel", null)
                .show());
    }

    private void switchTo(String name) {
        if (name.equalsIgnoreCase(library.activeProfile())) return;
        try { library.switchProfile(name, this::catalogFile); }
        catch (Exception e) { toastDialog("Could not switch the profile: " + e.getMessage()); return; }
        ensureConflicts();
        refresh();
        android.widget.Toast.makeText(this, "Profile: " + name, android.widget.Toast.LENGTH_SHORT).show();
    }

    /** A name for a profile, or null (and says why). except: the profile being renamed. */
    private String profileName(String typed, String except) {
        String n = typed.trim().replaceAll("\\s+", " ");
        if (n.length() > 40) n = n.substring(0, 40).trim();
        if (n.isEmpty()) { toastDialog("Give the profile a name."); return null; }
        String file = library.profileFile(n).getName();
        for (String x : library.profileNames()) {
            if (except != null && x.equalsIgnoreCase(except)) continue;
            if (x.equalsIgnoreCase(n) || library.profileFile(x).getName().equalsIgnoreCase(file)) {
                toastDialog("There is a profile called “" + x + "” already.");
                return null;
            }
        }
        return n;
    }

    private EditText nameBox(String text, LinearLayout into) {
        EditText e = new EditText(this);
        e.setHint("Name");
        e.setSingleLine(true);
        e.setText(text);
        e.setSelection(text.length());
        into.setPadding(dp(24), dp(8), dp(24), dp(8));
        into.addView(e);
        return e;
    }

    private void newProfileDialog() {
        LinearLayout f = column();
        EditText name = nameBox("", f);
        ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("New profile")
                .setMessage("Start from the mods of “" + library.activeProfile() + "”, or with every mod off. Your mods stay installed either way.")
                .setView(f)
                .setPositiveButton("Copy this one", (d, w) -> makeProfile(name.getText().toString(), true))
                .setNeutralButton("All mods off", (d, w) -> makeProfile(name.getText().toString(), false))
                .setNegativeButton("Cancel", null)
                .show());
    }

    private void makeProfile(String typed, boolean copy) {
        String n = profileName(typed, null);
        if (n == null) return;
        try { library.newProfile(n, copy); }
        catch (Exception e) { toastDialog("Could not make the profile: " + e.getMessage()); return; }
        ensureConflicts();
        refresh();
    }

    private void renameProfileDialog(String from) {
        LinearLayout f = column();
        EditText name = nameBox(from, f);
        ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Rename “" + from + "”")
                .setView(f)
                .setPositiveButton("Rename", (d, w) -> {
                    String n = profileName(name.getText().toString(), from);
                    if (n == null || n.equals(from)) return;
                    try { library.renameProfile(from, n); }
                    catch (Exception e) { toastDialog("Could not rename the profile: " + e.getMessage()); return; }
                    refresh();
                })
                .setNegativeButton("Cancel", null)
                .show());
    }

    private void deleteProfileDialog() {
        String active = library.activeProfile();
        java.util.List<String> others = new java.util.ArrayList<>();
        for (String x : library.profileNames()) if (!x.equalsIgnoreCase(active)) others.add(x);
        if (others.isEmpty()) return;
        ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Delete a profile")
                .setItems(others.toArray(new String[0]), (d, w) -> {
                    String x = others.get(w);
                    ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                            .setMessage("Delete the profile “" + x + "”? Only its list goes: the mods stay installed.")
                            .setPositiveButton("Delete", (d2, w2) -> { library.deleteProfile(x); refresh(); })
                            .setNegativeButton("Cancel", null)
                            .show());
                })
                .setNegativeButton("Cancel", null)
                .show());
    }

    /** Get mods > Setups: each ready-made setup as a card. */
    private void fillSetups(LinearLayout list) {
        TextView intro = text("Mod lists put together and tested on our device. Using one makes a new profile with its mods "
                + "in the right order and downloads what's missing; your other profiles stay as they are.", 14, DIM);
        intro.setPadding(0, 0, 0, dp(6));
        list.addView(intro);
        if (setups.list.isEmpty()) list.addView(text("No setups loaded. Check the internet connection and press Refresh.", 16, DIM));
        for (Setups.Setup st : setups.list) {
            View d = new View(this);
            d.setBackgroundColor(0x30FFFFFF);
            list.addView(d, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1))));
            LinearLayout card = column();
            card.setPadding(0, dp(8), 0, dp(8));
            TextView t = text(st.name, 18, TEXT);
            t.setTypeface(Typeface.DEFAULT_BOLD);
            card.addView(t);
            card.addView(text(st.summary, 14, TEXT));
            StringBuilder mods = new StringBuilder();
            long kb = 0;
            int toGet = 0, listed = 0;
            for (Setups.Item it : st.mods) {
                ModCatalog.Mod cm = catalog.byId(it.catalogId);
                if (cm == null) continue;      // not in this player's catalogs
                listed++;
                boolean have = catalogFile(it.catalogId) != null;
                if (!have) { kb += cm.sizeKb; toGet++; }
                mods.append(mods.length() > 0 ? "\n" : "").append(have ? "✓  " : "•  ").append(cm.name)
                        .append(have || cm.sizeKb <= 0 ? "" : "   " + cm.sizeText());
            }
            if (mods.length() > 0) {
                TextView ml = text(mods.toString(), 13, DIM);
                ml.setPadding(dp(8), dp(4), 0, dp(4));
                card.addView(ml);
            }
            String line = st.mods.isEmpty() ? "Every mod off"
                    : listed == 0 ? "Not in your mod catalogs"
                    : toGet == 0 ? "Everything is installed already"
                    : "To download: " + ModDownloader.human(kb * 1024) + " (" + toGet + " of " + listed + (listed == 1 ? " mod)" : " mods)");
            if (!st.tested.isEmpty()) line += "   ·   " + st.tested;
            card.addView(text(line, 13, ACCENT));
            ViewGroup b = buttonRow();
            Button use = small("Use this setup", v -> useSetupDialog(st));
            use.setTag("focus:setup:" + st.id);
            b.addView(use);
            card.addView(b);
            list.addView(card);
        }
    }

    private void useSetupDialog(Setups.Setup st) {
        java.util.List<ModCatalog.Mod> missing = new java.util.ArrayList<>();
        long kb = 0;
        for (Setups.Item it : st.mods) {
            ModCatalog.Mod cm = catalog.byId(it.catalogId);
            if (cm != null && catalogFile(it.catalogId) == null) { missing.add(cm); kb += cm.sizeKb; }
        }
        String name = st.name;
        for (int k = 2; profileNameTaken(name); k++) name = st.name + " " + k;
        final String profile = name;
        String msg = st.description + "\n\n"
                + (st.mods.isEmpty() ? "" : missing.isEmpty() ? "Everything it needs is installed already.\n\n"
                : "It downloads " + missing.size() + (missing.size() == 1 ? " mod" : " mods") + " (" + ModDownloader.human(kb * 1024)
                  + "). Each one switches on in its place when it finishes; you can play meanwhile.\n\n")
                + "It becomes a new profile, “" + profile + "”. Your other profiles stay as they are; switch back on the Mods page.";
        ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(st.name)
                .setMessage(msg)
                .setPositiveButton("Use it", (d, w) -> useSetup(st, profile, missing))
                .setNegativeButton("Cancel", null)
                .show());
    }

    private boolean profileNameTaken(String n) {
        String file = library.profileFile(n).getName();
        for (String x : library.profileNames())
            if (x.equalsIgnoreCase(n) || library.profileFile(x).getName().equalsIgnoreCase(file)) return true;
        return false;
    }

    private void useSetup(Setups.Setup st, String profile, java.util.List<ModCatalog.Mod> missing) {
        java.util.List<ModLibrary.Entry> es = new java.util.ArrayList<>();
        for (Setups.Item it : st.mods) {
            ModCatalog.Mod cm = catalog.byId(it.catalogId);
            if (cm == null) continue;
            ModLibrary.Entry e = new ModLibrary.Entry();
            String f = catalogFile(it.catalogId);
            if (f != null) {
                e.path = f;
                // the mod's own option choices, then the setup's
                for (ModLibrary.Mod m : library.mods) if (m.file.equalsIgnoreCase(f)) e.chosen.putAll(m.chosen);
            } else {
                e.id = it.catalogId;
                e.name = cm.name;
            }
            e.enabled = true;
            e.chosen.putAll(it.options);
            es.add(e);
        }
        try { library.useSetup(profile, es, this::catalogFile); }
        catch (Exception e) { toastDialog("Could not use the setup: " + e.getMessage()); return; }
        if (!missing.isEmpty()) enqueueSetup(missing);
        if (st.id.startsWith("community:")) { String cid = st.id.substring(10); new Thread(() -> community.used(cid)).start(); }
        ensureConflicts();
        show("mods");
        android.widget.Toast.makeText(this, "Profile: " + profile, android.widget.Toast.LENGTH_SHORT).show();
    }

    /** A setup's downloads, with what they require; no conflict question: the setup was tested
     *  as a whole. */
    private void enqueueSetup(java.util.List<ModCatalog.Mod> wanted) {
        java.util.List<ModCatalog.Mod> order = new java.util.ArrayList<>();
        for (ModCatalog.Mod m : wanted) addWithRequirements(m, order, 0);
        java.util.List<ModCatalog.Mod> todo = new java.util.ArrayList<>();
        for (ModCatalog.Mod m : order) if (catalog.installedOf(m) == null && queue.pending(m) == null) todo.add(m);
        if (!todo.isEmpty()) enqueue(todo);
    }

    // ------------------------------------------------------------------ community setups (2.0)
    private String appVersion() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception e) { return ""; }
    }

    private boolean communityLoading;

    private void loadCommunity() {
        if (communityLoading) return;
        communityLoading = true;
        community.serverUrl = setups.communityUrl;
        final boolean newest = communityNewest;
        new Thread(() -> {
            community.load(newest);
            runOnUiThread(() -> {
                communityLoading = false;
                if ("catalog".equals(page) && catCommunity) refresh();
            });
        }).start();
    }

    /** Get mods > Community: what players shared, most used and liked first; this phone's own. */
    private void fillCommunity(LinearLayout list) {
        community.serverUrl = setups.communityUrl;
        TextView intro = text("Setups other players shared. Each was checked before it was published, and they use mods from "
                + "7th Heaven's catalogs only. Share your own from the Mods page (Share…).", 14, DIM);
        intro.setPadding(0, 0, 0, dp(6));
        list.addView(intro);
        if (!community.available()) {
            list.addView(text("Community setups open soon.", 16, DIM));
            return;
        }
        ViewGroup sort = buttonRow();
        Button pop = small(communityNewest ? "Popular" : "● Popular", v -> { communityNewest = false; community.loaded = false; refresh(); });
        Button nw = small(communityNewest ? "● New" : "New", v -> { communityNewest = true; community.loaded = false; refresh(); });
        sort.addView(compact(pop));
        sort.addView(compact(nw));
        sort.addView(compact(small("⟳", v -> { community.loaded = false; refresh(); })));
        list.addView(sort);
        if (!community.loaded) {
            list.addView(text("Loading…", 16, DIM));
            loadCommunity();
            return;
        }
        if (community.error != null) {
            list.addView(text("Couldn't load the community setups: " + community.error, 14, 0xFFFFC060));
            return;
        }
        if (!community.mine.isEmpty()) {
            TextView h = text("Shared from this device", 15, ACCENT);
            h.setPadding(0, dp(8), 0, dp(2));
            list.addView(h);
            for (Community.Shared s : community.mine) {
                String st = "approved".equals(s.status) ? "Published  ·  used by " + s.uses + "  ·  👍 " + s.votes
                        : "pending".equals(s.status) ? "Waiting for review" : "Not published";
                LinearLayout info = column();
                info.addView(text(s.name, 15, TEXT));
                info.addView(text(st, 13, DIM));
                ViewGroup bs = buttonRow();
                bs.addView(small("Withdraw", v -> ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setMessage("Withdraw “" + s.name + "”? It is deleted from the server, with its uses and votes.")
                        .setPositiveButton("Withdraw", (d, w) -> new Thread(() -> {
                            String err = community.withdraw(s);
                            runOnUiThread(() -> { if (err != null) toastDialog("Not withdrawn: " + err); community.loaded = false; refresh(); });
                        }).start())
                        .setNegativeButton("Cancel", null).show())));
                list.addView(details(info, bs));
            }
        }
        if (community.list.isEmpty()) list.addView(text("Nothing published yet. Be the first: Mods > Share….", 16, DIM));
        for (Community.Shared s : community.list) {
            View d = new View(this);
            d.setBackgroundColor(0x30FFFFFF);
            list.addView(d, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1))));
            LinearLayout card = column();
            card.setPadding(0, dp(8), 0, dp(8));
            TextView t = text(s.name, 18, TEXT);
            t.setTypeface(Typeface.DEFAULT_BOLD);
            card.addView(t);
            if (!s.description.isEmpty()) card.addView(text(s.description, 14, TEXT));
            StringBuilder mods = new StringBuilder();
            long kb = 0;
            int toGet = 0, listed = 0;
            for (Setups.Item it : s.mods) {
                ModCatalog.Mod cm = catalog.byId(it.catalogId);
                if (cm == null) continue;
                listed++;
                boolean have = catalogFile(it.catalogId) != null;
                if (!have) { kb += cm.sizeKb; toGet++; }
                mods.append(mods.length() > 0 ? "\n" : "").append(have ? "✓  " : "•  ").append(cm.name);
            }
            if (mods.length() > 0) {
                TextView ml = text(mods.toString(), 13, DIM);
                ml.setPadding(dp(8), dp(4), 0, dp(4));
                card.addView(ml);
            }
            card.addView(text("Used by " + s.uses + "  ·  👍 " + s.votes + "   ·   "
                    + (toGet == 0 ? "everything installed" : "to download: " + ModDownloader.human(kb * 1024)), 13, ACCENT));
            ViewGroup b = buttonRow();
            b.addView(small("Use this setup", v -> useSetupDialog(s.asSetup())));
            b.addView(small(s.voted ? "👍 Liked" : "👍 Like", v -> new Thread(() -> {
                String err = community.vote(s, !s.voted);
                runOnUiThread(() -> { if (err != null) toastDialog("Not counted: " + err); refresh(); });
            }).start()));
            card.addView(b);
            list.addView(card);
        }
    }

    /** Mods page > Share…: this profile's catalog mods, in order with their options, to the
     *  community server (published after review). */
    private void shareProfileDialog() {
        community.serverUrl = setups.communityUrl;
        if (!community.available()) { toastDialog("Community setups open soon: sharing works once FF7Recomp's server is up."); return; }
        java.util.List<java.util.Map.Entry<String, java.util.Map<String, Integer>>> mods = new java.util.ArrayList<>();
        java.util.List<String> left = new java.util.ArrayList<>();
        for (ModLibrary.Mod m : library.mods) {
            if (!m.enabled || m.error != null) continue;
            ModCatalog.Installed in = catalog.installedByFile(m.file);
            if (in == null || catalog.byId(in.id) == null) { left.add(m.title()); continue; }
            mods.add(new java.util.AbstractMap.SimpleEntry<>(in.id, new java.util.LinkedHashMap<>(m.chosen)));
        }
        if (mods.isEmpty()) {
            toastDialog("This profile has no catalog mods switched on. Only mods from 7th Heaven's catalogs can be shared.");
            return;
        }
        LinearLayout f = column();
        EditText name = nameBox(library.activeProfile(), f);
        EditText about = new EditText(this);
        about.setHint("What it's for (optional)");
        about.setMinLines(2);
        about.setMaxLines(4);
        f.addView(about);
        String msg = "Shares this profile's " + mods.size() + (mods.size() == 1 ? " mod" : " mods") + " in their order, with their options. "
                + "A person checks it before it is published under Get mods > Community.\n\n"
                + "FF7Recomp sends the mod list, the name and description, and a random ID made for this app; nothing else."
                + (left.isEmpty() ? "" : "\n\nLeft out (not from a catalog): " + android.text.TextUtils.join(", ", left));
        ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Share “" + library.activeProfile() + "”")
                .setMessage(msg)
                .setView(f)
                .setPositiveButton("Share", (d, w) -> {
                    String n = name.getText().toString().trim(), a = about.getText().toString().trim();
                    background(() -> {
                        progress("Sharing");
                        String err = community.share(n, a, mods, appVersion());
                        community.loaded = false;
                        return err != null ? "Not shared: " + err
                                : "Sent for review. Once it's published it appears under Get mods > Community, where you can follow it.";
                    });
                })
                .setNegativeButton("Cancel", null)
                .show());
    }

    private void saveProfile() {
        try { library.save(); } catch (Exception e) { toastDialog("Could not save the mod list: " + e); }
    }

    /** Nothing is using the files now (a build, a download, the game), else says so and returns false. */
    private boolean canMoveStorage() {
        if (busy) return false;
        if (GameBuild.running) { toastDialog("Not moved: the game is being built. Wait for the build to finish."); return false; }
        if (JobService.running != null || JobService.pending(this) != null) { toastDialog("Not moved: finish or cancel the download or import on the Game files page first."); return false; }
        if (sQueue != null && sQueue.pendingCount() > 0) { toastDialog("Not moved: mods are downloading. Wait for them, or cancel them, first."); return false; }
        if (TestControl.gamePid(this) > 0) { toastDialog("Not moved: close the game first."); return false; }
        return true;
    }

    /** Every per-process object points at the old folder: start the launcher afresh. */
    private void restartLauncher() {
        startActivity(Intent.makeRestartActivityTask(new android.content.ComponentName(this, LauncherActivity.class)));
        Runtime.getRuntime().exit(0);
    }

    /** Settings > Storage: move everything to internal storage, the SD card or a custom folder, then restart the launcher. */
    private void moveStorage(int place, File custom) {
        if (!canMoveStorage()) return;
        long size = Storage.size(install.files);
        String where = place == Storage.CUSTOM ? custom.getAbsolutePath() : place == Storage.SD ? "the SD card" : "internal storage";
        ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setMessage("Move your game files, mods, saves and save states (" + ModDownloader.human(size) + ") to "
                        + where + "? The launcher restarts when it is done.")
                .setPositiveButton("Move", (d, w) -> background(() -> {
                    Storage.move(this, place, custom, this::progress);
                    runOnUiThread(this::restartLauncher);
                    return null;
                }))
                .setNegativeButton("Cancel", null)
                .show());
    }

    /** Settings > Storage > Mods folder (GitHub #120): All files access first, then the folder. */
    private void modsFolder() {
        if (!canMoveStorage()) return;
        accessFor = PICK_MODS_FOLDER;
        if (Storage.allFilesAccess(this)) { pick(PICK_MODS_FOLDER); return; }
        askAllFilesAccess("To keep your mods in a folder you choose");
    }

    /** The folder picked for Settings > Storage > Mods folder. */
    private void pickedModsFolder(Uri tree) {
        File to = Storage.treeToPath(tree);
        String why = Storage.modsRefusal(this, to);
        if (why != null) { toastDialog("Not moved. " + why); return; }
        moveMods(to);
    }

    /** Move the mods to `to` (null: back with the game files), then restart the launcher. */
    private void moveMods(File to) {
        if (!canMoveStorage()) return;
        File from = Storage.modsRoot(this);
        long size = 0;
        for (String k : Storage.MOD_DIRS) size += Storage.size(new File(from, k));
        String where = to != null ? to.getAbsolutePath() : "the game files' folder (" + install.files.getAbsolutePath() + ")";
        ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setMessage("Move your mods, mod lists and mod downloads (" + ModDownloader.human(size) + ") to " + where
                        + "? The launcher restarts when it is done.")
                .setPositiveButton("Move", (d, w) -> background(() -> {
                    Storage.moveMods(this, to, this::progress);
                    runOnUiThread(this::restartLauncher);
                    return null;
                }))
                .setNegativeButton("Cancel", null)
                .show());
    }

    /** Settings > Storage > Custom folder (GitHub #61): All files access first, then the folder. */
    private void customStorage() {
        if (!canMoveStorage()) return;
        accessFor = PICK_STORAGE;
        if (Storage.allFilesAccess(this)) { pick(PICK_STORAGE); return; }
        askAllFilesAccess("To keep your files in a folder you choose");
    }

    private void askAllFilesAccess(String why) {
        ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setMessage(why + ", FF7Recomp needs Android's \"All files access\" "
                        + "(apps can only use their own Android/data folder without it). Turn it on for FF7Recomp on the "
                        + "next screen, then go back and pick the folder.")
                .setPositiveButton("Continue", (d, w) -> {
                    wantStorageFolder = true;
                    if (android.os.Build.VERSION.SDK_INT >= 30) {
                        try {
                            startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                    Uri.parse("package:" + getPackageName())));
                        } catch (Exception e) {
                            startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                        }
                    } else {
                        requestPermissions(new String[] { android.Manifest.permission.WRITE_EXTERNAL_STORAGE,
                                android.Manifest.permission.READ_EXTERNAL_STORAGE }, 10);
                    }
                })
                .setNegativeButton("Cancel", null)
                .show());
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (req == 10 && wantStorageFolder) storageAccessBack();
    }

    /** The folder picked for Settings > Storage > Custom folder. */
    private void pickedStorageFolder(Uri tree) {
        File to = Storage.treeToPath(tree);
        String why = Storage.customRefusal(this, to);
        if (why != null) { toastDialog("Not moved. " + why); return; }
        if (to.isDirectory() && !Storage.emptyEnough(to)) {
            if (!Storage.looksLikeOurs(to)) {
                toastDialog("Not moved: " + to.getAbsolutePath() + " already has other files in it. Pick an empty folder, "
                        + "or create a new one in the folder picker.");
                return;
            }
            ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setMessage(to.getAbsolutePath() + " already has FF7Recomp's files in it (a backup, or a synced copy). "
                            + "Use the files there? Your current files stay where they are ("
                            + install.files.getAbsolutePath() + "); delete them yourself once you no longer need them. "
                            + "The launcher restarts.")
                    .setPositiveButton("Use them", (d, w) -> {
                        try { Storage.useCustom(this, to); restartLauncher(); }
                        catch (java.io.IOException e) { toastDialog("Not changed: " + e.getMessage()); }
                    })
                    .setNegativeButton("Cancel", null)
                    .show());
            return;
        }
        moveStorage(Storage.CUSTOM, to);
    }

    // ------------------------------------------------------------- Sound, Game options
    /** Settings > Sound and Game options: FFNx.toml keys (FfnxOptions; FF9Recomp's Memoria page). */
    private void ffnxSections(LinearLayout col) {
        java.util.Map<String, String> last = lastToml();
        col.addView(heading("Sound"));
        col.addView(text("The game's own volumes, under the device's volume. Default: as the game or a mod sets it.", 14, DIM));
        for (FfnxOptions.Opt o : FfnxOptions.SOUND) ffnxRow(col, o, last);
        col.addView(space(16));
        col.addView(heading("Game options"));
        col.addView(text("FFNx settings (its FFNx.toml, written before each start). A mod may set these too; what you "
                + "change here wins. A ticked box shows how the game last started.", 14, DIM));
        for (FfnxOptions.Opt o : FfnxOptions.GAME) ffnxRow(col, o, last);
        col.addView(small("Put Sound and Game options back to the defaults", v -> {
            SharedPreferences.Editor e = prefs.edit();
            for (FfnxOptions.Opt o : FfnxOptions.all()) e.remove(FfnxOptions.PREFIX + o.key);
            e.apply();
            refresh();
        }));
        col.addView(space(16));
    }

    private void ffnxRow(LinearLayout col, FfnxOptions.Opt o, java.util.Map<String, String> last) {
        final String key = FfnxOptions.PREFIX + o.key;
        if (o.isSwitch()) {
            CheckBox cb = new CheckBox(this);
            cb.setText(o.label + (o.help == null ? "" : "\n" + o.help));
            cb.setTextColor(TEXT);
            cb.setTextSize(16);
            String v = prefs.getString(key, null);
            if (v == null) v = last.get(o.key);
            cb.setChecked(v == null ? o.defOn : v.equals("true"));
            cb.setOnCheckedChangeListener((b, on) -> prefs.edit().putString(key, on ? "true" : "false").apply());
            col.addView(cb);
            return;
        }
        // a volume: - and + step it, the middle button puts it back to Default
        final int[] at = { FfnxOptions.index(o, prefs.getString(key, null)) };
        final int full = Math.max(1, FfnxOptions.index(o, "100"));   // where Default stands (a volume's 100%, else the first value)
        ViewGroup r = buttonRow();
        final Button mid = small(o.label + ": " + o.names[at[0]], null);
        Runnable store = () -> {
            if (at[0] == 0) prefs.edit().remove(key).apply(); else prefs.edit().putString(key, o.values[at[0]]).apply();
            mid.setText(o.label + ": " + o.names[at[0]]);
        };
        r.addView(compact(small("−", v -> { at[0] = Math.min(o.values.length - 1, (at[0] == 0 ? full : at[0]) + 1); store.run(); })));
        mid.setOnClickListener(v -> { at[0] = 0; store.run(); });
        r.addView(mid);
        r.addView(compact(small("+", v -> { at[0] = Math.max(1, (at[0] == 0 ? full : at[0]) - 1); store.run(); })));
        if (o.help != null) r.addView(text(o.help, 13, DIM));
        col.addView(r);
    }

    /** FFNx.toml as the game last started with it: key -> value (quotes off). */
    private java.util.Map<String, String> lastToml() {
        java.util.Map<String, String> m = new java.util.HashMap<>();
        File f = new File(install.game, "FFNx.toml");
        if (!f.isFile()) return m;
        java.util.regex.Pattern p = java.util.regex.Pattern.compile("^([A-Za-z0-9_]+)\\s*=\\s*(.*?)\\s*$");
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(f))) {
            for (String line; (line = r.readLine()) != null; ) {
                java.util.regex.Matcher mm = p.matcher(line);
                if (mm.matches()) m.put(mm.group(1), mm.group(2).replace("\"", ""));
            }
        } catch (java.io.IOException ignored) {}
        return m;
    }

    // ------------------------------------------------------------------- plumbing
    private interface Job { String run() throws Exception; }

    private boolean warmingMods;

    /** Read the mods refresh() could not, off the UI thread, then refresh again. */
    private void warmMods() {
        if (warmingMods) return;
        warmingMods = true;
        new Thread(() -> {
            long t0 = android.os.SystemClock.uptimeMillis();
            try { library.warm(); } catch (Throwable t) { android.util.Log.w("FF7Recomp", "mod info: " + t); }
            android.util.Log.i("FF7Recomp", "mod info read in the background: " + (android.os.SystemClock.uptimeMillis() - t0) + " ms");
            runOnUiThread(() -> {
                warmingMods = false;
                if (!isFinishing() && !isDestroyed()) refresh();
            });
        }, "mod-info").start();
    }

    private void background(Job job) {
        busy = true;
        // Play stays tappable: it opens the Play page, whose rows say why the game cannot start yet.
        // It was disabled here and, since the redesign, never enabled again (GitHub #175).
        new Thread(() -> {
            String msg;
            try { msg = job.run(); } catch (Exception e) { msg = "Failed: " + e.getMessage(); }
            final String m = msg;
            runOnUiThread(() -> {
                busy = false;
                refresh();
                if (m != null) toastDialog(m);
            });
        }).start();
    }

    private void progress(String what) {
        runOnUiThread(() -> status.setText(what + "…"));
    }

    /** Quit (GitHub #42): the launcher closes; a game still running is closed too, if you say so. */
    private void quitApp() {
        int pid = TestControl.gamePid(this);
        if (pid <= 0) { finishAndRemoveTask(); return; }
        ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setMessage("The game is still running. Close it too? Anything since your last save is lost.")
                .setPositiveButton("Close both", (d, w) -> {
                    android.os.Process.killProcess(pid);
                    finishAndRemoveTask();
                })
                .setNegativeButton("Cancel", null).show());
    }

    private void toastDialog(String msg) {
        if (msg.startsWith("Failed") || msg.startsWith("Not ")) sound(Sfx.ERROR);
        ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setMessage(msg).setPositiveButton("OK", null).show());
    }

    /** The pad: A confirms, B goes back, Start plays (D-pad focus navigation is Android's). */
    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int code = e.getKeyCode();
        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            if (isNav(code)) lastNavKey = System.currentTimeMillis();
            else if ((code == KeyEvent.KEYCODE_BUTTON_B || code == KeyEvent.KEYCODE_BACK) && e.getRepeatCount() == 0) sound(Sfx.CANCEL);
        }
        if (code == KeyEvent.KEYCODE_BUTTON_A)
            return super.dispatchKeyEvent(new KeyEvent(e.getDownTime(), e.getEventTime(), e.getAction(), KeyEvent.KEYCODE_DPAD_CENTER, e.getRepeatCount()));
        if (code == KeyEvent.KEYCODE_BUTTON_B)
            return super.dispatchKeyEvent(new KeyEvent(e.getDownTime(), e.getEventTime(), e.getAction(), KeyEvent.KEYCODE_BACK, e.getRepeatCount()));
        if ((code == KeyEvent.KEYCODE_BUTTON_L1 || code == KeyEvent.KEYCODE_BUTTON_R1) && TABS.containsKey(page) && TABS.get(page).length > 1) {
            if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) {
                int n = TABS.get(page).length, t = tabs.containsKey(page) ? tabs.get(page) : 0;
                sound(Sfx.CURSOR);
                search = "";
                showTab(page, (t + (code == KeyEvent.KEYCODE_BUTTON_R1 ? 1 : n - 1)) % n);
            }
            return true;
        }
        if (code == KeyEvent.KEYCODE_BUTTON_START) {
            if (e.getAction() == KeyEvent.ACTION_UP) play();
            return true;
        }
        return super.dispatchKeyEvent(e);
    }

    private static boolean isNav(int code) {
        return code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN
                || code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT || code == KeyEvent.KEYCODE_TAB;
    }

    private void hideSystemBars() {
        Compat.hideSystemBars(getWindow());
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        shadow(t);
        return t;
    }

    /** FF7's menu text: a hard drop shadow down and to the right. */
    private void shadow(TextView t) {
        float d = getResources().getDisplayMetrics().density;
        t.setShadowLayer(1.2f * d, 1.4f * d, 1.4f * d, 0xE0000000);
    }

    /** A window: diagonal blue gradient, light outer border, darker inner line. */
    private android.graphics.drawable.Drawable window(int top, int bottom, int cornerDp) {
        GradientDrawable fill = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[] { top, bottom });
        fill.setCornerRadius(dp(cornerDp));
        fill.setStroke(dp(2), 0xFFE2E6F0);
        GradientDrawable inner = new GradientDrawable();
        inner.setColor(0);
        inner.setCornerRadius(Math.max(0, dp(cornerDp) - dp(2)));
        inner.setStroke(Math.max(1, dp(1)), 0xFF4C5576);
        android.graphics.drawable.LayerDrawable l = new android.graphics.drawable.LayerDrawable(
                new android.graphics.drawable.Drawable[] { fill, inner });
        l.setLayerInset(1, dp(2), dp(2), dp(2), dp(2));
        return l;
    }

    /** A command in the menu window: plain text, the glove cursor points at it. which: the page
     *  it shows, or null for Play. */
    /** Settings > Display > Launcher rotation (#117): landscape only, or with the device (and
     *  Android's own rotation lock). */
    private void applyLauncherRotation() {
        setRequestedOrientation(prefs.getBoolean("launcher_rotate", false)
                ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_FULL_USER
                : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        arrangeLauncher(c.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT);
    }

    /** Landscape: the menu column on the left of the page. Portrait (#117): the menu as a row
     *  across the top (scrolling sideways), the page below it. */
    private void arrangeLauncher(boolean portrait) {
        if (launcherRoot == null) return;
        if (portrait == launcherPortrait && launcherRoot.getChildCount() > 0) return;
        launcherPortrait = portrait;
        launcherRoot.removeAllViews();
        if (launcherSide.getParent() != null) ((ViewGroup) launcherSide.getParent()).removeView(launcherSide);
        for (LinearLayout r : new LinearLayout[] { mainMenu, settingsSide, settingsToc }) {
            r.setOrientation(portrait ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
            for (int i = 0; i < r.getChildCount(); i++) {
                View v = r.getChildAt(i);
                ViewGroup.LayoutParams lp = v.getLayoutParams();
                if (lp == null) continue;
                lp.width = portrait ? ViewGroup.LayoutParams.WRAP_CONTENT : ViewGroup.LayoutParams.MATCH_PARENT;
                v.setLayoutParams(lp);
            }
        }
        int menuW = portrait ? ViewGroup.LayoutParams.WRAP_CONTENT : dp(smallScreen ? 152 : 200);
        for (LinearLayout r : new LinearLayout[] { mainMenu, settingsSide }) {
            ViewGroup.LayoutParams lp = r.getLayoutParams();
            if (lp != null) { lp.width = menuW; r.setLayoutParams(lp); }
        }
        launcherSide.setPadding(0, 0, 0, portrait ? (smallScreen ? dp(6) : dp(10)) : 0);
        launcherRoot.setOrientation(portrait ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        if (portrait) {
            if (sideScrollH == null) {
                sideScrollH = new android.widget.HorizontalScrollView(this);
                sideScrollH.setHorizontalScrollBarEnabled(false);
            }
            sideScrollH.addView(launcherSide);
            launcherRoot.addView(sideScrollH, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            launcherRoot.addView(launcherRight, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        } else {
            sideScroll.addView(launcherSide);
            launcherRoot.addView(launcherRight, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
            launcherRoot.addView(sideScroll, new LinearLayout.LayoutParams(dp(smallScreen ? 160 : 214), ViewGroup.LayoutParams.MATCH_PARENT));
        }
    }

    private Button menuItem(String label, String which) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(smallScreen ? 13 : 16);
        b.setSingleLine(true);
        b.setTextColor(new android.content.res.ColorStateList(
                new int[][] { { -android.R.attr.state_enabled }, {} }, new int[] { 0xFF7F88AE, TEXT }));
        shadow(b);
        b.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        b.setBackground(null);
        b.setPadding(dp(4), 0, dp(4), 0);
        b.setCompoundDrawablesRelativeWithIntrinsicBounds(new HandCursor(getResources().getDisplayMetrics().density), null, null, null);
        b.setCompoundDrawablePadding(dp(6));
        b.setStateListAnimator(null);
        b.setFocusable(true);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setOnClickListener(v -> { if (which == null) play(); else show(which); });
        b.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                dp(which == null ? (smallScreen ? 34 : 42) : (smallScreen ? 28 : 34))));
        if (which != null) nav.put(which, b);
        return b;
    }

    // ------------------------------------------------------------- the launcher's shell (2.0.59)
    // Seven entries on the right as in FF7's own menu; a help line at the top that explains what the
    // hand is on; a page's tabs under it (L1 / R1); rows that show their value and open the choices.
    // The settings themselves are the ones settingsPage() has always made: sections() shows a group
    // of them and compact() moves their explanations into the help line (the user, 2026-12-19: "the
    // options are hard to find and traverse ... especially the hotkeys").

    private static final java.util.Map<String, String[]> TABS = new java.util.HashMap<>();
    private static final java.util.Map<String, String[]> OLD_PAGES = new java.util.HashMap<>();
    private static final java.util.Map<String, String> PAGE_HELP = new java.util.HashMap<>();
    static {
        TABS.put("play", new String[] { "Play" });
        TABS.put("mods", new String[] { "Installed", "Get mods", "Downloads", "Options" });
        TABS.put("saves", new String[] { "Saves" });
        TABS.put("settings", new String[] { "Picture", "Speed", "Game rules", "Second screen", "Sound and text", "Start", "Storage" });
        TABS.put("controls", new String[] { "Shortcuts", "Buttons", "On-screen" });
        TABS.put("game", new String[] { "Files", "Achievements" });
        TABS.put("help", new String[] { "Report a problem", "About" });
        OLD_PAGES.put("catalog", new String[] { "mods", "1" });
        OLD_PAGES.put("downloads", new String[] { "mods", "2" });
        OLD_PAGES.put("states", new String[] { "saves", "0" });
        OLD_PAGES.put("achievements", new String[] { "game", "1" });
        OLD_PAGES.put("report", new String[] { "help", "0" });
        PAGE_HELP.put("play", "Start the game, or see at a glance how it will start.");
        PAGE_HELP.put("mods", "Your mods, new ones from the catalogs, downloads, and where mods are kept.");
        PAGE_HELP.put("saves", "Save states and the game's own save files.");
        PAGE_HELP.put("settings", "Every setting, in seven groups. L1 and R1 switch groups; Search finds any of them.");
        PAGE_HELP.put("controls", "Every button shortcut in one list, the controller's buttons, and the on-screen controls.");
        PAGE_HELP.put("game", "Your copy of FF7: its files and build, Steam, and achievements.");
        PAGE_HELP.put("help", "Something wrong, what is new, and leaving.");
    }
    /** Settings' groups: the headings settingsPage() makes, in each tab. */
    private static final String[][] SETTING_GROUPS = {
        { "Display", "RetroArch shaders", "Frame generation" }, { "Frame rate", "Performance" }, { "Game boosters", "Game options" },
        { "Screen" }, { "Language", "Sound" }, { "Start", "Updates" }, { "Storage" } };
    private final java.util.Map<String, Integer> tabs = new java.util.HashMap<>();
    private final java.util.Map<View, String> helps = new java.util.WeakHashMap<>();
    private String search = "", tabsShown;

    /** The tabs over the page, for its current tab (rebuilt only when they change: the search box keeps its keyboard). */
    private void buildTabs() {
        if (tabBar == null) return;
        String[] names = TABS.get(page);
        int cur = tabs.containsKey(page) ? tabs.get(page) : 0;
        int n = queue == null ? 0 : queue.pendingCount();
        String key = page + "/" + cur + "/" + n;
        if (key.equals(tabsShown)) return;
        tabsShown = key;
        tabBar.removeAllViews();
        if (names == null || names.length < 2) { tabBar.setVisibility(View.GONE); return; }
        tabBar.setVisibility(View.VISIBLE);
        tabBar.setPadding(dp(8), 0, dp(8), dp(smallScreen ? 2 : 6));
        // the tabs scroll in a strip of their own, which always shows the one open: Settings' seven
        // and its search box ran past the edge on a 1920-pixel screen, and Start, Storage and the
        // search box could not be seen
        // L1 and R1 stay at the strip's two ends as the pad's buttons, whatever is scrolled (the user:
        // "very off": small, jammed against the tabs, and scrolled away with them); a touch works too
        final int count = names.length;
        final int reserve = dp(smallScreen ? 44 : 56) + ("settings".equals(page) ? dp(smallScreen ? 112 : 152) : 0);
        HorizontalScrollView strip = new HorizontalScrollView(this) {
            @Override protected void onMeasure(int w, int h) {   // as wide as its tabs, leaving R1 and the search box their room
                int avail = Math.max(0, MeasureSpec.getSize(w) - reserve);
                super.onMeasure(MeasureSpec.makeMeasureSpec(avail, MeasureSpec.AT_MOST), h);
            }
        };
        strip.setHorizontalScrollBarEnabled(false);
        strip.setFillViewport(false);
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        strip.addView(row);
        tabBar.addView(shoulder("L1", () -> showTab(page, (cur + count - 1) % count)));
        tabBar.addView(strip, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        View shown = null;
        for (int i = 0; i < names.length; i++) {
            final int t = i;
            String label = names[i].equals("Downloads") && n > 0 ? "Downloads (" + n + ")" : names[i];
            TextView b = text(label, smallScreen ? 13 : 16, i == cur ? TEXT : DIM);
            if (i == cur) {
                b.setTypeface(Typeface.DEFAULT_BOLD);
                b.setBackground(window(0x40FFFFFF, 0x20FFFFFF, 6));
            }
            b.setPadding(dp(smallScreen ? 8 : 12), dp(4), dp(smallScreen ? 8 : 12), dp(4));
            b.setOnClickListener(v -> { sound(Sfx.CURSOR); search = ""; showTab(page, t); });
            row.addView(b);
            if (i == cur) shown = b;
        }
        tabBar.addView(shoulder("R1", () -> showTab(page, (cur + 1) % count)));
        final View open = shown;
        if (open != null) strip.post(() -> {
            int left = open.getLeft() - dp(40), right = open.getRight() + dp(40);
            if (left < strip.getScrollX()) strip.scrollTo(Math.max(0, left), 0);
            else if (right > strip.getScrollX() + strip.getWidth()) strip.scrollTo(right - strip.getWidth(), 0);
        });
        if ("settings".equals(page)) {
            EditText q = new EditText(this);
            q.setHint("Search");
            q.setSingleLine(true);
            q.setTextSize(smallScreen ? 13 : 15);
            q.setText(search);
            q.addTextChangedListener(new android.text.TextWatcher() {
                @Override public void beforeTextChanged(CharSequence c, int a, int b, int d) { }
                @Override public void onTextChanged(CharSequence c, int a, int b, int d) { }
                @Override public void afterTextChanged(android.text.Editable e) { search = e.toString().trim(); refresh(); }
            });
            helps.put(q, "Type part of a setting's name: every group is searched.");
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(smallScreen ? 100 : 140), ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMarginStart(dp(12));
            tabBar.addView(q, lp);
            theme(q);
        }
    }

    /** L1 / R1 beside the tabs: the pad's shoulder buttons, drawn as small keys; a touch switches tabs too. */
    private TextView shoulder(String name, Runnable go) {
        TextView k = text(name, smallScreen ? 11 : 13, TEXT);
        k.setTypeface(Typeface.DEFAULT_BOLD);
        k.setGravity(Gravity.CENTER);
        k.setBackground(window(0x30FFFFFF, 0x18FFFFFF, 6));
        k.setPadding(dp(smallScreen ? 6 : 8), dp(2), dp(smallScreen ? 6 : 8), dp(2));
        k.setOnClickListener(v -> { sound(Sfx.CURSOR); search = ""; go.run(); });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(4), 0, dp(4), 0);
        k.setLayoutParams(lp);
        return k;
    }

    /** The help line: what the focused row is for; else the page's own line. */
    private void showHelp(View v) {
        if (helpLine == null) return;
        String h = null;
        for (java.util.Map.Entry<String, Button> e : nav.entrySet()) if (e.getValue() == v) h = PAGE_HELP.get(e.getKey());
        for (View c = v; h == null && c != null; c = c.getParent() instanceof View ? (View) c.getParent() : null) h = helps.get(c);
        if (h == null) h = PAGE_HELP.get(page);
        helpLine.setText(h == null ? "" : h);
    }

    /** One row: a name, its value at the right; A (or a touch) does the rest. */
    private LinearLayout valueRow(String name, String value, String help, View.OnClickListener l) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(smallScreen ? 36 : 44));
        row.setPadding(dp(10), dp(4), dp(10), dp(4));
        row.setFocusable(true);
        row.setClickable(true);
        GradientDrawable hot = new GradientDrawable();
        hot.setColor(0x40FFFFFF);
        hot.setStroke(Math.max(1, dp(1)), 0xFFE2E6F0);
        hot.setCornerRadius(dp(6));
        android.graphics.drawable.StateListDrawable sl = new android.graphics.drawable.StateListDrawable();
        sl.addState(new int[] { android.R.attr.state_focused }, hot);
        sl.addState(new int[] { android.R.attr.state_pressed }, hot);
        sl.addState(new int[] {}, new android.graphics.drawable.ColorDrawable(0));
        row.setBackground(sl);
        TextView n = text(name, smallScreen ? 14 : 16, TEXT);
        row.addView(n, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView val = text(value == null ? "" : value, smallScreen ? 14 : 16, ACCENT);
        val.setGravity(Gravity.END);
        val.setTag("value");
        row.addView(val);
        if (l != null) row.setOnClickListener(l);
        if (help != null && !help.isEmpty()) helps.put(row, help);
        return row;
    }

    private TextView subHeading(String s) {
        TextView t = text(s, smallScreen ? 13 : 15, ACCENT);
        t.setPadding(dp(10), dp(12), 0, dp(4));
        return t;
    }

    /** The settings that are under these headings in settingsPage(), with their explanations in the help line. */
    private View sections(String... names) {
        java.util.Set<String> want = new java.util.HashSet<>(java.util.Arrays.asList(names));
        tocHeadings = new java.util.ArrayList<>();
        View page = settingsPage();
        java.util.List<TextView> heads = tocHeadings;
        tocHeadings = null;
        LinearLayout col = (LinearLayout) ((ScrollView) page).getChildAt(0);
        String cur = null;
        int hide = 0;
        for (int i = 0; i < col.getChildCount(); i++) {
            View c = col.getChildAt(i);
            for (TextView h : heads) if (h == c || isIn(h, c)) cur = h.getText().toString();
            boolean on = cur != null && want.contains(cur);
            // the hotkeys are in Controls > Shortcuts now
            if (c instanceof TextView && "Hotkeys".contentEquals(((TextView) c).getText())) hide = 3;
            // the panels' button is in Controls > Shortcuts
            if (c instanceof TextView && ((TextView) c).getText().toString().startsWith("Open the panels with")) hide = 2;
            if (hide > 0) { hide--; on = false; }
            c.setVisibility(on ? View.VISIBLE : View.GONE);
        }
        compactGroup(col, null);
        return page;
    }

    /** Every setting whose name or explanation has the searched words. */
    private View searchPage() {
        java.util.List<String> all = new java.util.ArrayList<>();
        for (String[] g : SETTING_GROUPS) all.addAll(java.util.Arrays.asList(g));
        all.add("Controller");
        all.add("On-screen controls");
        View page = sections(all.toArray(new String[0]));
        LinearLayout col = (LinearLayout) ((ScrollView) page).getChildAt(0);
        String q = search.toLowerCase(java.util.Locale.ROOT);
        TextView head = null;
        boolean any = false, found = false;
        for (int i = 0; i < col.getChildCount(); i++) {
            View c = col.getChildAt(i);
            if (c.getVisibility() != View.VISIBLE) continue;
            if (c instanceof TextView && !(c instanceof Button) && ((TextView) c).getTextSize() >= dp(smallScreen ? 17 : 20)) {
                if (head != null) head.setVisibility(any ? View.VISIBLE : View.GONE);
                head = (TextView) c;
                any = false;
                continue;
            }
            boolean match = matches(c, q);
            c.setVisibility(match ? View.VISIBLE : View.GONE);
            any |= match;
            found |= match;
        }
        if (head != null) head.setVisibility(any ? View.VISIBLE : View.GONE);
        if (!found) col.addView(text("No setting by that name", 16, DIM), 0);
        return page;
    }

    private boolean matches(View v, String q) {
        String h = helps.get(v);
        if (h != null && h.toLowerCase(java.util.Locale.ROOT).contains(q)) return true;
        if (v instanceof TextView && ((TextView) v).getText().toString().toLowerCase(java.util.Locale.ROOT).contains(q)) return true;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) if (matches(g.getChildAt(i), q)) return true;
        }
        return false;
    }

    private View compact(View v) { return v; }

    /** In a settings column: the explanations (dim lines, an option's second line) go to the help line,
     *  and a list of choices becomes one row with its value that opens them. */
    private void compactGroup(ViewGroup g, String inherited) {
        String pending = inherited;
        TextView label = null;
        if (g instanceof LinearLayout && g.getParent() instanceof ScrollView) lastHeading = null;
        for (int i = 0; i < g.getChildCount(); i++) {
            View c = g.getChildAt(i);
            if (c.getVisibility() != View.VISIBLE) continue;
            if (c instanceof RadioGroup) {
                RadioGroup rg = (RadioGroup) c;
                String title = "Choose", more = pending;
                if (label != null) {
                    String[] t = label.getText().toString().split("\n", 2);
                    title = t[0];
                    if (t.length > 1) more = t[1] + (pending != null ? " " + pending : "");
                    label.setVisibility(View.GONE);
                } else {
                    String first = rg.getChildCount() > 0 && rg.getChildAt(0) instanceof RadioButton ? choiceName((RadioButton) rg.getChildAt(0)) : "";
                    title = UNNAMED.containsKey(first) ? UNNAMED.get(first) : !headingUsed && lastHeading != null ? lastHeading : guessTitle(rg);
                    headingUsed = true;
                    if (title.equals("?")) android.util.Log.i("FF7Recomp", "a list without a name: " + guessTitle(rg));
                }
                LinearLayout row = choiceRowFor(rg, title, more);
                rg.setVisibility(View.GONE);
                g.addView(row, i + 1);
                i++;
                label = null;
                pending = null;
                continue;
            }
            if (c instanceof android.widget.CompoundButton) {
                android.widget.CompoundButton cb = (android.widget.CompoundButton) c;
                String[] t = cb.getText().toString().split("\n", 2);
                if (t.length > 1) cb.setText(t[0]);
                String h = t.length > 1 ? t[1] : null;
                if (pending != null) h = h == null ? pending : h + " " + pending;
                if (h != null) helps.put(cb, h);
                label = null;
                continue;
            }
            if (c instanceof Button || c instanceof EditText) {
                if (pending != null) helps.put(c, pending);
                continue;
            }
            if (c instanceof TextView) {
                TextView tv = (TextView) c;
                if (tv.getTextSize() >= dp(smallScreen ? 17 : 20)) { pending = null; label = null; lastHeading = tv.getText().toString(); headingUsed = false; continue; }   // a heading
                if (tv.getCurrentTextColor() == DIM && tv.getTextSize() <= dp(15) * 1.05f) {
                    pending = pending == null ? tv.getText().toString() : pending + " " + tv.getText();
                    tv.setVisibility(View.GONE);
                    continue;
                }
                // a name with its explanation under it, not over a list (Sharpen: off): the explanation goes to the help line
                View next = null;
                for (int k = i + 1; k < g.getChildCount() && next == null; k++) if (g.getChildAt(k).getVisibility() == View.VISIBLE) next = g.getChildAt(k);
                String[] two = tv.getText().toString().split("\n", 2);
                if (two.length > 1 && !(next instanceof RadioGroup) && tv.getCurrentTextColor() == TEXT) {
                    tv.setText(two[0]);
                    tv.setPadding(dp(10), tv.getPaddingTop(), 0, tv.getPaddingBottom());
                    pending = pending == null ? two[1] : two[1] + " " + pending;
                    continue;
                }
                label = tv;
                continue;
            }
            if (c instanceof ViewGroup) {
                compactGroup((ViewGroup) c, pending);
                if (pending != null && c.isFocusable()) helps.put(c, pending);
                label = null;
            }
        }
    }

    private String lastHeading;
    private boolean headingUsed;
    /** Lists settingsPage() makes without a name of their own, by their first choice. */
    private static final java.util.Map<String, String> UNNAMED = new java.util.HashMap<>();
    static {
        UNNAMED.put("4:3", "Picture shape");
        UNNAMED.put("No rumble", "Rumble");
        UNNAMED.put("Original", "Frame rate");
        UNNAMED.put("Cooler", "Performance");
        UNNAMED.put("Off", "Open the panels with");
        UNNAMED.put("Classic", "CRT style");
        UNNAMED.put("1× speed", "Speed at start");
        UNNAMED.put("Normal", "When you press Play");
    }

    private static String guessTitle(RadioGroup rg) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < rg.getChildCount() && i < 3; i++)
            if (rg.getChildAt(i) instanceof RadioButton) b.append(i > 0 ? " / " : "").append(choiceName((RadioButton) rg.getChildAt(i)));
        return b.toString();
    }

    private static String choiceName(RadioButton rb) {
        String s = rb.getText().toString().split("\n", 2)[0];
        int at = s.indexOf("   ");
        s = (at > 0 ? s.substring(0, at) : s).trim();
        // "Balanced: the screen's resolution (recommended)" is "Balanced"; "4:3, original" is "4:3"
        for (String cut : new String[] { ": ", " (", ", " }) { int k = s.indexOf(cut); if (k > 0) s = s.substring(0, k); }
        return s.trim();
    }

    private static String choiceNote(RadioButton rb) {
        String s = rb.getText().toString();
        String[] t = s.split("\n", 2);
        String first = t[0], name = choiceName(rb), more = t.length > 1 ? t[1] : "";
        int at = first.indexOf("   ");
        if (at > 0) { more = (first.substring(at).trim() + " " + more).trim(); first = first.substring(0, at); }
        String rest = first.length() > name.length() ? first.substring(name.length()).replaceFirst("^[:,]\\s*", "").trim() : "";
        return (rest + (rest.isEmpty() || more.isEmpty() ? "" : ". ") + more).trim();
    }

    /** One row for a list of choices: its name, the one in use; A opens the list (each with its note). */
    private LinearLayout choiceRowFor(RadioGroup rg, String title, String help) {
        final java.util.List<RadioButton> rbs = new java.util.ArrayList<>();
        for (int i = 0; i < rg.getChildCount(); i++) if (rg.getChildAt(i) instanceof RadioButton) rbs.add((RadioButton) rg.getChildAt(i));
        String now = "";
        for (RadioButton rb : rbs) if (rb.isChecked()) now = choiceName(rb);
        final LinearLayout[] row = new LinearLayout[1];
        row[0] = valueRow(title, now, help, v -> {
            CharSequence[] items = new CharSequence[rbs.size()];
            int at = -1;
            for (int k = 0; k < rbs.size(); k++) {
                RadioButton rb = rbs.get(k);
                String note = choiceNote(rb);
                android.text.SpannableString t = new android.text.SpannableString(choiceName(rb) + (note.isEmpty() ? "" : "\n" + note));
                if (!note.isEmpty()) {
                    t.setSpan(new android.text.style.ForegroundColorSpan(DIM), t.length() - note.length(), t.length(), 0);
                    t.setSpan(new android.text.style.RelativeSizeSpan(0.8f), t.length() - note.length(), t.length(), 0);
                }
                items[k] = t;
                if (rb.isChecked()) at = k;
            }
            ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle(title)
                    .setSingleChoiceItems(items, at, (d, which) -> {
                        d.dismiss();
                        RadioButton rb = rbs.get(which);
                        if (!rb.isChecked()) { rb.performClick(); rb.setChecked(true); }
                        View val = row[0].findViewWithTag("value");
                        if (val instanceof TextView) ((TextView) val).setText(choiceName(rb));
                        updateStatus();
                    }).setNegativeButton("Cancel", null).show());
        });
        return row[0];
    }

    // ---- Play ------------------------------------------------------------------------------
    private View playPage() {
        LinearLayout col = column();
        // GitHub #156: rows that could not start the game were disabled, which on a touch screen looked
        // the same as enabled and did nothing when tapped (the reason was only in the help line, which a
        // tap never shows). They stay tappable now, dimmed, and say why with the way to fix it.
        final String why = playBlocked();
        LinearLayout go = playRow("Play", "", why, "Starts the game as Settings > Start says.", null);
        ((TextView) go.getChildAt(0)).setTextSize(smallScreen ? 18 : 22);
        ((TextView) go.getChildAt(0)).setTypeface(Typeface.DEFAULT_BOLD);
        col.addView(go);
        col.addView(playRow("Continue", "your newest save", why, "Straight into your newest save, past the title.", "continue"));
        col.addView(playRow("New game", "", why, "A new game from the beginning.", "newgame"));
        col.addView(playRow("Resume a save state", "the slot in use", why, "Loads the save state in the slot in use. Saves has all of them.", "resume"));
        col.addView(subHeading("How it will start"));
        col.addView(valueRow("Frame rate", fpsName(prefs.getInt("fps", 3)), "Settings > Speed.", v -> showTab("settings", 1)));
        boolean second = prefs.getBoolean("bottom_screen", true);
        col.addView(valueRow("Second screen", !second ? "Off" : prefs.getBoolean("ds_view", true) ? "DS view" : "Panels", "Settings > Second screen.", v -> showTab("settings", 3)));
        col.addView(valueRow("Random battles", prefs.getBoolean("no_encounters", false) ? "Off" : "On", "Settings > Game rules.", v -> showTab("settings", 2)));
        col.addView(valueRow("Battle+", prefs.getBoolean("battle_plus", false) ? "On" : "Off", "Settings > Game rules.", v -> showTab("settings", 2)));
        col.addView(valueRow("Speed", speedText(boosterSpeed10()) + "×", "Settings > Game rules.", v -> showTab("settings", 2)));
        col.addView(valueRow("Mods", library.enabledCount() + " of " + library.mods.size() + " on", "Mods > Installed.", v -> showTab("mods", 0)));
        col.addView(subHeading("Leave"));
        col.addView(valueRow("Quit", "", "Closes FF7Recomp (also in Help > About).", v -> quitApp()));   // #156
        return scroll(col);
    }

    /** Why Play can't start the game right now, or null when it can. */
    private String playBlocked() {
        if (busy) return "Wait for the work in progress to finish first.";
        if (!install.hasGame()) return "Your copy of FF7 isn't set up yet: Game > Files.";
        if (GameBuild.running) return "The game is being built for this device: Game > Files shows how far it is.";
        if (JobService.running != null) return "Wait for the work in progress to finish first.";
        if (!build.built()) return build.relinkOnly() ? "The game needs a quick update first: Game > Files > Update the game."
                : "The game isn't built for this device yet: Game > Files.";
        return null;
    }

    private LinearLayout playRow(String name, String value, final String why, String help, final String how) {
        LinearLayout row = valueRow(name, value, why != null ? why : help, v -> {
            String w = playBlocked();
            if (w == null) { play(how); return; }
            sound(Sfx.ERROR);
            android.widget.Toast.makeText(this, w, android.widget.Toast.LENGTH_LONG).show();
            if (!busy && JobService.running == null) show("game");
        });
        if (why != null) row.setAlpha(0.5f);
        return row;
    }

    // ---- Controls > Shortcuts ----------------------------------------------------------------
    /** Every button combination in one list. The engine's own (L3 then a button, Select with a button) stay;
     *  each action can also have one button of its own (#149). */
    private View shortcutsPage() {
        LinearLayout col = column();
        final java.util.Map<Integer, Integer> keys = Hotkeys.read(prefs);
        col.addView(subHeading("In the game"));
        Object[][] rows = {
            { "Speed up / down", "L3 then R1 / L1", Hotkeys.SPEED },
            { "Slow motion", "", Hotkeys.SLOW },
            { "Random battles on / off", "L3 then A", Hotkeys.BATTLES },
            { "Battle+ on / off", "L3 then B", Hotkeys.BPLUS },
            { "Auto battle on / off", "", Hotkeys.AUTO },
            { "Auto escape on / off", "", Hotkeys.ESCAPE },
            { "Save state", "Select + L1", Hotkeys.SAVE },
            { "Load state", "Select + R1", Hotkeys.LOAD },
        };
        String own = "A: give it a button of its own as well, such as a handheld's extra button. The game no longer gets that button.";
        for (Object[] r : rows) {
            final int action = (Integer) r[2];
            final String name = (String) r[0];
            Integer key = Hotkeys.keyOf(keys, action);
            String combo = (String) r[1], value = combo.isEmpty() ? (key == null ? "none" : Hotkeys.keyName(key))
                    : combo + (key == null ? "" : "  or  " + Hotkeys.keyName(key));
            col.addView(valueRow(name, value, own, v -> askHotkey(action, name, this::refresh)));
        }
        col.addView(valueRow("Change the slot", "Select + Left / Right", "Which slot Save state and Load state use.", null));
        String[] panelKeys = { "none", "Start", "L3", "R3" };
        int pk = prefs.getInt("panel_key", 0);
        Integer pOwn = Hotkeys.keyOf(keys, Hotkeys.PANELS);
        String pv = pk > 0 && pk < 4 ? panelKeys[pk] : pOwn == null ? "none" : "";
        if (pOwn != null) pv = (pv.isEmpty() ? "" : pv + "  or  ") + Hotkeys.keyName(pOwn);
        col.addView(valueRow("Open or close the panels", pv, "On one screen: the panels over the game, or Side by side's hidden and shown. The game no longer gets that button.", v ->
                ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle("Open or close the panels")
                        .setSingleChoiceItems(new CharSequence[] { "No button", "Start", "L3", "R3", "Another button..." }, pk >= 0 && pk < 4 ? pk : 0, (d, w) -> {
                            d.dismiss();
                            if (w < 4) { prefs.edit().putInt("panel_key", w).apply(); refresh(); }
                            else askHotkey(Hotkeys.PANELS, "Open or close the panels", this::refresh);
                        }).setNegativeButton("Cancel", null).show())));
        Integer dsOwn = Hotkeys.keyOf(keys, Hotkeys.DSVIEW);   // #152
        col.addView(valueRow("Second screen: DS view or panels", dsOwn == null ? "none" : Hotkeys.keyName(dsOwn),
                "Switches the second screen between the DS view and the panels while you play. " + own,
                v -> askHotkey(Hotkeys.DSVIEW, "Second screen: DS view or panels", this::refresh)));
        col.addView(valueRow("Skip a movie", "Start", null, null));
        col.addView(valueRow("Leave the game", "Hold Select + Start", "Back to this launcher. Also on the second screen: More (DS view) or Extras (panels).", null));
        col.addView(subHeading("Buttons of their own"));
        col.addView(valueRow("Remove them all", "", "Every action back to its combination only.", v -> { prefs.edit().remove("hotkeys").apply(); refresh(); }));
        boolean note = prefs.getBoolean("hotkey_note", true);   // #149: the speed badge already says it
        col.addView(valueRow("A note when one is used", note ? "on" : "off", "A short message in the game, such as \"Random battles off\".",
                v -> { prefs.edit().putBoolean("hotkey_note", !note).apply(); refresh(); }));
        return scroll(col);
    }

    // ---- Help > About ------------------------------------------------------------------------
    private View aboutPage() {
        LinearLayout col = column();
        col.addView(valueRow("FF7Recomp", Updater.installedVersion(this), "This app's version.", null));
        col.addView(valueRow("What's new", "", "The release notes on GitHub.", v -> {
            try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/bhuiyah/ff7-recomp-android/releases"))); }
            catch (RuntimeException e) { toastDialog("No browser to open github.com/bhuiyah/ff7-recomp-android/releases"); }
        }));
        col.addView(valueRow("Check for an update", Updater.available != null ? Updater.available.version + " is out" : "", "Settings > Start has the update too.", v -> checkUpdates(true)));
        col.addView(valueRow("Quit", "", "Closes FF7Recomp.", v -> quitApp()));
        return scroll(col);
    }

    /** Checkboxes, radio buttons and text fields inside v, in the window colours. */
    private void theme(View v) {
        if (v.isClickable() || v instanceof Button) {
            v.setSoundEffectsEnabled(false);
            v.setAccessibilityDelegate(clickSound);
        }
        if (v instanceof android.widget.AbsListView)     // dialog lists make their rows later
            ((ViewGroup) v).setOnHierarchyChangeListener(new ViewGroup.OnHierarchyChangeListener() {
                @Override public void onChildViewAdded(View parent, View child) { theme(child); }
                @Override public void onChildViewRemoved(View parent, View child) { }
            });
        if (v instanceof CheckBox || v instanceof RadioButton) {
            android.widget.CompoundButton c = (android.widget.CompoundButton) v;
            c.setButtonTintList(new android.content.res.ColorStateList(
                    new int[][] { { android.R.attr.state_checked }, {} }, new int[] { ACCENT, 0xFFE2E6F0 }));
            c.setTextColor(TEXT);
            shadow(c);
            // a clear mark on the one the controller is on (a faint ripple was all there was:
            // mod options could not be told apart with a D-pad, GitHub #47)
            GradientDrawable hot = new GradientDrawable();
            hot.setColor(0x40FFFFFF);
            hot.setStroke(Math.max(1, dp(1)), 0xFFE2E6F0);
            hot.setCornerRadius(dp(6));
            android.graphics.drawable.StateListDrawable sl = new android.graphics.drawable.StateListDrawable();
            sl.addState(new int[] { android.R.attr.state_focused }, hot);
            sl.addState(new int[] {}, new android.graphics.drawable.ColorDrawable(0));
            c.setBackground(sl);
            if (c.getPaddingRight() < dp(8)) c.setPadding(c.getPaddingLeft(), c.getPaddingTop(), dp(8), c.getPaddingBottom());
        } else if (v instanceof EditText) {
            EditText e = (EditText) v;
            e.setTextColor(TEXT);
            e.setHintTextColor(DIM);
            e.setBackgroundTintList(android.content.res.ColorStateList.valueOf(0xFFE2E6F0));
        } else if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) theme(g.getChildAt(i));
        }
    }

    /** A dialog in a window like the rest of the launcher. */
    private AlertDialog ff(AlertDialog d) {
        if (d.getWindow() != null) {
            android.graphics.drawable.InsetDrawable bg = new android.graphics.drawable.InsetDrawable(window(WIN_TOP, WIN_BOTTOM, 10), dp(16));
            d.getWindow().setBackgroundDrawable(bg);
            theme(d.getWindow().getDecorView());
            cursorOnFocus(d.getWindow().getDecorView());
            if (testW > 0) {   // TestControl SCREEN: the dialog within that screen too
                d.getWindow().setGravity(Gravity.TOP | Gravity.START);
                d.getWindow().setLayout(Math.max(testW, testH), Math.min(testW, testH));
            }
        }
        d.setOnKeyListener((di, code, e) -> {
            if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) {
                if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_BUTTON_B) sound(Sfx.CANCEL);
                else if (isNav(code)) lastNavKey = System.currentTimeMillis();
            }
            return false;
        });
        for (int which : new int[] { AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL }) {
            Button b = d.getButton(which);
            if (b != null) { b.setTextColor(ACCENT); shadow(b); }
        }
        return d;
    }

    private TextView heading(String s) {
        TextView t = text(s, smallScreen ? 18 : 22, TEXT);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, 0, 0, dp(8));
        if (tocHeadings != null) tocHeadings.add(t);
        return t;
    }

    /** Fills the Settings table of contents from the headings the page was built with. */
    private void buildSettingsToc(ScrollView sv) {
        settingsToc.removeAllViews();
        tocEntries.clear();
        tocCurrent = -1;
        final java.util.List<TextView> heads = tocHeadings == null ? new java.util.ArrayList<>() : tocHeadings;
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (final TextView h : heads) {
            String name = h.getText().toString();
            if (!seen.add(name)) continue;   // a heading used twice ("Controller") is listed once
            Button b = new Button(this);
            b.setText(name);
            b.setAllCaps(false);
            b.setTextSize(smallScreen ? 13 : 15);
            b.setSingleLine(true);
            b.setEllipsize(android.text.TextUtils.TruncateAt.END);
            b.setTextColor(DIM);
            shadow(b);
            b.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            b.setBackground(null);
            b.setPadding(dp(smallScreen ? 10 : 14), 0, dp(4), 0);
            b.setStateListAnimator(null);
            b.setFocusable(true);
            b.setMinHeight(0);
            b.setMinimumHeight(0);
            b.setOnClickListener(v -> {
                int y = topIn(h, sv);
                if (y != Integer.MIN_VALUE) sv.smoothScrollTo(0, Math.max(0, y - dp(4)));
            });
            b.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(smallScreen ? 26 : 32)));
            b.setTag(h);
            settingsToc.addView(b);
            tocEntries.add(b);
        }
        theme(settingsToc);
        sv.post(() -> markSettingsToc(sv, sv.getScrollY()));
    }

    /** Highlights the section whose heading was passed last (the one being read). */
    private void markSettingsToc(ScrollView sv, int scrollY) {
        int cur = 0;
        boolean atEnd = sv.getChildCount() > 0 && scrollY + sv.getHeight() >= sv.getChildAt(0).getHeight() - dp(2);
        for (int i = 0; i < tocEntries.size(); i++) {
            int y = topIn((View) tocEntries.get(i).getTag(), sv);
            if (y != Integer.MIN_VALUE && y <= scrollY + dp(24)) cur = i;
        }
        if (atEnd && scrollY > 0) cur = tocEntries.size() - 1;   // the last short section can't reach the top
        if (tocEntries.isEmpty() || cur == tocCurrent) return;
        tocCurrent = cur;
        for (int i = 0; i < tocEntries.size(); i++) {
            Button b = tocEntries.get(i);
            b.setTextColor(i == cur ? ACCENT : DIM);
            b.setTypeface(i == cur ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        }
        // the left menu scrolls along when the list is taller than the screen
        Button c = tocEntries.get(cur);
        if (c.getHeight() > 0) c.requestRectangleOnScreen(new android.graphics.Rect(0, -dp(8), c.getWidth(), c.getHeight() + dp(8)), false);
    }

    private Button button(String label, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(smallScreen ? 15 : 17);
        b.setTextColor(new android.content.res.ColorStateList(
                new int[][] { { -android.R.attr.state_enabled }, {} }, new int[] { 0xFF8088A8, Color.WHITE }));
        shadow(b);
        b.setStateListAnimator(null);
        android.graphics.drawable.StateListDrawable sl = new android.graphics.drawable.StateListDrawable();
        sl.addState(new int[] { android.R.attr.state_focused }, window(HOT_TOP, HOT_BOTTOM, 6));
        sl.addState(new int[] { android.R.attr.state_pressed }, window(HOT_TOP, HOT_BOTTOM, 6));
        sl.addState(new int[] {}, window(BTN_TOP, BTN_BOTTOM, 6));
        b.setBackground(sl);
        b.setFocusable(true);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(4), dp(8), dp(4));
        b.setLayoutParams(lp);
        return b;
    }

    /** A row's button, as small as its label. */
    private Button compact(Button b) {
        b.setTextSize(14);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setPadding(dp(14), dp(8), dp(14), dp(8));
        return b;
    }

    private Button small(String label, View.OnClickListener l) {
        Button b = button(label, l);
        b.setTextSize(smallScreen ? 14 : 15);
        if (smallScreen) {
            b.setMinWidth(0);
            b.setMinimumWidth(0);
            b.setPadding(dp(12), b.getPaddingTop(), dp(12), b.getPaddingBottom());
        }
        return b;
    }

    /** Buttons side by side, going on to the next line when they don't fit rather than being
     *  squeezed or cut off (GitHub #47). */
    private ViewGroup buttonRow() {
        return new FlowRow(this);
    }

    /** A line's details and its buttons: side by side, or on a small screen the buttons under the
     *  details, which then keep the whole width. */
    private LinearLayout details(View info, View buttons) {
        LinearLayout r = smallScreen ? column() : row();
        if (smallScreen) {
            r.addView(info, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            r.addView(buttons, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        } else {
            r.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            r.addView(buttons, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        return r;
    }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    private View space(int h) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, dp(h)));
        return v;
    }

    /** A title (first line bold-ish, the rest the explanation) over a row of choices, kept as the
     *  int launcher setting `key` (#98). */
    private LinearLayout choiceRow(String title, String[] names, int[] values, String key, int def) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        TextView label = new TextView(this);
        label.setText(title);
        label.setTextColor(TEXT);
        label.setTextSize(16);
        label.setPadding(0, dp(8), 0, 0);
        box.addView(label);
        RadioGroup group = new RadioGroup(this);
        group.setOrientation(RadioGroup.HORIZONTAL);
        int cur = prefs.getInt(key, def);
        for (int i = 0; i < names.length; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(View.generateViewId());
            rb.setText(names[i]);
            rb.setTextColor(TEXT);
            rb.setTextSize(16);
            final int v = values[i];
            rb.setOnClickListener(x -> prefs.edit().putInt(key, v).apply());
            group.addView(rb);
            if (v == cur) rb.setChecked(true);
        }
        box.addView(group);
        return box;
    }

    /** A Game boosters row: 1x / 2x / 5x / 10x, kept in the launcher setting `key`. */
    private void multiplierRow(LinearLayout col, String title, String key) {
        col.addView(text(title, 16, TEXT));
        RadioGroup gg = new RadioGroup(this);
        gg.setOrientation(LinearLayout.HORIZONTAL);
        int cur = prefs.getInt(key, 1);
        for (int gm : new int[] { 1, 2, 5, 10 }) {
            RadioButton rb = new RadioButton(this);
            rb.setText(gm + "×   ");
            rb.setTextColor(TEXT);
            rb.setTextSize(16);
            rb.setId(View.generateViewId());
            final int v = gm;
            rb.setOnClickListener(x -> prefs.edit().putInt(key, v).apply());
            gg.addView(rb);
            if (gm == cur) rb.setChecked(true);
        }
        col.addView(gg);
    }

    private ScrollView scroll(View child) {
        ScrollView s = new ScrollView(this);
        s.addView(child);
        return s;
    }

}
