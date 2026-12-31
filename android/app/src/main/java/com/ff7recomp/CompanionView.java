package com.ff7recomp;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The AYN Thor's bottom screen while the game runs (docs/ROADMAP.md M7): where the party is,
 * play time and gil; a row of tabs (Auto, Materia, Map, Items, Key items, Extras); the party
 * (HP, MP / ATB, Limit) beside the tab's panel; and a touch command deck. Auto picks the panel
 * by itself: the enemies (what Sense would tell) in battle, the map on the world map, the items
 * elsewhere. « hides the party so the panel takes the whole width.
 *
 * State comes from the game ten times a second (src/ffnx_port/companion.cpp); the buttons send
 * a short pad press or a command that the game thread runs (save / load state, boosters).
 * Nothing from the game ships here: names and the map come from the player's own copy.
 */
public class CompanionView extends View {
    static native String nativeState();
    /** The game's snapshot (JSON), for the top screen's booster icons (GameActivity). */
    static String snapshot() { return nativeState(); }
    static native void nativeCommand(int cmd);
    private static native void nativeTap(int buttons);
    private static native void nativeSetArea(int top, int bottom);
    private static native void nativeBattleTap(float x, float y);
    private static native void nativeBattleBack();
    private static native String nativeArtPath(String name);
    /** Where a mod replaces a game file (path relative to the game folder); null if none does. */
    static native String nativeModPath(String rel);
    private static native int[] nativeArtPixels(String path);
    /** The area map's geometry (src/ffnx_port/areamap.cpp), read when the snapshot's map.rev changes. */
    private static native String nativeMapGeometry();

    static final int CMD_SPEED = 1, CMD_SAVE = 2, CMD_LOAD = 3, CMD_BATTLES = 4, CMD_BPLUS = 5, CMD_SLOW = 6, CMD_AUTO = 7, CMD_ESCAPE = 8, CMD_MEMBER = 9, CMD_LEAVE = -1 /* handled here */;   // companion.cpp / boosters.cpp
    private static final int PAD_Y = 0x8000;   // Triangle: the game's main menu

    // FF7's menu colours
    private static final int WHITE = 0xFFFFFFFF, LIGHT = 0xFFDCDCF0, LABEL = 0xFF8FB4E8, DIM = 0xFF8090B0,
            GOLD = 0xFFF5C84A, LOW = 0xFFFFD040, DIVIDER = 0x30FFFFFF;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private JSONObject state = new JSONObject();
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint emoji = new Paint(Paint.ANTI_ALIAS_FLAG);
    private volatile android.graphics.Bitmap worldMap;   // WorldMap: drawn from the game files
    private final Paint mapPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private volatile android.graphics.Bitmap[] portraits;   // Portraits: from the game files
    private final RectF r = new RectF();
    private final SharedPreferences prefs;

    private static final class Button {
        final String label, icon; final int cmd, pad; final RectF box = new RectF();
        Button(String label, String icon, int cmd, int pad) { this.label = label; this.icon = icon; this.cmd = cmd; this.pad = pad; }
    }
    private final Button[] buttons = {
        new Button("Menu", "☰", 0, PAD_Y),
        new Button("Save", "💾", CMD_SAVE, 0),
        new Button("Load", "📂", CMD_LOAD, 0),
        new Button("Speed", "⏩", CMD_SPEED, 0),          // game boosters (docs/ROADMAP.md M8)
        new Button("Slow", "🐢", CMD_SLOW, 0),             // slow motion (#79)
        new Button("Battles", "🛡", CMD_BATTLES, 0),
        new Button("Battle+", "✚", CMD_BPLUS, 0),
        new Button("Auto", "⚔", CMD_AUTO, 0),              // auto battle (#161)
    };
    private Button pressed;
    // Settings > Screen > Second screen buttons (requested in the comments): off, the panels
    // take the deck's place and the controller does everything.
    private boolean deck = true;
    /** Side by side: the header's hide button (null: none), on the header's left or right end. */
    private Runnable onHide;
    private boolean hideAtLeft, hidePressed;
    private final RectF hideBox = new RectF();
    void setOnHide(Runnable r, boolean atLeft) { onHide = r; hideAtLeft = atLeft; if (r == null) hideBox.setEmpty(); invalidate(); }
    /** Settings > Screen > Game pictures (#79): the portraits and the world map as the game shows
     *  them, the enabled mods' versions where they have one. Loaded once a game is under way (the
     *  mods are loaded then); until then, and where nothing is found, the panels' own. */
    private boolean gameArt, artAsked;
    private volatile android.graphics.Bitmap gameMap, gameGround;
    private volatile android.graphics.Bitmap[] gameFaces;
    void setGameArt(boolean on) { gameArt = on; }

    // Missable warnings (2.0, FF9Recomp parity): a gold strip on the Auto tab, its list on a tap
    private boolean missablesOn = true;
    private boolean missOpen;
    private Missables.Stretch missShown;
    private final RectF stripBox = new RectF();
    void setMissables(boolean on) { missablesOn = on; }

    /** A stretch seen for the first time opens its list once (on the Auto tab), else says where it is. */
    private void noteStretch(Missables.Stretch ms) {
        if (ms == missShown) return;
        missShown = ms;
        missOpen = false;
        if (ms == null) return;
        java.util.Set<String> seen = new java.util.HashSet<>(prefs.getStringSet("miss_seen", new java.util.HashSet<>()));
        if (!seen.add(String.valueOf(ms.from))) return;
        if (!missTest()) prefs.edit().putStringSet("miss_seen", seen).apply();   // a test moment is not remembered
        if (tab == 0) missOpen = true;
        else { flash = "Can be missed here: see Auto"; flashUntil = System.currentTimeMillis() + 3000; }
    }

