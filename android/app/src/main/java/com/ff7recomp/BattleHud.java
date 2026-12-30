package com.ff7recomp;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.Map;

/**
 * The battle's HP on the top screen while the touch battle menu is on the bottom screen (and
 * the game's own windows are left off the top screen there): the enemies' names and HP bars in
 * the top-left corner, the party's names, HP and ATB in the bottom-right corner, drawn straight
 * over the battle with no windows. The enemy (or party member) the game's hand is on while a
 * target is chosen is drawn gold. The state comes from the companion snapshot
 * (src/ffnx_port/companion.cpp, battle_menu.cpp). Not touchable; the game keeps all input.
 */
final class BattleHud extends View {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private volatile GameFont font;
    private JSONObject state = new JSONObject();
    private boolean shown, modFontAsked;
    /** Settings > Display > Enemy HP over the game (FF8Recomp #40): the enemies' part without the touch battle menu too, with their HP. */
    private final boolean enemiesAlways;
    private final java.util.function.BooleanSupplier touchShown;   // the on-screen controls' L1 and L2 are in that corner
    private boolean enemiesOnly;                                   // drawn for that setting alone: the game's own windows have the party

    private static final int WHITE = 0xFFFFFFFF, GOLD = 0xFFFFD24A, LOW = 0xFFFF9A6A;

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            boolean battle = false;
            try {
                state = new JSONObject(CompanionView.snapshot());
                battle = "battle".equals(state.optString("mode"));
                if (!modFontAsked && state.optInt("ready") == 1) {
                    // a language mod's font, once the game (and so its mods) runs (#129)
                    modFontAsked = true;
                    final Context app = getContext().getApplicationContext();
                    new Thread(() -> {
                        GameFont f = GameFont.fromMods(new java.io.File(Storage.root(app), "game"));
                        if (f != null) { font = f; postInvalidate(); }
                    }, "hud-mod-font").start();
                }
            } catch (Exception e) { state = new JSONObject(); }
            boolean menu = CompanionView.battleMenuActive();
            boolean on = battle && (menu || enemiesAlways);
            enemiesOnly = !menu;
            if (on || shown) invalidate();
            shown = on;
            handler.postDelayed(this, battle ? 66 : 400);
        }
    };

    BattleHud(Context c, boolean enemiesAlways, java.util.function.BooleanSupplier touchShown) {
        super(c);
        this.enemiesAlways = enemiesAlways;
        this.touchShown = touchShown;
        setFocusable(false);
        setClickable(false);
        setWillNotDraw(false);
        text.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        final Context app = c.getApplicationContext();
        new Thread(() -> {
            GameFont gf = GameFont.load(new java.io.File(Storage.root(app), "game"));
            if (font == null) font = gf;           // unless a mod's came first (#129)
            postInvalidate();
        }, "hud-font").start();
    }

    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); handler.post(poll); }
    @Override protected void onDetachedFromWindow() { handler.removeCallbacks(poll); super.onDetachedFromWindow(); }

    /** Whether the targeting mode takes in that whole side: 4 says a whole side, 1 (party) or 2 (enemies) which;
     *  without the 4 they only say where the one target may be (Braver reads 2). */
    static boolean reaches(int mode, boolean foes) { return (mode & 4) != 0 && ((mode & 3) == 0 || (mode & (foes ? 2 : 1)) != 0); }

    /** Each enemy's name as the HUD and the target list show it: "Grunt A", "Grunt B" for twins. */
    static Map<Integer, String> enemyLabels(JSONArray en) {
        Map<Integer, String> out = new HashMap<>();
        Map<String, Integer> count = new HashMap<>(), seen = new HashMap<>();
        for (int i = 0; en != null && i < en.length(); i++) {
            JSONObject e = en.optJSONObject(i);
            if (e != null) count.merge(name(e), 1, Integer::sum);
        }
        for (int i = 0; en != null && i < en.length(); i++) {
            JSONObject e = en.optJSONObject(i);
            if (e == null) continue;
            String n = name(e);
            int k = seen.merge(n, 1, Integer::sum) - 1;
            out.put(e.optInt("slot"), count.get(n) > 1 ? n + " " + (char) ('A' + Math.min(25, k)) : n);
        }
        return out;
    }

    private static String name(JSONObject e) {
        String n = e.optString("name");
        return n.isEmpty() ? "Enemy " + e.optInt("slot") : n;
    }

    @Override
    protected void onDraw(Canvas c) {
        if (!shown) return;
        final float s = getHeight() / 1080f, W = getWidth(), H = getHeight();
        JSONObject bm = state.optJSONObject("bm");
        JSONObject tgt = bm != null && bm.optInt("st", -1) == 0 ? bm.optJSONObject("tgt") : null;
        int hand = tgt != null ? tgt.optInt("cur", -1) : -1;          // 0-2 party, 4-9 enemies
        int mode = tgt != null ? tgt.optInt("mode") : 0;               // see reaches()
        boolean allFoes = reaches(mode, true), allParty = reaches(mode, false);

        // the enemies, top left: a name and an HP bar each (two columns past three)
        JSONArray en = state.optJSONArray("enemies");
        Map<Integer, String> labels = enemyLabels(en);
        int alive = 0;
        for (int i = 0; en != null && i < en.length(); i++) {
            JSONObject e = en.optJSONObject(i);
            if (e != null && e.optInt("hp") > 0) alive++;
        }
        float colW = 330 * s, gapX = 34 * s, rowH = 64 * s, x0 = 28 * s, y0 = 58 * s;   // below the FPS counter
        final boolean beside = enemiesOnly && touchShown.getAsBoolean();     // one column, right of L1 and Select
        if (beside) { x0 = 452 * s; y0 = 14 * s; }
        int k = 0;
        for (int i = 0; en != null && i < en.length(); i++) {
            JSONObject e = en.optJSONObject(i);
            if (e == null || e.optInt("hp") <= 0) continue;
            int col = alive > 3 && !beside ? k % 2 : 0, row = alive > 3 && !beside ? k / 2 : k;
            float x = x0 + col * (colW + gapX), y = y0 + row * rowH;
            boolean lit = tgt != null && (allFoes || hand == e.optInt("slot") + 3);
            String nm = labels.get(e.optInt("slot"));
            double f = (double) e.optInt("hp") / Math.max(1, e.optInt("mhp"));
            if (enemiesOnly) {                                               // the HP itself beside the name
                String hp = String.valueOf(e.optInt("hp"));
                float hw = Math.min(colW * 0.42f, measure(hp, 30 * s));
                label(c, nm, x, y + 30 * s, 32 * s, colW - hw - 12 * s, WHITE, Paint.Align.LEFT);
                label(c, hp, x + colW, y + 30 * s, 30 * s, colW * 0.42f, f <= 0.25 ? LOW : WHITE, Paint.Align.RIGHT);
            } else label(c, (lit ? "▸ " : "") + nm, x, y + 30 * s, 32 * s, colW, lit ? GOLD : WHITE, Paint.Align.LEFT);
            bar(c, x, y + 42 * s, colW, 7 * s, f, hpColor(f), s);
            k++;
        }

        if (enemiesOnly) return;

        // the party, bottom right: name and HP, an HP bar, a thin ATB line
        JSONArray party = state.optJSONArray("party");
        int np = party == null ? 0 : party.length();
        float pw = 340 * s, prow = 76 * s, px = W - 28 * s - pw, py = H - 22 * s - np * prow;
        for (int i = 0; i < np; i++) {
            JSONObject m = party.optJSONObject(i);
            if (m == null) continue;
            float y = py + i * prow;
            int hp = m.optInt("hp"), mhp = Math.max(1, m.optInt("mhp"));
            double f = (double) hp / mhp;
            boolean lit = tgt != null && (allParty || hand == i);
            label(c, (lit ? "▸ " : "") + m.optString("name"), px, y + 32 * s, 32 * s, pw * 0.62f, lit ? GOLD : WHITE, Paint.Align.LEFT);
            label(c, String.valueOf(hp), px + pw, y + 32 * s, 32 * s, pw * 0.38f, f <= 0.25 ? LOW : WHITE, Paint.Align.RIGHT);
            bar(c, px, y + 44 * s, pw, 7 * s, f, hpColor(f), s);
            int atb = m.optInt("atb", -1);
            if (atb >= 0) bar(c, px, y + 55 * s, pw, 3.5f * s, atb / 65535.0, 0xFFF0E070, s);
        }
    }

    private static int hpColor(double f) { return f > 0.5 ? 0xFF7AD07A : f > 0.25 ? 0xFFE0B040 : 0xFFE05050; }

    /** A bar on a faint dark track, so the missing part shows over any background. */
    private void bar(Canvas c, float x, float y, float w, float h, double frac, int color, float s) {
        frac = Math.max(0, Math.min(1, frac));
        fill.setColor(0x8C000000);
        r.set(x - 1.5f * s, y - 1.5f * s, x + w + 1.5f * s, y + h + 1.5f * s);
        c.drawRoundRect(r, h, h, fill);
        if (frac <= 0) return;
        fill.setColor(color);
        r.set(x, y, x + (float) (w * frac), y + h);
        c.drawRoundRect(r, h / 2, h / 2, fill);
    }

    /** Text with a dark outline (readable over the battle), shrunk to fit maxW. */
    private void label(Canvas c, String str, float x, float y, float size, float maxW, int color, Paint.Align a) {
        float w = measure(str, size);
        if (w > maxW) size = Math.max(size * 0.7f, size * maxW / w);
        float o = Math.max(1.5f, size / 14f);
        for (int dx = -1; dx <= 1; dx++)
            for (int dy = -1; dy <= 1; dy++)
                if (dx != 0 || dy != 0) draw(c, str, x + dx * o, y + dy * o, size, 0xFF000000, a);
        draw(c, str, x, y, size, color, a);
    }

    private void draw(Canvas c, String str, float x, float y, float size, int color, Paint.Align a) {
        GameFont f = font;
        if (f != null) { f.draw(c, str, x, y, size, color, a, text); return; }
        text.setTextSize(size);
        text.setColor(color);
        text.setTextAlign(a);
        c.drawText(GameFont.plain(str), x, y, text);
    }

    private float measure(String str, float size) {
        GameFont f = font;
        if (f != null) return f.measure(str, size, text);
        text.setTextSize(size);
        return text.measureText(GameFont.plain(str));
    }
}
