package com.ff7recomp;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.Rect;
import android.graphics.RectF;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * FF7's own text font for the bottom screen (CompanionView), read from the player's game files
 * when the panels open: nothing from the game ships with the app.
 *
 * The hi-res font is data/menu/menu_us.lgp's usfont_a_h.tex and usfont_b_h.tex, the left and
 * right halves of one 512 x 256 image: 21 glyphs a row in 24 x 24 cells, indexed by FF7 text code
 * (ASCII - 0x20, then FF7's own table for accented letters and symbols). Pixel 3 is a glyph's
 * body, 1 its shadow. Glyphs advance by their own drawn width plus a pixel: kernel/window.bin's
 * widths are for the low-res font and spread this one out (and crowd M and W). Digits share the
 * widest digit's width, so a clock or HP that ticks does not jiggle.
 */
final class GameFont {
    private static final String TAG = "FF7GameFont";
    private static final int CELL = 24, COLS = 21;
    /** Codes from 210 on sit in the texture's last row, which it cuts off. */
    private static final int MAX_CODE = 209;
    /** FF7 text codes 0x60.. as Unicode (the accented letters and symbols that are drawn). */
    private static final String HIGH =
        "ÄÁÇÉÑÖÜáàâäãåçéè" +           // 0x60
        "êëíìîïñóòôöõúùûü" +           // 0x70
        "\0°¢£ÙÛ¶ß®©™´¨≠ÆØ" +          // 0x80
        "∞±≤≥¥µ∂ΣΠπ\0ªºΩæø" +          // 0x90
        "¿¡¬√ƒ≈∆«»…\0ÀÃÕŒœ" +          // 0xA0
        "–—“”‘’÷◊ÿŸ\0\0‹›";            // 0xB0

    private final Bitmap atlas;
    private final int[] advance;          // hi-res pixels
    /** Each glyph's used width in its cell plus an empty column: drawing the whole cell let the
     *  smoothing pick up the next glyph's edge and the row below's tops (thin lines and dots). */
    private final int[] glyphW, glyphH;   // glyphH: the same for the rows (g, j, p, q, y reach lower)
    /** Body height of a capital (hi-res pixels) and the row under it, for size and baseline. */
    private final int capH, baseRow;
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Rect src = new Rect();
    private final RectF dst = new RectF();
    private int tint;

    private GameFont(Bitmap atlas, int[] glyphW, int[] glyphH, int capH, int baseRow) {
        this.atlas = atlas;
        this.glyphW = glyphW;
        this.glyphH = glyphH;
        this.capH = capH;
        this.baseRow = baseRow;
        advance = glyphW.clone();             // used width + 1
        advance[0] = 9;                       // space
        int digit = 0;
        for (int c = 0x10; c <= 0x19; c++) digit = Math.max(digit, glyphW[c]);
        for (int c = 0x10; c <= 0x19; c++) advance[c] = digit;
    }

    /** The font, or null when the game files lack it. Call off the UI thread. */
    static GameFont load(File gameDir) {
        try {
            int[][] h = lgpHalves(new File(gameDir, "data/menu/menu_us.lgp"));
            return h == null ? null : build(h[0], h[1]);
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "font: " + e);
            return null;
        }
    }

    /** Each half's names, the one the game draws first: it uses the _l font (the same grid as
     *  _h), which is the one mods such as Finishing Touch replace. */
    private static final String[][] HALVES = { { "usfont_a_l", "usfont_a_h" }, { "usfont_b_l", "usfont_b_h" } };
    /** Where FFNx reads menu_us.lgp's entries from outside the archive (its direct mode). */
    private static final String[] DIRECT = { "direct/menu/", "direct/menu.lgp/", "direct/menu_us.lgp/", "direct/menu-us.lgp/" };
    private static boolean modAsked;
    private static GameFont modFont;

    /**
     * The font as the enabled mods replace it, or null when none does (#129: a language mod draws
     * its own letters into the font, so the panels' names must be drawn with its copy). For each
     * half, _l then _h: FFNx's hi-res texture (mods/Textures/menu/usfont_a_l_14.png or .dds, the
     * white palette; _00 is the grey one, #130), then the .tex entry (direct/menu/usfont_a_l.tex); then a whole replaced
     * menu_us.lgp; a half no mod replaces comes from the game. Call off the UI thread once the game runs (its mods are
     * loaded then); read once, shared by the panels and the battle HUD.
     */
    static synchronized GameFont fromMods(File gameDir) {
        if (modAsked) return modFont;
        modAsked = true;
        try {
            String lgp = CompanionView.nativeModPath("data/menu/menu_us.lgp");
            int[][] base = lgp != null ? lgpHalves(new File(lgp)) : null;
            boolean modded = base != null;
            int[][] out = new int[2][];
            for (int i = 0; i < 2; i++)
                for (String name : HALVES[i]) {
                    out[i] = modHalf(name);
                    if (out[i] != null) { modded = true; break; }
                }
            if (!modded) return null;
            for (int i = 0; i < 2; i++) {
                if (out[i] != null) continue;
                if (base == null) base = lgpHalves(new File(gameDir, "data/menu/menu_us.lgp"));
                if (base == null) return null;
                out[i] = base[i];
            }
            modFont = build(out[0], out[1]);
            Log.i(TAG, "the mods' font" + (lgp != null ? " (" + lgp + ")" : ""));
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "mod font: " + e);
        }
        return modFont;
    }

    /** A mod's copy of one font half (256 x 256 ARGB), or null. */
    private static int[] modHalf(String name) {
        try {
            Bitmap hi = CompanionView.modArt("menu/" + name + "#14");
            if (hi == null) hi = CompanionView.modArt("menu/" + name);
            if (hi != null) return argb(hi);
        } catch (RuntimeException e) { Log.w(TAG, name + " texture: " + e); }
        for (String d : DIRECT) {
            String p = CompanionView.nativeModPath(d + name + ".tex");
            if (p == null) continue;
            try {
                int[] px = argb(pixels(readAll(new File(p))));
                Log.i(TAG, name + ": " + p);
                return px;
            } catch (IOException | RuntimeException e) { Log.w(TAG, p + ": " + e); }
        }
        return null;
    }

    /** s without the font codes only the game's font draws (U+E000..), for Android's font. */
    static String plain(String s) {
        int i = 0;
        while (i < s.length() && (s.charAt(i) < 0xE000 || s.charAt(i) > 0xE0FF)) i++;
        if (i == s.length()) return s;
        StringBuilder b = new StringBuilder(s.length());
        for (int j = 0; j < s.length(); j++) {
            char c = s.charAt(j);
            if (c < 0xE000 || c > 0xE0FF) b.append(c);
        }
        return b.toString();
    }

    /** menu_us.lgp's two font halves (256 x 256 ARGB each); null without them. */
    private static int[][] lgpHalves(File lgp) throws IOException {
        if (!lgp.isFile()) return null;
        byte[] a = null, b = null;
        try (RandomAccessFile f = new RandomAccessFile(lgp, "r")) {
            ByteBuffer head = read(f, 0, 16);
            int count = head.getInt(12);
            if (count <= 0 || count > 100000) return null;
            ByteBuffer toc = read(f, 16, count * 27);
            for (int i = 0; i < count; i++) {
                String name = cString(toc, i * 27, 20);
                boolean isA = name.equalsIgnoreCase("usfont_a_h.tex"), isB = name.equalsIgnoreCase("usfont_b_h.tex");
                if (!isA && !isB) continue;
                long off = toc.getInt(i * 27 + 20) & 0xFFFFFFFFL;
                int size = read(f, off + 20, 4).getInt(0);
                if (size < 0xEC || size > 4 << 20) continue;
                byte[] px = pixels(read(f, off + 24, size));
                if (isA) a = px; else b = px;
            }
        }
        return a == null || b == null ? null : new int[][] { argb(a), argb(b) };
    }

    /** Pixel 3 is a glyph's body, 1 its shadow. */
    private static int[] argb(byte[] px) {
        int[] o = new int[256 * 256];
        for (int i = 0; i < o.length; i++) {
            int v = px[i];
            o[i] = v == 3 ? 0xFFFFFFFF : v == 1 ? 0xC0000000 : 0;
        }
        return o;
    }

    /** A mod's hi-res half (any size) at the game texture's 256 x 256. */
    private static int[] argb(Bitmap b) {
        Bitmap s = Bitmap.createScaledBitmap(b, 256, 256, true);
        int[] o = new int[256 * 256];
        s.getPixels(o, 0, 256, 0, 0, 256, 256);
        // as bright as the game's own font (white bodies): a mod with only the grey letters drew dim text
        int max = 0;
        for (int v : o) if ((v >>> 24) >= 0xC0) max = Math.max(max, Math.max((v >> 16) & 0xFF, Math.max((v >> 8) & 0xFF, v & 0xFF)));
        if (max >= 0x40 && max < 0xF8)
            for (int i = 0; i < o.length; i++) {
                int v = o[i];
                o[i] = v & 0xFF000000 | Math.min(255, ((v >> 16) & 0xFF) * 255 / max) << 16
                        | Math.min(255, ((v >> 8) & 0xFF) * 255 / max) << 8 | Math.min(255, (v & 0xFF) * 255 / max);
            }
        return o;
    }

    static boolean used(int v) { return (v >>> 24) >= 0x40; }

    /** A glyph's body: opaque and light (a shadow is dark). */
    static boolean body(int v) {
        return (v >>> 24) >= 0x80 && ((v >> 16) & 0xFF) + ((v >> 8) & 0xFF) + (v & 0xFF) > 3 * 0x60;
    }

    private static GameFont build(int[] a, int[] b) {
        int[] argb = new int[512 * 256];
        for (int y = 0; y < 256; y++)
            for (int x = 0; x < 512; x++)
                argb[y * 512 + x] = (x < 256 ? a : b)[y * 256 + (x & 255)];
        // 'H' (code 0x28): its body's rows give the cap height and the baseline
        int hx = (0x28 % COLS) * CELL, hy = (0x28 / COLS) * CELL, top = -1, bottom = -1;
        for (int y = 0; y < CELL; y++)
            for (int x = 0; x < CELL; x++)
                if (body(argb[(hy + y) * 512 + hx + x])) { if (top < 0) top = y; bottom = y; }
        if (top < 0) return null;
        dropOverhang(argb);
        int[] glyphW = new int[MAX_CODE + 1], glyphH = new int[MAX_CODE + 1];
        for (int c = 0; c <= MAX_CODE; c++) {
            int cx = (c % COLS) * CELL, cy = (c / COLS) * CELL, uw = 0, uh = 0;
            for (int y = 0; y < CELL && cy + y < 256; y++)
                for (int x = 0; x < CELL; x++)
                    if (used(argb[(cy + y) * 512 + cx + x])) { uw = Math.max(uw, x + 1); uh = y + 1; }
            glyphW[c] = Math.min(CELL, uw + 1);
            glyphH[c] = Math.min(Math.min(CELL, 256 - cy), uh + 1);
        }
        return new GameFont(Bitmap.createBitmap(argb, 512, 256, Bitmap.Config.ARGB_8888), glyphW, glyphH, bottom - top + 1, bottom + 1);
    }

    /** A smoothed hi-res font's letters can reach a pixel or two into the cell at their left (the j of
     *  Enhanced Stock UI, into the i's), which made that letter as wide as its cell (#130). Clears what
     *  touches a cell's right edge when at least 3 empty columns part it from the cell's own letter. */
    private static void dropOverhang(int[] argb) {
        for (int c = 0; c <= MAX_CODE; c++) {
            int cx = (c % COLS) * CELL, cy = (c / COLS) * CELL, x = CELL - 1;
            while (x >= 0 && !columnUsed(argb, cx + x, cy)) x--;
            if (x < CELL - 1) continue;                 // nothing at the edge
            while (x >= 0 && columnUsed(argb, cx + x, cy)) x--;
            int from = x + 1, gap = 0;
            while (x >= 0 && !columnUsed(argb, cx + x, cy)) { x--; gap++; }
            if (CELL - from > 3 || gap < 3 || x < 0) continue;
            for (int y = 0; y < CELL && cy + y < 256; y++)
                for (int k = from; k < CELL; k++) argb[(cy + y) * 512 + cx + k] = 0;
        }
    }

    private static boolean columnUsed(int[] argb, int x, int cy) {
        for (int y = 0; y < CELL && cy + y < 256; y++) if (used(argb[(cy + y) * 512 + x])) return true;
        return false;
    }

    private static ByteBuffer readAll(File f) throws IOException {
        long n = f.length();
        if (n < 0xEC || n > 4 << 20) throw new IOException("size " + n);
        try (RandomAccessFile r = new RandomAccessFile(f, "r")) { return read(r, 0, (int) n); }
    }

    /** The FF7 text code for ch, or -1 when the font has no glyph for it. */
    static int code(char ch) {
        if (ch >= 0x20 && ch <= 0x7E) return ch - 0x20;
        if (ch == 0xA0) return 0;
        if (ch >= 0xE000 && ch <= 0xE000 + MAX_CODE) return ch - 0xE000;   // a code with no letter of its own (#129)
        int i = HIGH.indexOf(ch);
        if (ch == 0 || i < 0) return -1;
        int c = 0x60 + i;
        return c <= MAX_CODE ? c : -1;
    }

    /** The whole font image, 512 x 256 (DsArt draws its letters dot by dot). */
    int[] pixels() {
        int[] px = new int[512 * 256];
        atlas.getPixels(px, 0, 512, 0, 0, 512, 256);
        return px;
    }

    /** Hi-res pixels to screen pixels: a capital as tall as a sans-serif one at this size. */
    private float scale(float size) { return size * 0.72f / capH; }

    /** s's width at size; fallback measures the characters the font lacks. */
    float measure(String s, float size, Paint fallback) {
        float k = scale(size), w = 0;
        fallback.setTextSize(size);
        for (int i = 0; i < s.length(); i++) {
            int c = code(s.charAt(i));
            if (c >= 0) { w += advance[c] * k; continue; }
            int j = s.offsetByCodePoints(i, 1);
            w += fallback.measureText(s, i, j);
            i = j - 1;
        }
        return w;
    }

    /** s at (x, baseline y) like Canvas.drawText; characters the font lacks use fallback. */
    void draw(Canvas cv, String s, float x, float y, float size, int color, Paint.Align align, Paint fallback) {
        float w = measure(s, size, fallback);
        if (align == Paint.Align.CENTER) x -= w / 2; else if (align == Paint.Align.RIGHT) x -= w;
        if (tint != color) { paint.setColorFilter(new PorterDuffColorFilter(color, PorterDuff.Mode.MULTIPLY)); tint = color; }
        fallback.setTextSize(size);
        fallback.setColor(color);
        fallback.setTextAlign(Paint.Align.LEFT);
        float k = scale(size), top = y - baseRow * k;
        for (int i = 0; i < s.length(); i++) {
            int c = code(s.charAt(i));
            if (c < 0) {
                int j = s.offsetByCodePoints(i, 1);
                cv.drawText(s, i, j, x, y, fallback);
                x += fallback.measureText(s, i, j);
                i = j - 1;
                continue;
            }
            if (c != 0) {
                int sx = (c % COLS) * CELL, sy = (c / COLS) * CELL;
                src.set(sx, sy, sx + glyphW[c], sy + glyphH[c]);
                float gx = digitPad(c, x, k);
                dst.set(gx, top, gx + glyphW[c] * k, top + (src.bottom - src.top) * k);
                cv.drawBitmap(atlas, src, dst, paint);
            }
            x += advance[c] * k;
        }
    }

    /** A digit narrower than the shared digit width sits in the middle of it. */
    private float digitPad(int c, float x, float k) {
        return c >= 0x10 && c <= 0x19 ? x + (advance[c] - glyphW[c]) * k / 2 : x;
    }

    /** The 8-bit pixel indices of a 256 x 256 FF7 .tex (0xEC-byte header, palette, pixels). */
    private static byte[] pixels(ByteBuffer t) {
        int w = t.getInt(0x3C), h = t.getInt(0x40), pal = t.getInt(0x58);
        if (w != 256 || h != 256 || pal <= 0 || pal > 256) throw new IllegalArgumentException("font texture " + w + "x" + h);
        int px = 0xEC + pal * 4;
        if (t.capacity() < px + w * h) throw new IllegalArgumentException("font texture short");
        byte[] out = new byte[w * h];
        t.position(px);
        t.get(out);
        return out;
    }

    private static ByteBuffer read(RandomAccessFile f, long off, int n) throws IOException {
        byte[] b = new byte[n];
        f.seek(off);
        f.readFully(b);
        return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static String cString(ByteBuffer b, int off, int max) {
        int n = 0;
        while (n < max && b.get(off + n) != 0) n++;
        byte[] s = new byte[n];
        for (int i = 0; i < n; i++) s[i] = b.get(off + i);
        return new String(s, StandardCharsets.US_ASCII);
    }
}
