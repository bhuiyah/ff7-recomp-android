package com.ff7recomp;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

/**
 * An on-screen pad over the game, for devices with one screen and no controller (GameActivity
 * decides when it shows). It feeds the same XInput-style state as a real pad:
 *
 *   D-pad (8-way, left)          face buttons (right): A = confirm (FF7's Circle),
 *   L1 / L2 (top left)            B = cancel, Y = menu, X = the fourth button
 *   R1 / R2 (top right)          SELECT / START (bottom middle)
 *
 * Multi-touch: every finger presses what is under it, and a finger can slide from one button to
 * another (the D-pad follows the finger's angle).
 *
 * Settings > On-screen controls (GitHub #28): a size, an opacity and where each of the four groups
 * sits (the D-pad, the face buttons, L2/L1/SELECT, R1/R2/START), as a layout string (layout()).
 * In edit mode (TouchLayoutActivity) a finger drags a group instead of pressing buttons.
 *
 * Optional (Settings > On-screen controls > Size and layout, "Right stick, L3 and R3", GitHub #62):
 * an analog right stick above the face buttons (a fifth group; the battle camera with FFNx's
 * analogue controls) and L3 / R3 under SELECT / START (FFNx's L3 shortcuts, e.g. L3+R1 speed).
 *
 * Any button can be hidden on its own (Settings > On-screen controls > Buttons shown, GitHub #88):
 * a hidden one is neither drawn nor pressed, and the others stay where they are.
 *
 * Optional (GitHub #95): an analog left stick above the D-pad (a sixth group; 360-degree walking
 * with Settings > Controller > Analog stick), and floating sticks: a stick's ring jumps to where a
 * finger lands anywhere in its area (drawn in edit mode, each area's size set on its own), and
 * goes back home when the finger lifts. Buttons inside an area still win.
 *
 * GitHub #98: each button, the D-pad and each stick can also be moved and sized on its own (the
 * layout's "I:" part), the editor can snap to a grid, the pad can fade out after a while without
 * a touch (setAutoHide), and presses vibrate as Settings > On-screen controls says (Haptics).
 *
 * BOOST (under START, GitHub #159, as FF9Recomp's): opens a row of the game boosters, speed, slow
 * motion, no random battles and Battle+, each showing what it is now; a tap switches it (the
 * panels' commands, src/ffnx_port/companion.cpp) and BOOST again closes the row. It is not a button
 * of the game's pad. Not in Split: the panels beside the pad have the same switches.
 */
final class TouchControls extends View {
    interface Listener { void pad(int buttons, int lt, int rt, int lx, int ly, int rx, int ry); }

    private static final int UP = 0x0001, DOWN = 0x0002, LEFT = 0x0004, RIGHT = 0x0008;
    private static final int START = 0x0010, SELECT = 0x0020, L1 = 0x0100, R1 = 0x0200;
    private static final int CIRCLE = 0x2000, CROSS = 0x1000, SQUARE = 0x4000, TRIANGLE = 0x8000;
    private static final int L3 = 0x0040, R3 = 0x0080;
    private static final int L2 = 1 << 20, R2 = 1 << 21;    // triggers: sent as analog values
    private static final int BOOST = 1 << 22;               // the boosters' row (#159), not a pad button

    private static final class Btn {
        final int bit; final String label, hint; final boolean round;
        final RectF r = new RectF();
        boolean hidden;   // Buttons shown (#88)
        Btn(int bit, String label, String hint, boolean round) { this.bit = bit; this.label = label; this.hint = hint; this.round = round; }
    }

    // face buttons laid out as an Android pad: A bottom, B right, X left, Y top
    private final Btn a = new Btn(CIRCLE, "A", "OK", true), b = new Btn(CROSS, "B", "Back", true),
            x = new Btn(SQUARE, "X", "", true), y = new Btn(TRIANGLE, "Y", "Menu", true),
            l1 = new Btn(L1, "L1", "", false), l2 = new Btn(L2, "L2", "", false),
            r1 = new Btn(R1, "R1", "", false), r2 = new Btn(R2, "R2", "", false),
            select = new Btn(SELECT, "SELECT", "", false), start = new Btn(START, "START", "", false),
            l3 = new Btn(L3, "L3", "", false), r3 = new Btn(R3, "R3", "", false),
            boost = new Btn(BOOST, "BOOST", "", false);
    private final Btn[] base = { a, b, x, y, l1, l2, r1, r2, select, start, boost },
            withExtra = { a, b, x, y, l1, l2, r1, r2, select, start, l3, r3, boost };
    private Btn[] buttons = base;

    // the boosters' row (#159): the panels' commands and what each shows (boostValue)
    private static final String[] BOOST_NAMES = { "Speed", "Slow motion", "No battles", "Battle+", "Auto battle", "Auto escape", "Swap member" };
    private static final int[] BOOST_CMDS = { Hotkeys.SPEED, Hotkeys.SLOW, Hotkeys.BATTLES, Hotkeys.BPLUS, Hotkeys.AUTO, Hotkeys.ESCAPE, Hotkeys.MEMBER };
    private RectF[] boostRects = { new RectF(), new RectF(), new RectF(), new RectF(), new RectF(), new RectF() };
    private boolean boostOpen;
    private final Runnable boostRefresh = new Runnable() {
        @Override public void run() {
            if (!isShown()) boostOpen = false;     // a controller took over, or the app went away
            if (!boostOpen) return;
            invalidate();
            postDelayed(this, 500);
        }
    };

    private void setBoostOpen(boolean on) {
        boostOpen = on;
        removeCallbacks(boostRefresh);
        if (on) post(boostRefresh);
        invalidate();
    }

    /** Not on the screen: hidden (#88), or BOOST in Split. */
    private boolean gone(Btn btn) { return btn.hidden || (btn == boost && passThrough); }

    // Buttons shown (GitHub #88): what each entry of the list is called in the "touch_hidden"
    // setting (the hidden ones, separated by commas) and on the screen
    static final String[] NAMES = { "DPAD", "A", "B", "X", "Y", "L1", "L2", "R1", "R2", "SELECT", "START", "BOOST", "L3", "R3", "STICK" };
    static final String[] TITLES = { "D-pad", "A (OK)", "B (Back)", "X", "Y (Menu)", "L1", "L2", "R1", "R2", "SELECT", "START",
            "BOOST (speed, battles)", "L3", "R3", "Right stick" };
    /** How many of them there are without the right stick, L3 and R3 (#62). */
    static final int NAMES_BASE = 12;
    private boolean padHidden, stickHidden;

    /** What the D-pad looks like (GitHub #147, "touch_dpad"); it is pressed the same way in each. */
    static final String[] PAD_STYLES = { "Ring", "Cross", "Four buttons" };
    private int padStyle;
    void setPadStyle(int style) { padStyle = style; invalidate(); }