    private Boolean missTest;
    /** FF7_TEST_GM in files/env.txt (companion.cpp shows that moment): nothing is marked seen. */
    private boolean missTest() {
        if (missTest == null) {
            missTest = false;
            try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(new java.io.File(Storage.root(getContext()), "env.txt")))) {
                for (String line; (line = r.readLine()) != null; ) if (line.trim().startsWith("FF7_TEST_GM=")) missTest = true;
            } catch (Exception ignored) { }
        }
        return missTest;
    }

    private java.util.List<String> wrap(String s, float size, float width) {
        java.util.List<String> out = new java.util.ArrayList<>();
        StringBuilder line = new StringBuilder();
        for (String w : s.split(" ")) {
            String t = line.length() == 0 ? w : line + " " + w;
            if (line.length() > 0 && measure(t, size) > width) { out.add(line.toString()); line = new StringBuilder(w); }
            else line = new StringBuilder(t);
        }
        if (line.length() > 0) out.add(line.toString());
        return out;
    }

    /** The open list: the heading, then each thing (wrapped). */
    private float drawMissables(Canvas c, RectF in, float y, float u, Missables.Stretch ms) {
        float size = 29 * u, lh = 40 * u;
        y += 44 * u;
        for (String line : wrap(ms.heading, 31 * u, in.width())) { label(c, line, in.left, y, 31 * u, 0xFFFFD24A, Paint.Align.LEFT); y += lh; }
        y += 6 * u;
        for (String thing : ms.things) {
            boolean first = true;
            for (String line : wrap(thing, size, in.width() - 34 * u)) {
                if (first) label(c, "•", in.left + 8 * u, y, size, 0xFFFFD24A, Paint.Align.LEFT);
                label(c, line, in.left + 34 * u, y, size, WHITE, Paint.Align.LEFT);
                y += lh;
                first = false;
            }
            y += 8 * u;
        }
        return y;
    }

    private void loadGameArt() {
        artAsked = true;
        final Context app = getContext().getApplicationContext();
        new Thread(() -> {
            java.io.File game = new java.io.File(Storage.root(app), "game");
            try {
                android.graphics.Bitmap map = null;
                for (String n : new String[] { "world/midlmap", "world/midlmap2" }) {
                    map = WorldMap.gamePart(modArt(n));
                    if (map != null) break;
                }
                if (map == null) map = WorldMap.gamePart(WorldMap.fromGame(game));
                gameMap = map;
                android.graphics.Bitmap[] faces = new android.graphics.Bitmap[Portraits.FILES.length];
                for (int i = 0; i < faces.length; i++) faces[i] = Portraits.face(modArt("menu/" + Portraits.FILES[i]));
                gameFaces = faces;
                if (map != null && map.getWidth() < 36 * 20) { postInvalidate(); gameGround = WorldGround.get(app.getFilesDir(), game); }
            } catch (Throwable t) {
                android.util.Log.w("FF7Companion", "game pictures: " + t);
            }
            postInvalidate();
        }, "game-art").start();
    }

    /** A mod's texture for a game picture; null without one. */
    static android.graphics.Bitmap modArt(String name) {
        String p = nativeArtPath(name);
        if (p == null) return null;
        android.graphics.Bitmap b;
        if (p.toLowerCase(java.util.Locale.US).endsWith(".png")) {
            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeFile(p, o);
            o.inSampleSize = 1;
            while (Math.max(o.outWidth, o.outHeight) / o.inSampleSize > 2048) o.inSampleSize *= 2;
            o.inJustDecodeBounds = false;
            b = android.graphics.BitmapFactory.decodeFile(p, o);
        } else {
            int[] px = nativeArtPixels(p);
            if (px != null && !name.startsWith("menu/")) for (int i = 2; i < px.length; i++) px[i] |= 0xFF000000;   // the map fills its box
            b = px == null ? null : android.graphics.Bitmap.createBitmap(px, 2, px[0], px[0], px[1], android.graphics.Bitmap.Config.ARGB_8888);
        }
        android.util.Log.i("FF7Companion", name + ": " + p + (b == null ? " (unreadable)" : " " + b.getWidth() + "x" + b.getHeight()));
        return b;
    }

    void setDeck(boolean on) { deck = on; if (!on) for (Button b : buttons) b.box.setEmpty(); invalidate(); }

    // ---- tabs ---------------------------------------------------------------------------------
    private static final String[] TABS = { "Auto", "Materia", "Map", "Items", "Key items", "Extras" };
    private static final int V_ENEMIES = 0, V_MATERIA = 1, V_MAP = 2, V_ITEMS = 3, V_KEYS = 4, V_EXTRAS = 5;
    private int tab;                                   // 0 Auto, else the view (V_MATERIA..V_EXTRAS)
    private boolean wide;                              // the party column hidden («)
    private final RectF[] tabBoxes = new RectF[TABS.length + 1];
    private int pressedTab = -1;
    private final RectF panelBox = new RectF();
    private final float[] scroll = new float[6];
    private final float[] contentH = new float[6];
    private int shownView = V_ITEMS;
    private float dragY0, dragScroll0;
    private boolean dragging, dragMoved;
    // Extras: its toggle buttons, as drawn (box, command)
    private final List<RectF> toggleBoxes = new ArrayList<>();
    private final List<Integer> toggleCmds = new ArrayList<>();

    // A game guide app (GuideApp: Game Twin, Pixel Guide or the player's own choice, #179): a book at the top right opens it
    // here on the bottom screen; when none is installed the book offers to install one.
    private String guideSetting = "";              // Settings: "" = automatic (#168)
    private GuideApp guideApp = GuideApp.GAME_TWIN;
    void setGuideApp(String key) { guideSetting = key == null ? "" : key; refreshGuide(); }
    private android.content.Intent guide;          // null: not installed
    private String guideName = "";
    private long guideCheckedAt;

    private void refreshGuide() {
        guideCheckedAt = android.os.SystemClock.uptimeMillis();
        guide = GuideApp.ownIntent(getContext(), guideSetting);
        if (guide != null) { guideName = GuideApp.name(getContext(), guideSetting); return; }
        guideApp = GuideApp.pick(getContext(), guideSetting);     // its own app was removed: as Automatic
        guide = guideApp.launchIntent(getContext());
        guideName = guideApp.label;
    }
    private final RectF bookBox = new RectF();
    private boolean bookPressed;
    private int areaTop = -1, areaBottom = -1;   // the game's battle windows (native code draws there)
    private JSONArray regions;                   // their layout: [sx0, sy0, sx1, sy1, dx, dy, dw, dh]
    private boolean battleNow;
    private String flash;            // a short note after a button ("Saving...")
    private long flashUntil;
    private int swapNo = -1;

    // Cutscenes (a movie, or a field scene that has taken the player's control; companion.cpp
    // "cine") dim the screen with a slow ease, like a theatre's lights. A state has to hold a
    // moment before the lights change, so a script that drops control for a frame does not flicker.
    private static final float DIM_MAX = 0.85f;
    private static final long DIM_HOLD_IN = 250, DIM_HOLD_OUT = 400, DIM_IN_MS = 1200, DIM_OUT_MS = 700;
    private float dim;                   // 0 lit .. 1 dimmed (drawn as DIM_MAX black)
    private boolean dimTarget, seenCine;
    private long seenSince;
    private android.animation.ValueAnimator dimAnim;

    /** Settings > Screen > Dim the panels in cutscenes (#141, as in FF9Recomp); off: always lit. */
    private boolean dimScenes = true;
    void setDimScenes(boolean on) { dimScenes = on; }
    // FF9Recomp #123: the guide's book can be left off, and the game left from here
    private boolean guideButton = true;
    void setGuideButton(boolean on) { guideButton = on; }
    boolean guideButton() { return guideButton; }
    private Runnable onLeave;
    void setOnLeave(Runnable r) { onLeave = r; }
    void leaveTap() { if (onLeave != null) onLeave.run(); }

    private void updateDim(boolean cine) {
        if (!dimScenes) return;
        long now = android.os.SystemClock.uptimeMillis();
        if (cine != seenCine) { seenCine = cine; seenSince = now; }
        if (cine == dimTarget || now - seenSince < (cine ? DIM_HOLD_IN : DIM_HOLD_OUT)) return;
        dimTarget = cine;
        if (dimAnim != null) dimAnim.cancel();
        dimAnim = android.animation.ValueAnimator.ofFloat(dim, cine ? 1f : 0f);
        dimAnim.setDuration((long) ((cine ? DIM_IN_MS : DIM_OUT_MS) * Math.abs((cine ? 1f : 0f) - dim)));
        dimAnim.setInterpolator(new android.view.animation.PathInterpolator(0.45f, 0f, 0.2f, 1f));
        dimAnim.addUpdateListener(a -> { dim = (float) a.getAnimatedValue(); invalidate(); });
        dimAnim.start();
    }

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            try { state = new JSONObject(nativeState()); } catch (JSONException e) { state = new JSONObject(); }
            WorldPlaces.visit(state, prefs);
            int no = state.optInt("swapno");             // the member can't leave: why (party_swap.cpp)
            if (no != swapNo && !state.has("pick")) {
                if (no > swapNo && swapNo >= 0) { flash = state.optString("swapwhy"); flashUntil = System.currentTimeMillis() + 2500; }
                swapNo = no;
            }
            if (gameArt && !artAsked && state.optInt("ready") == 1) loadGameArt();
            if (!modFontAsked && state.optInt("ready") == 1) {
                // a language mod's font, once the game (and so its mods) runs (#129)
                modFontAsked = true;
                new Thread(() -> {
                    GameFont f = GameFont.fromMods(new java.io.File(Storage.root(getContext().getApplicationContext()), "game"));
                    if (f != null) {
                        gameFont = f;
                        modFont = f;
                        DsView d = ds;
                        if (d != null) d.letters(f);
                        postInvalidate();
                    }
                }, "mod-font").start();
            }
            updateDim(state.optInt("cine") == 1);
            String md = state.optString("mode");
            if ("field".equals(md) || "world".equals(md)) lastPlay = md;
            JSONObject mp = state.optJSONObject("map");
            if (mp != null && mp.optInt("rev") != area.rev) area.load(nativeMapGeometry());
            if (guide == null && android.os.SystemClock.uptimeMillis() - guideCheckedAt > 2000) refreshGuide();
            String gs = GuideInstaller.status;
            if (gs != null && System.currentTimeMillis() < GuideInstaller.statusUntil) { flash = gs; flashUntil = GuideInstaller.statusUntil; }
            invalidate();
            handler.postDelayed(this, battleNow ? 50 : 100);
        }
    };

    public CompanionView(Context c) {
        super(c);
        text.setColor(Color.WHITE);
        text.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        stroke.setStyle(Paint.Style.STROKE);
        emoji.setTextAlign(Paint.Align.CENTER);
        setBackground(null);       // battle: the game's windows show through the top band
        setWillNotDraw(false);
        refreshGuide();
        for (int i = 0; i < tabBoxes.length; i++) tabBoxes[i] = new RectF();
        prefs = c.getSharedPreferences("companion", Context.MODE_PRIVATE);
        tab = Math.max(0, Math.min(TABS.length - 1, prefs.getInt("tab", 0)));
        wide = prefs.getBoolean("wide", false);
        worldClose = prefs.getBoolean("world_close", true);
        final Context app = c.getApplicationContext();
        new Thread(() -> {
            java.io.File game = new java.io.File(Storage.root(app), "game");
            portraits = Portraits.load(game);
            GameFont gf = GameFont.load(game);  // the game's own font (FF9Recomp 0.1.17 does the same)
            if (gameFont == null) gameFont = gf;   // unless a mod's came first (#129)
            postInvalidate();
            worldMap = WorldMap.get(app.getFilesDir(), game);
            postInvalidate();
        }, "world-map").start();
    }

    private SwapPicker picker;
    private static java.lang.ref.WeakReference<CompanionView> shownNow = new java.lang.ref.WeakReference<>(null);
    /** Whether the panels are in sight, on whichever screen: then they ask what would else be asked over the game. */
    static boolean onScreen() {
        CompanionView v = shownNow.get();
        return v != null && v.isAttachedToWindow() && v.isShown() && v.getWindowVisibility() == VISIBLE && v.getWidth() > 0;
    }

    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); shownNow = new java.lang.ref.WeakReference<>(this); handler.post(poll); }
    @Override protected void onDetachedFromWindow() {
        handler.removeCallbacks(poll);
        if (dimAnim != null) dimAnim.cancel();
        super.onDetachedFromWindow();
    }

    // ---- drawing helpers ----------------------------------------------------------------------

    /** A tall, narrow area (Side by side: the panels at the game's right on one screen). The panels
     *  then stack: a two-row header, tabs and deck, the party above the details. */
    private boolean narrow() { return getWidth() < getHeight() * 0.8f; }

    private float u() {
        return narrow() ? Math.min(getHeight() / 1500f, getWidth() / 620f) : Math.min(getHeight() / 1080f, getWidth() / 1240f);
    }

    /** An FF7 menu window: blue gradient, light border, rounded corners. */
    private void window(Canvas c, float l, float t, float rr, float b) {
        r.set(l, t, rr, b);
        float u = u();
        fill.setShader(new LinearGradient(l, t, rr, b, 0xFF2B4BA8, 0xFF0B1A4E, Shader.TileMode.CLAMP));
        c.drawRoundRect(r, 14 * u, 14 * u, fill);
        fill.setShader(null);
        stroke.setColor(0xFFDCDCF0);
        stroke.setStrokeWidth(4 * u);
        c.drawRoundRect(r, 14 * u, 14 * u, stroke);
    }

    /** A gold window: the selected tab, a lit booster, a warning banner. */
    private void goldWindow(Canvas c, RectF b, boolean solid) {
        float u = u();
        fill.setShader(solid ? new LinearGradient(b.left, b.top, b.left, b.bottom, 0xFFF0CF6A, 0xFFB98A28, Shader.TileMode.CLAMP)
                             : new LinearGradient(b.left, b.top, b.right, b.bottom, 0xFF5A4410, 0xFF2A1E06, Shader.TileMode.CLAMP));
        c.drawRoundRect(b, 14 * u, 14 * u, fill);
        fill.setShader(null);
        stroke.setColor(0xFFFFE08A);
        stroke.setStrokeWidth(4 * u);
        c.drawRoundRect(b, 14 * u, 14 * u, stroke);
    }

    private void bar(Canvas c, float l, float t, float w, float h, double frac, int color) {
        bar(c, l, t, w, h, frac, color, color);
    }

    private void bar(Canvas c, float l, float t, float w, float h, double frac, int c0, int c1) {
        frac = Math.max(0, Math.min(1, frac));
        fill.setShader(null);
        fill.setColor(0xFF0A0E1E);
        r.set(l, t, l + w, t + h);
        c.drawRoundRect(r, h / 2, h / 2, fill);
        if (frac <= 0) return;
        fill.setShader(new LinearGradient(l, t, l + w, t, c0, c1, Shader.TileMode.CLAMP));
        r.set(l, t, l + Math.max(h, (float) (w * frac)), t + h);
        c.drawRoundRect(r, h / 2, h / 2, fill);
        fill.setShader(null);
    }

    /** FF7's text font from the game files, once read (null: Android's sans-serif). */
    private volatile GameFont gameFont;
    private boolean modFontAsked;

    private void label(Canvas c, String s, float x, float y, float size, int color, Paint.Align a) {
        GameFont f = gameFont;
        if (f != null) { f.draw(c, s, x, y, size, color, a, text); return; }
        text.setTextSize(size);
        text.setColor(color);
        text.setTextAlign(a);
        c.drawText(GameFont.plain(s), x, y, text);
    }

    /** Text shrunk (to 70%) and then cut to fit maxW. */
    private void fitLabel(Canvas c, String s, float x, float y, float size, float maxW, int color, Paint.Align a) {
        float w = measure(s, size);
        if (w > maxW) {
            float sz = Math.max(size * 0.7f, size * maxW / w);
            if (measure(s, sz) > maxW) {
                int n = s.length();
                while (n > 0 && measure(s.substring(0, n) + "…", sz) > maxW) n--;
                s = s.substring(0, n) + "…";
            }
            size = sz;
        }
        label(c, s, x, y, size, color, a);
    }

    private float measure(String s, float size) {
        GameFont f = gameFont;
        if (f != null) return f.measure(s, size, text);
        text.setTextSize(size);
        return text.measureText(GameFont.plain(s));
    }

    private static String clock(long s) {
        return String.format(java.util.Locale.US, "%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60);
    }

    private static String grouped(long v) { return String.format(java.util.Locale.US, "%,d", v); }

    @Override
    protected void onDraw(Canvas c) {
        drawPanels(c);
        JSONObject pick = state.optJSONObject("pick");         // who takes the member's place? (#177)
        if (pick != null && !dsNow) {
            if (picker == null) picker = new SwapPicker(getContext());
            picker.draw(c, getWidth(), getHeight(), pick, this::face);
        }
        if (pick != null) postInvalidateDelayed(33);
        if (bmShown) {
            if (battleMenuHideTop && !topOnly && isShown()) nativeBattleMenuShown();
            postInvalidateDelayed(33);    // the hand's bob, the Limit flash (30 fps is plenty)
        }
        // the cinematic dim, over the panels and the game's battle windows below
        if (dim > 0.001f) {
            fill.setShader(null);
            fill.setColor(Color.BLACK);
            fill.setAlpha(Math.round(255 * DIM_MAX * dim));
            c.drawRect(0, 0, getWidth(), getHeight(), fill);
            fill.setAlpha(255);
        }
    }

    // ---- the screen ---------------------------------------------------------------------------

    private void drawPanels(Canvas c) {
        final float W = getWidth(), H = getHeight(), u = u(), pad = 14 * u;
        fill.setShader(null);
        bmShown = false;
        topOnly = false;
        if (state.optInt("ready") != 1) {
            fill.setColor(Color.BLACK);
            c.drawRect(0, 0, W, H, fill);      // blank until a game is under way (companion.cpp)
            if (onHide != null) {              // the way to close them is there all the same
                float hs = (narrow() ? 56 : 72) * u, hx = hideAtLeft ? pad + 12 * u : W - pad - 12 * u - hs;
                hideBox.set(hx, pad + 12 * u, hx + hs, pad + 12 * u + hs);
                drawHideButton(c, hideBox, u);
            }
            return;
        }
        final String mode = state.optString("mode");
        final boolean battle = "battle".equals(mode);
        battleNow = battle;
        final boolean nar = narrow();
        float deckH = deck ? (nar ? 212 * u : 110 * u) : 0, deckT = deck ? H - pad - deckH : H;

        JSONArray layout = state.optJSONArray("layout");
        dsNow = ds != null && ds.ready() && onHide == null && (!nar || dsBelow) && (layout == null || layout.length() == 0);
        if (dsNow) {
            regions = null;
            for (RectF b : new RectF[] { bookBox, hideBox, stripBox, panelBox }) b.setEmpty();
            for (RectF tb : tabBoxes) tb.setEmpty();
            for (Button b : buttons) b.box.setEmpty();
            ds.draw(c, getWidth(), getHeight(), state);
            bmShown = ds.battleShown;
            if (bmShown && battleMenuHideTop) bmDrawnAt = android.os.SystemClock.uptimeMillis();
            return;
        }
        if (!battle) bmMore = bmFull;   // each battle starts as Settings > Display chose
        JSONObject bmCompact = battle && battleMenuOn && !bmMore && onHide == null && (layout == null || layout.length() == 0)
                ? state.optJSONObject("bm") : null;
        if (bmCompact != null) {
            // the battle on its own: the turn, the commands and More (the HP is on the top screen)
            regions = null;
            fill.setColor(Color.BLACK);
            c.drawRect(0, 0, W, H, fill);
            bookBox.setEmpty();
            hideBox.setEmpty();
            stripBox.setEmpty();
            panelBox.setEmpty();
            for (RectF tb : tabBoxes) tb.setEmpty();
            for (Button b : buttons) b.box.setEmpty();
            drawBattleMenu(c, new RectF(pad, pad, W - pad, H - pad), u, bmCompact, true);
            if (flash != null && System.currentTimeMillis() < flashUntil) {
                float fw = measure(flash, 36 * u) + 40 * u, fy = H - 40 * u;
                fill.setShader(null);
                fill.setColor(0xD0000000);
                r.set(W / 2 - fw / 2, fy - 44 * u, W / 2 + fw / 2, fy + 14 * u);
                c.drawRoundRect(r, 12 * u, 12 * u, fill);
                label(c, flash, W / 2, fy, 36 * u, 0xFFFFE060, Paint.Align.CENTER);
            }
            return;
        }
        if (battle && layout != null && layout.length() > 0) {
            drawBattleWindows(c, W, u, 24 * u, deckT);   // the game's windows on this screen (testing)
        } else {
            regions = null;
            fill.setColor(Color.BLACK);
            c.drawRect(0, 0, W, H, fill);
            float top = pad, headH = nar ? 150 * u : 96 * u;
            drawHeader(c, pad, top, W - pad, top + headH, u);
            float tabT = top + headH + 12 * u, tabH = nar ? 134 * u : 62 * u;
            drawTabs(c, pad, tabT, W - pad, tabT + tabH, u);
            float bodyT = tabT + tabH + 12 * u, bodyB = deckT - (deck ? 12 * u : pad);
            int view = resolveView(mode);
            JSONObject bm = battle && battleMenuOn && tab == 0 ? state.optJSONObject("bm") : null;
            if (bm != null) {
                drawBattleMenu(c, new RectF(pad, bodyT, W - pad, bodyB), u, bm, false);
            } else {
            bmEnemy = -1;
            boolean party = !wide;
            float panelL = pad, panelT = bodyT;
            if (party && nar) {              // the party across the top, the details below
                // as many cards as the party has (empty slots would only shrink them)
                JSONArray members = state.optJSONArray("party");
                int slots = Math.max(1, Math.min(3, members == null ? 0 : members.length()));
                float partyH = Math.min(slots * 180 * u + (slots - 1) * 12 * u, (bodyB - bodyT) * 0.5f);
                drawParty(c, pad, bodyT, W - pad, bodyT + partyH, u, battle, slots);
                panelT = bodyT + partyH + 12 * u;
            } else if (party) {
                float colW = Math.min(420 * u, W * 0.36f);
                drawParty(c, pad, bodyT, pad + colW, bodyB, u, battle, 3);
                panelL = pad + colW + 12 * u;
            }
            panelBox.set(panelL, panelT, W - pad, bodyB);
            window(c, panelBox.left, panelBox.top, panelBox.right, panelBox.bottom);
            if (view != shownView) { shownView = view; }
            float in = 20 * u;
            RectF inner = new RectF(panelBox.left + in, panelBox.top + 12 * u, panelBox.right - in, panelBox.bottom - 12 * u);
            // missable warnings: the strip on the Auto tab (not in battle); its list in place of the view
            Missables.Stretch ms = missablesOn && !battle ? Missables.at(state.optInt("gm", -1)) : null;
            noteStretch(ms);
            stripBox.setEmpty();
            boolean missList = false;
            if (ms != null && tab == 0) {
                float sh = (nar ? 76 : 58) * u;
                stripBox.set(inner.left, inner.top, inner.right, inner.top + sh);
                fill.setShader(null);
                fill.setColor(0xFF5A4410);
                c.drawRoundRect(stripBox, 10 * u, 10 * u, fill);
                stroke.setColor(0xFFFFD24A);
                stroke.setStrokeWidth(2 * u);
                c.drawRoundRect(stripBox, 10 * u, 10 * u, stroke);
                int n = ms.things.length;
                label(c, "Can be missed here: " + n + (missOpen ? "  \u25B4" : "  \u25BE"), stripBox.left + 20 * u,
                        stripBox.centerY() + 11 * u, 30 * u, 0xFFFFD24A, Paint.Align.LEFT);
                inner.top += sh + 10 * u;
                missList = missOpen;
            }
            c.save();
            c.clipRect(panelBox.left + 4 * u, panelBox.top + 4 * u, panelBox.right - 4 * u, panelBox.bottom - 4 * u);
            float maxScroll = Math.max(0, contentH[view] - inner.height());
            scroll[view] = Math.max(0, Math.min(maxScroll, scroll[view]));
            float y0 = inner.top - scroll[view];
            toggleBoxes.clear();
            toggleCmds.clear();
            float end;
            if (missList) end = drawMissables(c, inner, y0, u, ms);
            else switch (view) {
            case V_ENEMIES: end = drawEnemies(c, inner, y0, u); break;
            case V_MATERIA: end = drawMateria(c, inner, y0, u); break;
            case V_MAP: drawMap(c, inner, u); end = y0 + inner.height(); scroll[view] = 0; break;
            case V_KEYS: end = drawList(c, inner, y0, u, state.optJSONArray("keys"), false); break;
            case V_EXTRAS: end = drawExtras(c, inner, y0, u); break;
            default: end = drawList(c, inner, y0, u, state.optJSONArray("inv"), true); break;
            }
            contentH[view] = end - y0;
            c.restore();
            if (contentH[view] > inner.height() + 1) {     // a scroll thumb
                float trackH = panelBox.height() - 40 * u, th = Math.max(40 * u, trackH * inner.height() / contentH[view]);
                float ty = panelBox.top + 20 * u + (trackH - th) * (scroll[view] / Math.max(1, contentH[view] - inner.height()));
                fill.setColor(0x60FFFFFF);
                r.set(panelBox.right - 12 * u, ty, panelBox.right - 7 * u, ty + th);
                c.drawRoundRect(r, 3 * u, 3 * u, fill);
            }
            }
        }
        drawDeck(c, W, u, pad, deckT, deckH, battle);
        if (flash != null && System.currentTimeMillis() < flashUntil) {
            float fy = deckT - 22 * u;
            float fw = measure(flash, 36 * u) + 40 * u;
            fill.setShader(null);
            fill.setColor(0xD0000000);
            r.set(W / 2 - fw / 2, fy - 44 * u, W / 2 + fw / 2, fy + 14 * u);
            c.drawRoundRect(r, 12 * u, 12 * u, fill);
            label(c, flash, W / 2, fy, 36 * u, 0xFFFFE060, Paint.Align.CENTER);
        }
    }

    private int resolveView(String mode) {
        if (tab > 0) return tab;                       // TABS[i] is view i past Auto
        if ("battle".equals(mode)) return V_ENEMIES;
        if ("world".equals(mode)) return V_MAP;
        if ("field".equals(mode) && area.rev > 0) return V_MAP;   // the area map
        return V_ITEMS;
    }

    private void drawHeader(Canvas c, float l, float t, float rr, float b, float u) {
        window(c, l, t, rr, b);
        float h = b - t;
        final boolean nar = narrow();
        final float l0 = l, r0 = rr;   // the second row (narrow) keeps the whole width
        if (onHide != null) {          // Side by side: hide the panels, on the edge next to the game
            float hs = nar ? 56 * u : Math.min(h - 24 * u, 72 * u);
            float hx = hideAtLeft ? l + 12 * u : rr - 12 * u - hs;
            hideBox.set(hx, t + 12 * u, hx + hs, t + 12 * u + hs);
            drawHideButton(c, hideBox, u);
            if (hideAtLeft) l = hideBox.right - 6 * u; else rr = hideBox.left - 6 * u;
        } else hideBox.setEmpty();
        if (!guideButton) {            // left off (Settings): an empty box at the edge, the rest moves up to it
            bookBox.set(rr - 14 * u, t + 12 * u, rr - 14 * u, t + 12 * u);
        } else {                       // the book, top right: the guide app on this screen
            float s = (nar ? 72 * u : h) - 24 * u, bw = s * 1.25f;
            bookBox.set(rr - 14 * u - bw, t + 12 * u, rr - 14 * u, t + 12 * u + s);
            if (bookPressed) {
                fill.setShader(null);
                fill.setColor(0x55FFFFFF);
                c.drawRoundRect(bookBox, 12 * u, 12 * u, fill);
            }
            drawBook(c, bookBox, u);
            if (guide == null) {       // not installed: a download badge (tap to install)
                float br = 14 * u, bx = bookBox.right - br, by = bookBox.bottom - br;
                fill.setColor(GuideInstaller.busy ? 0xFFE0B020 : 0xFF40B060);
                c.drawCircle(bx, by, br, fill);
                stroke.setColor(Color.WHITE);
                stroke.setStrokeWidth(3.5f * u);
                c.drawLine(bx, by - br * 0.55f, bx, by + br * 0.45f, stroke);
                c.drawLine(bx - br * 0.45f, by, bx, by + br * 0.45f, stroke);
                c.drawLine(bx + br * 0.45f, by, bx, by + br * 0.45f, stroke);
            }
        }
        String gil = grouped(state.optLong("gil")) + " G", time = clock(state.optLong("time"));
        if (nar) {                     // the location beside the book; time and gil below it
            String where = state.optString("loc");
            fitLabel(c, where.isEmpty() ? "-" : where, l + 24 * u, t + 56 * u, 40 * u, bookBox.left - l - 40 * u, WHITE, Paint.Align.LEFT);
            float y = t + h - 26 * u;
            label(c, "Time", l0 + 24 * u, y, 24 * u, LABEL, Paint.Align.LEFT);
            label(c, time, l0 + 24 * u + measure("Time ", 24 * u), y, 34 * u, WHITE, Paint.Align.LEFT);
            label(c, gil, r0 - 24 * u, y, 34 * u, GOLD, Paint.Align.RIGHT);
            label(c, "Gil", r0 - 24 * u - measure(gil + " ", 34 * u), y, 24 * u, LABEL, Paint.Align.RIGHT);
            return;
        }
        float gx = bookBox.left - 34 * u, gw = Math.max(measure(gil, 36 * u), measure("Gil", 24 * u));
        label(c, "Gil", gx - gw, t + 36 * u, 24 * u, LABEL, Paint.Align.LEFT);
        label(c, gil, gx - gw, t + 76 * u, 36 * u, GOLD, Paint.Align.LEFT);
        float tx = gx - gw - 34 * u, tw = measure(time, 36 * u);
        label(c, "Time", tx - tw, t + 36 * u, 24 * u, LABEL, Paint.Align.LEFT);
        label(c, time, tx - tw, t + 76 * u, 36 * u, WHITE, Paint.Align.LEFT);
        String where = state.optString("loc");
        fitLabel(c, where.isEmpty() ? "-" : where, l + 24 * u, t + h / 2 + 15 * u, 44 * u, tx - tw - l - 50 * u, WHITE, Paint.Align.LEFT);
    }

    private void drawTabs(Canvas c, float l, float t, float rr, float b, float u) {
        float gap = 10 * u, small = 70 * u;
        int rows = narrow() ? 2 : 1, first = rows == 1 ? TABS.length + 1 : 4;   // narrow: 4 tabs, then the rest and «
        float rowH = (b - t - gap * (rows - 1)) / rows;
        for (int i = 0; i <= TABS.length; i++) {
            int row = i < first ? 0 : 1, from = row == 0 ? 0 : first, to = row == 0 ? first : TABS.length + 1;
            boolean last = to == TABS.length + 1;       // the row with « at its end
            int n = to - from - (last ? 1 : 0);
            float w = (rr - l - (last ? small + gap * n : gap * (n - 1))) / n;
            float x0 = l + (i - from) * (w + gap), x1 = i < TABS.length ? x0 + w : rr, y0 = t + row * (rowH + gap);
            RectF box = tabBoxes[i];
            box.set(x0, y0, x1, y0 + rowH);
            boolean sel = i < TABS.length && i == tab;
            if (sel) goldWindow(c, box, true);
            else window(c, box.left, box.top, box.right, box.bottom);
            if (i == pressedTab) {
                fill.setColor(0x40FFFFFF);
                c.drawRoundRect(box, 14 * u, 14 * u, fill);
            }
            String s = i < TABS.length ? TABS[i] : (wide ? "»" : "«");
            fitLabel(c, s, box.centerX(), box.centerY() + 11 * u, 31 * u, box.width() - 16 * u, sel ? 0xFF2A1A00 : WHITE, Paint.Align.CENTER);
        }
    }

    private static final int[] PORTRAIT = { 0xFF7A6430, 0xFF5A4636, 0xFF7A3446, 0xFF8A3A6A, 0xFF8A4020,
                                            0xFF3A6A3A, 0xFF4A4A7A, 0xFF6A1A22, 0xFF3A5A7A };

    /** The party: a card each (portrait letter, name, Lv, HP, MP or ATB, Limit). */
    private void drawParty(Canvas c, float l, float t, float rr, float b, float u, boolean battle, int slots) {
        JSONArray party = state.optJSONArray("party");
        int n = party == null ? 0 : party.length();
        float gap = 12 * u, cardH = Math.min(260 * u, (b - t - (slots - 1) * gap) / slots);
        for (int i = 0; i < slots; i++) {
            float ct = t + i * (cardH + gap), cb = ct + cardH;
            window(c, l, ct, rr, cb);
            JSONObject m = i < n ? party.optJSONObject(i) : null;
            if (m == null) continue;
            String name = m.optString("name");
            int id = m.optInt("id");
            android.graphics.Bitmap[] faces = portraits;
            android.graphics.Bitmap[] modded = gameFaces;
            android.graphics.Bitmap face = modded != null && id >= 0 && id < modded.length && modded[id] != null ? modded[id] : faces != null && id >= 0 && id < faces.length ? faces[id] : null;
            // the game's own face (84 x 96) where the files have it, else a letter tile
            float ph = Math.min(cardH - 36 * u, 120 * u);
            float ps = face != null ? Math.min(ph, ph * face.getWidth() / face.getHeight()) : Math.min(92 * u, ph);
            float px = l + 18 * u, py = ct + (cardH - (face != null ? ph : ps)) / 2;
            fill.setShader(null);
            r.set(px, py, px + ps, py + (face != null ? ph : ps));
            if (face != null) {
                c.save();
                android.graphics.Path clip = new android.graphics.Path();
                clip.addRoundRect(r, 8 * u, 8 * u, android.graphics.Path.Direction.CW);
                c.clipPath(clip);
                fill.setColor(0xFF101830);   // behind a picture with see-through parts
                c.drawRect(r, fill);
                c.drawBitmap(face, null, r, mapPaint);
                c.restore();
            } else {
                fill.setColor(PORTRAIT[Math.max(0, Math.min(8, id))]);
                c.drawRoundRect(r, 8 * u, 8 * u, fill);
                label(c, name.isEmpty() ? "?" : name.substring(0, 1), px + ps / 2, py + ps / 2 + ps * 0.2f, ps * 0.58f, WHITE, Paint.Align.CENTER);
            }
            stroke.setColor(0xFFDCDCF0);
            stroke.setStrokeWidth(3 * u);
            c.drawRoundRect(r, 8 * u, 8 * u, stroke);
            float x = px + ps + 18 * u, xr = rr - 18 * u;
            label(c, "Lv " + m.optInt("lv"), xr, ct + 52 * u, 26 * u, LABEL, Paint.Align.RIGHT);
            fitLabel(c, name, x, ct + 52 * u, 36 * u, xr - x - measure("Lv 99", 26 * u) - 12 * u, WHITE, Paint.Align.LEFT);
            int hp = m.optInt("hp"), mhp = Math.max(1, m.optInt("mhp"));
            double hf = (double) hp / mhp;
            float lw = 58 * u, bx = x + lw, bw = xr - bx - 96 * u, rowH = Math.min(42 * u, (cb - ct - 80 * u) / 3f);
            float y = ct + 66 * u + rowH * 0.75f;
            label(c, "HP", x, y, 24 * u, LABEL, Paint.Align.LEFT);
            bar(c, bx, y - 14 * u, bw, 12 * u, hf, hf <= 0.25 ? 0xFFE0B020 : 0xFF5EC8F0, hf <= 0.25 ? 0xFFF0D060 : 0xFF2F6FD8);
            label(c, String.valueOf(hp), xr, y, 26 * u, hf <= 0.25 ? LOW : WHITE, Paint.Align.RIGHT);
            y += rowH;
            int atb = m.optInt("atb", -1);
            if (battle && atb >= 0) {
                boolean ready = atb >= 65000;
                label(c, "ATB", x, y, 24 * u, LABEL, Paint.Align.LEFT);
                bar(c, bx, y - 14 * u, bw, 12 * u, atb / 65535.0, 0xFFF0E070, 0xFFC09020);
                if (ready) label(c, "READY", xr, y, 24 * u, GOLD, Paint.Align.RIGHT);
            } else {
                int mp = m.optInt("mp"), mmp = Math.max(1, m.optInt("mmp"));
                label(c, "MP", x, y, 24 * u, LABEL, Paint.Align.LEFT);
                bar(c, bx, y - 14 * u, bw, 12 * u, (double) mp / mmp, 0xFF7CE07C, 0xFF2E9E4E);
                label(c, String.valueOf(mp), xr, y, 26 * u, WHITE, Paint.Align.RIGHT);
            }
            y += rowH;
            if (y < cb - 8 * u) {
                int lim = m.optInt("limit");
                label(c, "LMT", x, y, 24 * u, LABEL, Paint.Align.LEFT);
                bar(c, bx, y - 14 * u, bw, 12 * u, lim / 255.0, 0xFFF07FB0, 0xFFC0306E);
                label(c, lim >= 255 ? "LIMIT" : "Lv " + m.optInt("limlv"), xr, y, 24 * u, lim >= 255 ? 0xFFFF90C8 : DIM, Paint.Align.RIGHT);
            }
        }
    }

    // ---- panels -------------------------------------------------------------------------------

    private void divider(Canvas c, RectF in, float y, float u) {
        fill.setShader(null);
        fill.setColor(DIVIDER);
        c.drawRect(in.left, y, in.right, y + 2 * u, fill);
    }

    private static List<String> strings(JSONArray a) {
        List<String> out = new ArrayList<>();
        for (int i = 0; a != null && i < a.length(); i++) {
            String s = a.optString(i);
            if (!s.isEmpty() && !out.contains(s)) out.add(s);   // two drop slots can hold the same item
        }
        return out;
    }

    /** A row: a label on the left and chips (or plain text) packed from the right, wrapping. */
    private float chipRow(Canvas c, RectF in, float y, float u, String name, List<String> items, int chipFill,
                          int chipText, boolean chips) {
        float rowH = 54 * u, size = 28 * u, chipPad = 14 * u, gap = 10 * u;
        float labelW = measure(name, 30 * u) + 30 * u;
        label(c, name, in.left, y + 37 * u, 30 * u, LABEL, Paint.Align.LEFT);
        if (items.isEmpty()) {
            label(c, "-", in.right, y + 37 * u, 30 * u, DIM, Paint.Align.RIGHT);
            divider(c, in, y + rowH, u);
            return y + rowH + 2 * u;
        }
        float x = in.right, line = 0, minX = in.left + labelW;
        if (!chips) {
            fitLabel(c, android.text.TextUtils.join(" · ", items), in.right, y + 37 * u, 30 * u, in.right - minX, chipText, Paint.Align.RIGHT);
            divider(c, in, y + rowH, u);
            return y + rowH + 2 * u;
        }
        for (String s : items) {
            float w = measure(s, size) + 2 * chipPad;
            if (x - w < minX && x < in.right) { line++; x = in.right; }
            float cy = y + 8 * u + line * (rowH - 6 * u);
            r.set(x - w, cy, x, cy + 40 * u);
            fill.setShader(null);
            fill.setColor(chipFill);
            c.drawRoundRect(r, 20 * u, 20 * u, fill);
            stroke.setColor(chipText & 0x90FFFFFF);
            stroke.setStrokeWidth(2 * u);
            c.drawRoundRect(r, 20 * u, 20 * u, stroke);
            label(c, s, x - w / 2, cy + 29 * u, size, chipText, Paint.Align.CENTER);
            x -= w + gap;
        }
        float h = rowH + line * (rowH - 6 * u);
        divider(c, in, y + h, u);
        return y + h + 2 * u;
    }

    /** Battle: each kind of enemy once (HP of each), then what Sense would tell about it. */
    private float drawEnemies(Canvas c, RectF in, float y, float u) {
        JSONArray en = state.optJSONArray("enemies");
        if (en == null || en.length() == 0) {
            label(c, "battle".equals(state.optString("mode")) ? "No enemies left" : "Enemy details show here in battle",
                  in.centerX(), in.top + 70 * u, 32 * u, DIM, Paint.Align.CENTER);
            return y + 100 * u;
        }
        Map<String, List<JSONObject>> kinds = new LinkedHashMap<>();
        for (int i = 0; i < en.length(); i++) {
            JSONObject e = en.optJSONObject(i);
            if (e == null) continue;
            String k = e.optString("name");
            if (k.isEmpty()) k = "#" + e.optInt("slot");
            List<JSONObject> l = kinds.get(k);
            if (l == null) kinds.put(k, l = new ArrayList<>());
            l.add(e);
        }
        boolean firstKind = true;
        for (Map.Entry<String, List<JSONObject>> k : kinds.entrySet()) {
            JSONObject e = k.getValue().get(0);
            if (!firstKind) y += 18 * u;
            firstKind = false;
            float nameW = measure(k.getKey(), 38 * u);
            label(c, k.getKey(), in.left, y + 42 * u, 38 * u, WHITE, Paint.Align.LEFT);
            label(c, "Lv " + e.optInt("lv"), in.left + nameW + 14 * u, y + 42 * u, 30 * u, LABEL, Paint.Align.LEFT);
            boolean many = k.getValue().size() > 1;
            if (many) y += 56 * u;
            int nth = 0;
            for (JSONObject one : k.getValue()) {
                int hp = one.optInt("hp"), mhp = Math.max(1, one.optInt("mhp"));
                String hpText = grouped(hp) + " / " + grouped(mhp);
                if (many) {                           // one line each: A, B, C ... and HP
                    label(c, String.valueOf((char) ('A' + nth++)), in.left, y + 30 * u, 26 * u, LABEL, Paint.Align.LEFT);
                    label(c, hpText, in.right, y + 30 * u, 28 * u, hp > 0 ? WHITE : DIM, Paint.Align.RIGHT);
                    bar(c, in.left + 40 * u, y + 18 * u, in.width() - 40 * u - measure("99,999 / 99,999", 28 * u) - 20 * u, 14 * u,
                        (double) hp / mhp, 0xFF60D070, 0xFF9AE88A);
                    y += 46 * u;
                } else {
                    label(c, hpText, in.right, y + 42 * u, 34 * u, WHITE, Paint.Align.RIGHT);
                    bar(c, in.left, y + 60 * u, in.width(), 18 * u, (double) hp / mhp, 0xFF60D070, 0xFF9AE88A);
                    y += 92 * u;
                }
            }
            y = chipRow(c, in, y, u, "Weak", strings(e.optJSONArray("weak")), 0xFF6A1E1E, 0xFFFF9A8A, true);
            List<String> abs = strings(e.optJSONArray("absorb"));
            if (!abs.isEmpty()) y = chipRow(c, in, y, u, "Absorbs", abs, 0xFF0E4A50, 0xFF8AF0F0, true);
            List<String> vd = strings(e.optJSONArray("void"));
            if (!vd.isEmpty()) y = chipRow(c, in, y, u, "Void", vd, 0xFF2A2E3E, 0xFFD0D4E0, true);
            List<String> hv = strings(e.optJSONArray("half"));
            if (!hv.isEmpty()) y = chipRow(c, in, y, u, "Halves", hv, 0xFF1E3060, 0xFFA8C4FF, true);
            y = chipRow(c, in, y, u, "Steal", strings(e.optJSONArray("steal")), 0, GOLD, false);
            y = chipRow(c, in, y, u, "Drops", strings(e.optJSONArray("drop")), 0, WHITE, false);
            String morph = e.optString("morph");
            if (!morph.isEmpty()) y = chipRow(c, in, y, u, "Morph", java.util.Collections.singletonList(morph), 0, 0xFFE0B0FF, false);
            List<String> imm = strings(e.optJSONArray("immune"));
            if (!imm.isEmpty()) y = chipRow(c, in, y, u, "Immune", imm, 0xFF2A2E3E, 0xFFC0C4D0, true);
            List<String> st = strings(e.optJSONArray("status"));
            if (!st.isEmpty()) y = chipRow(c, in, y, u, "Status", st, 0xFF4A3A0A, 0xFFFFE080, true);
        }
        return y + 10 * u;
    }

    /** Equipped materia per party member: AP toward the next level, gold when mastered. */
    private float drawMateria(Canvas c, RectF in, float y, float u) {
        JSONArray party = state.optJSONArray("party");
        for (int i = 0; party != null && i < party.length(); i++) {
            JSONObject m = party.optJSONObject(i);
            if (m == null) continue;
            if (i > 0) y += 16 * u;
            String name = m.optString("name");
            float nw = measure(name, 36 * u);
            label(c, name, in.left, y + 40 * u, 36 * u, WHITE, Paint.Align.LEFT);
            List<String> eq = new ArrayList<>();
            for (String k : new String[] { "wpn", "arm", "acc" }) if (!m.optString(k).isEmpty()) eq.add(m.optString(k));
            fitLabel(c, android.text.TextUtils.join(" · ", eq), in.right, y + 38 * u, 24 * u, in.width() - nw - 30 * u, LABEL, Paint.Align.RIGHT);
            y += 54 * u;
            JSONArray mats = m.optJSONArray("mat");
            if (mats == null || mats.length() == 0) {
                label(c, "No materia", in.left, y + 34 * u, 28 * u, DIM, Paint.Align.LEFT);
                y += 50 * u;
                continue;
            }
            for (int k = 0; k < mats.length(); k++) {
                JSONObject t = mats.optJSONObject(k);
                if (t == null) continue;
                long ap = t.optLong("ap"), nx = t.optLong("nx");
                String right;
                int rc = WHITE;
                double frac;
                if (nx == -1) { right = "mastered"; rc = GOLD; frac = 1; }
                else if (nx < 0) { right = "-"; rc = DIM; frac = 0; }
                else { right = grouped(ap) + " / " + grouped(nx) + " AP"; frac = (double) ap / Math.max(1, nx); }
                String lv = t.optInt("lvs") > 1 ? "  Lv " + t.optInt("lv") : "";
                float rw = measure(right, 28 * u);
                fitLabel(c, t.optString("n") + lv, in.left, y + 32 * u, 30 * u, in.width() - rw - 20 * u, WHITE, Paint.Align.LEFT);
                label(c, right, in.right, y + 32 * u, 28 * u, rc, Paint.Align.RIGHT);
                if (nx == -1) bar(c, in.left, y + 44 * u, in.width(), 9 * u, 1, 0xFFC09020, 0xFFF5D86A);
                else bar(c, in.left, y + 44 * u, in.width(), 9 * u, frac, 0xFF2F6FD8, 0xFF7FC8FF);
                y += 64 * u;
            }
        }
        return y + 10 * u;
    }

    /** Items (with counts) or key items, in two columns. */
    private float drawList(Canvas c, RectF in, float y, float u, JSONArray a, boolean counts) {
        int n = a == null ? 0 : a.length();
        if (n == 0) {
            label(c, counts ? "No items" : "No key items", in.centerX(), in.top + 70 * u, 32 * u, DIM, Paint.Align.CENTER);
            return y + 100 * u;
        }
        int cols = in.width() > 560 * u ? 2 : 1;
        float gap = 36 * u, cw = (in.width() - gap * (cols - 1)) / cols, rowH = 52 * u;
        int rows = (n + cols - 1) / cols;
        for (int i = 0; i < n; i++) {
            int col = i / rows, row = i % rows;       // down the first column, then the next
            float x = in.left + col * (cw + gap), ry = y + row * rowH;
            String name;
            int qty = -1, color = WHITE;
            if (counts) {
                JSONArray it = a.optJSONArray(i);
                if (it == null) continue;
                name = it.optString(0);
                qty = it.optInt(1);
                if (it.optInt(2) == 1) color = 0xFFB8D0FF;    // weapons, armor, accessories
            } else name = a.optString(i);
            float qw = qty >= 0 ? measure(String.valueOf(qty), 28 * u) + 12 * u : 0;
            fitLabel(c, name, x, ry + 36 * u, 29 * u, cw - qw, color, Paint.Align.LEFT);
            if (qty >= 0) label(c, String.valueOf(qty), x + cw, ry + 36 * u, 28 * u, LIGHT, Paint.Align.RIGHT);
            fill.setShader(null);
            fill.setColor(0x18FFFFFF);
            c.drawRect(x, ry + rowH - 2 * u, x + cw, ry + rowH, fill);
        }
        return y + rows * rowH + 10 * u;
    }

    /** The world map with where the party and its vehicles are (from the savemap when the party
     *  is not on the world map now). */
    private float drawMap(Canvas c, RectF in, float u) {
        worldBox.setEmpty();
        // in a field (or its menu), the field's own map
        if (area.rev > 0 && "field".equals(lastPlay) && !"world".equals(state.optString("mode"))) {
            drawAreaMap(c, in, u);
            return in.bottom;
        }
        final boolean sea = state.optInt("wt") == 2;
        android.graphics.Bitmap map = sea ? seaFloor() : gameMap != null ? gameMap : worldMap;
        if (map == null) {
            label(c, "The world map appears after the game files are found", in.centerX(), in.top + 70 * u, 28 * u, DIM, Paint.Align.CENTER);
            return in.top + 100 * u;
        }
        // where the party is: live on the world map, else the savemap's last visit
        int wx = -1, wz = -1;
        if (state.has("wx")) { wx = state.optInt("wx"); wz = state.optInt("wz"); }
        else {
            JSONArray wl = state.optJSONArray("wlead");
            if (wl != null) { wx = wl.optInt(0); wz = wl.optInt(1); }
        }
        boolean close = worldClose && wx >= 0;
        float ux0, uz0, ux1, uz1;                      // the world units in view
        RectF dst;
        if (close) {
            // the close-up: about 7 meshes across, the whole panel, easing after the party and
            // never past the world's edge (FF8Recomp 0.4.23's world map does the same)
            dst = new RectF(in);
            // the game's picture here too when a mod's is sharp enough; its own is 216 pixels wide
            // (42 in this view), so the game's ground seen from above stands in (GitHub #143)
            if (sea) { }
            else if (gameMap == null) { if (worldMap != null) map = worldMap; }
            else if (gameMap.getWidth() < 36 * 20) map = gameGround != null ? gameGround : worldMap != null ? worldMap : gameMap;
            float vw = 7 * 8192f, vh = vw * dst.height() / Math.max(1, dst.width());
            vh = Math.min(vh, WorldMap.WORLD_H);
            float tx = Math.max(vw / 2, Math.min(WorldMap.WORLD_W - vw / 2, wx));
            float tz = Math.max(vh / 2, Math.min(WorldMap.WORLD_H - vh / 2, wz));
            if (wcX < 0 || Math.hypot(tx - wcX, tz - wcZ) > 4 * 8192) { wcX = tx; wcZ = tz; }
            else { wcX += (tx - wcX) * 0.25f; wcZ += (tz - wcZ) * 0.25f; }
            if (Math.abs(tx - wcX) > 8 || Math.abs(tz - wcZ) > 8) postInvalidateDelayed(33);
            ux0 = wcX - vw / 2; ux1 = wcX + vw / 2; uz0 = wcZ - vh / 2; uz1 = wcZ + vh / 2;
        } else {
            // the map trimmed of its open-sea border (the land spans 5..95% across, 3..97% down),
            // as big as the panel allows and centred; the legend sits inside it on the sea
            final float cx0 = 0.05f, cx1 = 0.955f, cz0 = 0.03f, cz1 = 0.975f;
            ux0 = cx0 * WorldMap.WORLD_W; ux1 = cx1 * WorldMap.WORLD_W;
            uz0 = cz0 * WorldMap.WORLD_H; uz1 = cz1 * WorldMap.WORLD_H;
            float cw = ux1 - ux0, ch = uz1 - uz0;
            float mw = in.width(), mh = mw * ch / cw;
            if (mh > in.height()) { mh = in.height(); mw = mh * cw / ch; }
            dst = new RectF(in.centerX() - mw / 2, in.centerY() - mh / 2, in.centerX() + mw / 2, in.centerY() + mh / 2);
            wcX = -1;
        }
        float sx = map.getWidth() / (float) WorldMap.WORLD_W, sz = map.getHeight() / (float) WorldMap.WORLD_H;
        android.graphics.Rect src = new android.graphics.Rect(Math.round(ux0 * sx), Math.round(uz0 * sz),
                Math.round(ux1 * sx), Math.round(uz1 * sz));
        c.drawBitmap(map, src, dst, mapPaint);
        stroke.setColor(0x80FFFFFF);
        stroke.setStrokeWidth(2 * u);
        c.drawRect(dst, stroke);
        worldBox.set(dst);
        final float kx = dst.width() / (ux1 - ux0), kz = dst.height() / (uz1 - uz0);
        List<String> legend = new ArrayList<>();
        JSONArray veh = sea ? null : state.optJSONArray("veh");
        drawPlaces(c, dst, ux0, uz0, kx, kz, u, close, veh, sea);
        for (int i = 0; veh != null && i < veh.length(); i++) {
            JSONArray v = veh.optJSONArray(i);
            if (v == null) continue;
            String kind = v.optString(0);
            String e = vehicleEmoji(kind);
            float px = dst.left + (v.optInt(1) - ux0) * kx, py = dst.top + (v.optInt(2) - uz0) * kz;
            if (!dst.contains(px, py)) continue;      // off the close-up
            fill.setShader(null);
            fill.setColor(0xB0101830);
            c.drawCircle(px, py, 22 * u, fill);
            emoji.setTextSize(28 * u);
            c.drawText(e, px, py + 10 * u, emoji);
            String n = vehicleName(kind);
            if (!legend.contains(e + " " + n)) legend.add(e + " " + n);
        }
        if (wx >= 0) {
            float px = dst.left + (wx - ux0) * kx, py = dst.top + (wz - uz0) * kz;
            // the way the party faces: the way it last moved (the world map keeps no facing we read)
            if (state.has("wx")) {
                if (wLastX >= 0 && Math.hypot(wx - wLastX, wz - wLastZ) > 300) {
                    wHead = Math.atan2(wz - wLastZ, wx - wLastX);
                    wLastX = wx; wLastZ = wz;
                } else if (wLastX < 0 || Math.hypot(wx - wLastX, wz - wLastZ) > 8 * 8192) { wLastX = wx; wLastZ = wz; }
            }
            if (close && !Double.isNaN(wHead)) {
                float cone = 90 * u;
                mapPath.reset();
                mapPath.moveTo(px, py);
                for (int j = -8; j <= 8; j++) {
                    double aa = wHead + Math.toRadians(j * 4.0);
                    mapPath.lineTo(px + (float) Math.cos(aa) * cone, py + (float) Math.sin(aa) * cone);
                }
                mapPath.close();
                fill.setShader(new android.graphics.RadialGradient(px, py, cone, 0x70F5C84A, 0x00F5C84A, Shader.TileMode.CLAMP));
                c.drawPath(mapPath, fill);
            }
            float pulse = (float) (0.5 + 0.5 * Math.sin(System.currentTimeMillis() / 180.0));
            fill.setShader(null);
            fill.setColor(0x60FF3030);
            c.drawCircle(px, py, (14 + 10 * pulse) * u, fill);
            fill.setColor(Color.WHITE);
            c.drawCircle(px, py, 9 * u, fill);
            fill.setColor(0xFFE02828);
            c.drawCircle(px, py, 6.5f * u, fill);
            if (state.has("wx")) postInvalidateDelayed(50);   // keep the marker pulsing
            legend.add(0, "● You" + (state.has("wx") ? "" : " (last visit)"));
        }
        // what a tap does, top right on the map
        if (wx >= 0) {
            String hint = close ? "Tap: whole world" : "Tap: close-up";
            float hw = measure(hint, 24 * u) + 28 * u;
            RectF hb = new RectF(dst.right - 10 * u - hw, dst.top + 10 * u, dst.right - 10 * u, dst.top + 50 * u);
            fill.setShader(null);
            fill.setColor(0xB0101830);
            c.drawRoundRect(hb, 12 * u, 12 * u, fill);
            label(c, hint, hb.centerX(), hb.bottom - 12 * u, 24 * u, LIGHT, Paint.Align.CENTER);
        }
        if (!legend.isEmpty()) {
            float lw = 16 * u;                         // the legend's width, to size its backing
            for (String s : legend) {
                int sp = s.indexOf(' ');
                lw += (s.startsWith("●") ? 26 * u : 34 * u) + measure(s.substring(sp + 1), 26 * u) + 24 * u;
            }
            RectF box = new RectF(dst.left + 10 * u, dst.bottom - 54 * u, dst.left + 10 * u + lw, dst.bottom - 10 * u);
            fill.setShader(null);
            fill.setColor(0xB0101830);
            c.drawRoundRect(box, 12 * u, 12 * u, fill);
            float lx = box.left + 12 * u, ly = box.bottom - 13 * u;
            for (String s : legend) {
                boolean you = s.startsWith("●");
                if (you) {
                    fill.setColor(0xFFE02828);
                    c.drawCircle(lx + 9 * u, ly - 10 * u, 9 * u, fill);
                    label(c, s.substring(2), lx + 26 * u, ly, 26 * u, LIGHT, Paint.Align.LEFT);
                    lx += 26 * u + measure(s.substring(2), 26 * u) + 24 * u;
                } else {
                    int sp = s.indexOf(' ');
                    emoji.setTextSize(26 * u);
                    c.drawText(s.substring(0, sp), lx + 14 * u, ly, emoji);
                    label(c, s.substring(sp + 1), lx + 34 * u, ly, 26 * u, LIGHT, Paint.Align.LEFT);
                    lx += 34 * u + measure(s.substring(sp + 1), 26 * u) + 24 * u;
                }
            }
        }
        return in.bottom;
    }

    /** The towns and other places on the world map: a mark each, and a name wherever one fits. */
    private void drawPlaces(Canvas c, RectF dst, float ux0, float uz0, float kx, float kz, float u, boolean close, JSONArray veh, boolean sea) {
        int n = WorldPlaces.ALL.length;
        float size = (close ? 28 : 22) * u, r = (close ? 9 : 7) * u;
        float[] sx = new float[n], sy = new float[n], w = new float[n];
        for (int i = 0; i < n; i++) {
            WorldPlaces.Place q = WorldPlaces.ALL[i];
            sx[i] = dst.left + (q.x - ux0) * kx; sy[i] = dst.top + (q.z - uz0) * kz; w[i] = measure(q.name, size);
        }
        List<float[]> busy = new ArrayList<>();
        busy.add(new float[] { dst.right - 250 * u, dst.top, dst.right, dst.top + 56 * u });      // the hint
        busy.add(new float[] { dst.left, dst.bottom - 60 * u, dst.right, dst.bottom });           // the legend
        if (!close) for (int i = 0; veh != null && i < veh.length(); i++) {
            JSONArray v = veh.optJSONArray(i);
            if (v == null) continue;
            float px = dst.left + (v.optInt(1) - ux0) * kx, py = dst.top + (v.optInt(2) - uz0) * kz;
            busy.add(new float[] { px - 22 * u, py - 22 * u, px + 22 * u, py + 22 * u });
        }
        float[] box = { dst.left + 4 * u, dst.top + 4 * u, dst.right - 4 * u, dst.bottom - 4 * u };
        boolean[] been = WorldPlaces.been(state, prefs), on = new boolean[n];
        for (int i = 0; i < n; i++) on[i] = WorldPlaces.shown(WorldPlaces.ALL[i], sea, state);
        float[][] at = WorldPlaces.names(sx, sy, w, size, r, box, busy, on, been);
        fill.setShader(null);
        for (int i = 0; i < n; i++) {
            if (!on[i] || !dst.contains(sx[i], sy[i])) continue;
            int k = WorldPlaces.ALL[i].kind;
            float q = k == WorldPlaces.TOWN ? r : r * 0.75f;
            fill.setColor(0xFF101828);
            c.drawCircle(sx[i], sy[i], q + 2.5f * u, fill);
            fill.setColor(k == WorldPlaces.TOWN ? 0xFFFF8A3C : k == WorldPlaces.PLACE ? 0xFFF0E6C8 : k == WorldPlaces.SEA ? 0xFF50E6D2 : 0xFF9CD8FF);
            c.drawCircle(sx[i], sy[i], q, fill);
        }
        for (int i = 0; i < n; i++) {
            if (at[i] == null) continue;
            String t = WorldPlaces.ALL[i].name;
            float x = at[i][0], y = at[i][1] + size * 0.82f, d = 2 * u;
            for (int k = 0; k < 4; k++) label(c, t, x + (k < 2 ? d : -d), y + (k % 2 == 0 ? d : -d), size, 0xFF101828, Paint.Align.LEFT);
            label(c, t, x, y, size, WorldPlaces.ALL[i].kind == WorldPlaces.TOWN ? Color.WHITE : 0xFFD8DCE8, Paint.Align.LEFT);
        }
        for (String key : WorldPlaces.next(state, been)) {            // where the story goes on; off the close-up: which way
            WorldPlaces.Place q = WorldPlaces.of(key);
            if (q == null) continue;
            float X = dst.left + (q.x - ux0) * kx, Y = dst.top + (q.z - uz0) * kz;
            boolean here = dst.contains(X, Y);
            float cx = here ? X : Math.max(dst.left + 34 * u, Math.min(dst.right - 34 * u, X));
            float cy = here ? Y - (12 + 5 * (float) Math.sin(System.currentTimeMillis() % 1257 / 200.0)) * u : Math.max(dst.top + 84 * u, Math.min(dst.bottom - 90 * u, Y));
            double a = here ? Math.PI / 2 : Math.atan2(Y - cy, X - cx);
            float dx = (float) Math.cos(a), dy = (float) Math.sin(a), len = (here ? 24 : 36) * u, half = (here ? 16 : 13) * u;
            if (!here) { cx += dx * len / 2; cy += dy * len / 2; }
            Path mk = new Path();                                   // the point at (cx, cy)
            mk.moveTo(cx, cy);
            mk.lineTo(cx - dx * len - dy * half, cy - dy * len + dx * half);
            if (!here) mk.lineTo(cx - dx * len * 0.75f, cy - dy * len * 0.75f);      // a notch: an arrow, not a triangle
            mk.lineTo(cx - dx * len + dy * half, cy - dy * len - dx * half);
            mk.close();
            fill.setColor(0xFFFFE85A);
            c.drawPath(mk, fill);
            stroke.setStrokeWidth(3 * u);
            stroke.setColor(0xFF141428);
            c.drawPath(mk, stroke);
        }
    }

    // the sea's floor, painted the first time the party is under water
    private volatile android.graphics.Bitmap seaMap;
    private boolean seaAsked;
    android.graphics.Bitmap seaFloor() {
        if (!seaAsked) {
            seaAsked = true;
            final Context app = getContext().getApplicationContext();
            new Thread(() -> {
                seaMap = WorldGround.sea(app.getFilesDir(), new java.io.File(Storage.root(app), "game"));
                postInvalidate();
            }, "sea-floor").start();
        }
        return seaMap;
    }
    android.content.SharedPreferences visits() { return prefs; }

    // ---- the world map's close-up (tap the map for the whole world and back; remembered)
    boolean worldClose;
    private final RectF worldBox = new RectF();
    private float wcX = -1, wcZ;                      // the close-up's centre, easing after the party
    private int wLastX = -1, wLastZ;
    private double wHead = Double.NaN;                // radians, map space (x east, z south)

    // ---- the area map (a field's own map: AreaMap, src/ffnx_port/areamap.cpp) ------------------
    private final AreaMap area = new AreaMap();
    String lastPlay = "";                     // field or world: what the menu was opened from
    private int framedRev;
    private final RectF frame = new RectF();          // the map units in view, eased toward the area's
    private float pX, pZ, pDeg;                       // the player, eased
    private boolean pSeen;
    private long lastMapNs;
    private final float[] trail = new float[96];      // breadcrumbs (x, z), a ring
    private int trailHead, trailN;
    private long lastCrumb;
    private final Path mapPath = new Path();

    private void drawAreaMap(Canvas c, RectF in, float u) {
        final long now = System.nanoTime();
        final float dt = lastMapNs == 0 ? 0.016f : Math.min(0.1f, (now - lastMapNs) / 1e9f);
        lastMapNs = now;
        final float T = (android.os.SystemClock.uptimeMillis() % 1000000) / 1000f;
        JSONObject live = state.optJSONObject("map");
        JSONArray p = live != null && live.optInt("rev") == area.rev ? live.optJSONArray("p") : null;
        // the height group the player is on (levels: see AreaMap); kept while the menu is open
        if (p != null && live.has("lv")) { meGroup = area.groupOf(live.optInt("lv")); meRev = area.rev; }
        else if (meRev != area.rev) meGroup = -1;
        final int me = area.groups > 1 ? meGroup : -1;
        // a new area: framing eases over from the last one, the trail starts again
        RectF want = new RectF(area.bounds);
        float mx = Math.max(want.width(), 600) * 0.06f + 60, mz = Math.max(want.height(), 600) * 0.06f + 60;
        want.inset(-mx, -mz);
        if (framedRev != area.rev) {
            if (framedRev == 0 || frame.isEmpty()) frame.set(want);
            framedRev = area.rev;
            trailN = 0;
            pSeen = false;
        }
        RectF v = new RectF(in.left, in.top + 4 * u, in.right, in.bottom - 44 * u);   // a legend row below
        float k = Math.min(1, dt * 3.5f);
        frame.left += (want.left - frame.left) * k; frame.right += (want.right - frame.right) * k;
        frame.top += (want.top - frame.top) * k; frame.bottom += (want.bottom - frame.bottom) * k;
        final float sc = Math.min(v.width() / Math.max(1, frame.width()), v.height() / Math.max(1, frame.height()));
        final float ox = v.centerX() - frame.centerX() * sc, oz = v.centerY() + frame.centerY() * sc;
        final float fade = Math.min(1, (android.os.SystemClock.uptimeMillis() - area.loadedAt) / 450f);
        if (p != null) {
            float x = p.optInt(0), z = p.optInt(1), d = p.optInt(2);
            if (!pSeen) { pX = x; pZ = z; pDeg = d; pSeen = true; }
            float pk = Math.min(1, dt * 12);
            pX += (x - pX) * pk; pZ += (z - pZ) * pk;
            float dd = ((d - pDeg) % 360 + 540) % 360 - 180;           // the short way round
            pDeg = (pDeg + dd * Math.min(1, dt * 14) + 360) % 360;
        }

        c.save();
        c.clipRect(v);
        // a faint grid, in map units
        fill.setShader(null);
        fill.setColor(0x10FFFFFF);
        float step = 250 * sc;
        if (step > 18 * u) {
            for (float gx = ox + (float) Math.floor((v.left - ox) / step) * step; gx < v.right; gx += step) c.drawRect(gx, v.top, gx + 1, v.bottom, fill);
            for (float gy = oz + (float) Math.floor((v.top - oz) / step) * step; gy < v.bottom; gy += step) c.drawRect(v.left, gy, v.right, gy + 1, fill);
        }
        // floor and walls
        c.save();
        c.translate(ox, oz);
        c.scale(sc, -sc);
        // levels: floors above and below yours faint and under it, yours as always
        for (int pass = 0; pass < 2; pass++) for (int g = 0; g < area.floors.size(); g++) {
            boolean mine = me < 0 || g == me;
            if (mine != (pass == 1)) continue;
            float lk = mine ? 1 : 0.38f;
            fill.setColor(Color.argb((int) (120 * fade * (mine ? 1 : 0.7f)), (int) (70 * lk), (int) (120 * lk), (int) (220 * lk)));
            c.drawPath(area.floors.get(g), fill);
            stroke.setColor(Color.argb((int) (40 * fade * lk), 160, 200, 255));
            stroke.setStrokeWidth(1 * u / sc);
            c.drawPath(area.floors.get(g), stroke);
            stroke.setColor(Color.argb((int) (230 * fade * (mine ? 1 : 0.35f)), 220, 220, 240));
            stroke.setStrokeWidth((mine ? 3.2f : 2f) * u / sc);
            stroke.setStrokeCap(Paint.Cap.ROUND);
            c.drawPath(area.wallsOf.get(g), stroke);
            stroke.setStrokeCap(Paint.Cap.BUTT);
        }
        c.restore();

        // the trail
        if (pSeen) {
            long ms = android.os.SystemClock.uptimeMillis();
            if (ms - lastCrumb > 220) {
                lastCrumb = ms;
                int last = (trailHead + trailN - 1) % 48;
                if (trailN == 0 || Math.hypot(trail[2 * last] - pX, trail[2 * last + 1] - pZ) > 40) {
                    int at = (trailHead + trailN) % 48;
                    trail[2 * at] = pX; trail[2 * at + 1] = pZ;
                    if (trailN < 48) trailN++; else trailHead = (trailHead + 1) % 48;
                }
            }
            for (int i = 0; i < trailN; i++) {
                int at = (trailHead + i) % 48;
                fill.setColor(Color.argb((int) (30 + 140f * i / Math.max(1, trailN)), 245, 200, 74));
                c.drawCircle(ox + trail[2 * at] * sc, oz - trail[2 * at + 1] * sc, 3.5f * u, fill);
            }
        }

        // what is not there now (taken, or not to be had yet), and the chests already opened
        java.util.HashSet<Integer> off = new java.util.HashSet<>();
        JSONArray offs = live != null && live.optInt("rev") == area.rev ? live.optJSONArray("off") : null;
        for (int i = 0; offs != null && i < offs.length(); i++) off.add(offs.optInt(i));
        java.util.HashSet<Integer> open = new java.util.HashSet<>();
        JSONArray opens = live != null && live.optInt("rev") == area.rev ? live.optJSONArray("open") : null;
        for (int i = 0; opens != null && i < opens.length(); i++) open.add(opens.optInt(i));

        // the other characters
        JSONArray ac = live != null && live.optInt("rev") == area.rev ? live.optJSONArray("a") : null;
        for (int i = 0; ac != null && i < ac.length(); i++) {
            JSONArray a = ac.optJSONArray(i);
            if (a == null) continue;
            float X = ox + a.optInt(0) * sc, Y = oz - a.optInt(1) * sc;
            fill.setColor(0xFF0B1A4E);
            c.drawCircle(X, Y, 8 * u, fill);
            fill.setColor(0xFFB8C8E8);
            c.drawCircle(X, Y, 6 * u, fill);
        }
        // the name banner's place once settled: exit labels keep out of it
        String nm = state.optString("loc", "");                  // what the game calls the place now
        if (nm.startsWith("Menu - ")) nm = nm.substring(7);
        if (nm.isEmpty()) nm = area.name;
        RectF banner = new RectF();
        if (!nm.isEmpty()) {
            banner.set(v.left + 6 * u, v.top + 4 * u, v.left + 6 * u + measure(nm, 26 * u) + 28 * u, v.top + 4 * u + 26 * u + 22 * u);
        }
        // exits: gold gates that breathe, with where they lead (labels kept apart)
        List<RectF> placed = new ArrayList<>();
        placed.add(banner);
        float br = 0.6f + 0.4f * (float) Math.sin(T * 2.6);
        for (AreaMap.Mark m : area.marks) {
            if (m.kind != 4 && m.kind != 8) continue;
            RectF b;
            if (m.kind == 8) {                         // a line: drawn as a thick glowing bar
                float ax = ox + m.x * sc, ay = oz - m.z * sc, bx = ox + m.w * sc, by = oz - m.d * sc;
                b = new RectF(Math.min(ax, bx), Math.min(ay, by), Math.max(ax, bx), Math.max(ay, by));
                stroke.setStrokeCap(Paint.Cap.ROUND);
                stroke.setStrokeWidth(22 * u);
                stroke.setColor(Color.argb((int) (90 * br * fade), 245, 200, 74));
                c.drawLine(ax, ay, bx, by, stroke);
                stroke.setStrokeWidth(9 * u);
                stroke.setColor(Color.argb((int) (240 * fade), 245, 200, 74));
                c.drawLine(ax, ay, bx, by, stroke);
                stroke.setStrokeCap(Paint.Cap.BUTT);
                if (b.width() < 10 * u) b.inset((b.width() - 10 * u) / 2, 0);
                if (b.height() < 10 * u) b.inset(0, (b.height() - 10 * u) / 2);
            } else {
                b = new RectF(ox + m.x * sc, oz - (m.z + m.d) * sc, ox + (m.x + m.w) * sc, oz - m.z * sc);
                float minS = 12 * u;
                if (b.width() < minS) b.inset((b.width() - minS) / 2, 0);
                if (b.height() < minS) b.inset(0, (b.height() - minS) / 2);
                fill.setColor(Color.argb((int) (90 * br * fade), 245, 200, 74));
                r.set(b.left - 7 * u, b.top - 7 * u, b.right + 7 * u, b.bottom + 7 * u);
                c.drawRoundRect(r, 9 * u, 9 * u, fill);
                fill.setColor(Color.argb((int) (240 * fade), 245, 200, 74));
                c.drawRoundRect(b, 5 * u, 5 * u, fill);
            }
            int way = me < 0 ? 0 : area.above(m.group, me);      // up a level, or down
            if (!m.label.isEmpty()) {
                String lab = "→ " + m.label;
                float tw = measure(lab, 24 * u) + (way != 0 ? 22 * u : 0);
                float lx = Math.max(v.left + 6 * u, Math.min(v.right - tw - 6 * u, b.centerX() - tw / 2));
                float ly = b.top - 14 * u < v.top + 26 * u ? b.bottom + 30 * u : b.top - 14 * u;
                RectF lr = new RectF(lx - 8 * u, ly - 24 * u, lx + tw + 8 * u, ly + 8 * u);
                // above the exit, else below it, else nudged down past what is in the way
                if (hits(lr, placed)) { ly = b.bottom + 30 * u; lr.offsetTo(lr.left, ly - 24 * u); }
                for (int tries = 0; tries < 6 && hits(lr, placed); tries++) { ly += 34 * u; lr.offsetTo(lr.left, ly - 24 * u); }
                if (hits(lr, placed) && RectF.intersects(lr, banner)) { lx = Math.min(v.right - tw - 6 * u, banner.right + 14 * u); lr.offsetTo(lx - 8 * u, lr.top); }
                placed.add(new RectF(lr));
                fill.setColor(0xB0101830);
                r.set(lx - 8 * u, ly - 24 * u, lx + tw + 8 * u, ly + 8 * u);
                c.drawRoundRect(r, 8 * u, 8 * u, fill);
                if (way != 0) { drawStep(c, lx + 8 * u, ly - 8 * u, u, way > 0); lx += 22 * u; }
                label(c, lab, lx, ly, 24 * u, 0xFFFFE6A0, Paint.Align.LEFT);
            } else if (way != 0) drawStep(c, b.centerX(), b.top - 14 * u, u, way > 0);
        }
        // things to look at (small pale dots), items, hidden finds (a glowing gold dot) and save
        // points: marks only, no names (as the FF9 port, the user's choice)
        boolean finds = false;
        for (AreaMap.Mark m : area.marks) {                       // where the story goes on: a yellow marker that bobs
            if (m.kind != 13 || off.contains(m.index)) continue;
            float X = ox + m.x * sc, Y = oz - m.z * sc - (12 + 5 * (float) Math.sin(T * 5)) * u;
            Path mk = new Path();
            mk.moveTo(X - 17 * u, Y - 24 * u); mk.lineTo(X + 17 * u, Y - 24 * u); mk.lineTo(X, Y); mk.close();
            fill.setColor(Color.argb((int) (255 * fade), 255, 232, 90));
            c.drawPath(mk, fill);
            stroke.setStrokeWidth(3 * u);
            stroke.setColor(Color.argb((int) (255 * fade), 20, 20, 40));
            c.drawPath(mk, stroke);
        }
        for (AreaMap.Mark m : area.marks) {
            if (m.kind != 11 || off.contains(m.index)) continue;
            float X = ox + m.x * sc, Y = oz - m.z * sc;
            float fa = me >= 0 && m.group >= 0 && m.group != me ? fade * 0.4f : fade;
            fill.setColor(Color.argb((int) (255 * fa), 26, 32, 56));
            c.drawCircle(X, Y, 6.5f * u, fill);
            fill.setColor(Color.argb((int) (230 * fa), 232, 238, 255));
            c.drawCircle(X, Y, 4.5f * u, fill);
        }
        for (AreaMap.Mark m : area.marks) {
            if ((m.kind < 5 || m.kind > 7) && m.kind != 10 && m.kind != 12 || off.contains(m.index)) continue;
            float X = ox + m.x * sc, Y = oz - m.z * sc;
            boolean elsewhere = me >= 0 && m.group >= 0 && m.group != me;   // on another level
            float fa = elsewhere ? fade * 0.4f : fade;
            if (m.kind == 12) { if (!elsewhere) drawLadderIcon(c, X, Y, u, m.sub, fa); }
            else if (m.kind == 7) drawSaveIcon(c, X, Y, u, T, fa);
            else if (m.kind == 10) { drawFindIcon(c, X, Y, u, T + m.index, fa); finds = true; }
            else if (open.contains(m.index)) drawOpenedIcon(c, X, Y, u, fa);
            else drawItemIcon(c, X, Y, u, m.kind == 6 ? 0 : m.sub, fa);
        }
        // the player: facing cone, pulsing ring, arrow
        if (pSeen) {
            float X = ox + pX * sc, Y = oz - pZ * sc;
            double a = Math.toRadians(pDeg);
            float fx = (float) Math.sin(a), fz = (float) Math.cos(a);       // 0 = up on the map, clockwise
            float cone = 90 * u;
            mapPath.reset();
            mapPath.moveTo(X, Y);
            for (int j = -8; j <= 8; j++) {
                double aa = a + Math.toRadians(j * 4.0);
                mapPath.lineTo(X + (float) Math.sin(aa) * cone, Y - (float) Math.cos(aa) * cone);
            }
            mapPath.close();
            fill.setShader(new android.graphics.RadialGradient(X, Y, cone, 0x70F5C84A, 0x00F5C84A, Shader.TileMode.CLAMP));
            c.drawPath(mapPath, fill);
            fill.setShader(null);
            float ph = (T * 0.9f) % 1f;
            stroke.setStrokeWidth(3 * u);
            stroke.setColor(Color.argb((int) (255 * (1 - ph)), 245, 200, 74));
            c.drawCircle(X, Y, (13 + 30 * ph) * u, stroke);
            fill.setColor(Color.WHITE);
            c.drawCircle(X, Y, 12 * u, fill);
            fill.setColor(0xFFE02828);
            c.drawCircle(X, Y, 8.5f * u, fill);
            mapPath.reset();
            mapPath.moveTo(X + fx * 24 * u, Y - fz * 24 * u);
            mapPath.lineTo(X - fz * 8 * u + fx * 11 * u, Y - fx * 8 * u - fz * 11 * u);
            mapPath.lineTo(X + fz * 8 * u + fx * 11 * u, Y + fx * 8 * u - fz * 11 * u);
            mapPath.close();
            fill.setColor(Color.WHITE);
            c.drawPath(mapPath, fill);
        }
        c.restore();

        // the area's name: big on entry, then it settles in the corner
        if (!nm.isEmpty()) {
            float age = (android.os.SystemClock.uptimeMillis() - area.loadedAt) / 1000f;
            float big = age < 2.2f ? 1 : Math.max(0, 1 - (age - 2.2f) / 0.5f);
            float slide = Math.min(1, age / 0.35f);
            float sz = (26 + 16 * big) * u;
            float tw = measure(nm, sz);
            float bx = v.left + 6 * u, by = v.top + 4 * u - (1 - slide) * 30 * u;
            fill.setColor(Color.argb((int) (210 * slide), 10, 16, 40));
            r.set(bx, by, bx + tw + 28 * u, by + sz + 22 * u);
            c.drawRoundRect(r, 12 * u, 12 * u, fill);
            stroke.setStrokeWidth(2 * u);
            stroke.setColor(Color.argb((int) (160 * slide), 245, 200, 74));
            c.drawRoundRect(r, 12 * u, 12 * u, stroke);
            label(c, nm, bx + 14 * u, by + sz + 6 * u, sz, Color.argb((int) (255 * slide), 255, 255, 255), Paint.Align.LEFT);
        }
        // the key
        float ly = in.bottom - 12 * u, lx = in.left + 8 * u;
        fill.setColor(0xFFE02828);
        c.drawCircle(lx + 9 * u, ly - 9 * u, 8 * u, fill);
        label(c, "You", lx + 24 * u, ly, 22 * u, LIGHT, Paint.Align.LEFT);
        lx += 24 * u + measure("You", 22 * u) + 22 * u;
        fill.setColor(0xFFF5C84A);
        r.set(lx, ly - 15 * u, lx + 18 * u, ly - 3 * u);
        c.drawRoundRect(r, 3 * u, 3 * u, fill);
        label(c, "Exit", lx + 26 * u, ly, 22 * u, LIGHT, Paint.Align.LEFT);
        lx += 26 * u + measure("Exit", 22 * u) + 22 * u;
        drawItemIcon(c, lx + 9 * u, ly - 9 * u, u * 0.8f, 0, 1);
        label(c, "Item", lx + 24 * u, ly, 22 * u, LIGHT, Paint.Align.LEFT);
        lx += 24 * u + measure("Item", 22 * u) + 22 * u;
        drawItemIcon(c, lx + 9 * u, ly - 9 * u, u * 0.8f, 1, 1);
        label(c, "Materia", lx + 24 * u, ly, 22 * u, LIGHT, Paint.Align.LEFT);
        lx += 24 * u + measure("Materia", 22 * u) + 22 * u;
        drawSaveIcon(c, lx + 9 * u, ly - 9 * u, u * 0.8f, T, 1);
        label(c, "Save", lx + 24 * u, ly, 22 * u, LIGHT, Paint.Align.LEFT);
        lx += 24 * u + measure("Save", 22 * u) + 22 * u;
        if (finds && lx + 24 * u + measure("Hidden", 22 * u) < in.right) {
            drawFindIcon(c, lx + 9 * u, ly - 9 * u, u * 0.8f, T, 1);
            label(c, "Hidden", lx + 24 * u, ly, 22 * u, LIGHT, Paint.Align.LEFT);
        }
        postInvalidateOnAnimation();
    }

    private int meGroup = -1, meRev;

    /** A small yellow arrowhead: up a level (or down). */
    private void drawStep(Canvas c, float x, float y, float u, boolean up) {
        mapPath.reset();
        float h = up ? -7 * u : 7 * u;
        mapPath.moveTo(x, y + h); mapPath.lineTo(x + 8 * u, y - h); mapPath.lineTo(x - 8 * u, y - h); mapPath.close();
        fill.setShader(null);
        fill.setColor(0xFFFFE85A);
        c.drawPath(mapPath, fill);
        stroke.setStrokeWidth(1.5f * u);
        stroke.setColor(0xFF281C00);
        c.drawPath(mapPath, stroke);
    }

    /** A ladder's end: gold rails and rungs, with the way it goes (sub 1 up, 2 down). */
    private void drawLadderIcon(Canvas c, float X, float Y, float u, int way, float alpha) {
        int al = (int) (255 * alpha);
        fill.setShader(null);
        fill.setColor(Color.argb(al, 60, 40, 8));
        r.set(X - 10 * u, Y - 14 * u, X + 10 * u, Y + 14 * u);
        c.drawRoundRect(r, 4 * u, 4 * u, fill);
        fill.setColor(Color.argb(al, 245, 200, 74));
        c.drawRect(X - 7 * u, Y - 12 * u, X - 4 * u, Y + 12 * u, fill);
        c.drawRect(X + 4 * u, Y - 12 * u, X + 7 * u, Y + 12 * u, fill);
        for (int k = -1; k <= 2; k++) c.drawRect(X - 5 * u, Y + (k * 7 - 4) * u, X + 5 * u, Y + (k * 7 - 2) * u, fill);
        if (way != 0) drawStep(c, X, way == 1 ? Y - 24 * u : Y + 24 * u, u, way == 1);
    }

    private static boolean hits(RectF r, List<RectF> others) {
        for (RectF o : others) if (RectF.intersects(r, o)) return true;
        return false;
    }

    /** Something hidden to pick up: a gold dot with a slow glow. */
    private void drawFindIcon(Canvas c, float X, float Y, float u, float T, float alpha) {
        float ph = 0.5f + 0.5f * (float) Math.sin(T * 3);
        fill.setColor(Color.argb((int) ((40 + 50 * ph) * alpha), 245, 200, 74));
        c.drawCircle(X, Y, (11 + 6 * ph) * u, fill);
        fill.setColor(Color.argb((int) (255 * alpha), 32, 24, 16));
        c.drawCircle(X, Y, 9 * u, fill);
        fill.setColor(Color.argb((int) (255 * alpha), 245, 200, 74));
        c.drawCircle(X, Y, 7 * u, fill);
    }

    /** A chest (or whatever held the item) already emptied: its outline. */
    private void drawOpenedIcon(Canvas c, float X, float Y, float u, float alpha) {
        stroke.setStrokeWidth(2.5f * u);
        stroke.setColor(Color.argb((int) (150 * alpha), 200, 154, 96));
        r.set(X - 13 * u, Y - 10 * u, X + 13 * u, Y + 10 * u);
        c.drawRoundRect(r, 4 * u, 4 * u, stroke);
        c.drawLine(X - 13 * u, Y - 3 * u, X + 13 * u, Y - 3 * u, stroke);
    }

    /** An item on the map: a chest (item), a green orb (materia), a coin (gil). */
    private void drawItemIcon(Canvas c, float X, float Y, float u, int sub, float alpha) {
        int al = (int) (255 * alpha);
        fill.setShader(null);
        if (sub == 1) {
            fill.setColor(Color.argb(al, 10, 30, 14));
            c.drawCircle(X, Y, 11 * u, fill);
            fill.setShader(new android.graphics.RadialGradient(X - 3 * u, Y - 3 * u, 11 * u,
                    Color.argb(al, 200, 255, 190), Color.argb(al, 40, 170, 70), Shader.TileMode.CLAMP));
            c.drawCircle(X, Y, 9 * u, fill);
            fill.setShader(null);
        } else if (sub == 2) {
            fill.setColor(Color.argb(al, 60, 40, 0));
            c.drawCircle(X, Y, 11 * u, fill);
            fill.setColor(Color.argb(al, 245, 200, 74));
            c.drawCircle(X, Y, 9 * u, fill);
            label(c, "G", X, Y + 6 * u, 16 * u, Color.argb(al, 90, 60, 0), Paint.Align.CENTER);
        } else {
            r.set(X - 11 * u, Y - 9 * u, X + 11 * u, Y + 9 * u);
            fill.setColor(Color.argb(al, 40, 20, 6));
            c.drawRoundRect(r, 4 * u, 4 * u, fill);
            r.inset(2 * u, 2 * u);
            fill.setColor(Color.argb(al, 190, 120, 50));
            c.drawRoundRect(r, 3 * u, 3 * u, fill);
            fill.setColor(Color.argb(al, 245, 200, 74));
            c.drawRect(X - 9 * u, Y - 2 * u, X + 9 * u, Y + 1 * u, fill);
            c.drawRect(X - 2 * u, Y - 3 * u, X + 2 * u, Y + 3 * u, fill);
        }
    }

    /** A save point: a turning crystal in the save point's colours. */
    private void drawSaveIcon(Canvas c, float X, float Y, float u, float T, float alpha) {
        int al = (int) (255 * alpha);
        float glow = 0.5f + 0.5f * (float) Math.sin(T * 3);
        fill.setShader(null);
        fill.setColor(Color.argb((int) (al * (0.25f + 0.25f * glow)), 120, 220, 255));
        c.drawCircle(X, Y, (16 + 4 * glow) * u, fill);
        float w = 9 * u * (0.55f + 0.45f * Math.abs((float) Math.cos(T * 1.6))), h = 14 * u;
        mapPath.reset();
        mapPath.moveTo(X, Y - h); mapPath.lineTo(X + w, Y); mapPath.lineTo(X, Y + h); mapPath.lineTo(X - w, Y); mapPath.close();
        fill.setShader(new LinearGradient(X - w, Y - h, X + w, Y + h, new int[] {
                Color.argb(al, 255, 120, 200), Color.argb(al, 120, 220, 255), Color.argb(al, 160, 255, 160) }, null, Shader.TileMode.CLAMP));
        c.drawPath(mapPath, fill);
        fill.setShader(null);
        stroke.setStrokeWidth(1.5f * u);
        stroke.setColor(Color.argb(al, 255, 255, 255));
        c.drawPath(mapPath, stroke);
    }

    private static String vehicleEmoji(String k) {
        switch (k) {
        case "highwind": return "✈️";
        case "buggy": return "🚙";
        case "bronco": return "🛩️";
        case "chocobo": return "🐤";
        case "submarine": return "🚢";
        case "ultima": return "🐉";
        default: return "•";
        }
    }

    static String vehicleName(String k) {
        switch (k) {
        case "highwind": return "Highwind";
        case "buggy": return "Buggy";
        case "bronco": return "Tiny Bronco";
        case "chocobo": return "Chocobo";
        case "submarine": return "Submarine";
        case "ultima": return "Ultimate Weapon";
        default: return k;
        }
    }

    private static String slowText(int percent) { return percent == 50 ? "½×" : percent == 25 ? "¼×" : percent + "%"; }

    /** The boosters as big buttons, a countdown banner when one runs, and the save's counters. */
    private float drawExtras(Canvas c, RectF in, float y, float u) {
        JSONObject st = state.optJSONObject("stats");
        if (st == null) st = new JSONObject();
        long cd = st.optLong("countdown");
        if (cd > 0) {
            RectF bn = new RectF(in.left, y + 4 * u, in.right, y + 64 * u);
            goldWindow(c, bn, false);
            label(c, "Countdown", bn.left + 20 * u, bn.centerY() + 11 * u, 30 * u, 0xFFFFE08A, Paint.Align.LEFT);
            label(c, String.format(java.util.Locale.US, "%d:%02d left", cd / 60, cd % 60), bn.right - 20 * u, bn.centerY() + 11 * u, 30 * u,
                  0xFFFFE08A, Paint.Align.RIGHT);
            y += 80 * u;
        }
        int speed = Math.max(1, state.optInt("speed", 1)), slow = state.optInt("slow");
        String[] names = { "Speed", "Slow", "No battles", "Battle+", "Auto battle", "Auto escape" };
        int[] cmds = { CMD_SPEED, CMD_SLOW, CMD_BATTLES, CMD_BPLUS, CMD_AUTO, CMD_ESCAPE };
        boolean[] on = { speed > 1, slow > 0, state.optInt("noenc") == 1, state.optInt("bplus") == 1, state.optInt("auto") == 1, state.optInt("esc") == 1 };
        String[] val = { speed > 1 ? state.optString("speedx", String.valueOf(speed)) + "×" : "OFF", slow > 0 ? slowText(slow) : "OFF", on[2] ? "ON" : "OFF", on[3] ? "ON" : "OFF", on[4] ? "ON" : "OFF", on[5] ? "ON" : "OFF" };
        if (state.optInt("swap") == 1) {                        // Swap members in battle (#177)
            names = java.util.Arrays.copyOf(names, 7); names[6] = "Swap member";
            cmds = java.util.Arrays.copyOf(cmds, 7); cmds[6] = CMD_MEMBER;
            on = java.util.Arrays.copyOf(on, 7);
            val = java.util.Arrays.copyOf(val, 7); val[6] = "";
        }
        float gap = 12 * u, bh = 74 * u;
        int cols = in.width() >= 4 * 250 * u + 3 * gap ? 4 : in.width() >= 2 * 250 * u + gap ? 2 : 1;   // narrow: one under another
        float bw = (in.width() - (cols - 1) * gap) / cols;
        for (int i = 0; i < names.length; i++) {
            float bx = in.left + (i % cols) * (bw + gap), by = y + 4 * u + (i / cols) * (bh + gap);
            RectF b = new RectF(bx, by, bx + bw, by + bh);
            if (on[i]) {
                fill.setShader(new LinearGradient(b.left, b.top, b.left, b.bottom, 0xFF22306A, 0xFF101A44, Shader.TileMode.CLAMP));
                c.drawRoundRect(b, 12 * u, 12 * u, fill);
                fill.setShader(null);
                stroke.setColor(GOLD);
                stroke.setStrokeWidth(4 * u);
                c.drawRoundRect(b, 12 * u, 12 * u, stroke);
            } else window(c, b.left, b.top, b.right, b.bottom);
            float tw = measure(names[i] + "  ", 30 * u), vw = measure(val[i], 28 * u);
            float sx = b.centerX() - (tw + vw) / 2;
            label(c, names[i] + "  ", sx, b.centerY() + 11 * u, 30 * u, on[i] ? GOLD : WHITE, Paint.Align.LEFT);
            label(c, val[i], sx + tw, b.centerY() + 11 * u, 28 * u, on[i] ? GOLD : LIGHT, Paint.Align.LEFT);
            toggleBoxes.add(b);
            toggleCmds.add(cmds[i]);
        }
        int trows = (names.length + cols - 1) / cols;
        y += trows * bh + (trows - 1) * gap + 24 * u;
        String[][] rows = {
            { "Battles fought", grouped(st.optLong("battles")) },
            { "Escapes", grouped(st.optLong("escapes")) },
            { "Enemies defeated", grouped(st.optLong("kills")) },
            { "Chocobo races won", grouped(st.optLong("races")) },
            { "Key items", String.valueOf(strings(state.optJSONArray("keys")).size()) },
        };
        for (String[] row : rows) {
            label(c, row[0], in.left, y + 36 * u, 30 * u, LABEL, Paint.Align.LEFT);
            label(c, row[1], in.right, y + 36 * u, 30 * u, WHITE, Paint.Align.RIGHT);
            divider(c, in, y + 52 * u, u);
            y += 54 * u;
        }
        // Date points (#71): who Cloud is closest to; the highest goes on the Gold Saucer date.
        JSONArray love = state.optJSONArray("love");
        if (love != null && love.length() > 0) {
            y += 20 * u;
            label(c, "Date points", in.left, y + 36 * u, 30 * u, GOLD, Paint.Align.LEFT);
            label(c, "highest = Gold Saucer date", in.right, y + 36 * u, 24 * u, DIM, Paint.Align.RIGHT);
            y += 50 * u;
            int best = -1, top = -1;
            for (int i = 0; i < love.length(); i++) {
                JSONArray e = love.optJSONArray(i);
                int v = e == null ? 0 : e.optInt(1);
                if (v > top) { top = v; best = i; }
            }
            String[] fallback = { "Aerith", "Tifa", "Yuffie", "Barret" };
            for (int i = 0; i < love.length(); i++) {
                JSONArray e = love.optJSONArray(i);
                if (e == null) continue;
                String nm = e.optString(0);
                if (nm.isEmpty() && i < fallback.length) nm = fallback[i];
                int v = e.optInt(1);
                boolean lead = i == best && v > 0;
                label(c, (lead ? "♥ " : "") + nm, in.left, y + 36 * u, 30 * u, lead ? 0xFFFF8FB0 : LABEL, Paint.Align.LEFT);
                float bx = in.left + in.width() * 0.42f, bwid = in.width() * 0.40f;
                bar(c, bx, y + 22 * u, bwid, 10 * u, Math.min(1.0, v / 255.0), lead ? 0xFFFF8FB0 : 0xFF6F8FD0);
                label(c, String.valueOf(v), in.right, y + 36 * u, 30 * u, WHITE, Paint.Align.RIGHT);
                divider(c, in, y + 52 * u, u);
                y += 54 * u;
            }
        }
        if (onLeave != null) {         // last, away from the boosters; it asks first
            RectF b = new RectF(in.left, y + 24 * u, in.right, y + 98 * u);
            window(c, b.left, b.top, b.right, b.bottom);
            label(c, "Leave the game", b.centerX(), b.centerY() + 11 * u, 30 * u, WHITE, Paint.Align.CENTER);
            toggleBoxes.add(b);
            toggleCmds.add(CMD_LEAVE);
            y += 110 * u;
        }
        return y + 10 * u;
    }

    // ---- the deck -----------------------------------------------------------------------------

    private void drawDeck(Canvas c, float W, float u, float pad, float deckT, float deckH, boolean battle) {
        if (!deck) return;
        float gap = 12 * u;
        int rows = narrow() ? 2 : 1, per = (buttons.length + rows - 1) / rows;
        float bw = (W - 2 * pad - gap * (per - 1)) / per, bh = (deckH - gap * (rows - 1)) / rows;
        for (int i = 0; i < buttons.length; i++) {
            Button b = buttons[i];
            float l = pad + (i % per) * (bw + gap), top = deckT + (i / per) * (bh + gap);
            b.box.set(l, top, l + bw, top + bh);
            boolean on = (b.cmd == CMD_SPEED && state.optInt("speed", 1) > 1)
                    || (b.cmd == CMD_SLOW && state.optInt("slow") > 0)
                    || (b.cmd == CMD_BATTLES && state.optInt("noenc") == 1)
                    || (b.cmd == CMD_BPLUS && state.optInt("bplus") == 1)
                    || (b.cmd == CMD_AUTO && state.optInt("auto") == 1);
            window(c, b.box.left, b.box.top, b.box.right, b.box.bottom);
            if (on) {
                stroke.setColor(GOLD);
                stroke.setStrokeWidth(5 * u);
                c.drawRoundRect(b.box, 14 * u, 14 * u, stroke);
            }
            if (b == pressed) {
                fill.setColor(0x55FFFFFF);
                c.drawRoundRect(b.box, 14 * u, 14 * u, fill);
            }
            String t = (battle && b.pad == PAD_Y) ? "Back" : b.label;
            if (b.cmd == CMD_SPEED && state.optInt("speed", 1) > 1) t = "Speed " + state.optString("speedx", String.valueOf(state.optInt("speed", 1))) + "×";
            else if (b.cmd == CMD_SLOW && state.optInt("slow") > 0) t = "Slow " + slowText(state.optInt("slow"));
            else if (b.cmd == CMD_BATTLES && state.optInt("noenc") == 1) t = "No battles";
            emoji.setTextSize(30 * u);
            emoji.setColor(on ? GOLD : WHITE);
            c.drawText(b.icon, b.box.centerX(), b.box.top + bh * 0.40f, emoji);
            fitLabel(c, t, b.box.centerX(), b.box.top + bh * 0.80f, 30 * u, bw - 12 * u, on ? GOLD : WHITE, Paint.Align.CENTER);
        }
    }

    // ---- battle windows on this screen (Settings: off by default; companion_render.cpp) -------

    private void drawBattleWindows(Canvas c, float W, float u, float pad, float deckT) {
        JSONArray en = state.optJSONArray("enemies");
        int ne = en == null ? 0 : en.length();
        int rows = Math.max(1, (ne + 1) / 2);
        float rowH = 50 * u, enT = pad, enB = enT + 16 * u + rows * rowH;
        fill.setShader(null);
        fill.setColor(Color.BLACK);
        c.drawRect(0, 0, W, enB + pad, fill);
        window(c, pad, enT, W - pad, enB);
        float colW = (W - pad * 2 - 80 * u) / 2f;   // 20 margins, 40 between the columns
        for (int i = 0; i < ne; i++) {
            JSONObject e = en.optJSONObject(i);
            int hp = e.optInt("hp"), mhp = Math.max(1, e.optInt("mhp"));
            float x = pad + 20 * u + (i % 2) * (colW + 40 * u), y = enT + 8 * u + (i / 2) * rowH;
            String nm = e.optString("name");
            label(c, nm.isEmpty() ? "#" + e.optInt("slot") : nm, x, y + 28 * u, 28 * u, hp > 0 ? Color.WHITE : 0xFF8090B0, Paint.Align.LEFT);
            label(c, hp + "/" + mhp, x + colW, y + 28 * u, 26 * u, 0xFFDCDCF0, Paint.Align.RIGHT);
            bar(c, x, y + 36 * u, colW, 8 * u, (double) hp / mhp, 0xFFE05050);
        }
        // the game's windows in between (native code draws them; leave the area clear)
        int areaTop = (int) (enB + pad), areaBottom = (int) (deckT - pad);
        if (areaTop != this.areaTop || areaBottom != this.areaBottom) {
            this.areaTop = areaTop; this.areaBottom = areaBottom;
            nativeSetArea(areaTop, areaBottom);
        }
        fill.setColor(Color.BLACK);
        c.drawRect(0, areaBottom, W, getHeight(), fill);
        regions = state.optJSONArray("layout");
    }

    /** The hide button: a small window with a chevron pointing toward the panels' outer edge. */
    private void drawHideButton(Canvas c, RectF b, float u) {
        window(c, b.left, b.top, b.right, b.bottom);
        if (hidePressed) {
            fill.setShader(null);
            fill.setColor(0x55FFFFFF);
            c.drawRoundRect(b, 14 * u, 14 * u, fill);
        }
        stroke.setColor(WHITE);
        stroke.setStrokeWidth(5 * u);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        float cx = b.centerX(), cy = b.centerY(), dx = b.width() * 0.13f, dy = b.height() * 0.22f;
        // panels at the game's right hide to the right: the chevron points right (away from the game)
        float tip = hideAtLeft ? cx + dx : cx - dx, back = hideAtLeft ? cx - dx : cx + dx;
        c.drawLine(back, cy - dy, tip, cy, stroke);
        c.drawLine(tip, cy, back, cy + dy, stroke);
        stroke.setStrokeCap(Paint.Cap.BUTT);
    }

    /** An open book: two pages with a few lines, on the window's colours. */
    private void drawBook(Canvas c, RectF b, float u) {
        float cx = b.centerX(), w = b.width() * 0.42f, top = b.top + b.height() * 0.2f, bot = b.bottom - b.height() * 0.16f;
        float sag = b.height() * 0.08f;
        fill.setShader(null);
        for (int side = -1; side <= 1; side += 2) {
            android.graphics.Path p = new android.graphics.Path();
            p.moveTo(cx, top + sag);
            p.quadTo(cx + side * w * 0.5f, top - sag, cx + side * w, top);
            p.lineTo(cx + side * w, bot);
            p.quadTo(cx + side * w * 0.5f, bot - sag * 2, cx, bot);
            p.close();
            fill.setColor(0xFFF2EEDC);
            c.drawPath(p, fill);
            stroke.setColor(0xFF2A3A80);
            stroke.setStrokeWidth(3 * u);
            c.drawPath(p, stroke);
            stroke.setStrokeWidth(2 * u);
            stroke.setColor(0xFF8090B0);
            for (int k = 1; k <= 3; k++) {
                float y = top + sag + (bot - top - sag) * k / 4.5f;
                c.drawLine(cx + side * w * 0.18f, y, cx + side * w * 0.82f, y - sag * 0.6f, stroke);
            }
        }
    }

    /** The guide app on this (the bottom) screen: the panels step aside, and its back button
     *  brings them back. Started straight from here, with no activity of ours on this screen:
     *  the Thor gives an app with an activity on the bottom screen that screen's volume (0 out
     *  of the box), which muted the game while the guide was open. Its launcher intent brings a
     *  guide that is already running back to the front, on the page it was left on. */
    private void openGuide() {
        try {
            android.content.Intent i = new android.content.Intent(guide);
            i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK | android.content.Intent.FLAG_ACTIVITY_NO_ANIMATION);
            android.app.ActivityOptions o = android.app.ActivityOptions.makeBasic();
            if (getDisplay() != null) o.setLaunchDisplayId(getDisplay().getDisplayId());
            getContext().startActivity(i, o.toBundle());
            GameActivity.guideOpened(getDisplay() != null ? getDisplay().getDisplayId() : -1);
        } catch (RuntimeException e) {
            flash = guideName + " could not open";
            flashUntil = System.currentTimeMillis() + 2500;
            invalidate();
        }
    }

    // ---- the DS view (DsView), Settings > Screen > Second screen style -------------------------
    // Drawn in the panels' place on a second screen of its own; the panels stay for the narrow
    // column beside the game, the ones that open over it, and the game's windows drawn here.
    private DsView ds;
    private boolean dsNow;
    /** Below the game on the only screen (Portrait, Split; #145), where the area may be a tall one: the
     *  DS view is centred in it. Beside the game or over it (onHide) the panels stay. */
    private boolean dsBelow;
    void setDsBelow() { dsBelow = true; setDsView(true); }
    private volatile GameFont modFont;
    /** Settings > Second screen (#160): the DS view stretched over a second screen of another shape (4:3), no bars. */
    private boolean dsFill;
    void setDsFill(boolean on) { dsFill = on; }
    boolean dsFill() { return dsFill && !dsBelow; }
    boolean dsViewOn() { return ds != null; }
    boolean dsBelowSet() { return dsBelow; }
    void setDsView(boolean on) {
        if (!on) { ds = null; postInvalidate(); return; }
        final DsView d = ds = new DsView(this);
        final Context app = getContext().getApplicationContext();
        new Thread(() -> {
            d.load(app, new java.io.File(Storage.root(app), "game"));
            d.letters(modFont);
        }, "ds-view").start();
    }
    AreaMap areaMap() { return area; }
    android.graphics.Bitmap flatWorld() { return worldMap; }
    boolean battleMenuOn() { return battleMenuOn; }
    boolean hasGuide() { return guide != null; }
    String note() { return flash != null && System.currentTimeMillis() < flashUntil ? flash : null; }
    Missables.Stretch missables() { return missablesOn ? Missables.at(state.optInt("gm", -1)) : null; }
    void tapFeel() { Haptics.tap(this, android.view.HapticFeedbackConstants.VIRTUAL_KEY); }
    void guideTap() {
        refreshGuide();                  // installed or removed meanwhile
        if (guide != null) openGuide();
        else GuideInstaller.start(getContext(), guideApp, getDisplay() != null ? getDisplay().getDisplayId() : -1);
    }
    void command(int cmd) {
        for (Button b : buttons) if (b.cmd == cmd && b.pad == 0) { runButton(b); return; }
        nativeCommand(cmd);   // not in the deck: auto escape (#166)
    }
    void menuTap() { for (Button b : buttons) if (b.pad == PAD_Y) runButton(b); }
    void worldToggle() { worldClose = !worldClose; prefs.edit().putBoolean("world_close", worldClose).apply(); }

    // ---- the touch battle menu (battle_menu.cpp "bm") -----------------------------------------
    // In battle the Auto tab is the game's battle menu drawn for touch: the enemies across the
    // top (tap one for what Sense would tell), whose turn it is with the party's portraits and
    // ATB, then the commands as big buttons. A tap steers the game's own cursor there and
    // presses OK (native code, one D-pad step at a time); the game's cursor, moved by either,
    // is drawn as the gold outline and the hand.

    static native void nativeBattleMenu(int kind, int a, int b);
    private static native void nativeBattleMenuShown();
    static native void nativeBattleMenuLayout(int per);   // the D-pad follows this list's layout
    static final int BM_CMD = 1, BM_CHANGE = 2, BM_DEFEND = 3, BM_LIST = 4, BM_TARGET = 5, BM_BACK = 6, BM_ALL = 7,
            BM_ENEMY = 100, BM_ENEMY_BACK = 101, BM_GUIDE = 102, BM_MORE = 103;
    private static final String[] ELEMENTS = { "Fire", "Ice", "Lightning", "Earth", "Poison", "Gravity", "Water", "Wind",
                                               "Holy", "Restorative", "Cut", "Hit", "Punch", "Shoot", "Shout", "Hidden" };
    private boolean battleMenuOn = true;
    void setBattleMenu(boolean on) { battleMenuOn = on; }
    /** Settings > Screen: the game's own battle windows left off the top screen while the menu is here. */
    private boolean battleMenuHideTop = true;
    void setBattleMenuHideTop(boolean on) { battleMenuHideTop = on; }
    /** When the battle menu (with the game's windows off the top screen) was last drawn: the top
     *  screen's BattleHud shows the HP while it is recent. */
    private static volatile long bmDrawnAt;
    static boolean battleMenuActive() { return android.os.SystemClock.uptimeMillis() - bmDrawnAt < 700; }
    /** More: the header, tabs, enemy tiles and touch deck around the battle menu (Close hides them). */
    private boolean bmMore;
    /** Settings > Display > Battle menu "Always the full view" (Reddit): battles start with the
     *  header, tabs, enemy tiles and touch deck around the commands; Close still closes them. */
    private boolean bmFull;
    void setBattleMenuFull(boolean on) { bmFull = on; if (!battleNow) bmMore = on; }
    private boolean bmCompact;               // the battle menu drawn on its own (no header, tabs or deck)

    private static final class Hit {
        final RectF box; final int kind, a, b;
        Hit(RectF box, int kind, int a, int b) { this.box = box; this.kind = kind; this.a = a; this.b = b; }
    }
    private final List<Hit> bmHits = new ArrayList<>();
    private final RectF bmArea = new RectF(), bmListBox = new RectF();
    private boolean bmShown;                 // drawn this frame
    private boolean topOnly;                 // ... but this window has no touch page: the game's own stay on the top screen
    private int bmEnemy = -1;                // the enemy whose details are open (its slot), or -1
    private float bmScroll, bmScrollMax;     // the open list's scroll (pixels)
    private int bmScrollFor = -99;           // the window it belongs to
    private int bmLastCursor = -1;           // the list cursor last drawn (scroll follows it)
    private String bmPicked = "";            // the list entry the cursor was on (shown while targeting)
    private int bmPickedElem;
    private boolean bmDragging, bmDragMoved;
    private float bmDragY0, bmScroll0;
    private Hit bmPressed;

    private static final int DEFEND = 0xFFA83232, SMALL_CMD = 0xFF242C55;

    private static int cmdColor(int id) {
        switch (id) {
        case 1: case 0x18: case 0x19: case 0x1a: case 0x1b: return 0xFF2A3E9E;   // Attack, Cloud's 2x-Cut etc.
        case 2: case 0x15: return 0xFF2E8A4A;                                       // Magic, W-Magic (magic materia green)
        case 3: case 0x16: return 0xFF6C45C2;                                       // Summon, W-Summon
        case 4: case 0x17: return 0xFFC7841B;                                       // Item, W-Item
        case 0xd: return 0xFF1F7FA8;                                                // E.Skill
        case 5: case 0x11: return 0xFF2E6E7A;                                       // Steal, Mug
        case 6: return 0xFF3A6FB0;                                                  // Sense
        default: return 0xFF4A5578;
        }
    }

    /** A hue-cycling colour (the game's Limit flash), at this moment. */
    private static int flashColor(float speed, float sat, float val) {
        float h = (android.os.SystemClock.uptimeMillis() * speed / 1000f * 360f) % 360f;
        return Color.HSVToColor(new float[] { h, sat, val });
    }

    private void bmButton(Canvas c, RectF b, int color, boolean flash, String label, float size, float u, boolean lit) {
        fill.setShader(null);
        fill.setColor(flash ? flashColor(0.8f, 0.65f, 0.85f) : color);
        float rad = Math.min(b.height(), b.width()) * 0.22f;
        c.drawRoundRect(b, rad, rad, fill);
        stroke.setColor(flash ? 0xFFFFFFFF : 0x90FFFFFF);
        stroke.setStrokeWidth((flash ? 5 : 3) * u);
        c.drawRoundRect(b, rad, rad, stroke);
        fitLabel(c, label, b.centerX(), b.centerY() + size * 0.36f, size, b.width() - 24 * u, WHITE, Paint.Align.CENTER);
        if (lit) bmCursor(c, b, u);
    }

    /** A command place this character doesn't have: a faint outline, so the others stay put. */
    private void emptySlot(Canvas c, RectF b, float u) {
        stroke.setColor(0x30FFFFFF);
        stroke.setStrokeWidth(2 * u);
        float rad = Math.min(b.height(), b.width()) * 0.22f;
        c.drawRoundRect(b, rad, rad, stroke);
    }

    /** The game's cursor: a gold outline and the hand, bobbing at the left. */
    private void bmCursor(Canvas c, RectF b, float u) {
        stroke.setColor(0xFFFFD24A);
        stroke.setStrokeWidth(6 * u);
        float rad = Math.min(b.height(), b.width()) * 0.22f;
        r.set(b.left - 5 * u, b.top - 5 * u, b.right + 5 * u, b.bottom + 5 * u);
        c.drawRoundRect(r, rad + 5 * u, rad + 5 * u, stroke);
        float bob = (float) Math.sin(android.os.SystemClock.uptimeMillis() / 160.0) * 5 * u;
        emoji.setTextSize(44 * u);
        emoji.setColor(WHITE);
        c.drawText("👉", b.left - 6 * u + bob, b.centerY() + 16 * u, emoji);
    }

    private android.graphics.Bitmap face(int id) {
        android.graphics.Bitmap[] faces = portraits, modded = gameFaces;
        if (modded != null && id >= 0 && id < modded.length && modded[id] != null) return modded[id];
        return faces != null && id >= 0 && id < faces.length ? faces[id] : null;
    }

    /** A party member's portrait in a frame; the frame flashes when their Limit is ready. */
    private void bmFace(Canvas c, JSONObject m, RectF b, float u) {
        int id = m.optInt("id");
        android.graphics.Bitmap f = face(id);
        fill.setShader(null);
        c.save();
        android.graphics.Path clip = new android.graphics.Path();
        clip.addRoundRect(b, 8 * u, 8 * u, android.graphics.Path.Direction.CW);
        c.clipPath(clip);
        fill.setColor(f != null ? 0xFF101830 : PORTRAIT[Math.max(0, Math.min(8, id))]);
        c.drawRect(b, fill);
        if (f != null) {
            float s = Math.max(b.width() / f.getWidth(), b.height() / f.getHeight());
            float w = f.getWidth() * s, h = f.getHeight() * s;
            r.set(b.centerX() - w / 2, b.top, b.centerX() + w / 2, b.top + h);
            c.drawBitmap(f, null, r, mapPaint);
        } else {
            String n = m.optString("name");
            label(c, n.isEmpty() ? "?" : n.substring(0, 1), b.centerX(), b.centerY() + b.height() * 0.2f, b.height() * 0.58f, WHITE, Paint.Align.CENTER);
        }
        c.restore();
        boolean ready = m.optInt("limit") >= 255;
        stroke.setColor(ready ? flashColor(1.2f, 0.7f, 1f) : 0xFFDCDCF0);
        stroke.setStrokeWidth((ready ? 5 : 3) * u);
        c.drawRoundRect(b, 8 * u, 8 * u, stroke);
    }

    private JSONObject partyAt(int slot) {
        JSONArray p = state.optJSONArray("party");
        return p != null && slot >= 0 && slot < p.length() ? p.optJSONObject(slot) : null;
    }

    private JSONObject enemyAt(int actor) {
        JSONArray en = state.optJSONArray("enemies");
        for (int i = 0; en != null && i < en.length(); i++) {
            JSONObject e = en.optJSONObject(i);
            if (e != null && e.optInt("slot") + 3 == actor) return e;
        }
        return null;
    }

    private static List<String> elementNames(int mask) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < 9; i++) if ((mask & (1 << i)) != 0) out.add(ELEMENTS[i]);
        return out;
    }

    /** What an element mask does to an enemy: "Absorbs", "Immune", "Weak ×2", "Half", or null. */
    static String elementEffect(JSONObject e, int mask) {
        if (e == null || mask == 0) return null;
        List<String> el = elementNames(mask);
        if (el.isEmpty()) return null;
        for (String s : el) if (strings(e.optJSONArray("absorb")).contains(s)) return "Absorbs";
        for (String s : el) if (strings(e.optJSONArray("void")).contains(s)) return "Immune";
        for (String s : el) if (strings(e.optJSONArray("weak")).contains(s)) return "Weak ×2";
        for (String s : el) if (strings(e.optJSONArray("half")).contains(s)) return "Half";
        return null;
    }

    private float chip(Canvas c, String s, float right, float cy, float u, int bg, int fg) {
        float size = 22 * u, w = measure(s, size) + 18 * u;
        r.set(right - w, cy - 16 * u, right, cy + 16 * u);
        fill.setShader(null);
        fill.setColor(bg);
        c.drawRoundRect(r, 8 * u, 8 * u, fill);
        label(c, s, right - w / 2, cy + 8 * u, size, fg, Paint.Align.CENTER);
        return right - w - 6 * u;
    }

    private static int elementColor(String el) {
        switch (el) {
        case "Fire": return 0xFFE8643A;
        case "Ice": return 0xFF5BB8E8;
        case "Lightning": return 0xFFE8CF3A;
        case "Earth": return 0xFFA5793E;
        case "Poison": return 0xFF8FC44A;
        case "Gravity": return 0xFF9A7AD6;
        case "Water": return 0xFF3A8FE8;
        case "Wind": return 0xFF7ED6B0;
        case "Holy": return 0xFFF0F0C0;
        default: return 0xFFB0B0B0;
        }
    }

    /** The whole battle screen in the area below the tabs. */
    private void drawBattleMenu(Canvas c, RectF area, float u, JSONObject bm, boolean compact) {
        bmShown = true;
        if (battleMenuHideTop) bmDrawnAt = android.os.SystemClock.uptimeMillis();
        bmCompact = compact;
        bmArea.set(area);
        bmHits.clear();
        bmListBox.setEmpty();
        fill.setShader(null);
        final boolean nar = narrow();
        float y = area.top, gap = 10 * u;

        // the enemies: a tile each (name, HP, weaknesses); tap for details (More only: the
        // compact screen leaves the HP to the top screen)
        JSONArray en = state.optJSONArray("enemies");
        int ne = en == null || compact ? 0 : en.length();
        if (ne > 0) {
            int per = nar ? 2 : 3, rows = (ne + per - 1) / per;
            float th = rows > 1 ? 92 * u : 112 * u, tw = (area.width() - gap * (per - 1)) / per;
            for (int i = 0; i < ne; i++) {
                JSONObject e = en.optJSONObject(i);
                if (e == null) continue;
                float tx = area.left + (i % per) * (tw + gap), ty = y + (i / per) * (th + gap);
                RectF b = new RectF(tx, ty, tx + tw, ty + th);
                fill.setColor(bmEnemy == e.optInt("slot") ? 0xFF5A2030 : 0xFF3A1620);
                c.drawRoundRect(b, 12 * u, 12 * u, fill);
                stroke.setColor(0x80FF8C96);
                stroke.setStrokeWidth(2 * u);
                c.drawRoundRect(b, 12 * u, 12 * u, stroke);
                int hp = e.optInt("hp"), mhp = Math.max(1, e.optInt("mhp"));
                String nm = e.optString("name");
                fitLabel(c, nm.isEmpty() ? "Enemy " + e.optInt("slot") : nm, b.left + 14 * u, b.top + 32 * u, 26 * u, tw - 60 * u, WHITE, Paint.Align.LEFT);
                label(c, "ⓘ", b.right - 14 * u, b.top + 32 * u, 26 * u, 0xFFFFB3BB, Paint.Align.RIGHT);
                double f = (double) hp / mhp;
                bar(c, b.left + 14 * u, b.top + th * 0.48f, tw - 28 * u, 10 * u, f, f < 0.5 ? 0xFFFFB03A : 0xFF5AD17A);
                label(c, grouped(hp) + "/" + grouped(mhp), b.left + 14 * u, b.bottom - 14 * u, 22 * u, 0xFFDDDDDD, Paint.Align.LEFT);
                float cx = b.right - 12 * u;
                for (String w : strings(e.optJSONArray("weak"))) {
                    if (cx < b.left + tw * 0.55f) break;
                    cx = chip(c, w.equals("Lightning") ? "Bolt" : w, cx, b.bottom - 22 * u, u, elementColor(w), 0xFF111111);
                }
                bmHits.add(new Hit(b, BM_ENEMY, e.optInt("slot"), 0));
            }
            y += rows * th + (rows - 1) * gap + gap;
        }

        int st = bm.optInt("st", -1), who = bm.optInt("who", -1);
        // the battle's Limit gauges and "ready" bits (the party's own are the last battle's)
        JSONArray lims = bm.optJSONArray("lim");
        int readyBits = bm.optInt("ready");
        for (int i = 0; lims != null && i < 3; i++) {
            JSONObject m = partyAt(i);
            if (m == null) continue;
            try { m.put("limit", (readyBits & (1 << i)) != 0 ? 255 : Math.min(254, lims.optInt(i))); } catch (JSONException ignored) { }
        }
        JSONObject me = partyAt(who);
        // whose turn, with the others' ATB
        float sh = (nar ? 110 : 120) * u;
        RectF strip = new RectF(area.left, y, area.right, y + sh);
        window(c, strip.left, strip.top, strip.right, strip.bottom);
        JSONArray party = state.optJSONArray("party");
        int np = party == null || compact ? 0 : party.length();
        float othersW = compact ? 0 : Math.min(300 * u, strip.width() * 0.34f);
        if (compact && guideButton) {        // the guide's book at the strip's right: one tap in battle
            float bs = sh - 36 * u, bw = bs * 1.25f;
            RectF book = new RectF(strip.right - 18 * u - bw, strip.top + 18 * u, strip.right - 18 * u, strip.bottom - 18 * u);
            if (bmPressed != null && bmPressed.kind == BM_GUIDE) {
                fill.setColor(0x55FFFFFF);
                c.drawRoundRect(book, 12 * u, 12 * u, fill);
            }
            drawBook(c, book, u);
            if (guide == null) {
                float br = 12 * u;
                fill.setColor(GuideInstaller.busy ? 0xFFE0B020 : 0xFF40B060);
                c.drawCircle(book.right - br, book.bottom - br, br, fill);
            }
            bmHits.add(new Hit(new RectF(book.left - 12 * u, strip.top, strip.right, strip.bottom), BM_GUIDE, 0, 0));
            othersW = bw + 30 * u;
        }
        if (me != null && st >= 0) {
            RectF fb = new RectF(strip.left + 14 * u, strip.top + 12 * u, strip.left + 14 * u + (sh - 24 * u) * 0.875f, strip.bottom - 12 * u);
            bmFace(c, me, fb, u);
            float x = fb.right + 18 * u, xr = strip.right - othersW - 20 * u;
            fitLabel(c, me.optString("name") + "'s turn", x, strip.top + 44 * u, 32 * u, xr - x - 200 * u, WHITE, Paint.Align.LEFT);
            label(c, compact ? "MP " + me.optInt("mp") : "HP " + me.optInt("hp") + "  MP " + me.optInt("mp"), xr, strip.top + 44 * u, 24 * u, LABEL, Paint.Align.RIGHT);
            int lim = me.optInt("limit");
            boolean ready = lim >= 255;
            label(c, ready ? "LIMIT!" : "Limit", x, strip.top + 88 * u, 24 * u, ready ? 0xFFFFD24A : LABEL, Paint.Align.LEFT);
            float lx = x + 90 * u;
            if (ready) {
                int col = flashColor(1.4f, 0.75f, 1f);
                bar(c, lx, strip.top + 74 * u, xr - lx, 16 * u, 1, col, flashColor(1.4f, 0.4f, 1f));
            } else bar(c, lx, strip.top + 76 * u, xr - lx, 12 * u, lim / 255.0, 0xFFF07FB0, 0xFFC0306E);
        } else {
            label(c, "Waiting…", strip.left + 30 * u, strip.centerY() + 12 * u, 34 * u, LABEL, Paint.Align.LEFT);
        }
        // the others (or everyone, while nobody's turn)
        float oy = strip.top + 14 * u, oh = (sh - 28 * u) / Math.max(1, np - (me != null && st >= 0 ? 1 : 0));
        for (int i = 0; i < np; i++) {
            if (me != null && st >= 0 && i == who) continue;
            JSONObject m = party.optJSONObject(i);
            if (m == null) continue;
            float fs = Math.min(oh - 6 * u, 44 * u);
            RectF fb = new RectF(strip.right - othersW, oy, strip.right - othersW + fs * 0.875f, oy + fs);
            bmFace(c, m, fb, u);
            float bx = fb.right + 12 * u;
            label(c, m.optString("name"), bx, oy + fs * 0.45f, 20 * u, LABEL, Paint.Align.LEFT);
            int ohp = m.optInt("hp"), omhp = Math.max(1, m.optInt("mhp"));
            label(c, "HP " + ohp, strip.right - 18 * u, oy + fs * 0.45f, 20 * u, ohp * 4 <= omhp ? LOW : WHITE, Paint.Align.RIGHT);
            int atb = m.optInt("atb", 0);
            bar(c, bx, oy + fs * 0.62f, strip.right - 18 * u - bx, 8 * u, Math.max(0, atb) / 65535.0, 0xFFF0E070, 0xFFC09020);
            oy += oh;
        }
        y = strip.bottom + gap;
        RectF body = new RectF(area.left, y, area.right, area.bottom);

        if (bmEnemy >= 0) { drawEnemyDetail(c, body, u, enemyAt(bmEnemy + 3)); return; }
        if (me == null || st < 0) return;
        try { nativeBattleMenuLayout(listPer(bm, st)); } catch (UnsatisfiedLinkError ignored) {}   // as drawBmList lays it out
        switch (st) {
        case 1: case 2: case 3: drawCommands(c, body, u, bm, st); break;
        case 0: drawTargets(c, body, u, bm); break;
        case 4: case 5: case 6: case 7: case 0x18: drawBmList(c, body, u, bm, st); break;
        default:                         // the reels, a W-command's second pick: the game's own windows have to show
            topOnly = true;
            bmDrawnAt = 0;
            backRow(c, body, u, "Choose on the top screen");
            break;
        }
    }

    private float backRow(Canvas c, RectF body, float u, String title) {
        float h = 64 * u;
        RectF b = new RectF(body.left, body.top, body.left + 190 * u, body.top + h);
        bmButton(c, b, 0xFF3A3F5C, false, "↩ Back", 28 * u, u, false);
        bmHits.add(new Hit(b, BM_BACK, 0, 0));
        fitLabel(c, title, body.right - 10 * u, body.top + h / 2 + 10 * u, 28 * u, body.width() - 230 * u, LABEL, Paint.Align.RIGHT);
        return body.top + h + 10 * u;
    }

    private void drawCommands(Canvas c, RectF body, float u, JSONObject bm, int st) {
        JSONArray cmds = bm.optJSONArray("cmds");
        JSONArray cc = bm.optJSONArray("cc");
        int cc0 = cc != null ? cc.optInt(0) : 0, cc1 = cc != null ? cc.optInt(1) : 0;
        if (cmds == null || cmds.length() == 0) return;
        float gap = 12 * u;
        // The game's own command window (Reddit: the stick and D-pad move the game's cursor, so the
        // buttons are where it goes): columns of 4 rows, column 0 Attack (or Limit), Magic, Summon,
        // Item; the other columns the materia's commands (Steal, Sense, W-Item ...). Up/Down moves
        // within a column, Left/Right across them; Left past the first column is Change row, Right
        // past the last is Defend: the side buttons. A command a character lacks stays an empty
        // place, and there are as many columns as the party member with the most needs, so
        // nothing moves when the turn passes.
        JSONObject[][] grid = new JSONObject[4][4];
        int cols = 1 + (Math.max(0, bm.optInt("xmax", 0)) + 3) / 4;
        for (int i = 0; i < cmds.length(); i++) {
            JSONObject o = cmds.optJSONObject(i);
            if (o == null) continue;
            int oc = o.optInt("c"), orow = o.optInt("r");
            if (oc < 0 || oc > 3 || orow < 0 || orow > 3) continue;
            grid[oc][orow] = o;
            cols = Math.max(cols, oc + 1);
        }
        cols = Math.min(4, cols);
        if (st == 1) for (int i = 0; i < cmds.length(); i++) {      // what targeting will say it is for
            JSONObject o = cmds.optJSONObject(i);
            if (o != null && o.optInt("c") == cc0 && o.optInt("r") == cc1) { bmPicked = o.optString("n"); bmPickedElem = 0; }
        }
        float smallH = 76 * u;
        float areaT = body.top, areaB = body.bottom - smallH - gap;
        float rowH = Math.max(64 * u, Math.min(170 * u, (areaB - areaT - 3 * gap) / 4));
        float gridH = 4 * rowH + 3 * gap;
        float top = areaT + Math.max(0, (areaB - areaT - gridH) / 2);
        float sideW = Math.min(170 * u, body.width() * (cols > 2 ? 0.13f : 0.17f));
        float gl = body.left + sideW + gap, gr = body.right - sideW - gap;
        float colW = (gr - gl - gap * (cols - 1)) / cols;
        float size = cols > 2 ? 30 * u : 36 * u;
        // Change row (the game's Left past the commands) and Defend (its Right), the grid's height
        RectF ch = new RectF(body.left, top, body.left + sideW, top + gridH);
        RectF df = new RectF(body.right - sideW, top, body.right, top + gridH);
        bmButton(c, ch, SMALL_CMD, false, "\u2039 Change", 28 * u, u, st == 2);
        bmButton(c, df, DEFEND, false, "Defend \u203A", 28 * u, u, st == 3);
        bmHits.add(new Hit(ch, BM_CHANGE, 0, 0));
        bmHits.add(new Hit(df, BM_DEFEND, 0, 0));
        for (int col = 0; col < cols; col++)
            for (int row = 0; row < 4; row++) {
                float x = gl + col * (colW + gap), y = top + row * (rowH + gap);
                RectF b = new RectF(x, y, x + colW, y + rowH);
                JSONObject o = grid[col][row];
                if (o == null) { emptySlot(c, b, u); continue; }   // a place this character doesn't have
                int id = o.optInt("id");
                bmButton(c, b, cmdColor(id), id == 0x14, o.optString("n"), size, u, st == 1 && cc0 == col && cc1 == row);
                bmHits.add(new Hit(b, BM_CMD, col, row));
            }
        // Back (Cancel) and More / Close
        float by = body.bottom - smallH, sw = (body.width() - gap) / 2;
        RectF bk = new RectF(body.left, by, body.left + sw, body.bottom);
        RectF mo = new RectF(bk.right + gap, by, body.right, body.bottom);
        bmButton(c, bk, SMALL_CMD, false, "Back", 28 * u, u, false);
        bmButton(c, mo, SMALL_CMD, false, bmCompact ? "More" : "Close", 28 * u, u, false);
        bmHits.add(new Hit(bk, BM_BACK, 0, 0));
        bmHits.add(new Hit(mo, BM_MORE, 0, 0));
    }

    /** A list's entries per row: two, or one on a narrow screen. The Limits keep the game's own
     *  columns (its Limit window is one column, so Up / Down move through them as there; KnaLL_DuR). */
    private int listPer(JSONObject bm, int st) {
        if (narrow()) return 1;
        JSONObject list = bm != null ? bm.optJSONObject("list") : null;
        if (st == 0x18 && list != null) return Math.max(1, Math.min(2, list.optInt("cols", 1)));
        return 2;
    }

    private void drawBmList(Canvas c, RectF body, float u, JSONObject bm, int st) {
        JSONObject list = bm.optJSONObject("list");
        String title = st == 4 ? "E.Skill" : st == 5 ? "Item" : st == 6 ? "Magic" : st == 7 ? "Summon" : "Limit Break";
        float top = backRow(c, body, u, title);
        if (list == null) return;
        JSONArray items = list.optJSONArray("items");
        int cols = Math.max(1, list.optInt("cols", 1));
        int cursor = (list.optInt("top") + list.optInt("row")) * cols + list.optInt("col");
        // the entries that exist, two per row (the game's own places keep their index)
        List<Integer> shown = new ArrayList<>();
        for (int i = 0; items != null && i < items.length(); i++) {
            JSONObject o = items.optJSONObject(i);
            if (o != null && !o.optString("n").isEmpty()) shown.add(i);
        }
        if (items != null && cursor >= 0 && cursor < items.length()) {
            JSONObject o = items.optJSONObject(cursor);
            if (o != null && !o.optString("n").isEmpty()) { bmPicked = o.optString("n"); bmPickedElem = o.optInt("e"); }
        }
        boolean limit = st == 0x18;
        int per = listPer(bm, st);
        float gap = 10 * u, rowH = (limit ? 96 : 76) * u, w = (body.width() - gap * (per - 1)) / per;
        bmListBox.set(body.left, top, body.right, body.bottom);
        int n = shown.size(), rows = (n + per - 1) / per;
        float contentH = rows * (rowH + gap);
        bmScrollMax = Math.max(0, contentH - bmListBox.height());
        if (bmScrollFor != st) { bmScrollFor = st; bmScroll = 0; bmLastCursor = -1; }
        // keep the game's cursor in view when it moves
        int at = shown.indexOf(cursor);
        if (at >= 0 && cursor != bmLastCursor && !bmDragging) {
            float cy = (at / per) * (rowH + gap);
            if (cy < bmScroll) bmScroll = cy;
            if (cy + rowH > bmScroll + bmListBox.height()) bmScroll = cy + rowH - bmListBox.height();
        }
        bmLastCursor = cursor;
        bmScroll = Math.max(0, Math.min(bmScrollMax, bmScroll));
        if (n == 0) { label(c, "Nothing here", body.centerX(), top + 60 * u, 30 * u, DIM, Paint.Align.CENTER); return; }
        c.save();
        c.clipRect(bmListBox.left - 60 * u, bmListBox.top - 8 * u, bmListBox.right + 8 * u, bmListBox.bottom);
        for (int k = 0; k < n; k++) {
            int idx = shown.get(k);
            JSONObject o = items.optJSONObject(idx);
            float x = body.left + (k % per) * (w + gap), ty = top + (k / per) * (rowH + gap) - bmScroll;
            if (ty + rowH < top - 10 * u || ty > body.bottom) continue;
            RectF b = new RectF(x, ty, x + w, ty + rowH);
            boolean grey = o.optInt("g") == 1;
            fill.setShader(null);
            fill.setColor(limit ? flashColor(0.5f, 0.6f, 0.75f) : grey ? 0xFF1A2040 : 0xFF1D2C78);
            c.drawRoundRect(b, 12 * u, 12 * u, fill);
            stroke.setColor(0x70FFFFFF);
            stroke.setStrokeWidth(2 * u);
            c.drawRoundRect(b, 12 * u, 12 * u, stroke);
            String cost = o.optString("c");
            String costText = cost.isEmpty() ? "" : st == 5 ? "×" + cost : cost + " MP";
            float costW = costText.isEmpty() ? 0 : measure(costText, 24 * u) + 16 * u;
            float nx = b.left + 22 * u;
            int el = o.optInt("e");
            if (el != 0) {
                List<String> names = elementNames(el);
                if (!names.isEmpty()) {
                    fill.setColor(elementColor(names.get(0)));
                    c.drawCircle(nx + 7 * u, b.centerY(), 7 * u, fill);
                    nx += 24 * u;
                }
            }
            fitLabel(c, o.optString("n"), nx, b.centerY() + 11 * u, (limit ? 36 : 30) * u, b.right - nx - costW - 16 * u,
                     grey ? DIM : WHITE, Paint.Align.LEFT);
            if (!costText.isEmpty()) label(c, costText, b.right - 16 * u, b.centerY() + 9 * u, 24 * u, grey ? DIM : 0xFFFFD24A, Paint.Align.RIGHT);
            if (idx == cursor) bmCursor(c, b, u);
            if (ty >= top - rowH / 2 && ty + rowH <= body.bottom + rowH / 2) bmHits.add(new Hit(b, BM_LIST, idx, st));
        }
        c.restore();
        if (bmScrollMax > 0) {                       // a scroll thumb
            float trackH = bmListBox.height(), th = Math.max(40 * u, trackH * trackH / contentH);
            float tyy = bmListBox.top + (trackH - th) * (bmScroll / bmScrollMax);
            fill.setColor(0x60FFFFFF);
            r.set(body.right + 2 * u, tyy, body.right + 7 * u, tyy + th);
            c.drawRoundRect(r, 3 * u, 3 * u, fill);
        }
    }

    private void drawTargets(Canvas c, RectF body, float u, JSONObject bm) {
        JSONObject t = bm.optJSONObject("tgt");
        int cur = t != null ? t.optInt("cur", -1) : -1, mask = t != null ? t.optInt("mask") : 0;
        float top = backRow(c, body, u, (bmPicked.isEmpty() ? "" : bmPicked + " → ") + "choose a target");
        List<int[]> rows = new ArrayList<>();          // {actor}
        for (int a = 4; a < 10; a++) if ((mask & (1 << a)) != 0 && enemyAt(a) != null) rows.add(new int[] { a });
        for (int a = 0; a < 3; a++) if ((mask & (1 << a)) != 0 && partyAt(a) != null) rows.add(new int[] { a });
        if (rows.isEmpty()) return;
        java.util.Map<Integer, String> labels = BattleHud.enemyLabels(state.optJSONArray("enemies"));
        float gap = 8 * u;
        // an action that can switch to everyone on a side (All materia; the game's L1 / R1)
        int flags = t != null ? t.optInt("flags") : 0, mode = t != null ? t.optInt("mode") : 0;
        if ((flags & 8) != 0) {
            boolean enemies = (mode & 3) != 0 ? (mode & 2) != 0 : cur >= 4;   // the side the hand is on
            RectF b = new RectF(body.left, top, body.right, top + 72 * u);
            bmButton(c, b, enemies ? 0xFF7A2838 : 0xFF1F5A45, false, enemies ? "All enemies" : "All allies", 32 * u, u, (mode & 4) != 0);
            bmHits.add(new Hit(b, BM_ALL, 0, 0));
            top = b.bottom + gap + 6 * u;
        }
        // The side the action is meant for gets the big buttons: the game's targeting flags say
        // whether the hand starts on the enemies (0x02: Attack, attack magic) or on the party
        // (Cure, Potion...); the other side stays smaller but still there to pick.
        boolean forEnemies = (flags & 2) != 0;
        int nBig = 0, nSmall = 0;
        for (int[] row : rows) if ((row[0] >= 4) == forEnemies) nBig++; else nSmall++;
        float avail = body.bottom - top - gap * (rows.size() - 1);
        float smallH = 0, bigH;
        if (nBig == 0 || nSmall == 0) bigH = Math.min(nSmall == 0 ? 130 * u : 84 * u, avail / rows.size());
        else {
            smallH = Math.min(60 * u, avail / rows.size());
            bigH = Math.max(smallH, Math.min(150 * u, (avail - nSmall * smallH) / nBig));
        }
        float y = top;
        for (int[] row : rows) {
            int a = row[0];
            boolean enemy = a >= 4;
            boolean big = enemy == forEnemies || nBig == 0;
            float rowH = big || nSmall == 0 || nBig == 0 ? bigH : smallH;
            float nameSz = Math.max(26 * u, Math.min(42 * u, rowH * 0.36f));
            RectF b = new RectF(body.left, y, body.right, y + rowH);
            fill.setShader(null);
            fill.setColor(enemy ? 0xFF5A1F2A : 0xFF1F5A45);
            c.drawRoundRect(b, 12 * u, 12 * u, fill);
            stroke.setColor(0x70FFFFFF);
            stroke.setStrokeWidth(2 * u);
            c.drawRoundRect(b, 12 * u, 12 * u, stroke);
            float x = b.left + 22 * u;
            JSONObject o = enemy ? enemyAt(a) : partyAt(a);
            if (!enemy) {
                RectF fb = new RectF(x, b.top + 8 * u, x + (rowH - 16 * u) * 0.875f, b.bottom - 8 * u);
                bmFace(c, o, fb, u);
                x = fb.right + 16 * u;
            }
            String nm = enemy ? labels.get(o.optInt("slot")) : o.optString("name");
            if (nm == null || nm.isEmpty()) nm = "Enemy " + o.optInt("slot");
            int hp = o.optInt("hp"), mhp = Math.max(1, o.optInt("mhp"));
            double hf = (double) hp / mhp;
            // the HP: a bar for an enemy (as on the top screen), the number too for the party
            float barW = Math.min(260 * u, b.width() * 0.3f), barR = b.right - 22 * u;
            if (!enemy) {
                String hpText = "HP " + grouped(hp);
                label(c, hpText, barR, b.centerY() + 9 * u, 24 * u, hf <= 0.25 ? LOW : 0xFFDDDDDD, Paint.Align.RIGHT);
                barR -= measure(hpText, 24 * u) + 16 * u;
            }
            bar(c, barR - barW, b.centerY() - 5 * u, barW, 10 * u, hf, hf > 0.5 ? 0xFF7AD07A : hf > 0.25 ? 0xFFE0B040 : 0xFFE05050);
            float rx = barR - barW - 14 * u;
            String eff = enemy ? elementEffect(o, bmPickedElem) : null;
            if (eff != null) {
                int bg = eff.startsWith("Weak") ? 0xFFFFD24A : eff.equals("Absorbs") ? 0xFF5AD17A : 0xFF9AA0A8;
                rx = chip(c, eff, rx, b.centerY(), u, bg, 0xFF1A1A1A);
            }
            fitLabel(c, nm, x, b.centerY() + nameSz * 0.34f, nameSz, rx - x - 10 * u, WHITE, Paint.Align.LEFT);
            if (a == cur) bmCursor(c, b, u);
            bmHits.add(new Hit(b, BM_TARGET, a, 0));
            y += rowH + gap;
        }
    }

    private void drawEnemyDetail(Canvas c, RectF body, float u, JSONObject e) {
        RectF b = new RectF(body.left, body.top, body.left + 190 * u, body.top + 64 * u);
        bmButton(c, b, 0xFF3A3F5C, false, "↩ Back", 28 * u, u, false);
        bmHits.add(new Hit(b, BM_ENEMY_BACK, 0, 0));
        if (e == null) { bmEnemy = -1; return; }
        RectF in = new RectF(body.left, b.bottom + 10 * u, body.right, body.bottom);
        fill.setShader(null);
        fill.setColor(0xFF2A1018);
        c.drawRoundRect(in, 14 * u, 14 * u, fill);
        c.save();
        c.clipRect(in);
        RectF inner = new RectF(in.left + 20 * u, in.top, in.right - 20 * u, in.bottom);
        // the Auto tab's enemy panel, for this one enemy
        JSONArray all = state.optJSONArray("enemies");
        try {
            JSONArray one = new JSONArray();
            one.put(e);
            state.put("enemies", one);
            drawEnemies(c, inner, inner.top + 4 * u, u);
        } catch (JSONException ignored) {
        } finally {
            try { state.put("enemies", all); } catch (JSONException ignored) { }
        }
        c.restore();
    }

    /** A tap on the battle menu (or a drag of its list). */
    private boolean battleMenuTouch(MotionEvent e) {
        if (!bmShown) return false;
        float x = e.getX(), y = e.getY(), u = u();
        switch (e.getActionMasked()) {
        case MotionEvent.ACTION_DOWN:
            if (!bmArea.contains(x, y)) return false;
            bmPressed = null;
            for (Hit h : bmHits) if (h.box.contains(x, y)) bmPressed = h;
            bmDragging = !bmListBox.isEmpty() && bmListBox.contains(x, y);
            bmDragMoved = false;
            bmDragY0 = y;
            bmScroll0 = bmScroll;
            return true;
        case MotionEvent.ACTION_MOVE:
            if (bmDragging) {
                float dy = y - bmDragY0;
                if (Math.abs(dy) > 14 * u) bmDragMoved = true;
                if (bmDragMoved) { bmScroll = bmScroll0 - dy; invalidate(); }
            }
            return bmPressed != null || bmDragging;
        case MotionEvent.ACTION_UP: {
            Hit h = bmPressed;
            boolean moved = bmDragMoved;
            bmPressed = null; bmDragging = false; bmDragMoved = false;
            if (h == null || moved || !h.box.contains(x, y)) { invalidate(); return h != null || moved; }
            Haptics.tap(CompanionView.this, android.view.HapticFeedbackConstants.VIRTUAL_KEY);
            if (h.kind == BM_ENEMY) bmEnemy = bmEnemy == h.a ? -1 : h.a;
            else if (h.kind == BM_ENEMY_BACK) bmEnemy = -1;
            else if (h.kind == BM_MORE) { bmMore = !bmMore; bmEnemy = -1; if (bmMore) tab = 0; }
            else if (h.kind == BM_GUIDE) {
                refreshGuide();              // installed or removed meanwhile
                if (guide != null) openGuide();
                else GuideInstaller.start(getContext(), guideApp, getDisplay() != null ? getDisplay().getDisplayId() : -1);
            }
            else nativeBattleMenu(h.kind, h.a, h.b);
            invalidate();
            return true;
        }
        case MotionEvent.ACTION_CANCEL:
            bmPressed = null; bmDragging = false;
            return false;
        default:
            return false;
        }
    }

    // ---- touch --------------------------------------------------------------------------------

    private boolean legacyBattle() { return battleNow && regions != null && regions.length() > 0; }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        float x = e.getX(), y = e.getY(), u = u();
        if (state.optInt("ready") != 1) {                   // blank: no buttons but the hide arrow
            pressed = null;
            boolean on = onHide != null && hideBox.contains(x, y);
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) hidePressed = on;
            else if (e.getActionMasked() == MotionEvent.ACTION_UP || e.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                boolean act = hidePressed && on && e.getActionMasked() == MotionEvent.ACTION_UP;
                hidePressed = false;
                if (act) {
                    Haptics.tap(CompanionView.this, android.view.HapticFeedbackConstants.VIRTUAL_KEY);
                    onHide.run();
                }
            }
            invalidate();
            return true;
        }
        if (dsNow) return ds.touch(e);
        if (picker != null && state.optJSONObject("pick") != null) return picker.touch(this, e);
        if (battleMenuTouch(e)) return true;
        switch (e.getActionMasked()) {
        case MotionEvent.ACTION_DOWN:
            pressed = null;
            pressedTab = -1;
            dragging = false;
            bookPressed = !legacyBattle() && !bookBox.isEmpty() && bookBox.contains(x, y);
            if (bookPressed) { invalidate(); return true; }
            hidePressed = onHide != null && !legacyBattle() && !hideBox.isEmpty() && hideBox.contains(x, y);
            if (hidePressed) { invalidate(); return true; }
            for (Button b : buttons) if (b.box.contains(x, y)) pressed = b;
            if (pressed == null && legacyBattle()) {
                if (y >= areaTop && y < areaBottom) battleTap(x, y);
            } else if (pressed == null) {
                for (int i = 0; i < tabBoxes.length; i++) if (tabBoxes[i].contains(x, y)) pressedTab = i;
                if (pressedTab < 0 && panelBox.contains(x, y)) {
                    dragging = true;
                    dragMoved = false;
                    dragY0 = y;
                    dragScroll0 = scroll[shownView];
                }
            }
            invalidate();
            return true;
        case MotionEvent.ACTION_MOVE:
            if (dragging) {
                float dy = y - dragY0;
                if (Math.abs(dy) > 14 * u) dragMoved = true;
                if (dragMoved) { scroll[shownView] = dragScroll0 - dy; invalidate(); }
            }
            return true;
        case MotionEvent.ACTION_UP:
            if (hidePressed) {
                hidePressed = false;
                invalidate();
                if (hideBox.contains(x, y) && onHide != null) {
                    Haptics.tap(CompanionView.this, android.view.HapticFeedbackConstants.VIRTUAL_KEY);
                    onHide.run();
                }
                return true;
            }
            if (bookPressed) {
                bookPressed = false;
                if (bookBox.contains(x, y)) {
                    refreshGuide();          // installed or removed meanwhile
                    if (guide != null) openGuide();   // new, or in front again where it was left (#30)
                    else GuideInstaller.start(getContext(), guideApp, getDisplay() != null ? getDisplay().getDisplayId() : -1);
                }
                invalidate();
                return true;
            }
            if (pressedTab >= 0) {
                int t = pressedTab;
                pressedTab = -1;
                if (tabBoxes[t].contains(x, y)) selectTab(t);
                invalidate();
                return true;
            }
            if (dragging) {
                dragging = false;
                if (!dragMoved && !stripBox.isEmpty() && stripBox.contains(x, y)) {
                    Haptics.tap(CompanionView.this, android.view.HapticFeedbackConstants.VIRTUAL_KEY);
                    missOpen = !missOpen;
                    scroll[shownView] = 0;
                } else if (!dragMoved && shownView == V_MAP && !worldBox.isEmpty() && worldBox.contains(x, y)) {
                    Haptics.tap(CompanionView.this, android.view.HapticFeedbackConstants.VIRTUAL_KEY);
                    worldClose = !worldClose;          // the close-up or the whole world
                    wcX = -1;
                    prefs.edit().putBoolean("world_close", worldClose).apply();
                } else if (!dragMoved) {
                    for (int i = 0; i < toggleBoxes.size(); i++) {
                        if (toggleBoxes.get(i).contains(x, y)) {
                            Haptics.tap(CompanionView.this, android.view.HapticFeedbackConstants.VIRTUAL_KEY);
                            if (toggleCmds.get(i) == CMD_LEAVE) leaveTap();
                            else nativeCommand(toggleCmds.get(i));
                        }
                    }
                }
                invalidate();
                return true;
            }
            Button b = pressed;
            pressed = null;
            if (b != null && b.box.contains(x, y)) fire(b);
            invalidate();
            return true;
        case MotionEvent.ACTION_CANCEL:
            pressed = null;
            pressedTab = -1;
            bookPressed = false;
            hidePressed = false;
            dragging = false;
            invalidate();
            return true;
        default:
            return true;
        }
    }

    private void selectTab(int t) {
        Haptics.tap(CompanionView.this, android.view.HapticFeedbackConstants.VIRTUAL_KEY);
        if (t == TABS.length) wide = !wide;          // « / »: the party column
        else if (t == 0 && tab == 0 && bmMore && battleNow) bmMore = false;   // Auto again: back to the battle on its own
        else tab = t;
        prefs.edit().putInt("tab", tab).putBoolean("wide", wide).apply();
    }

    /** A tap on the game's battle windows: back to the game's 2D coordinates through the
     *  layout native code drew them with; the game thread steers the cursor there. A tap
     *  outside them (choosing a target on the top screen) confirms. */
    private void battleTap(float x, float y) {
        Haptics.tap(CompanionView.this, android.view.HapticFeedbackConstants.VIRTUAL_KEY);
        for (int i = 0; regions != null && i < regions.length(); i++) {
            JSONArray r = regions.optJSONArray(i);
            if (r == null || r.length() < 8) continue;
            float dx = (float) r.optDouble(4), dy = (float) r.optDouble(5), dw = (float) r.optDouble(6), dh = (float) r.optDouble(7);
            if (x < dx || x >= dx + dw || y < dy || y >= dy + dh) continue;
            float sx0 = (float) r.optDouble(0), sy0 = (float) r.optDouble(1), sx1 = (float) r.optDouble(2), sy1 = (float) r.optDouble(3);
            nativeBattleTap(sx0 + (x - dx) / dw * (sx1 - sx0), sy0 + (y - dy) / dh * (sy1 - sy0));
            return;
        }
        nativeBattleTap(-1, -1);
    }

    private void fire(Button b) {
        tapFeel();
        runButton(b);
    }

    private void runButton(Button b) {
        if (battleNow && b.pad == PAD_Y) { nativeBattleBack(); return; }
        if (b.pad != 0) {
            // held long enough for the game to see it (it reads the pad once per frame)
            nativeTap(b.pad);
            handler.postDelayed(() -> nativeTap(0), 150);
            return;
        }
        nativeCommand(b.cmd);
        flash = b.cmd == CMD_SAVE ? "Saving state..." : b.cmd == CMD_LOAD ? "Loading state..." : null;
        flashUntil = System.currentTimeMillis() + 1500;
    }
}
