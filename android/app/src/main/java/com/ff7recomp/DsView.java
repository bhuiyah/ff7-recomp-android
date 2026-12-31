package com.ff7recomp;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.MotionEvent;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The second screen's "DS view" (Settings > Screen), the default since 2.0.51, CompanionView's panels the other choice: one
 * big thing a screen, drawn as FF7's own menu draws, from the player's own files (DsArt). 414 x 360
 * dots, every dot the same size (3 x 3 pixels on the AYN Thor's 1240 x 1080).
 *
 * Walking: the area's floor plan with its ways out named, the party along the bottom (not while the
 * game's menu shows it above). World map: the ground itself. Battle: the acting member, the commands,
 * lists and targets, and what each enemy is weak to or carries; HP and time stay on the top screen
 * (BattleHud). A face opens its materia; the book opens the guide; More holds every other page and
 * the app's tools. The state and the touches are CompanionView's (the same feed and commands).
 */
final class DsView {
    static final int W = 414, H = 360;
    private static final int WHITE = 0xFFFFFF, TEAL = 0x40DCE2, YELLOW = 0xFFE85A, GOLD = 0xFFD65A, GREY = 0x8A92AE, SOFT = 0xAAB0C4, RED = 0xFF6054,
            FLOOR = 0x3468B2, EDGE = 0x96BAE8, MARK = 0xEC2C24, LIT = 0x2C4CB0,
            FAINT = 0x1A3866, FAINT_EDGE = 0x46628C;          // a floor on another level

    private static final int HOME = 0, MATERIA = 1, ITEMS = 2, KEYS = 3, MISSABLE = 4, RECORDS = 5, WORLD = 6, MORE = 7;
    private static final int K_PAGE = 200, K_MEMBER = 201, K_SLOT = 202, K_GUIDE = 203, K_CMD = 204, K_MENU = 205, K_WORLD = 206, K_ENEMY = 207, K_LEAVE = 208, K_PICK = 209;

    private final CompanionView v;
    private volatile DsArt art;
    private volatile Bitmap ground;
    private final int[] p = new int[W * H];
    private final Bitmap bm = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
    private Bitmap big;                                  // 3 x, for screens where a dot isn't a whole number of pixels
    private final Paint sharp = new Paint(), smooth = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final RectF dst = new RectF();
    private float scale = 3, scaleY = 3, left, top;     // scaleY differs only when stretched to fill (#160)

    private int page = HOME, member, slot = -1, enemy = -1, who;
    private boolean battleBefore;
    boolean battleShown;                                 // the touch battle menu is on the screen
    private JSONObject s = new JSONObject();

    private static final class Hit {
        final int x0, y0, x1, y1, kind, a, b;
        Hit(int x, int y, int w, int h, int kind, int a, int b) { x0 = x; y0 = y; x1 = x + w; y1 = y + h; this.kind = kind; this.a = a; this.b = b; }
        boolean in(float x, float y) { return x >= x0 && x < x1 && y >= y0 && y < y1; }
    }
    private final List<Hit> hits = new ArrayList<>();
    private Hit pressed;
    private int listY0, listY1, scrollMax;               // the part of the page that scrolls (none: listY1 = 0)
    private float scroll, scrollStart, downY;
    private boolean moved;
    private int scrollFor = -1, cursorSeen = -1;
    private String picked = "";
    private int pickedElem;

    DsView(CompanionView v) { this.v = v; }

    /** Off the UI thread: the menu art, then the world's ground (painted once, some seconds). */
    void load(android.content.Context app, java.io.File game) {
        art = DsArt.load(game);
        v.postInvalidate();
        ground = WorldGround.get(app.getFilesDir(), game);
        v.postInvalidate();
    }

    void letters(GameFont f) { DsArt a = art; if (a != null && f != null) a.letters(f); }

    boolean ready() { return art != null; }

    // ---- dots ---------------------------------------------------------------------------------

    private int cx0, cy0, cx1 = W, cy1 = H;              // the clip
    private void clip(int x, int y, int w, int h) { cx0 = Math.max(0, x); cy0 = Math.max(0, y); cx1 = Math.min(W, x + w); cy1 = Math.min(H, y + h); }
    private void unclip() { cx0 = cy0 = 0; cx1 = W; cy1 = H; }

    private void dot(int x, int y, int c) { if (x >= cx0 && x < cx1 && y >= cy0 && y < cy1) p[y * W + x] = 0xFF000000 | c; }
    private void box(int x, int y, int w, int h, int c) { for (int j = y; j < y + h; j++) for (int i = x; i < x + w; i++) dot(i, j, c); }
    private static int times(int c, float k) {
        return Math.min(255, (int) ((c >> 16 & 0xFF) * k)) << 16 | Math.min(255, (int) ((c >> 8 & 0xFF) * k)) << 8 | Math.min(255, (int) ((c & 0xFF) * k));
    }
    private static int mix(int a, int b, float t) {
        int r = 0;
        for (int sh = 0; sh <= 16; sh += 8) r |= (int) ((a >> sh & 0xFF) * (1 - t) + (b >> sh & 0xFF) * t) << sh;
        return r;
    }
    private void put(DsArt.Sprite q, int x, int y, float k) {
        for (int j = 0; j < q.h; j++) for (int i = 0; i < q.w; i++) {
            int c = q.px[j * q.w + i];
            if (c != 0) dot(x + i, y + j, k == 1 ? c & 0xFFFFFF : times(c, k));
        }
    }

    private int closer;                                  // dots the letters move together (fit)
    private int adv(DsArt.Letters f, int g) { return (g >= 0x10 && g <= 0x19 ? f.digit : f.adv[g]) - closer; }
    private static int pad(DsArt.Letters f, int g) { return g >= 0x10 && g <= 0x19 ? (f.digit - f.adv[g]) / 2 : 0; }

    /** A line of letters; y is the top of a capital. Returns where it ends. */
    private int write(DsArt.Letters f, int x, int y, String t, int c, boolean edge) {
        int at = x;
        if (edge) for (int i = 0; i < t.length(); i++) {       // dark all round: it reads on the floor too
            int g = GameFont.code(t.charAt(i));
            if (g < 0) continue;
            int pad = pad(f, g);
            for (int j = 0; j < f.cell; j++) for (int k = 0; k < f.cell; k++)
                if (f.at(g, k, j) == 2) for (int d = 0; d < 9; d++) dot(at + pad + k + d % 3 - 1, y + j - f.capTop + d / 3 - 1, 0x0A0E28);
            at += adv(f, g);
        }
        at = x;
        for (int i = 0; i < t.length(); i++) {
            int g = GameFont.code(t.charAt(i));
            if (g < 0) continue;
            int pad = pad(f, g);
            for (int j = 0; j < f.cell; j++) for (int k = 0; k < f.cell; k++) {
                int n = f.at(g, k, j);
                if (n != 0) dot(at + pad + k, y + j - f.capTop, n == 2 ? c : 0x101018);
            }
            at += adv(f, g);
        }
        return at;
    }

    private int text(int x, int y, String t, int c) { return write(art.big, x, y, t, c, false); }
    private void right(int x, int y, String t, int c) { write(art.big, x - art.big.width(t), y, t, c, false); }
    private void centre(int x, int y, String t, int c) { write(art.big, x - art.big.width(t) / 2, y, t, c, false); }
    private int wide(String t) { return art.big.width(t); }
    /** How much closer the big letters must stand for t to fit: 0 to 2 dots each, or -1 when that isn't enough. */
    private int squeeze(String t, int max) {
        int w = wide(t);
        for (int k = 0; k < 3; k++) if (w - k * (t.length() - 1) <= max) return k;
        return -1;
    }
    /** Big letters, a little closer together where they must be, or the small ones, or those cut short. */
    private void fit(int x, int y, String t, int max, int c) {
        if (t == null) return;
        int k = squeeze(t, max);
        if (k < 0) { fitSmall(x, y + 4, t, max, c); return; }
        closer = k;
        text(x, y, t, c);
        closer = 0;
    }
    private void fitSmall(int x, int y, String t, int max, int c) {
        while (t.length() > 1 && art.small.width(t) > max) t = t.substring(0, t.length() - 1);
        write(art.small, x, y, t, c, false);
    }
    private void fitCentre(int x, int y, String t, int max, int c) {
        int k = squeeze(t, max), w = k < 0 ? art.small.width(t) : wide(t) - k * (t.length() - 1);
        fit(x - Math.min(max, w) / 2, y, t, max, c);
    }
    /** Where a line of the big letters starts so that its capitals (16 dots) stand in the middle of a cell. */
    private static int mid(int y, int h) { return y + (h - 16) / 2; }
    /** The width fitCentre gives a word. */
    private int fitWidth(String t, int max) {
        int k = squeeze(t, max);
        return Math.min(max, k < 0 ? art.small.width(t) : wide(t) - k * (t.length() - 1));
    }
    /** A word in the middle of its cell, and the game's hand just left of it: the small hand where the big one has no room. */
    private void cell(int x, int y, int w, int h, String t, int c, boolean hand) {
        int max = w - 2 * (hand ? art.handSmall.w + 6 : 6), n = fitWidth(t, max), cx = x + w / 2, at = cx - n / 2;
        fitCentre(cx, mid(y, h), t, max, c);
        if (!hand) return;
        DsArt.Sprite q = at - x >= art.hand.w + 8 ? art.hand : art.handSmall;
        put(q, at - q.w - 5, y + (h - q.h) / 2 + 1, 1);
    }
    private List<String> wrap(String t, int max) {
        List<String> out = new ArrayList<>();
        StringBuilder l = new StringBuilder();
        for (String w : t.split(" ")) {
            if (l.length() > 0 && wide(l + " " + w) > max) { out.add(l.toString()); l.setLength(0); }
            if (l.length() > 0) l.append(' ');
            l.append(w);
        }
        if (l.length() > 0) out.add(l.toString());
        return out;
    }

    private final Map<Integer, int[]> frames = new HashMap<>();
    private String colours = "";
    private final int[] col = { 0x0058B0, 0x000050, 0x000080, 0x000020 };   // upper left, upper right, lower left, lower right

    /** A menu window, in the colours the player chose in the game's Config. */
    private void window(int x, int y, int w, int h, boolean dim) {
        JSONArray wc = s.optJSONArray("wc");
        if (wc != null && wc.length() == 12 && !wc.toString().equals(colours)) {
            colours = wc.toString();
            frames.clear();
            for (int i = 0; i < 4; i++) col[i] = wc.optInt(3 * i) << 16 | wc.optInt(3 * i + 1) << 8 | wc.optInt(3 * i + 2);
        }
        int key = w << 12 | h << 1 | (dim ? 1 : 0);
        int[] f = frames.get(key);
        if (f == null) {
            f = new int[w * h];
            float k = dim ? 0.6f : 1;
            int[] rim = { 0x606474, 0xE2E4EC, 0x787C90 };
            for (int j = 0; j < h; j++) for (int i = 0; i < w; i++) {
                int ei = Math.min(i, w - 1 - i), ej = Math.min(j, h - 1 - j), e = Math.min(ei, ej);
                int c = ei + ej < 2 ? -1 : e < 3 ? ei + ej == 2 && e == 1 ? 0xAAACBA : rim[e]
                        : mix(mix(col[0], col[1], (float) i / w), mix(col[2], col[3], (float) i / w), (float) j / h);
                f[j * w + i] = c < 0 ? 0 : 0xFF000000 | times(c, k);
            }
            if (frames.size() > 60) frames.clear();
            frames.put(key, f);
        }
        for (int j = 0; j < h; j++) for (int i = 0; i < w; i++) { int c = f[j * w + i]; if (c != 0) dot(x + i, y + j, c & 0xFFFFFF); }
    }

    private void bar(int x, int y, int w, double f, int c) {
        int n = (int) Math.round(w * Math.max(0, Math.min(1, f)));
        for (int j = 0; j < 4; j++) for (int i = 0; i < w; i++) dot(x + i, y + j, i < n ? times(c, 1 - j * 0.16f) : 0x141424);
    }
    private void rule(int x0, int x1, int y) { for (int x = x0; x < x1; x++) dot(x, y, 0x34488C); }
    private static int hp(double f) { return f <= 0 ? RED : f <= 0.25 ? YELLOW : WHITE; }
    private static int rainbow(float t) {
        int[] c = { 0xFF5A5A, 0xFFBE46, 0xFAFA6E, 0x78F078, 0x64BEFF, 0xCD82FF };
        t = (t % 1 + 1) % 1 * 6;
        int i = (int) t;
        return mix(c[i % 6], c[(i + 1) % 6], t - i);
    }

    private void hit(int x, int y, int w, int h, int kind, int a, int b) {
        Hit n = new Hit(x, y, w, h, kind, a, b);
        hits.add(n);
        if (pressed == null || moved || pressed.kind != kind || pressed.a != a || pressed.b != b) return;
        for (int j = Math.max(cy0, n.y0 + 3); j < Math.min(cy1, n.y1 - 3); j++)       // the touch answers
            for (int i = Math.max(cx0, n.x0 + 3); i < Math.min(cx1, n.x1 - 3); i++)
                p[j * W + i] = 0xFF000000 | mix(p[j * W + i] & 0xFFFFFF, WHITE, 0.25f);
    }

    /** A window that is a button: its word in the middle. */
    private void button(int x, int y, int w, int h, String t, int kind, int a) {
        window(x, y, w, h, false);
        fitCentre(x + w / 2, y + (h - 16) / 2 + 1, t, w - 10, WHITE);
        hit(x, y, w, h, kind, a, 0);
    }

    // ---- the screen ---------------------------------------------------------------------------

    void draw(Canvas c, int vw, int vh, JSONObject state) {
        s = state;
        boolean battle = "battle".equals(s.optString("mode"));
        if (battle != battleBefore) { battleBefore = battle; page = HOME; enemy = -1; pressed = null; picked = ""; pickedElem = 0; lastCmds = null; }
        if (art == null) return;
        java.util.Arrays.fill(p, 0xFF000000);
        hits.clear();
        unclip();
        listY1 = 0;
        if (!s.has("pick")) battleShown = false;                // while it asks, the game's windows stay as they were
        JSONObject pick = s.optJSONObject("pick");
        if (pick != null) { page = HOME; pick(pick); } else switch (page) {
        case MATERIA: materia(); break;
        case ITEMS: list("Items", s.optJSONArray("inv"), true); break;
        case KEYS: list("Key Items", s.optJSONArray("keys"), false); break;
        case MISSABLE: missable(); break;
        case RECORDS: records(); break;
        case WORLD: world(false, true); break;
        case MORE: home(battle); more(battle); break;
        default: home(battle); break;
        }
        note();
        bm.setPixels(p, 0, W, 0, 0, W, H);
        // whole dots where they fit (a dot may hang over the edge: 1240 pixels are 413 and a third)
        float fit = Math.min((vw + 2f) / W, (float) vh / H), whole = (float) Math.floor(fit);
        boolean crisp = whole >= 1 && fit - whole < 0.08f;
        scale = scaleY = crisp ? whole : fit;
        if (v.dsFill() && (vw - W * scale > 2 || vh - H * scale > 2)) {
            crisp = false;
            scale = (float) vw / W;
            scaleY = (float) vh / H;
        }
        left = (int) ((vw - W * scale) / 2);
        top = (int) ((vh - H * scaleY) / 2);
        dst.set(left, top, left + W * scale, top + H * scaleY);
        c.drawColor(0xFF000000);
        if (crisp) { c.drawBitmap(bm, null, dst, sharp); return; }
        if (big == null) big = Bitmap.createBitmap(W * 3, H * 3, Bitmap.Config.ARGB_8888);
        new Canvas(big).drawBitmap(bm, null, new Rect(0, 0, W * 3, H * 3), sharp);
        c.drawBitmap(big, null, dst, smooth);
    }

    /** Who takes the member's place? (Swap members in battle, #177; SwapPicker has it for the other views.) */
    private void pick(JSONObject q) {
        window(0, 0, 340, 36, false);
        fit(12, 11, "Swap " + q.optString("who") + " for...", 318, WHITE);
        button(338, 0, W - 338, 36, "Back", K_PICK, SwapPicker.CANCEL);
        JSONArray a = q.optJSONArray("list");
        for (int i = 0; i < 6; i++) {
            int x = i % 2 * 207, y = 36 + i / 2 * 108, w = 207, h = 108;
            JSONObject m = a == null ? null : a.optJSONObject(i);
            window(x, y, w, h, m == null);
            if (m == null) continue;
            boolean ok = m.optInt("ok") == 1, on = i == q.optInt("sel");
            if (on) {
                box(x + 4, y + 4, w - 8, h - 8, GOLD);
                box(x + 6, y + 6, w - 12, h - 12, LIT);
            }
            int id = m.optInt("id"), tx = x + 97, rx = x + w - 11, c = ok ? WHITE : GREY, hp = m.optInt("hp"), mp = m.optInt("mp");
            DsArt.Sprite f = id >= 0 && id < art.face.length ? art.face[id] : null;
            if (f != null) put(f, x + 7 + (84 - f.w) / 2, y + 6 + (96 - f.h) / 2, ok ? 1 : 0.4f);
            fit(tx, y + 12, m.optString("name"), rx - tx, c);
            text(tx, y + 35, "LV", ok ? TEAL : GREY);
            right(rx, y + 35, String.valueOf(m.optInt("lv")), c);
            text(tx, y + 58, "HP", ok ? TEAL : GREY);
            right(rx, y + 58, String.valueOf(hp), ok ? hp((double) hp / Math.max(1, m.optInt("mhp"))) : GREY);
            text(tx, y + 81, "MP", ok ? TEAL : GREY);
            right(rx, y + 81, String.valueOf(mp), c);
            if (ok) hit(x, y, w, h, K_PICK, SwapPicker.CHOOSE + id, 0);
        }
    }

    private void home(boolean battle) {
        if (battle) battle();
        else if ("world".equals(v.lastPlay)) world(v.worldClose, false);
        else walking();
    }

    private void note() {
        String t = v.note();
        if (t == null) return;
        int w = Math.min(W - 20, wide(t) + 24);
        window((W - w) / 2, 238, w, 36, false);
        fitCentre(W / 2, 249, t, w - 16, GOLD);
    }

    /** The place's name (the game's, as its menu writes it). */
    private String place(String other) {
        String t = s.optString("loc");
        if (t.startsWith("Menu - ")) t = t.substring(7);
        return t.isEmpty() ? other : t;
    }

    /** Top right everywhere you walk or fight: the guide's book, then More. */
    private void corner(int h) {
        if (!v.guideButton()) { button(307, 0, 107, h, "More", K_PAGE, MORE); return; }
        window(307, 0, 46, h, false);
        book(316, h / 2 - 11);
        hit(307, 0, 46, h, K_GUIDE, 0, 0);
        button(351, 0, 63, h, "More", K_PAGE, MORE);
    }

    /** An open book in the colours of the game's icons (FF7 has no book), 28 x 21; a green dot: the guide isn't installed yet. */
    private void book(int x, int y) {
        for (int side = 0; side < 2; side++) for (int i = 0; i < 14; i++) {
            int X = side == 0 ? x + 13 - i : x + 14 + i, up = i < 2 ? 2 : i < 5 ? 1 : i < 11 ? 0 : 1;
            for (int j = 0; j < 19; j++) {
                boolean rim = j == 0 || j == 18 || i == 13;
                int c = rim ? 0x5A3C1C : i == 0 ? 0x9C8C70 : j == 17 ? 0xB4A078 : side == 0 ? 0xF0E6CC : 0xE0D2B0;
                if (!rim && i > 2 && i < 12 && j > 3 && j < 15 && j % 3 == 1) c = 0x8C7A60;
                dot(X, y + up + j, c);
            }
            dot(X, y + up + 19, 0x8C2C20);
            dot(X, y + up + 20, 0x5C1810);
        }
        if (!v.hasGuide()) for (int j = -4; j <= 4; j++) for (int i = -4; i <= 4; i++) if (i * i + j * j <= 18)
            dot(x + 25 + i, y + 18 + j, i * i + j * j > 10 ? 0x103018 : GuideInstaller.busy ? 0xE0B020 : 0x40C060);
    }

    /** Where each portrait is cut for the strip (68 of 84 x 96), so that the whole face is in it, centred. */
    private static final int[] FACE_X = { 15, 3, 8, 8, 0, 8, 4, 8, 3 }, FACE_Y = { 28, 16, 20, 22, 20, 20, 11, 20, 18 };

    /** The party along the bottom, as the game's battle keeps it. */
    private void strip(int sel) {
        JSONArray a = s.optJSONArray("party");
        for (int i = 0; i < 3; i++) {
            JSONObject m = a == null ? null : a.optJSONObject(i);
            boolean on = sel < 0 || sel == i;
            int x = i * 138;
            window(x, 284, 138, 76, !on);
            if (m == null) continue;
            int id = m.optInt("id"), now = m.optInt("hp");
            double f = (double) now / Math.max(1, m.optInt("mhp"));
            DsArt.Sprite q = id >= 0 && id < art.face.length ? art.face[id] : null;
            float k = (on ? 1 : 0.5f) * (now == 0 ? 0.45f : 1);
            if (q != null) for (int j = 0; j < 68; j++) for (int n = 0; n < 68; n++) dot(x + 4 + n, 288 + j, times(q.px[(j + FACE_Y[id]) * q.w + n + FACE_X[id]], k));
            right(x + 133, 297, "HP", on ? TEAL : 0x28787E);
            right(x + 133, 321, String.valueOf(now), on ? hp(f) : 0x9696A0);
            bar(x + 76, 344, 57, f, on ? 0x5AAAFA : 0x325A82);
            hit(x, 284, 138, 76, K_MEMBER, i, 0);
        }
    }

    // ---- walking ------------------------------------------------------------------------------

    /** An area's floor as one shape, worked out once: furniture filled in, its ways out named. */
    private static final class Plan {
        int rev, h;
        String name = "";
        boolean crowded;                 // a name has no free place
        byte[] m;                        // 1 floor, 2 its edge
        byte[][] mg;                     // the same for each height group (more than one: levels)
        float sc, ox, oz;                // map units to dots
        final List<float[]> exits = new ArrayList<>();        // x, y
        final List<String> names = new ArrayList<>();          // each one's name, "" when another says it
        final List<int[]> at = new ArrayList<>();              // where the name stands
        final List<Integer> exitGroup = new ArrayList<>();     // each exit's height group
        float x(float x) { return ox + x * sc; }
        float y(float z) { return oz - z * sc; }
    }
    private Plan plan = new Plan();

    private void walking() {
        AreaMap a = v.areaMap();
        boolean menu = "menu".equals(s.optString("mode"));   // the game's menu has the party above: not twice
        boolean miss = missing();
        int h = (menu ? H : 282) - (miss ? LINE_H : 0);
        window(0, 0, W, h, false);
        String name = place(a.name);
        if (a.rev > 0) {
            if (plan.rev != a.rev || plan.h != h || !plan.name.equals(name)) {
                long t0 = SystemClock.uptimeMillis();
                plan = plan(a, h, name, false);
                if (plan.crowded) plan = plan(a, h, name, true);        // a name under a window: the map moves below them
                android.util.Log.i("FF7DsView", "plan of " + a.id + " in " + (SystemClock.uptimeMillis() - t0) + " ms");
            }
            map(a, plan);
        }
        int nw = Math.min(300, wide(name) + 20);
        window(0, 0, nw, 34, false);
        fit(10, 11, name, nw - 16, WHITE);
        JSONObject st = s.optJSONObject("stats");
        int left = st == null ? 0 : st.optInt("countdown");
        if (left > 0) {
            String t = String.format(java.util.Locale.US, "%d:%02d", left / 60, left % 60);
            window(0, 32, wide(t) + 20, 34, false);
            text(10, 43, t, YELLOW);
        }
        corner(34);
        if (miss) missLine(h);
        if (!menu) strip(-1);
    }

    private static final int LINE_H = 32;
    private static final long LINE_MS = 4000;
    private Missables.Stretch lineOf;
    private final List<String> line = new ArrayList<>();     // what the line says, one after the other
    private long lineFrom;

    private boolean missing() { Missables.Stretch m = v.missables(); return m != null && m.names.length > 0; }

    /** What can only be had in this stretch of the story: one line, as the menu's help line, with the names,
     *  a few at a time. Touch it for where they are. Not there when there is nothing to miss. */
    private void missLine(int y) {
        Missables.Stretch m = v.missables();
        if (m != lineOf) {
            lineOf = m;
            line.clear();
            String l = "";                                  // as many names as fit, then the next ones
            for (String t : m.names) {
                if (!l.isEmpty() && wide(l + ", " + t) > W - 66) { line.add(l); l = ""; }
                l = l.isEmpty() ? t : l + ", " + t;
            }
            line.add(l);
            lineFrom = SystemClock.uptimeMillis();
        }
        window(0, y, W, LINE_H, false);
        write(art.small, 10, y + 7, "Can be", GOLD, false);
        write(art.small, 10, y + 18, "missed", GOLD, false);
        fit(54, y + 9, line.get((int) ((SystemClock.uptimeMillis() - lineFrom) / LINE_MS % line.size())), W - 62, WHITE);
        hit(0, y, W, LINE_H, K_PAGE, MISSABLE, 0);
    }

    private Plan plan(AreaMap a, int h, String name, boolean below) {
        Plan q = new Plan();
        q.rev = a.rev;
        q.h = h;
        q.name = name;
        RectF b = a.bounds;
        float bw = Math.max(1, b.width()), bh = Math.max(1, b.height());
        // under the windows along the top, or between them when it is taller than wide
        int nw = Math.min(300, wide(name) + 20);
        float[][] r = { { 10, 40, W - 10, h - 12 }, { nw + 8, 12, 300, h - 12 } };
        float[] sc = new float[2];
        for (int i = 0; i < 2; i++) sc[i] = r[i][2] - r[i][0] < 20 ? 0 : Math.min((r[i][2] - r[i][0]) / bw, (r[i][3] - r[i][1]) / bh);
        int best = sc[1] > sc[0] && !below ? 1 : 0;
        q.sc = Math.min(sc[best], 0.6f);                            // a closet isn't blown up to a hall
        q.ox = (r[best][0] + r[best][2]) / 2 - b.centerX() * q.sc;
        q.oz = (r[best][1] + r[best][3]) / 2 + b.centerY() * q.sc;

        for (AreaMap.Mark e : a.marks) if (e.kind == 8 || e.kind == 4) {
            q.exits.add(new float[] { q.x(e.kind == 8 ? (e.x + e.w) / 2 : e.x + e.w / 2), q.y(e.kind == 8 ? (e.z + e.d) / 2 : e.z + e.d / 2) });
            q.names.add(shorter(e.label, name));              // what the place's own name says already is dropped
            q.exitGroup.add(e.group);
        }
        q.m = floorMask(floorDots(a.polys, q, h), q, h, null);
        if (a.groups > 1) {                                   // levels: each group on its own
            boolean[][] raw = new boolean[a.groups][];
            for (int g = 0; g < a.groups; g++) {
                List<float[]> mine = new ArrayList<>();
                for (int i = 0; i < a.polys.size(); i++) if (a.polyGroup.get(i) == g) mine.add(a.polys.get(i));
                raw[g] = floorDots(mine, q, h);
            }
            q.mg = new byte[a.groups][];
            for (int g = 0; g < a.groups; g++) {
                boolean[] others = new boolean[W * h];       // a gap with another level's floor in it stays a gap
                for (int k = 0; k < a.groups; k++) if (k != g) for (int i = 0; i < others.length; i++) others[i] |= raw[k][i];
                q.mg[g] = floorMask(raw[g].clone(), q, h, others);
            }
        }
        // neighbours to one place share its name
        for (int i = 0; i < q.names.size(); i++) for (int j = 0; j < i; j++)
            if (q.names.get(i).equals(q.names.get(j)) && Math.hypot(q.exits.get(i)[0] - q.exits.get(j)[0], q.exits.get(i)[1] - q.exits.get(j)[1]) < 60) { q.names.set(i, ""); break; }
        names(a, q);
        return q;
    }

    /** A floor as dots: 3 x 3 to a dot, small gaps closed. */
    private boolean[] floorDots(List<float[]> polys, Plan q, int h) {
        // the floor, 3 x 3 to a dot; gaps of a few dots close (grow, then shrink)
        final int S = 3, w3 = W * S, h3 = h * S;
        Bitmap t = Bitmap.createBitmap(w3, h3, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(t);
        Paint f = new Paint();
        f.setColor(0xFFFFFFFF);
        f.setStyle(Paint.Style.FILL_AND_STROKE);
        f.setStrokeWidth(1);
        Path path = new Path();
        for (float[] e : polys) {
            path.rewind();
            for (int j = 0; j + 1 < e.length; j += 2) {
                float x = q.x(e[j]) * S, y = q.y(e[j + 1]) * S;
                if (j == 0) path.moveTo(x, y); else path.lineTo(x, y);
            }
            path.close();
            c.drawPath(path, f);
        }
        int[] px = new int[w3 * h3];
        t.getPixels(px, 0, w3, 0, 0, w3, h3);
        t.recycle();
        boolean[] g = new boolean[px.length];
        for (int i = 0; i < px.length; i++) g[i] = px[i] != 0;
        g = spread(spread(g, w3, h3, 4, true), w3, h3, 4, false);
        boolean[] m = new boolean[W * h];
        for (int y = 0; y < h; y++) for (int x = 0; x < W; x++) {
            int n = 0;
            for (int k = 0; k < 9; k++) if (g[(y * 3 + k / 3) * w3 + x * 3 + k % 3]) n++;
            m[y * W + x] = n >= 4;
        }
        return m;
    }

    /** The floor's dots (1 floor, 2 its edge), furniture filled in, but not over another level (avoid). */
    private byte[] floorMask(boolean[] m, Plan q, int h, boolean[] avoid) {
        // holes: desks and shelves are filled in (up to about 340 x 340 units), houses with a door in them stay
        int limit = (int) (120000 * q.sc * q.sc);
        boolean[] seen = m.clone();
        int[] st = new int[W * h];
        for (int i = 0; i < seen.length; i++) {
            if (seen[i]) continue;
            int n = 0, end = 0;
            boolean outside = false;
            st[end++] = i;
            seen[i] = true;
            while (n < end) {
                int k = st[n++], x = k % W, y = k / W;
                if (x == 0 || y == 0 || x == W - 1 || y == h - 1) outside = true;
                for (int d = 0; d < 4; d++) {
                    int X = x + (d == 0 ? 1 : d == 1 ? -1 : 0), Y = y + (d == 2 ? 1 : d == 3 ? -1 : 0);
                    if (X < 0 || Y < 0 || X >= W || Y >= h || seen[Y * W + X]) continue;
                    seen[Y * W + X] = true;
                    st[end++] = Y * W + X;
                }
            }
            if (outside || end >= limit) continue;
            boolean door = false;
            if (avoid != null) for (int k = 0; k < end && !door; k++) if (avoid[st[k]]) door = true;
            if (end > 60) for (float[] e : q.exits) for (int k = 0; k < end && !door; k += 3) if (Math.hypot(st[k] % W - e[0], st[k] / W - e[1]) < 8) door = true;
            if (!door) for (int k = 0; k < end; k++) m[st[k]] = true;
        }
        byte[] out = new byte[W * h];
        for (int y = 0; y < h; y++) for (int x = 0; x < W; x++) {
            int i = y * W + x;
            if (m[i]) out[i] = 1;
            else if (x > 0 && m[i - 1] || x < W - 1 && m[i + 1] || y > 0 && m[i - W] || y < h - 1 && m[i + W]) out[i] = 2;
        }
        return out;
    }

    /** "Shinra Bldg. 65f." in "Shinra Building, 64F" is "65F". */
    private static String shorter(String t, String place) {
        t = t.trim();
        if (t.equalsIgnoreCase(place)) return "";               // more of the same place: the arrow says it
        int sp = t.indexOf(' '), last = t.lastIndexOf(' ');
        if (sp < 0 || !place.regionMatches(true, 0, t, 0, sp + 1)) return t;
        String e = t.substring(last + 1).replace(".", "");
        return e.matches("(?i)B?\\d+F") ? e.toUpperCase(java.util.Locale.US) : t;
    }

    /** Every set spot grown by r each way, or (grow off) shrunk. */
    private static boolean[] spread(boolean[] a, int w, int h, int r, boolean grow) {
        for (int pass = 0; pass < 2; pass++) {
            boolean[] o = new boolean[a.length];
            int n = pass == 0 ? w : h, lines = pass == 0 ? h : w, step = pass == 0 ? 1 : w, next = pass == 0 ? w : 1;
            for (int l = 0; l < lines; l++) {
                int at = l * next, sum = 0;
                for (int i = -r; i < n; i++) {                   // how many are set in i - r .. i + r
                    if (i + r < n && a[at + (i + r) * step]) sum++;
                    if (i - r - 1 >= 0 && a[at + (i - r - 1) * step]) sum--;
                    if (i < 0) continue;
                    int have = Math.min(n - 1, i + r) - Math.max(0, i - r) + 1;
                    o[at + i * step] = grow ? sum > 0 : sum == have;
                }
            }
            a = o;
        }
        return a;
    }

    /** Each name touching its own mark: right, left, below or above, where it covers least. */
    private void names(AreaMap a, Plan q) {
        int n = q.exits.size();
        List<int[]> busy = new ArrayList<>();
        busy.add(new int[] { 0, 0, Math.min(300, wide(q.name) + 20), 36 });
        busy.add(new int[] { 305, 0, W, 36 });
        for (AreaMap.Mark e : a.marks) if (e.kind == 5 || e.kind == 6 || e.kind == 7 || e.kind == 10 || e.kind == 11 || e.kind == 12) {
            int x = (int) q.x(e.x), y = (int) q.y(e.z);
            busy.add(new int[] { x - 7, y - 8, x + 7, y + 8 });
        }
        int[] ch = new int[n];
        for (int round = 0; round < 5; round++) for (int i = 0; i < n; i++) {
            if (q.names.get(i).isEmpty()) continue;
            double low = 1e18;
            for (int k = 0; k < 4; k++) {
                int[] r = spot(q, i, k);
                double co = k < 2 ? k : 3;
                if (r[0] < 5 || r[2] > W - 5 || r[1] < 5 || r[3] > q.h - 4) co += 1e6;
                for (int[] z : busy) co += 4 * over(r, z);
                for (int j = 0; j < n; j++) {
                    if (j == i) continue;
                    int X = (int) q.exits.get(j)[0], Y = (int) q.exits.get(j)[1];
                    co += 4 * over(r, new int[] { X - 7, Y - 6, X + 7, Y + 3 });
                    if (Math.hypot(Math.min(Math.max(X, r[0]), r[2]) - X, Math.min(Math.max(Y, r[1]), r[3]) - Y) < 12) co += 15;
                    if (round == 0 || q.names.get(j).isEmpty()) continue;
                    int[] z = spot(q, j, ch[j]);
                    co += 4 * over(r, new int[] { z[0] - 2, z[1] - 1, z[2] + 2, z[3] + 1 });
                }
                for (int y = Math.max(0, r[1]); y < Math.min(q.h, r[3]); y++) for (int x = Math.max(0, r[0]); x < Math.min(W, r[2]); x++) if (q.m[y * W + x] == 2) co += 0.12;
                if (co < low) { low = co; ch[i] = k; }
            }
        }
        for (int i = 0; i < n; i++) {
            int[] r = q.names.get(i).isEmpty() ? null : spot(q, i, ch[i]);
            q.at.add(r);
            if (r != null) for (int k = 0; k < 2; k++) if (over(r, busy.get(k)) > 0) q.crowded = true;
        }
    }
    private int[] spot(Plan q, int i, int k) {
        int w = art.small.width(q.names.get(i)), x = (int) q.exits.get(i)[0], y = (int) q.exits.get(i)[1];
        int X = k == 0 ? x + 9 : k == 1 ? x - 9 - w : Math.max(6, Math.min(W - 6 - w, x - w / 2)), Y = k < 2 ? y - 6 : k == 2 ? y + 6 : y - 18;
        return new int[] { X, Y, X + w, Y + 9 };
    }
    private static double over(int[] a, int[] b) {
        return Math.max(0, Math.min(a[2], b[2]) - Math.max(a[0], b[0])) * (double) Math.max(0, Math.min(a[3], b[3]) - Math.max(a[1], b[1]));
    }

    private float px, pz;
    private int pRev, pDeg, goneRev;
    private final Set<Integer> gone = new HashSet<>();

    private int meGroup = -1, meRev;                   // the height group the player is on (kept while the menu is open)

    private void map(AreaMap a, Plan q) {
        JSONObject live = s.optJSONObject("map");
        boolean now = live != null && live.optInt("rev") == a.rev;
        if (now && live.has("lv")) { meGroup = a.groupOf(live.optInt("lv")); meRev = a.rev; }
        else if (meRev != a.rev) meGroup = -1;
        final int me = q.mg != null ? meGroup : -1;
        if (me < 0) {
            for (int i = 0; i < q.m.length; i++) if (q.m[i] != 0) p[i] = 0xFF000000 | (q.m[i] == 1 ? FLOOR : EDGE);
        } else {
            // levels: the floor you are on as always; floors above and below it faint, under it
            for (int g = 0; g < q.mg.length; g++) {
                if (g == me) continue;
                byte[] m = q.mg[g];
                for (int i = 0; i < m.length; i++) if (m[i] != 0) p[i] = 0xFF000000 | (m[i] == 1 ? FAINT : FAINT_EDGE);
            }
            byte[] m = q.mg[me];
            for (int i = 0; i < m.length; i++) if (m[i] != 0) p[i] = 0xFF000000 | (m[i] == 1 ? FLOOR : EDGE);
        }
        if (now || goneRev != a.rev) { gone.clear(); goneRev = a.rev; }   // the game's menu is open: as it was
        for (String k : new String[] { "off", "open" }) {       // taken, or not there yet; a chest already opened
            JSONArray o = now ? live.optJSONArray(k) : null;
            for (int i = 0; o != null && i < o.length(); i++) gone.add(o.optInt(i));
        }
        for (AreaMap.Mark m : a.marks) {
            if (gone.contains(m.index)) continue;
            int x = (int) q.x(m.x), y = (int) q.y(m.z);
            float k = me >= 0 && m.group >= 0 && m.group != me ? 0.45f : 1;     // on another level
            if (m.kind == 7) crystal(x, y, k);
            else if (m.kind == 5 && m.sub == 1) put(art.orbSmall[3], x - art.orbSmall[3].w / 2, y - art.orbSmall[3].h / 2, k);
            else if (m.kind == 5 || m.kind == 6 || m.kind == 10) put(art.bag, x - 8, y - 8, k);
            else if (m.kind == 11) for (int j = -3; j <= 3; j++) for (int i = -3; i <= 3; i++) {     // something to look at
                int d = i * i + j * j;
                if (d <= 10) dot(x + i, y + j, d <= 4 ? times(WHITE, k) : 0x101838);
            }
            else if (m.kind == 12 && (me < 0 || m.group == me)) ladder(x, y, m.sub);
        }
        for (int i = 0; i < q.exits.size(); i++) {
            int x = (int) q.exits.get(i)[0], y = (int) q.exits.get(i)[1];
            mark(x, y);
            int way = me < 0 ? 0 : a.above(q.exitGroup.get(i), me);
            if (way != 0) step(x, y - 10, way > 0);           // up a level, or down
        }
        for (AreaMap.Mark m : a.marks) if (m.kind == 13 && !gone.contains(m.index)) waits((int) q.x(m.x), (int) q.y(m.z), me < 0 || m.group < 0 || m.group == me);
        for (int i = 0; i < q.exits.size(); i++) if (q.at.get(i) != null) write(art.small, q.at.get(i)[0], q.at.get(i)[1] + 1, q.names.get(i), WHITE, true);
        JSONArray pl = now ? live.optJSONArray("p") : null;
        if (pl == null) {                                       // the game's menu is open: where you were
            if (pRev == a.rev) you((int) q.x(px), (int) q.y(pz), Math.toRadians(pDeg));
            return;
        }
        pDeg = pl.optInt(2);
        float x = pl.optInt(0), z = pl.optInt(1);
        if (pRev != a.rev) { pRev = a.rev; px = x; pz = z; }
        px += (x - px) * 0.6f;
        pz += (z - pz) * 0.6f;
        you((int) q.x(px), (int) q.y(pz), Math.toRadians(pDeg));
    }

    /** Where the story goes on: the yellow marker the game puts over whoever acts in battle. */
    private void waits(int x, int y, boolean here) {
        int up = 3 + (int) Math.round(2 * Math.sin(SystemClock.uptimeMillis() % 1200 / 1200.0 * 2 * Math.PI)), c = here ? YELLOW : times(YELLOW, 0.45f);
        for (int r = -1; r < 11; r++) for (int i = -11; i <= 11; i++) {
            int w = 9 - Math.max(0, r);
            if (r >= 0 && r < 9 && Math.abs(i) <= w - 1) dot(x + i, y - 9 - up + r, i < 0 ? c : times(c, 0.72f));
            else if (Math.abs(i) <= w + 1 && w + 1 > 0) dot(x + i, y - 9 - up + r, 0x141428);
        }
    }

    /** The red arrow the game itself puts over a way out (Select shows it). */
    private void mark(int x, int y) { for (int r = 0; r < 6; r++) for (int i = r - 5; i <= 5 - r; i++) dot(x + i, y - 6 + r, i < 1 ? MARK : times(MARK, 0.72f)); }
    private void crystal(int x, int y, float k) {
        for (int r = -7; r <= 7; r++) { int w = (int) ((7 - Math.abs(r)) * 0.6f); for (int i = -w; i <= w; i++) dot(x + i, y + r, times(Math.abs(i) == w ? WHITE : 0x6EE6FF, k)); }
    }
    /** A ladder's end: two gold rails and rungs; its arrow the way it goes (sub 1 up, 2 down). */
    private void ladder(int x, int y, int way) {
        for (int r = -6; r <= 6; r++) { dot(x - 3, y + r, GOLD); dot(x + 3, y + r, GOLD); dot(x - 4, y + r, 0x3C2808); dot(x + 4, y + r, 0x3C2808); }
        for (int r = -5; r <= 5; r += 3) for (int i = -2; i <= 2; i++) dot(x + i, y + r, GOLD);
        if (way != 0) step(x, way == 1 ? y - 9 : y + 12, way == 1);
    }
    /** A small yellow arrowhead: a way up (or down) a level. */
    private void step(int x, int y, boolean up) {
        for (int r = 0; r < 4; r++) for (int i = -r; i <= r; i++) dot(x + i, up ? y - 3 + r : y - r, r == 3 || Math.abs(i) == r ? 0x281C00 : YELLOW);
    }
    /** You: a red dot in a white ring, its tip the way you face (0 up, clockwise; NaN: not known). */
    private void you(int x, int y, double a) {
        if (!Double.isNaN(a)) {
            double fx = Math.sin(a), fy = -Math.cos(a);
            for (int j = -11; j <= 11; j++) for (int i = -11; i <= 11; i++) {
                double on = i * fx + j * fy, side = Math.abs(-i * fy + j * fx);
                if (on > 0 && on < 11 && side < (11 - on) * 0.75) dot(x + i, y + j, WHITE);
            }
        }
        for (int r = -6; r <= 6; r++) for (int i = -6; i <= 6; i++) if (i * i + r * r <= 38) dot(x + i, y + r, i * i + r * r > 16 ? WHITE : 0xE02828);
    }

    /** The towns and other places: a mark each, and a name wherever one fits. */
    private void places(float u, float x0, float z0, boolean asPage, boolean close, JSONArray ve, boolean sea) {
        int n = WorldPlaces.ALL.length;
        float[] sx = new float[n], sy = new float[n], w = new float[n];
        List<float[]> busy = new ArrayList<>();
        int low = H - (!asPage && missing() ? LINE_H : 0);
        busy.add(new float[] { 0, 0, asPage ? wide("World map") + 24 : 0, asPage ? 38 : 0 });
        busy.add(new float[] { 300, 0, W, 38 });                                   // the buttons above
        if (!asPage) busy.add(new float[] { 0, low - 38, W, H });                  // the line below
        if (!close) for (int i = 0; ve != null && i < ve.length(); i++) {          // the vehicles and their names
            JSONArray e = ve.optJSONArray(i);
            if (e == null) continue;
            float ex = (e.optInt(1) - x0) / u, ey = (e.optInt(2) - z0) / u;
            busy.add(new float[] { ex - 6, ey - 6, ex + 12 + art.small.width(CompanionView.vehicleName(e.optString(0))), ey + 6 });
        }
        for (int i = 0; i < n; i++) {
            WorldPlaces.Place q = WorldPlaces.ALL[i];
            sx[i] = (q.x - x0) / u; sy[i] = (q.z - z0) / u; w[i] = art.small.width(q.name);
        }
        boolean[] been = WorldPlaces.been(s, v.visits()), on = new boolean[n];
        for (int i = 0; i < n; i++) on[i] = WorldPlaces.shown(WorldPlaces.ALL[i], sea, s);
        float[][] at = WorldPlaces.names(sx, sy, w, 10, 4, new float[] { 3, 3, W - 3, H - 3 }, busy, on, been);
        for (int i = 0; i < n; i++) {
            if (!on[i]) continue;
            int X = (int) sx[i], Y = (int) sy[i], k = WorldPlaces.ALL[i].kind, r = k == WorldPlaces.TOWN ? 3 : 2;
            for (int j = -r - 1; j <= r + 1; j++) for (int m = -r - 1; m <= r + 1; m++) {
                boolean edge = Math.abs(j) > r || Math.abs(m) > r;
                if (Math.abs(j) + Math.abs(m) <= 2 * r) dot(X + m, Y + j, edge ? 0x101828 : k == WorldPlaces.TOWN ? 0xFF8A3C : k == WorldPlaces.PLACE ? 0xF0E6C8 : k == WorldPlaces.SEA ? 0x50E6D2 : 0x9CD8FF);
            }
        }
        for (int i = 0; i < n; i++) if (at[i] != null)
            write(art.small, (int) at[i][0], (int) at[i][1] + 1, WorldPlaces.ALL[i].name, WorldPlaces.ALL[i].kind == WorldPlaces.TOWN ? WHITE : 0xD8DCE8, true);
        for (String key : WorldPlaces.next(s, been)) {                              // where the story goes on
            WorldPlaces.Place q = WorldPlaces.of(key);
            if (q == null) continue;
            float X = (q.x - x0) / u, Y = (q.z - z0) / u;
            float cx = Math.max(16, Math.min(W - 16, X)), cy = Math.max(52, Math.min(low - 50, Y));
            if (X >= 4 && X <= W - 4 && Y >= 40 && Y <= low - 4) waits((int) X, (int) Y - 3, true);
            else toward((int) cx, (int) cy, Math.atan2(Y - cy, X - cx));            // off the close-up: which way
        }
    }

    /** At the edge: the story's marker, pointing the way. */
    private void toward(int x, int y, double a) {
        float dx = (float) Math.cos(a), dy = (float) Math.sin(a);
        for (int j = -18; j <= 18; j++) for (int i = -18; i <= 18; i++) {
            float f = i * dx + j * dy, side = Math.abs(j * dx - i * dy);
            if (f >= -9 && f <= 13 && side <= (13 - f) * 0.36f && (f > -4 || side >= (-4 - f) * 1.2f)) dot(x + i, y + j, j * dx - i * dy < 0 ? YELLOW : times(YELLOW, 0.72f));
            else if (f >= -11 && f <= 17 && side <= (17 - f) * 0.38f && (f > -7 || side >= (-7 - f) * 1.2f)) dot(x + i, y + j, 0x141428);
        }
    }

    // ---- the world ----------------------------------------------------------------------------

    private final Bitmap worldBm = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
    private final Canvas worldCv = new Canvas(worldBm);
    private Bitmap small, smallOf;                      // the whole world, halved from the big one
    private float wx = -1, wz;
    private int lastX = -1, lastZ;
    private double heading = Double.NaN;

    private void world(boolean close, boolean asPage) {
        final boolean sea = s.optInt("wt") == 2;
        Bitmap g = sea ? v.seaFloor() : ground != null ? ground : v.flatWorld();
        int x = -1, z = -1;
        boolean live = s.has("wx");
        if (live) { x = s.optInt("wx"); z = s.optInt("wz"); }
        else { JSONArray l = s.optJSONArray("wlead"); if (l != null) { x = l.optInt(0); z = l.optInt(1); } }
        if (x < 0) close = false;
        float u, x0, z0;                                 // world units a dot; the corner
        if (close) {
            u = 8192f / WorldGround.PX;
            float tx = Math.max(W * u / 2, Math.min(WorldMap.WORLD_W - W * u / 2, x)), tz = Math.max(H * u / 2, Math.min(WorldMap.WORLD_H - H * u / 2, z));
            if (wx < 0 || Math.hypot(tx - wx, tz - wz) > 4 * 8192) { wx = tx; wz = tz; }
            wx += (tx - wx) * 0.5f;
            wz += (tz - wz) * 0.5f;
            x0 = Math.round((wx - W * u / 2) / u) * u;   // whole dots: the ground doesn't shimmer
            z0 = Math.round((wz - H * u / 2) / u) * u;
        } else {
            u = WorldMap.WORLD_W / (float) W;
            x0 = 0;
            z0 = -(H * u - WorldMap.WORLD_H) / 2;
            wx = -1;
        }
        if (g != null) {
            if (!close) {
                if (smallOf != g) { smallOf = g; small = Bitmap.createScaledBitmap(g, g.getWidth() / 2, g.getHeight() / 2, true); }
                g = small;
            }
            float k = g.getWidth() / (float) WorldMap.WORLD_W;
            worldCv.drawColor(0xFF102C58);
            Rect from = new Rect(Math.round(x0 * k), Math.round(z0 * k), Math.round((x0 + W * u) * k), Math.round((z0 + H * u) * k));
            worldCv.drawBitmap(g, from, new Rect(0, 0, W, H), from.width() == W ? sharp : smooth);
            worldBm.getPixels(p, 0, W, 0, 0, W, H);
        } else centre(W / 2, 170, sea ? "Painting the sea's floor..." : "Painting the world...", WHITE);
        if (live) {
            if (lastX < 0 || Math.hypot(x - lastX, z - lastZ) > 8 * 8192) { lastX = x; lastZ = z; }
            else if (Math.hypot(x - lastX, z - lastZ) > 300) { heading = Math.atan2(x - lastX, -(z - lastZ)); lastX = x; lastZ = z; }
        }
        int X = (int) ((x - x0) / u), Y = (int) ((z - z0) / u);
        JSONArray ve = s.optJSONArray("veh");
        if (sea) ve = null;                              // the others are up there
        places(u, x0, z0, asPage, close, ve, sea);
        for (int i = 0; ve != null && i < ve.length(); i++) {
            JSONArray e = ve.optJSONArray(i);
            if (e == null) continue;
            int ex = (int) ((e.optInt(1) - x0) / u), ey = (int) ((e.optInt(2) - z0) / u);
            if (ex < 0 || ey < 0 || ex >= W || ey >= H) continue;
            boolean mine = x >= 0 && Math.hypot(ex - X, ey - Y) < 14;
            if (!mine) for (int r = -4; r <= 4; r++) for (int n = Math.abs(r) - 4; n <= 4 - Math.abs(r); n++) dot(ex + n, ey + r, Math.abs(n) + Math.abs(r) == 4 ? 0x101828 : GOLD);
            String t = CompanionView.vehicleName(e.optString(0));
            int tx = mine ? X + 13 : ex + 8;
            if (tx + art.small.width(t) > W - 4) tx = (mine ? X - 13 : ex - 8) - art.small.width(t);
            write(art.small, tx, (mine ? Y : ey) - 4, t, WHITE, true);
        }
        if (x >= 0) you(X, Y, live && close ? heading : Double.NaN);
        if (asPage) {
            window(0, 0, wide("World map") + 20, 34, false);
            text(10, 11, "World map", WHITE);
            back();
            return;
        }
        corner(34);
        int low = H - (missing() ? LINE_H : 0);
        if (missing()) missLine(low);
        if (x >= 0) { String t = close ? "Whole world" : "Close-up"; button(0, low - 34, wide(t) + 20, 34, t, K_WORLD, 0); }
        String t = place("");
        if (!t.isEmpty() && !t.equals("World map")) { int w = Math.min(260, wide(t) + 20); window(W - w, low - 34, w, 34, false); fit(W - w + 10, low - 23, t, w - 16, WHITE); }
    }

    // ---- pages --------------------------------------------------------------------------------

    private void back() { button(351, 0, 63, 34, "Back", K_PAGE, HOME); }

    private JSONObject partyAt(int i) { JSONArray a = s.optJSONArray("party"); return a == null || i < 0 ? null : a.optJSONObject(i); }

    private static final int SLOT_X = 62, SLOT_W = 43;   // the first slot, and from one to the next

    private void materia() {
        JSONObject m = partyAt(member);
        if (m == null) { member = 0; m = partyAt(0); }
        window(0, 0, W, 132, false);
        window(0, 134, W, 148, false);
        strip(member);
        back();
        if (m == null) return;
        JSONArray mats = m.optJSONArray("mat");
        JSONObject[] at = new JSONObject[16];
        for (int i = 0; mats != null && i < mats.length(); i++) { JSONObject e = mats.optJSONObject(i); if (e != null && e.optInt("s") >= 0 && e.optInt("s") < 16) at[e.optInt("s")] = e; }
        if (slot < 0 || slot > 15 || at[slot] == null) { slot = -1; for (int i = 15; i >= 0; i--) if (at[i] != null) slot = i; }
        int[] kinds = new int[16];
        for (int part = 0; part < 2; part++) {
            int y = part == 0 ? 6 : 68;
            put(part == 0 ? art.sword : art.bangle, 8, y + 10, 1);
            fit(48, y + 4, m.optString(part == 0 ? "wpn" : "arm"), part == 0 ? 296 : 190, WHITE);
            String acc = m.optString("acc");
            if (part == 1 && !acc.isEmpty()) fit(W - 12 - (wide(acc) <= 150 ? wide(acc) : Math.min(150, art.small.width(acc))), y + 4, acc, 150, SOFT);
            JSONArray sl = m.optJSONArray(part == 0 ? "ws" : "as");
            for (int k = 0; k < 8; k++) kinds[part * 8 + k] = sl == null ? 0 : sl.optInt(k);
            for (int k = 0; k < 8; k++) {
                int i = part * 8 + k, x = SLOT_X + k * SLOT_W;   // the ring's middle: x + 12, y + 37
                if (kinds[i] == 0) continue;
                if (k < 7 && (kinds[i] == 2 || kinds[i] == 6)) for (int n = x + 23; n < x + SLOT_W + 1; n++) {
                    dot(n, y + 35, 0x969AAA); dot(n, y + 36, 0xDCDEE6); dot(n, y + 37, 0xDCDEE6); dot(n, y + 38, 0x787C90);
                }
                put(art.ring, x, y + 24, 1);
                if (at[i] == null) continue;
                put(art.orb[at[i].optInt("k") % 5], x, y + 25, 1);
                hit(x - 9, y + 20, SLOT_W, 38, K_SLOT, i, 0);
            }
        }
        JSONObject e = slot < 0 ? null : at[slot];
        if (e == null) { centre(W / 2, 200, "No materia", GREY); return; }
        // the chosen one: a gold ring (the hand would cover its neighbour)
        int hx = SLOT_X + slot % 8 * SLOT_W, hy = (slot < 8 ? 6 : 68) + 37;
        for (int j = -16; j <= 16; j++) for (int i = -16; i <= 16; i++) {
            int d = i * i + j * j;
            if (d >= 169 && d < 225) dot(hx + 12 + i, hy + j, d < 182 || d >= 212 ? 0xB88A28 : 0xFFE27A);
        }
        int k = e.optInt("k") % 5, lvs = e.optInt("lvs"), lv = e.optInt("lv");
        put(art.orb[k], 12, 148, 1);
        fit(44, 152, e.optString("n"), lvs > 1 ? 190 : 350, WHITE);
        if (lvs > 1) for (int i = 0; i < lvs; i++) put(i < lv ? art.star[k] : art.starOff[k], W - 6 - (lvs - i) * 30, 147, 1);
        long ap = e.optLong("ap"), nx = e.optLong("nx"), pv = e.optLong("pv");
        int y = 187;
        if (nx > 0) {
            text(12, y, "To next level", TEAL);
            right(402, y, (nx - ap) + " AP", WHITE);
            bar(12, y + 21, 390, (double) (ap - pv) / Math.max(1, nx - pv), 0x78DC82);
            y += 36;
        } else if (nx == -1) { text(12, y, "Master", GOLD); y += 26; }
        JSONArray sp = e.optJSONArray("sp");
        int n = sp == null ? 0 : sp.length();
        for (int i = 0; i < n; i++) {
            JSONArray q = sp.optJSONArray(i);
            int w = 390 / Math.max(3, n);
            if (q != null) fit(12 + i * w, y, q.optString(0), w - 6, q.optInt(1) == 1 ? WHITE : 0x767E9C);
        }
        if (n == 0) {
            List<String> l = wrap(e.optString("h"), 390);
            for (int i = 0; i < Math.min(2, l.size()); i++) text(12, y - 2 + 19 * i, l.get(i), 0xD6DCEC);
        }
        int i = slot % 8, link = i < 7 && (kinds[slot] == 2 || kinds[slot] == 6) ? slot + 1 : i > 0 && (kinds[slot] == 3 || kinds[slot] == 7) ? slot - 1 : -1;
        if (link >= 0 && at[link] != null) fit(text(12, 260, "Linked with", TEAL) + 10, 260, at[link].optString("n"), 270, WHITE);
    }

    /** A page that scrolls: its window, then rows drawn from the y this returns. */
    private int page(String title, int height) {
        window(0, 0, W, H, false);
        window(0, 0, wide(title) + 20, 34, false);
        text(10, 11, title, WHITE);
        back();
        return scroller(page, 38, H - 5, height);
    }
    private int scroller(int id, int y0, int y1, int height) {
        if (scrollFor != id) { scrollFor = id; scroll = 0; cursorSeen = -1; }
        listY0 = y0;
        listY1 = y1;
        scrollMax = Math.max(0, height - (y1 - y0));
        scroll = Math.max(0, Math.min(scrollMax, scroll));
        if (scrollMax > 0) {
            int t = y1 - y0, n = Math.max(16, t * t / height);
            box(W - 7, y0 + Math.round((t - n) * scroll / scrollMax), 2, n, 0xC8D2F0);
        }
        return y0 - Math.round(scroll);
    }

    private void list(String title, JSONArray a, boolean counts) {
        int n = a == null ? 0 : a.length(), rows = (n + 1) / 2, rh = 26;
        int y = page(title, rows * rh + 6) + 6;
        if (n == 0) centre(W / 2, 170, "Nothing yet", GREY);
        clip(0, listY0, W, listY1 - listY0);
        for (int i = 0; i < n; i++) {
            int x = i / rows == 0 ? 12 : 214, ry = y + i % rows * rh;
            JSONArray e = counts ? a.optJSONArray(i) : null;
            fit(x, ry, counts ? e == null ? "" : e.optString(0) : a.optString(i), counts ? 150 : 184, e != null && e.optInt(2) == 1 ? 0xB8D0FF : WHITE);
            if (e != null) right(x + 184, ry, String.valueOf(e.optInt(1)), SOFT);
        }
        unclip();
    }

    private void missable() {
        Missables.Stretch m = v.missables();
        List<String> l = new ArrayList<>();
        List<Integer> c = new ArrayList<>();
        if (m != null) {
            for (String t : wrap(m.heading, 386)) { l.add(t); c.add(GOLD); }
            for (String g : m.things) { l.add(""); c.add(0); for (String t : wrap(g, 386)) { l.add(t); c.add(WHITE); } }
        }
        int y = page("Missables", l.size() * 20 + 12) + 8;
        if (m == null) centre(W / 2, 170, "Nothing here right now", GREY);
        clip(0, listY0, W, listY1 - listY0);
        for (int i = 0; i < l.size(); i++) { text(12, y, l.get(i), c.get(i)); y += l.get(i).isEmpty() ? 10 : 20; }
        unclip();
    }

    private void records() {
        JSONObject st = s.optJSONObject("stats");
        if (st == null) st = new JSONObject();
        long t = s.optLong("time");
        String[][] r = { { "Time", String.format(java.util.Locale.US, "%d:%02d", t / 3600, t / 60 % 60) }, { "Gil", String.valueOf(s.optLong("gil")) },
            { "Battles fought", String.valueOf(st.optLong("battles")) }, { "Escapes", String.valueOf(st.optLong("escapes")) },
            { "Enemies defeated", String.valueOf(st.optLong("kills")) }, { "Chocobo races won", String.valueOf(st.optLong("races")) } };
        JSONArray love = s.optJSONArray("love");
        int n = love == null ? 0 : love.length(), y = page("Records", r.length * 28 + 50 + n * 26) + 8;
        clip(0, listY0, W, listY1 - listY0);
        for (String[] e : r) { text(12, y, e[0], TEAL); right(398, y, e[1], WHITE); rule(10, 400, y + 20); y += 28; }
        if (n > 0) {
            int x = text(12, y + 8, "Date points", GOLD);
            write(art.small, x + 12, y + 13, "the highest goes on the Gold Saucer date", SOFT, false);
            y += 36;
        }
        for (int i = 0; i < n; i++) {
            JSONArray e = love.optJSONArray(i);
            if (e == null) continue;
            fit(12, y, e.optString(0), 120, WHITE);
            bar(150, y + 6, 190, e.optInt(1) / 255.0, 0xFF8FB0);
            right(398, y, String.valueOf(e.optInt(1)), WHITE);
            y += 26;
        }
        unclip();
    }

    private void more(boolean battle) {
        for (int i = 0; i < p.length; i++) p[i] = 0xFF000000 | times(p[i], 0.35f);
        hits.clear();
        listY1 = 0;
        hit(0, 0, 96, H, K_PAGE, HOME, 0);
        window(96, 0, 318, H, false);
        text(110, 12, "Look up", TEAL);
        text(261, 12, "Tools", TEAL);
        for (int y = 10; y < 318; y++) dot(251, y, 0x5A6EAA);
        String[] l = { "Items", "Key Items", "Materia", "World map", "Missables", "Records", battle ? "Cancel" : "Menu" };
        int[] lp = { ITEMS, KEYS, MATERIA, WORLD, MISSABLE, RECORDS, -1 };
        if (battle && s.optInt("swap") == 1) {                  // Swap members in battle (#177)
            l = java.util.Arrays.copyOf(l, 8); l[7] = "Swap member";
            lp = java.util.Arrays.copyOf(lp, 8); lp[7] = -2;
        }
        int speed = s.optInt("speed", 1), slow = s.optInt("slow");
        String[] t = { "Guide", "Save state", "Load state", "Speed", "Slow", "No battles", "Full HP/MP", "Autobattle", "Escape" };
        int[] cmd = { 0, CompanionView.CMD_SAVE, CompanionView.CMD_LOAD, CompanionView.CMD_SPEED, CompanionView.CMD_SLOW, CompanionView.CMD_BATTLES, CompanionView.CMD_BPLUS, CompanionView.CMD_AUTO, CompanionView.CMD_ESCAPE };
        boolean[] on = { false, false, false, speed > 1, slow > 0, s.optInt("noenc") == 1, s.optInt("bplus") == 1, s.optInt("auto") == 1, s.optInt("esc") == 1 };
        final int rh = 32;
        for (int i = 0; i < t.length; i++) {
            int y = 34 + i * rh;
            if (i > 0) { if (i < l.length) rule(106, 244, y - 1); rule(258, 404, y - 1); }
            if (i < l.length) {
                fit(110, y + 8, l[i], 140, i == 4 && v.missables() != null ? GOLD : WHITE);
                if (lp[i] == -2) hit(98, y, 152, rh, K_CMD, CompanionView.CMD_MEMBER, 1);   // and back to the commands
                else if (lp[i] >= 0) hit(98, y, 152, rh, K_PAGE, lp[i], 0); else hit(98, y, 152, rh, K_MENU, 0, 0);
            }
            if (i == 0 && !v.guideButton()) continue;
            int ty = v.guideButton() ? y : y - rh;   // no Guide: the other tools move up
            text(261, ty + 8, t[i], WHITE);
            if (i > 2) right(404, ty + 8, i == 3 ? (on[3] ? s.optString("speedx", "1") : "1") + "x" : i == 4 && on[4] ? slow + "%" : on[i] ? "On" : "Off", on[i] ? GOLD : SOFT);
            if (i == 0) hit(253, ty, 159, rh, K_GUIDE, 0, 0); else hit(253, ty, 159, rh, K_CMD, cmd[i], 0);
        }
        right(404, 337, "Close", WHITE);
        hit(300, 322, 114, 38, K_PAGE, HOME, 0);
        text(110, 337, "Leave the game", WHITE);   // asks first
        hit(98, 325, 152, 35, K_LEAVE, 0, 0);
    }

    // ---- battle -------------------------------------------------------------------------------

    private static final int AREA_X = 104, AREA_Y = 38, AREA_W = W - 104, AREA_H = 232;

    private JSONObject enemyAt(int actor) {
        JSONArray en = s.optJSONArray("enemies");
        for (int i = 0; en != null && i < en.length(); i++) { JSONObject e = en.optJSONObject(i); if (e != null && e.optInt("slot") + 3 == actor) return e; }
        return null;
    }

    private void battle() {
        JSONObject b = v.battleMenuOn() ? s.optJSONObject("bm") : null;
        if (b == null) { enemiesFull(); return; }
        int st = b.optInt("st", -1), w = b.optInt("who", -1);
        boolean turn = st >= 0 && w >= 0 && partyAt(w) != null;
        boolean known = st <= 7 || st == 0x18;
        battleShown = known;                               // the reels and the like stay on the top screen, the game's own windows with them
        if (turn) who = w;
        JSONObject me = partyAt(who);
        String help = !turn ? "" : !known ? "Choose on the top screen" : st == 0 ? (picked.isEmpty() ? "Choose a target" : picked + ": choose a target") : b.optString("help");
        window(0, 0, 309, 36, false);
        fitCentre(154, mid(0, 36), help, 290, WHITE);
        corner(36);
        if (turn && (st < 1 || st > 3)) button(351, 0, 63, 36, "Back", CompanionView.BM_BACK, 0);
        // whose turn (beside a list, down to its end)
        window(0, AREA_Y, 102, turn && (st >= 4 && st <= 7 || st == 0x18) ? H - AREA_Y : AREA_H, !turn);
        if (me != null) {
            int id = me.optInt("id"), lim = b.optJSONArray("lim") == null ? 0 : b.optJSONArray("lim").optInt(who);
            boolean full = (b.optInt("ready") & 1 << who) != 0;
            // face to gauge, 198 dots, in the middle of the window's height
            int m = AREA_Y + (AREA_H - 198) / 2;
            if (id >= 0 && id < art.face.length && art.face[id] != null) put(art.face[id], 9, m, turn ? 1 : 0.5f);
            fitCentre(51, m + 106, me.optString("name"), 92, turn ? WHITE : SOFT);
            text(9, m + 136, "MP", TEAL);
            right(93, m + 136, String.valueOf(me.optInt("mp")), turn ? WHITE : SOFT);
            fitCentre(51, m + 166, "Limit", 92, TEAL);
            float t = SystemClock.uptimeMillis() % 2400 / 2400f;
            for (int x = 0; x < 84; x++) {
                int c = full ? rainbow(x / 84f + t) : x < 84 * lim / 255 ? 0xF07FB0 : 0x141424;
                for (int y = 0; y < 6; y++) dot(9 + x, m + 190 + y, times(c, 1 - y * 0.12f));
            }
        }
        if (enemy >= 0) {
            JSONObject e = enemyAt(enemy + 3);
            if (e != null && (st < 0 || st >= 1 && st <= 3)) { detail(e); foes(); return; }
            enemy = -1;
        }
        if (!turn) { commands(b, st, false); foes(); return; }
        try { CompanionView.nativeBattleMenuLayout(perRow(b, st)); } catch (UnsatisfiedLinkError ignored) { }
        switch (st) {
        case 1: case 2: case 3: commands(b, st, true); foes(); break;
        case 0: targets(b); foes(); break;
        case 4: case 5: case 6: case 7: case 0x18: choices(b, st); break;
        default: window(AREA_X, AREA_Y, AREA_W, AREA_H, true); foes(); break;
        }
    }

    private static int perRow(JSONObject b, int st) {
        JSONObject l = b.optJSONObject("list");
        // Item, E.Skill and Summon have long names ("Phoenix Down" had to be in the small letters): one a row
        return st == 0x18 ? l == null ? 1 : Math.max(1, Math.min(2, l.optInt("cols", 1))) : st == 6 ? 2 : 1;
    }

    private JSONObject lastCmds;                          // kept between turns, greyed

    /** The game's command window: a column of four; Change is the D-pad's left of it, Defend its right. More
     *  commands (Steal, Sense...) are the game's further columns: then the two stand below them. */
    private void commands(JSONObject b, int st, boolean on) {
        if (b.optJSONArray("cmds") != null) lastCmds = b; else if (lastCmds != null) b = lastCmds;
        JSONArray a = b.optJSONArray("cmds"), cc = b.optJSONArray("cc");
        JSONObject[][] g = new JSONObject[4][4];
        int cols = 1 + (Math.max(0, b.optInt("xmax")) + 3) / 4;
        for (int i = 0; a != null && i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null || o.optInt("c") > 3 || o.optInt("r") > 3) continue;
            g[o.optInt("c")][o.optInt("r")] = o;
            cols = Math.max(cols, o.optInt("c") + 1);
        }
        cols = Math.min(4, cols);
        int c0 = cc == null ? 0 : cc.optInt(0), c1 = cc == null ? 0 : cc.optInt(1);
        boolean one = cols == 1;
        int x0 = one ? 178 : AREA_X, w = one ? 160 : AREA_W, h = one ? AREA_H : 184, rh = one ? 56 : 44, cw = (w - 10) / cols;
        window(x0, AREA_Y, w, h, !on);
        int top = AREA_Y + (h - 4 * rh) / 2;
        if (a != null && a.length() > 0) for (int r = 1; r < 4; r++) rule(x0 + 8, x0 + w - 8, top + r * rh);
        for (int i = 0; i < cols; i++) for (int r = 0; r < 4; r++) {
            JSONObject o = g[i][r];
            if (o == null) continue;
            int x = x0 + 5 + i * cw, y = top + r * rh;
            boolean cur = on && st == 1 && c0 == i && c1 == r;
            String n = o.optString("n");
            if (cur) { picked = n; pickedElem = 0; }
            if (cur && cols > 2) box(x + 1, y + 2, cw - 2, rh - 3, LIT);
            if (o.optInt("id") == 0x14 && on) {              // Limit, in the game's changing colours
                float t = SystemClock.uptimeMillis() % 1600 / 1600f;
                int X = x + (cw - wide(n)) / 2;
                if (cur && cols <= 2) cell(x, y, cw, rh, n, WHITE, true);      // the hand; the letters go over it
                for (int k = 0; k < n.length(); k++) X = text(X, mid(y, rh), n.substring(k, k + 1), rainbow(k / 6f - t));
            } else cell(x, y, cw, rh, n, on ? WHITE : GREY, cur && cols <= 2);
            if (on) hit(x, y, cw, rh, CompanionView.BM_CMD, i, r);
        }
        int[][] side = one ? new int[][] { { 104, AREA_Y, 72, AREA_H }, { 340, AREA_Y, 74, AREA_H } } : new int[][] { { AREA_X, 224, 154, 46 }, { AREA_X + 156, 224, 154, 46 } };
        for (int i = 0; i < 2; i++) {
            int[] q = side[i];
            window(q[0], q[1], q[2], q[3], !on);
            if (on && st == 2 + i) box(q[0] + 4, q[1] + 4, q[2] - 8, q[3] - 8, LIT);
            // the word and its arrow, 43 dots, in the middle; in the low windows the arrow is at the side
            int block = q[1] + (q[3] - 43) / 2;
            fitCentre(q[0] + q[2] / 2, one ? block : mid(q[1], q[3]), i == 0 ? "Change" : "Defend", q[2] - 6, on ? WHITE : GREY);
            int mx = one ? q[0] + q[2] / 2 : i == 0 ? q[0] + 16 : q[0] + q[2] - 17, my = one ? block + 35 : q[1] + q[3] / 2, d = i == 0 ? -1 : 1;
            for (int k = 0; k < 8; k++) for (int r = -k; r <= k; r++) dot(mx + d * (4 - k), my + r, on ? 0xD2D8EC : GREY);
            if (on) hit(q[0], q[1], q[2], q[3], i == 0 ? CompanionView.BM_CHANGE : CompanionView.BM_DEFEND, 0, 0);
        }
    }

    /** Along the bottom: each enemy, and the one thing worth knowing. Touch it for the rest. */
    private void foes() {
        JSONArray en = s.optJSONArray("enemies");
        List<JSONObject> l = new ArrayList<>();
        for (int i = 0; en != null && i < en.length(); i++) { JSONObject e = en.optJSONObject(i); if (e != null && e.optInt("hp") > 0) l.add(e); }
        Map<Integer, String> names = BattleHud.enemyLabels(en);
        boolean few = l.size() <= 3;
        for (int i = 0; i < (few ? 3 : 6); i++) {
            int x = i % 3 * 138, y = few ? 272 : 272 + i / 3 * 44, h = few ? 88 : 44;
            window(x, y, 138, h, false);
            if (i >= l.size()) continue;
            JSONObject e = l.get(i);
            String[] f = fact(e);
            int c = f != null && f[0].equals("Weak to") ? YELLOW : WHITE;
            // its lines as one block in the middle of the box
            int cx = x + 69, ty = f == null ? mid(y, h) : few ? y + (h - 60) / 2 : y + 7;
            fitCentre(cx, ty, names.get(e.optInt("slot")), 124, WHITE);
            if (f != null && few) { fitCentre(cx, ty + 22, f[0], 124, TEAL); fitCentre(cx, ty + 44, f[1], 124, c); }
            else if (f != null) {
                String l1 = f[0] + " " + f[1];
                fitSmall(cx - Math.min(124, art.small.width(l1)) / 2, y + 28, l1, 124, c == YELLOW ? YELLOW : 0x9CDCE4);
            }
            hit(x, y, 138, h, K_ENEMY, e.optInt("slot"), 0);
        }
    }
    private static String join(JSONArray a) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; a != null && i < a.length(); i++) b.append(i > 0 ? ", " : "").append(a.optString(i));
        return b.toString();
    }
    private static String[] fact(JSONObject e) {
        String[][] k = { { "weak", "Weak to" }, { "steal", "Steal" }, { "absorb", "Absorbs" }, { "drop", "Drops" } };
        for (String[] q : k) {
            JSONArray a = e.optJSONArray(q[0]);
            if (a != null && a.length() > 0) return new String[] { q[1], q[0].equals("weak") ? join(a) : a.optString(0) };
        }
        return null;
    }

    private static final String[][] FACTS = { { "weak", "Weak to" }, { "absorb", "Absorbs" }, { "void", "Immune to" }, { "half", "Halves" }, { "steal", "Steal" },
        { "drop", "Drops" }, { "immune", "Can't get" }, { "status", "Now" } };

    private int facts(JSONObject e, int x, int y, int w, boolean draw) {
        int in = 0;
        for (String[] q : FACTS) in = Math.max(in, wide(q[1]) + 10);
        for (String[] q : FACTS) {
            String t = join(e.optJSONArray(q[0]));
            if (t.isEmpty()) continue;
            if (draw) text(x, y, q[1], TEAL);
            for (String l : wrap(t, w - in)) { if (draw) text(x + in, y, l, q[0].equals("weak") ? YELLOW : WHITE); y += 20; }
            y += 4;
        }
        if (!e.optString("morph").isEmpty()) { if (draw) { text(x, y, "Morph", TEAL); text(x + in, y, e.optString("morph"), WHITE); } y += 24; }
        return y;
    }

    /** One enemy, in the commands' place. */
    private void detail(JSONObject e) {
        window(AREA_X, AREA_Y, AREA_W, AREA_H, false);
        fit(AREA_X + 12, 49, BattleHud.enemyLabels(s.optJSONArray("enemies")).get(e.optInt("slot")), 170, WHITE);
        right(W - 72, 49, "Lv " + e.optInt("lv"), SOFT);
        int h = facts(e, 0, 0, AREA_W - 26, false), y = scroller(100 + e.optInt("slot"), 78, AREA_Y + AREA_H - 5, h);
        clip(AREA_X, 78, AREA_W, listY1 - 78);
        facts(e, AREA_X + 12, y, AREA_W - 26, true);
        unclip();
        button(351, 38, 63, 34, "Close", K_ENEMY, -1);
    }

    /** The game's own battle menu above (Settings): here what Sense would tell of everyone. */
    private void enemiesFull() {
        window(0, 0, W, H, false);
        window(0, 0, wide("Enemies") + 20, 36, false);
        text(10, 12, "Enemies", WHITE);
        corner(36);
        JSONArray en = s.optJSONArray("enemies");
        Map<Integer, String> names = BattleHud.enemyLabels(en);
        int h = 0;
        for (int i = 0; en != null && i < en.length(); i++) { JSONObject e = en.optJSONObject(i); if (e != null) h = facts(e, 0, h + 24, 376, false) + 10; }
        int y = scroller(99, 42, H - 5, h);
        clip(0, 42, W, listY1 - 42);
        for (int i = 0; en != null && i < en.length(); i++) {
            JSONObject e = en.optJSONObject(i);
            if (e == null) continue;
            fit(12, y, names.get(e.optInt("slot")), 220, GOLD);
            right(398, y, e.optInt("hp") + "/" + e.optInt("mhp"), WHITE);
            y = facts(e, 24, y + 24, 376, true) + 10;
        }
        unclip();
    }

    /** Magic (two a row), Summon, Item, E.Skill, Limit: the entries there are. */
    private void choices(JSONObject b, int st) {
        window(AREA_X, AREA_Y, AREA_W, H - AREA_Y, false);
        JSONObject l = b.optJSONObject("list");
        JSONArray it = l == null ? null : l.optJSONArray("items");
        if (it == null) return;
        int cols = Math.max(1, l.optInt("cols", 1)), cur = (l.optInt("top") + l.optInt("row")) * cols + l.optInt("col"), per = perRow(b, st);
        List<Integer> sh = new ArrayList<>();
        for (int i = 0; i < it.length(); i++) if (it.optJSONObject(i) != null && !it.optJSONObject(i).optString("n").isEmpty()) sh.add(i);
        int rh = st == 0x18 ? 52 : 38, cw = (AREA_W - 16) / per, y0 = AREA_Y + 5, y1 = H - 5, rows = (sh.size() + per - 1) / per, at = sh.indexOf(cur);
        if (at >= 0) { picked = it.optJSONObject(cur).optString("n"); pickedElem = it.optJSONObject(cur).optInt("e"); }
        int y = scroller(200 + st, y0, y1, rows * rh);
        if (at >= 0 && cur != cursorSeen && pressed == null) {                    // the game's cursor stays in view
            cursorSeen = cur;
            int cy = at / per * rh;
            if (cy < scroll) scroll = cy;
            if (cy + rh > scroll + y1 - y0) scroll = cy + rh - (y1 - y0);
            y = y0 - Math.round(Math.max(0, Math.min(scrollMax, scroll)));
        }
        if (sh.isEmpty()) centre(AREA_X + AREA_W / 2, 180, "Nothing here", GREY);
        clip(AREA_X, y0, AREA_W, y1 - y0);
        for (int k = 0; k < sh.size(); k++) {
            int x = AREA_X + 5 + k % per * cw, ry = y + k / per * rh;
            if (ry + rh < y0 || ry > y1) continue;
            JSONObject o = it.optJSONObject(sh.get(k));
            boolean grey = o.optInt("g") == 1;
            if (sh.get(k) == cur) box(x + 1, ry + 1, cw - 2, rh - 3, LIT);
            String c = o.optString("c");
            int rw = c.isEmpty() ? 0 : wide(c) + 8, ty = ry + (rh - 16) / 2;
            int nc = grey ? GREY : st == 0x18 ? rainbow(k / 6f + SystemClock.uptimeMillis() % 2400 / 2400f) : WHITE;
            // in the middle of the cell; beside a number, of what the number leaves where the cell is narrow
            int side = per == 1 ? 2 * rw : rw;
            fitCentre(x + (per == 1 ? cw : cw - rw) / 2, ty, o.optString("n"), cw - 16 - side, nc);
            if (rw > 0) right(x + cw - 8, ty, c, grey ? GREY : st == 5 ? SOFT : TEAL);
            rule(x + 4, x + cw - 4, ry + rh - 1);
            if (ry > y0 - rh / 2 && ry + rh < y1 + rh / 2) hit(x, ry, cw, rh, CompanionView.BM_LIST, sh.get(k), st);
        }
        unclip();
    }

    /** Who: the enemies at the left, the party at the right, as the fight above stands. */
    private void targets(JSONObject b) {
        window(AREA_X, AREA_Y, AREA_W, AREA_H, false);
        JSONObject t = b.optJSONObject("tgt");
        if (t == null) return;
        int cur = t.optInt("cur", -1), mask = t.optInt("mask"), mode = t.optInt("mode"), y0 = AREA_Y + 5;
        if ((t.optInt("flags") & 8) != 0) {
            boolean foes = (mode & 3) != 0 ? (mode & 2) != 0 : cur >= 4;
            if ((mode & 4) != 0) box(AREA_X + 5, y0, AREA_W - 10, 36, LIT);
            centre(AREA_X + AREA_W / 2, mid(y0, 36), foes ? "All enemies" : "All allies", WHITE);
            rule(AREA_X + 8, W - 8, y0 + 38);
            hit(AREA_X, y0, AREA_W, 38, CompanionView.BM_ALL, 0, 0);
            y0 += 40;
        }
        List<Integer> foe = new ArrayList<>(), own = new ArrayList<>();
        for (int a = 4; a < 10; a++) if ((mask & 1 << a) != 0 && enemyAt(a) != null) foe.add(a);
        for (int a = 0; a < 3; a++) if ((mask & 1 << a) != 0 && partyAt(a) != null) own.add(a);
        Map<Integer, String> names = BattleHud.enemyLabels(s.optJSONArray("enemies"));
        boolean both = !foe.isEmpty() && !own.isEmpty();
        for (int side = 0; side < 2; side++) {
            List<Integer> l = side == 0 ? foe : own;
            if (l.isEmpty()) continue;
            int x = side == 1 && both ? AREA_X + 168 : AREA_X + 5, w = !both ? AREA_W - 10 : side == 0 ? 162 : 137, rh = Math.min(62, (AREA_Y + AREA_H - 5 - y0) / l.size());
            for (int i = 0; i < l.size(); i++) {
                int a = l.get(i), y = y0 + i * rh;
                JSONObject o = side == 0 ? enemyAt(a) : partyAt(a);
                boolean lit = (mode & 4) == 0 && a == cur || BattleHud.reaches(mode, side == 0);
                if (lit) box(x, y + 1, w, rh - 3, LIT);
                String fx = side == 0 ? CompanionView.elementEffect(o, pickedElem) : null;
                boolean hand = lit && a == cur;
                if (side == 1) {
                    String n = String.valueOf(o.optInt("hp"));
                    int hc = hp((double) o.optInt("hp") / Math.max(1, o.optInt("mhp")));
                    if (rh >= 48) {                            // the name over the HP, both in the middle
                        cell(x, y + (rh - 40) / 2, w, 18, o.optString("name"), WHITE, hand);
                        centre(x + w / 2, y + (rh - 40) / 2 + 23, n, hc);
                    } else {
                        if (hand) put(art.handSmall, x + 2, y + (rh - art.handSmall.h) / 2 + 1, 1);
                        fit(x + 26, mid(y, rh), o.optString("name"), w - 36 - wide(n), WHITE);
                        right(x + w - 6, mid(y, rh), n, hc);
                    }
                } else if (fx != null && rh >= 34) {
                    String el = fx.startsWith("Weak") ? "Weak" : fx;
                    cell(x, y + (rh - 30) / 2, w, 16, names.get(o.optInt("slot")), WHITE, hand);
                    write(art.small, x + (w - art.small.width(el)) / 2, y + (rh - 30) / 2 + 21, el, fx.startsWith("Weak") ? YELLOW : 0x9CDCE4, false);
                } else cell(x, y, w, rh, names.get(o.optInt("slot")), WHITE, hand);
                if (i > 0) rule(x + 3, x + w - 3, y - 1);
                hit(x, y, w, rh, CompanionView.BM_TARGET, a, 0);
            }
        }
        if (both) for (int y = y0 + 3; y < AREA_Y + AREA_H - 6; y++) dot(AREA_X + 167, y, 0x34488C);
    }

    // ---- touch --------------------------------------------------------------------------------

    boolean touch(MotionEvent e) {
        float x = (e.getX() - left) / scale, y = (e.getY() - top) / scaleY;
        switch (e.getActionMasked()) {
        case MotionEvent.ACTION_DOWN:
            pressed = null;
            moved = false;
            downY = y;
            scrollStart = scroll;
            for (Hit h : hits) if (h.in(x, y)) pressed = h;
            break;
        case MotionEvent.ACTION_MOVE:
            if (listY1 > 0 && downY >= listY0 && downY < listY1 && scrollMax > 0) {
                if (Math.abs(y - downY) > 6) moved = true;
                if (moved) scroll = Math.max(0, Math.min(scrollMax, scrollStart - (y - downY)));
            }
            break;
        case MotionEvent.ACTION_UP: {
            Hit h = pressed;
            pressed = null;
            if (h != null && !moved && h.in(x, y)) { v.tapFeel(); act(h); }
            break;
        }
        case MotionEvent.ACTION_CANCEL:
            pressed = null;
            break;
        default:
            break;
        }
        v.invalidate();
        return true;
    }

    private void act(Hit h) {
        switch (h.kind) {
        case K_PAGE: page = h.a; break;
        case K_MEMBER: if (partyAt(h.a) != null) { if (member != h.a) slot = -1; member = h.a; page = MATERIA; } break;
        case K_SLOT: slot = h.a; break;
        case K_GUIDE: v.guideTap(); break;
        case K_CMD: v.command(h.a); if (h.b == 1) page = HOME; break;
        case K_MENU: page = HOME; v.menuTap(); break;
        case K_WORLD: v.worldToggle(); break;
        case K_PICK: CompanionView.nativeCommand(h.a); break;
        case K_LEAVE: page = HOME; v.leaveTap(); break;
        case K_ENEMY: enemy = enemy == h.a ? -1 : h.a; break;
        default: enemy = -1; CompanionView.nativeBattleMenu(h.kind, h.a, h.b); break;
        }
    }
}