    /** A, B, X, Y as PlayStation symbols (#174, FfnxOptions.prompts): only what is drawn, the same as the game's texts. */
    private static final String[] SYMBOLS = { "ABXY", "\u2715\u25CB\u25A1\u25B3", "\u25CB\u2715\u25B3\u25A1" };
    private int symbols;
    void setSymbols(int style) { symbols = style; invalidate(); }
    private String shown(Btn btn) {
        int i = btn.round ? SYMBOLS[0].indexOf(btn.label) : -1;
        return i < 0 ? btn.label : SYMBOLS[symbols].substring(i, i + 1);
    }

    static java.util.Set<String> hiddenSet(String hidden) {
        java.util.Set<String> s = new java.util.LinkedHashSet<>();
        if (hidden != null) for (String n : hidden.split(",")) if (!n.trim().isEmpty()) s.add(n.trim());
        return s;
    }

    /** Hides these buttons ("touch_hidden"). */
    void setHidden(String hidden) {
        java.util.Set<String> s = hiddenSet(hidden);
        padHidden = s.contains("DPAD");
        stickHidden = s.contains("STICK");
        for (Btn btn : withExtra) btn.hidden = s.contains(btn.label);
        if (stickHidden) rStick.release();
        if (boost.hidden) setBoostOpen(false);
        if (getWidth() > 0) { place(getWidth(), getHeight()); invalidate(); }
    }

    /** An analog stick (#62 right, #95 left): its ring, the finger that holds it and where the
     *  knob is (-1..1). Floating (#95): the ring's centre moves to where the finger lands in its
     *  area (around home) and comes home when it lifts. */
    private static final class Stick {
        final String label;
        float homeX, homeY, x, y, r;
        int pointer = -1;
        float knobX, knobY;
        float area = 1f;   // the floating area's size (#95), 1 = the default
        Stick(String label) { this.label = label; }
        void release() { pointer = -1; knobX = knobY = 0; x = homeX; y = homeY; }
    }
    private boolean extra, leftStick, floating;
    private final Stick rStick = new Stick("R"), lStick = new Stick("L");

    private final Listener listener;
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG), fill = new Paint(Paint.ANTI_ALIAS_FLAG),
            text = new Paint(Paint.ANTI_ALIAS_FLAG), small = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float padX, padY, padR, unit;
    private int state;

    // the four groups that move together
    static final int G_PAD = 0, G_FACE = 1, G_LEFT = 2, G_RIGHT = 3, G_STICK = 4, G_LSTICK = 5, GROUPS = 6;
    private float scale = 1f;
    private final float[] groupOff = new float[2 * GROUPS];   // each group's offset, as fractions of the width / height
    private boolean editing;
    private int dragGroup = -1;
    private float dragX, dragY;
    private Runnable onEdited;

    // Split layout (GameActivity.arrangeSplit): the pad lies over the panels, so a finger that
    // lands on no button goes through to them, and the panels are told where the pad's sides end.
    private boolean passThrough;
    private Runnable onPlaced;
    void setPassThrough(boolean on) { passThrough = on; if (on) setBoostOpen(false); }
    void setOnPlaced(Runnable r) { onPlaced = r; }
    private boolean narrow;
    /** Split: the panels go above the pad rather than between its sides (see place). */
    boolean narrow() { return narrow; }

    /** How far the D-pad and the left buttons reach in from the left edge. */
    float leftEdge() {
        float e = 0;
        for (int g : new int[] { G_PAD, G_LEFT, G_LSTICK }) { RectF r = bounds(g); if (r != null) e = Math.max(e, r.right); }
        return e;
    }

    /** Shows the right stick, L3 and R3 (#62). */
    void setExtra(boolean on) {
        extra = on;
        buttons = on ? withExtra : base;
        if (!on) rStick.release();
        if (getWidth() > 0) { place(getWidth(), getHeight()); invalidate(); }
    }
    boolean extra() { return extra; }

    /** Shows the left stick (#95). */
    void setLeftStick(boolean on) {
        leftStick = on;
        if (!on) lStick.release();
        if (getWidth() > 0) { place(getWidth(), getHeight()); invalidate(); }
    }
    boolean leftStick() { return leftStick; }

    /** Floating sticks (#95), and each stick's area size (1 = the default; 0.5 to 4, #99). */
    void setFloating(boolean on, float leftArea, float rightArea) {
        floating = on;
        lStick.area = Math.max(0.5f, Math.min(4f, leftArea));
        rStick.area = Math.max(0.5f, Math.min(4f, rightArea));
        lStick.release();
        rStick.release();
        invalidate();
    }
    boolean floating() { return floating; }

    /** The top of the highest group (split: the panels end above it when the screen is narrow). */
    float topEdge() {
        float t = getHeight();
        for (int g = 0; g < GROUPS; g++) { RectF r = bounds(g); if (r != null) t = Math.min(t, r.top); }
        return t;
    }

    /** How far the face and right buttons reach in from the right edge. */
    float rightEdge() {
        float l = getWidth();
        for (int g : new int[] { G_FACE, G_RIGHT, G_STICK }) { RectF r = bounds(g); if (r != null) l = Math.min(l, r.left); }
        return getWidth() - l;
    }

    /** "scale;opacity;padX,padY;faceX,faceY;leftX,leftY;rightX,rightY[;stickX,stickY]" (Settings > On-screen controls). */
    /** GitHub #66: a foldable's inner screen (nearly square) and its cover screen (long and
     *  narrow) each keep their own size and layout. The launcher setting for the window's shape:
     *  "touch_layout" for ordinary screens, "touch_layout_square" for ones narrower than 3:2. */
    static String layoutKey(Context c) {
        android.content.res.Configuration cf = c.getResources().getConfiguration();
        int lo = Math.min(cf.screenWidthDp, cf.screenHeightDp), hi = Math.max(cf.screenWidthDp, cf.screenHeightDp);
        return lo > 0 && hi * 2 < lo * 3 ? "touch_layout_square" : "touch_layout";
    }

    /** The saved layout for this window's shape; a square screen without one of its own starts
     *  from the ordinary one. */
    static String savedLayout(android.content.SharedPreferences prefs, String key) {
        String main = prefs.getString("touch_layout", "");
        return key.equals("touch_layout") ? main : prefs.getString(key, main);
    }

    void setLayout(String layout) {
        java.util.Arrays.fill(groupOff, 0f);
        items.clear();
        scale = 1f;
        float alpha = 1f;
        if (layout != null && !layout.isEmpty()) {
            try {
                String[] p = layout.split(";");
                scale = Math.max(0.5f, Math.min(2f, Float.parseFloat(p[0])));
                alpha = Math.max(0.15f, Math.min(1f, Float.parseFloat(p[1])));
                for (int g = 0; g < GROUPS && 2 + g < p.length && !p[2 + g].startsWith("I:"); g++) {
                    String[] xy = p[2 + g].split(",");
                    groupOff[2 * g] = Float.parseFloat(xy[0]);
                    groupOff[2 * g + 1] = Float.parseFloat(xy[1]);
                }
                // each button's own move and size (#98): "I:NAME=dx,dy,size|NAME=..."
                for (String part : p) {
                    if (!part.startsWith("I:")) continue;
                    for (String it : part.substring(2).split("\\|")) {
                        int eq = it.indexOf('=');
                        if (eq <= 0) continue;
                        String[] v = it.substring(eq + 1).split(",");
                        if (v.length < 3) continue;
                        items.put(it.substring(0, eq), new float[] { Float.parseFloat(v[0]), Float.parseFloat(v[1]),
                                Math.max(0.5f, Math.min(2f, Float.parseFloat(v[2]))) });
                    }
                }
            } catch (RuntimeException ignored) { }   // a damaged setting: the default layout
        }
        setAlpha(alpha);
        if (getWidth() > 0) { place(getWidth(), getHeight()); invalidate(); }
    }

    String layout() {
        StringBuilder b = new StringBuilder();
        b.append(String.format(java.util.Locale.ROOT, "%.2f;%.2f", scale, getAlpha()));
        for (int g = 0; g < GROUPS; g++) b.append(String.format(java.util.Locale.ROOT, ";%.4f,%.4f", groupOff[2 * g], groupOff[2 * g + 1]));
        StringBuilder it = new StringBuilder();
        for (java.util.Map.Entry<String, float[]> en : items.entrySet()) {
            float[] v = en.getValue();
            if (v[0] == 0 && v[1] == 0 && v[2] == 1f) continue;
            it.append(it.length() > 0 ? "|" : "").append(en.getKey())
              .append(String.format(java.util.Locale.ROOT, "=%.4f,%.4f,%.2f", v[0], v[1], v[2]));
        }
        if (it.length() > 0) b.append(";I:").append(it);
        return b.toString();
    }

    // ---- One by one (GitHub #98): every button, the D-pad and each stick can also be moved and
    // sized on its own, on top of its group's place and the overall size. Kept in the layout
    // string's "I:" part, by the names of Buttons shown (NAMES) plus "LSTICK" for the left stick.
    private final java.util.Map<String, float[]> items = new java.util.LinkedHashMap<>();   // dx, dy (fractions), size
    private boolean single;            // edit mode drags single buttons
    private String selected;           // the one last touched in that mode
    private java.util.function.BiConsumer<String, Float> onSelect;
    private int grid;                  // snap grid: cells across the screen's shorter side, 0 = off

    void setSingle(boolean on, java.util.function.BiConsumer<String, Float> selectListener) {
        single = on;
        onSelect = selectListener;
        if (!on) selected = null;
        invalidate();
    }

    /** The picked button's title, or null. */
    String selectedTitle() {
        if (selected == null) return null;
        if (selected.equals("LSTICK")) return "Left stick";
        for (int i = 0; i < NAMES.length; i++) if (NAMES[i].equals(selected)) return TITLES[i];
        return selected;
    }

    void setSelectedSize(float s) {
        if (selected == null) return;
        float[] v = items.computeIfAbsent(selected, k -> new float[] { 0, 0, 1f });
        v[2] = Math.max(0.5f, Math.min(2f, s));
        if (getWidth() > 0) { place(getWidth(), getHeight()); invalidate(); }
    }

    /** Puts the picked button back in its group's place, at the group's size. */
    void resetSelected() {
        if (selected == null) return;
        items.remove(selected);
        if (getWidth() > 0) { place(getWidth(), getHeight()); invalidate(); }
        if (onSelect != null) onSelect.accept(selected, 1f);
    }

    void setGrid(int cells) { grid = Math.max(0, cells); invalidate(); }

    private float gridStep() {
        int w = getWidth(), h = getHeight();
        return grid > 0 && w > 0 && h > 0 ? Math.min(w, h) / (float) grid : 0;
    }

    private Btn btnNamed(String name) {
        for (Btn btn : withExtra) if (btn.label.equals(name)) return btn;
        return null;
    }

    private boolean itemShown(String name) {
        if (name.equals("DPAD")) return !padHidden;
        if (name.equals("STICK")) return stick();
        if (name.equals("LSTICK")) return leftStick;
        Btn btn = btnNamed(name);
        if (btn == null || gone(btn)) return false;
        for (Btn s : buttons) if (s == btn) return true;
        return false;
    }

    /** Where a single item is on the screen; null when it is not shown. */
    private RectF itemBounds(String name) {
        if (!itemShown(name)) return null;
        if (name.equals("DPAD")) return new RectF(padX - padR, padY - padR, padX + padR, padY + padR);
        if (name.equals("STICK") || name.equals("LSTICK")) {
            Stick st = name.equals("STICK") ? rStick : lStick;
            return new RectF(st.homeX - st.r, st.homeY - st.r, st.homeX + st.r, st.homeY + st.r);
        }
        return new RectF(btnNamed(name).r);
    }

    private void moveItem(String name, float dx, float dy) {
        if (name.equals("DPAD")) { padX += dx; padY += dy; return; }
        if (name.equals("STICK") || name.equals("LSTICK")) {
            Stick st = name.equals("STICK") ? rStick : lStick;
            st.homeX += dx; st.homeY += dy;
            return;
        }
        Btn btn = btnNamed(name);
        if (btn != null) btn.r.offset(dx, dy);
    }

    /**
     * GitHub #99: what one unit of a group's or button's offset is in pixels. Offsets are
     * fractions of the window the layout was made in (Settings > On-screen controls, full
     * screen). With the side panel open the pad covers only the smaller game picture, whose
     * width shrinks more than its height; offsets taken as fractions of the picture's own width
     * and height moved buttons by different amounts across and down than their sizes (which
     * follow the shorter side) changed, so a layout made one button at a time came apart. They
     * now scale from the window by the same factor as the buttons, keeping the layout's shape.
     */
    private float offW = 1, offH = 1;
    private void offsetScale(int w, int h) {
        offW = w; offH = h;
        if (w <= 0 || h <= 0) return;
        View content = getRootView() != null ? getRootView().findViewById(android.R.id.content) : null;
        if (content == null) return;
        int rw = content.getWidth(), rh = content.getHeight();
        // GitHub #148: the window held upright (Portrait, Split) with a layout made in the editor,
        // which is always sideways: its offsets are fractions of that sideways screen, so they are
        // taken from it (long side across), by the same factor as the buttons' size. Taken from the
        // upright window they came out too short across and too long down, and the buttons overlapped.
        // Nearly square screens keep their own layout (#66) and fractions.
        if (rw > 0 && rh * 2 >= rw * 3) {
            float k = unit / (rw / 8f * scale);
            offW = rh * k;
            offH = rw * k;
            return;
        }
        if (passThrough) return;
        if (rw <= 0 || rh <= 0 || (rw >= rh) != (w >= h) || w > rw || h > rh || (w == rw && h == rh)) return;
        float k = Math.min(w, h) / (float) Math.min(rw, rh);
        offW = rw * k;
        offH = rh * k;
    }

    /** place(): each item's own move and size, after the groups, kept on the screen. */
    private void placeItems(int w, int h, boolean boostItem) {
        for (java.util.Map.Entry<String, float[]> en : items.entrySet()) {
            String name = en.getKey();
            if (name.equals(boost.label) != boostItem) continue;   // BOOST after the others (placeBoost)
            float[] v = en.getValue();
            if (name.equals("DPAD")) padR *= v[2];
            else if (name.equals("STICK") || name.equals("LSTICK")) (name.equals("STICK") ? rStick : lStick).r *= v[2];
            else {
                Btn btn = btnNamed(name);
                if (btn == null) continue;
                float cx = btn.r.centerX(), cy = btn.r.centerY(), hw = btn.r.width() / 2 * v[2], hh = btn.r.height() / 2 * v[2];
                btn.r.set(cx - hw, cy - hh, cx + hw, cy + hh);
            }
            moveItem(name, v[0] * offW, v[1] * offH);
            RectF r = itemBounds(name);
            if (r == null) continue;
            float dx = r.left < 0 ? -r.left : r.right > w ? w - r.right : 0;
            float dy = r.top < 0 ? -r.top : r.bottom > h ? h - r.bottom : 0;
            if (dx == 0 && dy == 0) continue;
            moveItem(name, dx, dy);
            if (editing) { v[0] += dx / offW; v[1] += dy / offH; }
        }
    }

    /** BOOST (#159): under START (R3). A layout saved before it existed can have something else
     *  there, or no room below: then the first free place of a few near by. START's group is where
     *  its own offset put it, without the single buttons' moves. */
    private void placeBoost(int w, int h, RectF startHome, RectF selectHome, RectF rTop) {
        float pw = boost.r.width(), ph = boost.r.height(), g = unit * 0.2f;
        float below = boost.r.top - startHome.top;
        float[][] at = {
            { boost.r.left, boost.r.top },
            { startHome.left - g - pw, startHome.top },
            { startHome.left, rTop.top - g - ph },
            { selectHome.left, selectHome.top + below },
            { selectHome.right + g, selectHome.top },
            { (w - pw) / 2, unit * 0.25f },
        };
        java.util.List<RectF> others = new java.util.ArrayList<>();
        for (Btn btn : buttons) if (btn != boost && !gone(btn)) others.add(btn.r);
        for (String n : new String[] { "DPAD", "STICK", "LSTICK" }) { RectF r = itemBounds(n); if (r != null) others.add(r); }
        float[] pick = null;
        for (float[] p : at) {
            RectF r = new RectF(p[0], p[1], p[0] + pw, p[1] + ph);
            boolean free = r.left >= 0 && r.top >= 0 && r.right <= w && r.bottom <= h;
            for (RectF o : others) free &= !RectF.intersects(r, o);
            if (free) { pick = p; break; }
        }
        if (pick == null) pick = new float[] { Math.max(0, Math.min(w - pw, at[0][0])), Math.max(0, Math.min(h - ph, at[0][1])) };
        boost.r.offsetTo(pick[0], pick[1]);
        placeItems(w, h, true);
        // the row it opens: at the top between the shoulders if the names fit, else lower down
        float nameW = 0;
        for (int i = 0; i < boostRects.length; i++) nameW = Math.max(nameW, small.measureText(BOOST_NAMES[i]));
        others.add(boost.r);
        float[][] shown = new float[others.size()][];
        for (int i = 0; i < shown.length; i++) { RectF o = others.get(i); shown[i] = new float[] { o.left, o.top, o.right, o.bottom }; }
        float[][] row = BoostLayout.place(w, unit, nameW, unit * 0.25f, unit * 1.1f, boostRects.length, shown);
        for (int i = 0; i < boostRects.length; i++) boostRects[i].set(row[i][0], row[i][1], row[i][2], row[i][3]);
    }

    /** The item a finger at (px, py) picks in "one by one" mode. */
    private String itemAt(float px, float py) {
        for (String name : new String[] { "LSTICK", "STICK", "DPAD" }) {
            RectF r = itemBounds(name);
            if (r != null && Math.hypot(px - r.centerX(), py - r.centerY()) < r.width() / 2 * 1.1f) return name;
        }
        String best = null;
        float bestD = Float.MAX_VALUE;
        for (Btn btn : buttons) {
            if (gone(btn)) continue;
            RectF r = new RectF(btn.r);
            r.inset(-unit * 0.2f, -unit * 0.2f);
            if (!r.contains(px, py)) continue;
            float d = (float) Math.hypot(px - r.centerX(), py - r.centerY());
            if (d < bestD) { bestD = d; best = btn.label; }
        }
        return best;
    }

    void setScale(float s) { scale = s; if (getWidth() > 0) { place(getWidth(), getHeight()); invalidate(); } }
    float scale() { return scale; }
    void resetPositions() { java.util.Arrays.fill(groupOff, 0f); if (getWidth() > 0) { place(getWidth(), getHeight()); invalidate(); } }

    /** Edit mode: fingers drag the groups; edited runs after each drag. */
    void setEditing(boolean on, Runnable edited) { editing = on; onEdited = edited; invalidate(); }

    TouchControls(Context c, Listener l) {
        super(c);
        listener = l;
        if (c.getSharedPreferences("launcher", Context.MODE_PRIVATE).getBoolean("party_swap", false)) {   // the row's seventh (#177)
            boostRects = java.util.Arrays.copyOf(boostRects, 7);
            boostRects[6] = new RectF();
        }
        line.setStyle(Paint.Style.STROKE);
        line.setColor(0x80FFFFFF);
        fill.setStyle(Paint.Style.FILL);
        text.setColor(0xB0FFFFFF);
        text.setTextAlign(Paint.Align.CENTER);
        text.setTypeface(Typeface.DEFAULT_BOLD);
        small.setColor(0x90FFFFFF);
        small.setTextAlign(Paint.Align.CENTER);
        setHapticFeedbackEnabled(true);
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) { place(w, h); }

    private void place(int w, int h) {
        // Split: the pad lies over the panel area under the game, a strip much lower than the
        // screen. Its size follows the whole window, as in Settings > On-screen controls (where the
        // size is chosen full screen), not the strip; capped so the shoulder buttons and the D-pad
        // below them still fit the strip's height (#56: the pad came out about a third smaller).
        float ref = Math.min(w, h);
        View root = passThrough ? getRootView() : null;
        if (root != null && root.getWidth() > 0 && root.getHeight() > 0) ref = Math.min(root.getWidth(), root.getHeight());
        unit = ref / 8f * scale;
        if (passThrough) unit = Math.min(unit, h / 4.6f);
        line.setStrokeWidth(Math.max(2f, unit * 0.04f));
        text.setTextSize(unit * 0.38f);
        small.setTextSize(unit * 0.24f);
        // D-pad, bottom left, close to the corner (FF7's windows sit at the bottom middle)
        padR = unit * 1.25f;
        padX = unit * 0.3f + padR;
        padY = h - unit * 0.3f - padR;
        // face buttons, bottom right
        float br = unit * 0.5f, off = unit * 0.85f;
        float fx = w - unit * 0.3f - off - br, fy = h - unit * 0.3f - off - br;
        circle(a, fx, fy + off, br);
        circle(b, fx + off, fy, br);
        circle(x, fx - off, fy, br);
        circle(y, fx, fy - off, br);
        // shoulders, top corners, side by side (L2 L1 ... R1 R2)
        float sw = unit * 1.4f, sh = unit * 0.6f, m = unit * 0.25f, g = unit * 0.15f;
        l2.r.set(m, m, m + sw, m + sh);
        l1.r.set(m + sw + g, m, m + 2 * sw + g, m + sh);
        r2.r.set(w - m - sw, m, w - m, m + sh);
        r1.r.set(w - m - 2 * sw - g, m, w - m - sw - g, m + sh);
        // select / start, below the shoulders at the sides (the bottom middle is FF7's windows)
        float pw = unit * 1.4f, ph = unit * 0.5f, py = m + sh + unit * 0.25f;
        select.r.set(m, py, m + pw, py + ph);
        start.r.set(w - m - pw, py, w - m, py + ph);
        // L3 / R3 under SELECT / START, in their groups (#62)
        float py3 = py + ph + unit * 0.2f;
        l3.r.set(m, py3, m + pw, py3 + ph);
        r3.r.set(w - m - pw, py3, w - m, py3 + ph);
        // BOOST under START, under R3 with the extras (#159)
        float pyb = (extra ? py3 : py) + ph + unit * 0.2f;
        boost.r.set(w - m - pw, pyb, w - m, pyb + ph);
        // the right stick, above the face buttons (#62)
        rStick.r = unit * 0.85f;
        rStick.homeX = fx;
        rStick.homeY = fy - off - br - unit * 0.35f - rStick.r;
        // the left stick, above the D-pad (#95)
        lStick.r = unit * 0.85f;
        lStick.homeX = padX;
        lStick.homeY = padY - padR - unit * 0.35f - lStick.r;
        // each group moved by its offset, then kept on the screen (a bigger size can push it off)
        offsetScale(w, h);
        for (int gi = 0; gi < GROUPS; gi++) {
            shift(gi, groupOff[2 * gi] * offW, groupOff[2 * gi + 1] * offH);
            RectF r = bounds(gi, false);   // without BOOST: a saved layout's group stays where it was
            if (r == null) continue;
            float dx = r.left < 0 ? -r.left : r.right > w ? w - r.right : 0;
            float dy = r.top < 0 ? -r.top : r.bottom > h ? h - r.bottom : 0;
            if (dx != 0 || dy != 0) {
                shift(gi, dx, dy);
                if (editing) {   // in the game the layout stays as saved: the screen may turn (#148)
                    groupOff[2 * gi] += dx / offW;
                    groupOff[2 * gi + 1] += dy / offH;
                }
            }
        }
        RectF startHome = new RectF(start.r), selectHome = new RectF(select.r), rTop = new RectF(r1.r);
        placeItems(w, h, false);   // each button's own move and size (#98)
        placeBoost(w, h, startHome, selectHome, rTop);
        // Split on a narrow screen (a foldable's cover screen held upright): the panels between
        // the pad's sides would be a thin column, so they go above the pad instead, the shoulder
        // groups brought down from the strip's top to sit just above the D-pad and face buttons.
        // Chosen by which gives the panels (drawn at min(w/1240, h/1080), CompanionView) more
        // room (#56). After the layout's own moves, so that the groups are lowered as they were
        // arranged and stay clear of each other (#148).
        narrow = false;
        if (passThrough) {
            float gap = 8 * getResources().getDisplayMetrics().density;
            float top = h;
            for (int gi : new int[] { G_PAD, G_FACE, G_STICK, G_LSTICK }) { RectF r = bounds(gi); if (r != null) top = Math.min(top, r.top); }
            top -= unit * 0.3f;
            float shoulders = 0;
            for (int gi : new int[] { G_LEFT, G_RIGHT }) { RectF r = bounds(gi); if (r != null) shoulders = Math.max(shoulders, r.height()); }
            float between = Math.min((w - leftEdge() - rightEdge() - 2 * gap) / 1240f, h / 1080f);
            float above = Math.min(w / 1240f, (top - shoulders - gap) / 1080f);
            if (above > between) {
                narrow = true;
                for (int gi : new int[] { G_LEFT, G_RIGHT }) {
                    RectF r = bounds(gi);
                    if (r == null) continue;
                    float dy = top - r.bottom;
                    if (dy > 0) shift(gi, 0, dy);
                }
            }
        }
        for (Stick st : new Stick[] { lStick, rStick }) if (st.pointer < 0) { st.x = st.homeX; st.y = st.homeY; }
        if (onPlaced != null) post(onPlaced);
    }

    private boolean stick() { return extra && !stickHidden; }
    private boolean shown(Stick st) { return st == rStick ? stick() : leftStick; }

    /** A floating stick's area (#95): around its home, kept on the screen. */
    private RectF area(Stick st) {
        float hw = st.r * 2.2f * st.area, hh = st.r * 1.8f * st.area;
        RectF a = new RectF(st.homeX - hw, st.homeY - hh, st.homeX + hw, st.homeY + hh);
        if (!a.intersect(0, 0, getWidth(), getHeight())) a.setEmpty();
        return a;
    }

    private Btn[] members(int g) {
        switch (g) {
            case G_FACE: return new Btn[] { a, b, x, y };
            case G_LEFT: return extra ? new Btn[] { l2, l1, select, l3 } : new Btn[] { l2, l1, select };
            case G_RIGHT: return extra ? new Btn[] { r1, r2, start, r3, boost } : new Btn[] { r1, r2, start, boost };
            default: return new Btn[0];
        }
    }

    private void shift(int g, float dx, float dy) {
        if (g == G_PAD) { padX += dx; padY += dy; return; }
        if (g == G_STICK || g == G_LSTICK) {
            Stick st = g == G_STICK ? rStick : lStick;
            st.homeX += dx; st.homeY += dy;
            return;
        }
        for (Btn btn : members(g)) btn.r.offset(dx, dy);
    }

    /** Where a group's shown buttons are; null when all of them are hidden (#88). */
    private RectF bounds(int g) { return bounds(g, true); }

    private RectF bounds(int g, boolean withBoost) {
        if (g == G_PAD) return padHidden ? null : new RectF(padX - padR, padY - padR, padX + padR, padY + padR);
        if (g == G_STICK || g == G_LSTICK) {
            Stick st = g == G_STICK ? rStick : lStick;
            return !shown(st) ? null : new RectF(st.homeX - st.r, st.homeY - st.r, st.homeX + st.r, st.homeY + st.r);
        }
        RectF r = null;
        for (Btn btn : members(g)) { if (gone(btn) || (btn == boost && !withBoost)) continue; if (r == null) r = new RectF(btn.r); else r.union(btn.r); }
        return r;
    }

    private static void circle(Btn btn, float cx, float cy, float r) { btn.r.set(cx - r, cy - r, cx + r, cy + r); }

    @Override
    protected void onDraw(Canvas c) {
        if (!editing && shownMul <= 0f) return;            // hidden after a while (#98)
        if (!editing && shownMul < 1f) {
            int save = c.saveLayerAlpha(0, 0, getWidth(), getHeight(), Math.round(255 * shownMul));
            drawPad(c);
            c.restoreToCount(save);
            return;
        }
        drawPad(c);
    }

    private void drawPad(Canvas c) {
        if (editing) {
            // the snap grid (#98)
            float step = gridStep();
            if (step > 0) {
                line.setColor(0x26FFFFFF);
                float sw = line.getStrokeWidth();
                line.setStrokeWidth(1f);
                for (float gx = step; gx < getWidth(); gx += step) c.drawLine(gx, 0, gx, getHeight(), line);
                for (float gy = step; gy < getHeight(); gy += step) c.drawLine(0, gy, getWidth(), gy, line);
                line.setStrokeWidth(sw);
                line.setColor(0x80FFFFFF);
            }
            // the button picked in "one by one" mode (#98)
            RectF sel = selected != null ? itemBounds(selected) : null;
            if (sel != null) {
                sel.inset(-unit * 0.12f, -unit * 0.12f);
                fill.setColor(0x704FC3F7);
                c.drawRoundRect(sel, unit * 0.2f, unit * 0.2f, fill);
            }
            // floating sticks' areas (#95)
            if (floating) for (Stick st : new Stick[] { lStick, rStick }) {
                if (!shown(st)) continue;
                RectF a = area(st);
                fill.setColor(0x1A4FC3F7);
                c.drawRoundRect(a, unit * 0.2f, unit * 0.2f, fill);
                line.setColor(0x804FC3F7);
                c.drawRoundRect(a, unit * 0.2f, unit * 0.2f, line);
                line.setColor(0x80FFFFFF);
            }
            fill.setColor(0x30FFD54F);
            for (int g = 0; g < GROUPS && !single; g++) {
                RectF r = bounds(g);
                if (r == null) continue;
                r.inset(-unit * 0.15f, -unit * 0.15f);
                fill.setColor(g == dragGroup ? 0x60FFD54F : 0x30FFD54F);
                c.drawRoundRect(r, unit * 0.2f, unit * 0.2f, fill);
            }
        }
        // D-pad: four arrows on a ring, a cross or a button each; the pressed directions light up
        if (!padHidden) {
            if (padStyle == 1) drawCross(c);
            else if (padStyle == 2) {
                drawPadButton(c, 0, -1, UP);
                drawPadButton(c, 0, 1, DOWN);
                drawPadButton(c, -1, 0, LEFT);
                drawPadButton(c, 1, 0, RIGHT);
            } else {
                fill.setColor(0x26FFFFFF);
                c.drawCircle(padX, padY, padR, fill);
                c.drawCircle(padX, padY, padR, line);
            }
            drawArrow(c, 0, -1, UP);
            drawArrow(c, 0, 1, DOWN);
            drawArrow(c, -1, 0, LEFT);
            drawArrow(c, 1, 0, RIGHT);
        }
        for (Stick st : new Stick[] { lStick, rStick }) {
            if (!shown(st)) continue;
            // floating (#99): no stick until a finger lands in its area (the editor still shows it)
            if (floating && !editing && st.pointer < 0) continue;
            // a stick: a ring and a knob that follows the finger
            fill.setColor(0x26FFFFFF);
            c.drawCircle(st.x, st.y, st.r, fill);
            c.drawCircle(st.x, st.y, st.r, line);
            float kr = st.r * 0.45f, kx = st.x + st.knobX * (st.r - kr), ky = st.y + st.knobY * (st.r - kr);
            fill.setColor(st.pointer >= 0 ? 0x90FFFFFF : 0x50FFFFFF);
            c.drawCircle(kx, ky, kr, fill);
            c.drawCircle(kx, ky, kr, line);
            c.drawText(st.label, kx, ky - (text.descent() + text.ascent()) / 2, text);
        }
        if (boostOpen && !editing) drawBoosters(c);
        for (Btn btn : buttons) {
            if (gone(btn)) continue;
            boolean on = btn == boost ? boostOpen : (state & btn.bit) != 0;
            fill.setColor(on ? 0x90FFFFFF : 0x26FFFFFF);
            float cy = btn.r.centerY() - (text.descent() + text.ascent()) / 2;
            if (btn.round) {
                c.drawOval(btn.r, fill);
                c.drawOval(btn.r, line);
                if (!btn.hint.isEmpty()) {
                    c.drawText(shown(btn), btn.r.centerX(), cy - unit * 0.08f, text);
                    c.drawText(btn.hint, btn.r.centerX(), cy + unit * 0.24f, small);
                } else {
                    c.drawText(shown(btn), btn.r.centerX(), cy, text);
                }
            } else {
                float rr = btn.r.height() / 2;
                c.drawRoundRect(btn.r, rr, rr, fill);
                c.drawRoundRect(btn.r, rr, rr, line);
                Paint p = btn.label.length() > 2 ? small : text;
                c.drawText(btn.label, btn.r.centerX(), btn.r.centerY() - (p.descent() + p.ascent()) / 2, p);
            }
        }
    }

    /** The boosters' row (#159), each with what it is now, from the game's state for the panels. */
    private void drawBoosters(Canvas c) {
        org.json.JSONObject st;
        try { st = new org.json.JSONObject(CompanionView.nativeState()); } catch (org.json.JSONException e) { st = new org.json.JSONObject(); }
        for (int i = 0; i < boostRects.length; i++) {
            RectF r = boostRects[i];
            String v = boostValue(i, st);
            fill.setColor(v != null ? 0xB0C89B28 : 0x80000000);
            float rr = r.height() / 2;
            c.drawRoundRect(r, rr, rr, fill);
            c.drawRoundRect(r, rr, rr, line);
            c.drawText(BOOST_NAMES[i], r.centerX(), r.centerY() - unit * 0.04f, small);
            c.drawText(v != null ? v : i == 6 ? "in battle" : "OFF", r.centerX(), r.centerY() + unit * 0.24f, small);
        }
    }

    /** What a booster is on: "2×", "0.5×", "ON"; null when it is off. */
    private static String boostValue(int i, org.json.JSONObject st) {
        int slow = st.optInt("slow");   // a percentage, 0 when not slowed down
        switch (i) {
            case 0: { String x = st.optString("speedx", "1"); return slow > 0 || x.equals("1") ? null : x + "×"; }
            case 1: return slow > 0 ? slow / 100f + "×" : null;
            case 2: return st.optInt("noenc") != 0 ? "ON" : null;
            case 3: return st.optInt("bplus") != 0 ? "ON" : null;
            case 4: return st.optInt("auto") != 0 ? "ON" : null;
            case 5: return st.optInt("esc") != 0 ? "ON" : null;
            default: return null;                           // Swap member: nothing to be on
        }
    }

    /** A finger came down at (px, py): BOOST opens or closes the row, a booster in it is switched. */
    private void boostTap(float px, float py) {
        int i = boosterAt(px, py);
        if (i >= 0) {
            CompanionView.nativeCommand(BOOST_CMDS[i]);
            // the game writes its state ten times a second
            removeCallbacks(boostRefresh);
            postDelayed(boostRefresh, 150);
        } else if (hit(px, py) == BOOST) setBoostOpen(!boostOpen);
        else return;
        Haptics.tap(this, HapticFeedbackConstants.KEYBOARD_TAP);
    }

    /** The open row's booster there, or -1. */
    private int boosterAt(float px, float py) {
        for (int i = 0; boostOpen && i < boostRects.length; i++) if (boostRects[i].contains(px, py)) return i;
        return -1;
    }

    /** The D-pad as a cross (#147): one outline, a circle in the middle, pressed arms lighter. */
    private void drawCross(Canvas c) {
        float arm = padR * 0.34f, rr = padR * 0.14f;
        android.graphics.Path p = new android.graphics.Path(), q = new android.graphics.Path();
        p.addRoundRect(padX - arm, padY - padR, padX + arm, padY + padR, rr, rr, android.graphics.Path.Direction.CW);
        q.addRoundRect(padX - padR, padY - arm, padX + padR, padY + arm, rr, rr, android.graphics.Path.Direction.CW);
        p.op(q, android.graphics.Path.Op.UNION);
        fill.setColor(0x26FFFFFF);
        c.drawPath(p, fill);
        int save = c.save();
        c.clipPath(p);
        fill.setColor(0x50FFFFFF);
        if ((state & UP) != 0) c.drawRect(padX - arm, padY - padR, padX + arm, padY - arm, fill);
        if ((state & DOWN) != 0) c.drawRect(padX - arm, padY + arm, padX + arm, padY + padR, fill);
        if ((state & LEFT) != 0) c.drawRect(padX - padR, padY - arm, padX - arm, padY + arm, fill);
        if ((state & RIGHT) != 0) c.drawRect(padX + arm, padY - arm, padX + padR, padY + arm, fill);
        c.restoreToCount(save);
        c.drawPath(p, line);
        c.drawCircle(padX, padY, padR * 0.17f, line);
    }

    /** One of the D-pad's four buttons (#147). */
    private void drawPadButton(Canvas c, int dx, int dy, int bit) {
        float cx = padX + dx * padR * 0.66f, cy = padY + dy * padR * 0.66f, s = padR * 0.32f, rr = padR * 0.12f;
        RectF r = new RectF(cx - s, cy - s, cx + s, cy + s);
        fill.setColor((state & bit) != 0 ? 0x60FFFFFF : 0x26FFFFFF);
        c.drawRoundRect(r, rr, rr, fill);
        c.drawRoundRect(r, rr, rr, line);
    }

    private void drawArrow(Canvas c, int dx, int dy, int bit) {
        float at = padR * (padStyle == 0 ? 0.6f : 0.66f);
        float cx = padX + dx * at, cy = padY + dy * at, s = padR * (padStyle == 0 ? 0.22f : 0.17f);
        android.graphics.Path p = new android.graphics.Path();
        // a triangle pointing (dx, dy)
        p.moveTo(cx + dx * s, cy + dy * s);
        p.lineTo(cx - dx * s + dy * s, cy - dy * s + dx * s);
        p.lineTo(cx - dx * s - dy * s, cy - dy * s - dx * s);
        p.close();
        fill.setColor((state & bit) != 0 ? 0xE0FFFFFF : 0x80FFFFFF);
        c.drawPath(p, fill);
    }

    // ---- Hide after a while (GitHub #98): with no finger on the pad for that long it fades out, for
    // a clean view of FMVs or a screenshot; any touch brings it back (and still presses what it
    // lands on).
    private long hideMs;
    private float shownMul = 1f;
    private android.animation.ValueAnimator fade;
    private final Runnable fadeOut = () -> {
        if (state != 0 || lStick.pointer >= 0 || rStick.pointer >= 0 || boostOpen) { scheduleHide(); return; }
        animateShown(0f, 600);
    };

    /** Seconds without a touch before the pad fades out; 0 = never. */
    void setAutoHide(int seconds) {
        hideMs = Math.max(0, seconds) * 1000L;
        animateShown(1f, 0);
        scheduleHide();
    }

    private void scheduleHide() {
        removeCallbacks(fadeOut);
        if (hideMs > 0 && !editing) postDelayed(fadeOut, hideMs);
    }

    private void animateShown(float to, long ms) {
        if (fade != null) fade.cancel();
        fade = null;
        if (ms <= 0 || shownMul == to) { shownMul = to; invalidate(); return; }
        fade = android.animation.ValueAnimator.ofFloat(shownMul, to);
        fade.setDuration(ms);
        fade.addUpdateListener(an -> { shownMul = (float) an.getAnimatedValue(); invalidate(); });
        fade.start();
    }

    @Override
    protected void onAttachedToWindow() { super.onAttachedToWindow(); scheduleHide(); }

    @Override
    protected void onDetachedFromWindow() { boostOpen = false; removeCallbacks(boostRefresh); removeCallbacks(fadeOut); if (fade != null) fade.cancel(); super.onDetachedFromWindow(); }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (editing) return drag(e);
        if (hideMs > 0) {
            // a touch while hidden: back at once (split: only where the pad takes it)
            if (shownMul < 1f && e.getActionMasked() == MotionEvent.ACTION_DOWN && !(passThrough && !takes(e.getX(), e.getY()))) animateShown(1f, 0);
            scheduleHide();
        }
        // split: a first finger on no button belongs to the panels under the pad
        if (passThrough && e.getActionMasked() == MotionEvent.ACTION_DOWN && hit(e.getX(), e.getY()) == 0
                && stickAt(e.getX(), e.getY()) == null) return false;
        int s = 0;
        int lifted = -1;
        int act = e.getActionMasked();
        if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_POINTER_UP) lifted = e.getActionIndex();
        float oldLx = lStick.knobX, oldLy = lStick.knobY, oldRx = rStick.knobX, oldRy = rStick.knobY;
        boolean grabbed = false, wasHeld = lStick.pointer >= 0 || rStick.pointer >= 0;
        if (act == MotionEvent.ACTION_DOWN || act == MotionEvent.ACTION_POINTER_DOWN)
            boostTap(e.getX(e.getActionIndex()), e.getY(e.getActionIndex()));   // #159
        // a stick: a finger that lands on it (floating: in its area) holds it until it lifts,
        // wherever it slides
        if (act == MotionEvent.ACTION_CANCEL) { lStick.release(); rStick.release(); }
        else {
            if (act == MotionEvent.ACTION_DOWN || act == MotionEvent.ACTION_POINTER_DOWN) {
                int i = e.getActionIndex();
                Stick st = boosterAt(e.getX(i), e.getY(i)) >= 0 ? null : stickAt(e.getX(i), e.getY(i));
                if (st != null && st.pointer < 0) {
                    st.pointer = e.getPointerId(i);
                    if (floating) { st.x = e.getX(i); st.y = e.getY(i); }
                    grabbed = true;
                }
            }
            for (Stick st : new Stick[] { lStick, rStick }) {
                if (!shown(st)) { if (st.pointer >= 0) st.release(); continue; }
                if (lifted >= 0 && e.getPointerId(lifted) == st.pointer) st.release();
                int si = st.pointer >= 0 ? e.findPointerIndex(st.pointer) : -1;
                if (si >= 0) {
                    float dx = (e.getX(si) - st.x) / (st.r * 0.8f), dy = (e.getY(si) - st.y) / (st.r * 0.8f);
                    float d = (float) Math.hypot(dx, dy);
                    if (d > 1f) { dx /= d; dy /= d; }
                    st.knobX = dx; st.knobY = dy;
                } else if (st.pointer >= 0) st.release();
            }
        }
        if (act != MotionEvent.ACTION_CANCEL) {
            for (int i = 0; i < e.getPointerCount(); i++) {
                int id = e.getPointerId(i);
                if (i == lifted || id == lStick.pointer || id == rStick.pointer) continue;
                if (boosterAt(e.getX(i), e.getY(i)) < 0) s |= hit(e.getX(i), e.getY(i));
            }
        }
        boolean held = lStick.pointer >= 0 || rStick.pointer >= 0;
        boolean stickMoved = lStick.knobX != oldLx || lStick.knobY != oldLy || rStick.knobX != oldRx || rStick.knobY != oldRy;
        if (s != state || stickMoved || grabbed || held != wasHeld) {
            if ((s & ~state & ~BOOST) != 0 || grabbed) Haptics.tap(this, HapticFeedbackConstants.KEYBOARD_TAP);   // #98
            state = s;
            // XInput: Y points up, the screen's down
            listener.pad(s & 0xFFFF, (s & L2) != 0 ? 255 : 0, (s & R2) != 0 ? 255 : 0,
                         Math.round(lStick.knobX * 32767f), Math.round(-lStick.knobY * 32767f),
                         Math.round(rStick.knobX * 32767f), Math.round(-rStick.knobY * 32767f));
            invalidate();
        }
        return true;
    }

    /** Edit mode: the first finger drags the group it lands on. */
    private boolean drag(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                dragGroup = -1;
                dragItem = null;
                if (single) {
                    // one by one (#98): the button under the finger, picked for the size slider
                    dragItem = itemAt(e.getX(), e.getY());
                    if (dragItem != null) {
                        selected = dragItem;
                        float[] v = items.computeIfAbsent(dragItem, k -> new float[] { 0, 0, 1f });
                        rawX = v[0]; rawY = v[1];
                        if (onSelect != null) onSelect.accept(dragItem, v[2]);
                    }
                } else {
                    for (int g = 0; g < GROUPS; g++) {
                        RectF r = bounds(g);
                        if (r == null) continue;
                        r.inset(-unit * 0.3f, -unit * 0.3f);
                        if (r.contains(e.getX(), e.getY())) { dragGroup = g; break; }
                    }
                    if (dragGroup >= 0) { rawX = groupOff[2 * dragGroup]; rawY = groupOff[2 * dragGroup + 1]; }
                }
                dragX = e.getX(); dragY = e.getY();
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_MOVE:
                if (dragGroup >= 0 || dragItem != null) {
                    int w = getWidth(), h = getHeight();
                    rawX += (e.getX() - dragX) / w;
                    rawY += (e.getY() - dragY) / h;
                    dragX = e.getX(); dragY = e.getY();
                    float[] off = dragItem != null ? items.get(dragItem) : groupOff;
                    int i = dragItem != null ? 0 : 2 * dragGroup;
                    off[i] = rawX; off[i + 1] = rawY;
                    place(w, h);
                    // snap grid (#98): the centre goes to the nearest grid point
                    float step = gridStep();
                    RectF r = step > 0 ? (dragItem != null ? itemBounds(dragItem) : bounds(dragGroup)) : null;
                    if (r != null) {
                        off[i] += (Math.round(r.centerX() / step) * step - r.centerX()) / w;
                        off[i + 1] += (Math.round(r.centerY() / step) * step - r.centerY()) / h;
                        place(w, h);
                    }
                    invalidate();
                }
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if ((dragGroup >= 0 || dragItem != null) && onEdited != null) onEdited.run();
                dragGroup = -1;
                dragItem = null;
                invalidate();
                return true;
        }
        return true;
    }

    private String dragItem;
    private float rawX, rawY;

    /** The stick a finger landing at (px, py) takes, if any: on its ring, or (floating, #95)
     *  anywhere in its area that is not a button. */
    private Stick stickAt(float px, float py) {
        for (Stick st : new Stick[] { lStick, rStick })
            if (shown(st) && Math.hypot(px - st.homeX, py - st.homeY) < st.r * 1.2f) return st;
        if (!floating || buttonAt(px, py) != 0) return null;
        for (Stick st : new Stick[] { lStick, rStick })
            if (shown(st) && area(st).contains(px, py)) return st;
        return null;
    }

    /** A button, a stick or an open booster is there. */
    boolean takes(float px, float py) { return hit(px, py) != 0 || stickAt(px, py) != null || boosterAt(px, py) >= 0; }

    /** What a finger at (px, py) presses. */
    private int hit(float px, float py) {
        if (stickAt(px, py) != null) return 0;
        return buttonAt(px, py);
    }

    private int buttonAt(float px, float py) {
        float dx = px - padX, dy = py - padY;
        float d = (float) Math.hypot(dx, dy);
        if (!padHidden && d < padR * 1.35f) {
            if (d < padR * 0.2f) return 0;                       // dead centre
            double ang = Math.toDegrees(Math.atan2(dy, dx));     // 0 = right, 90 = down
            int bits = 0;
            if (ang > -67.5 && ang < 67.5) bits |= RIGHT;
            if (ang > 22.5 && ang < 157.5) bits |= DOWN;
            if (ang > 112.5 || ang < -112.5) bits |= LEFT;
            if (ang > -157.5 && ang < -22.5) bits |= UP;
            return bits;
        }
        Btn best = null;
        float bestD = Float.MAX_VALUE;
        for (Btn btn : buttons) {
            if (gone(btn)) continue;
            RectF r = btn.r;
            float grow = btn.round ? unit * 0.25f : unit * 0.15f;  // a little forgiveness around each
            if (px < r.left - grow || px > r.right + grow || py < r.top - grow || py > r.bottom + grow) continue;
            float dd = (float) Math.hypot(px - r.centerX(), py - r.centerY());
            if (dd < bestD) { bestD = dd; best = btn; }
        }
        return best != null ? best.bit : 0;
    }
}
