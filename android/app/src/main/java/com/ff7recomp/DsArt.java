package com.ff7recomp;

import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * The pieces the DS view (DsView) is drawn with, read from the player's own menu_us.lgp: the menu's
 * letters (big: the 24-dot font; small: the 12-dot one), the hand, the materia orbs, the stars, the
 * equipment icons and the portraits. Nothing from the game ships with the app.
 *
 * Every piece is plain pixels (ARGB, 0 = see-through), drawn one dot to one.
 */
final class DsArt {
    private static final String TAG = "FF7DsArt";

    static final class Sprite {
        final int w, h;
        final int[] px;
        Sprite(int w, int h, int[] px) { this.w = w; this.h = h; this.px = px; }
        /** A part of it, cut to what is drawn there. */
        Sprite cut(int x0, int y0, int x1, int y1, boolean tight) {
            if (tight) {
                int l = x1, t = y1, r = x0, b = y0;
                for (int y = y0; y < y1; y++) for (int x = x0; x < x1; x++) if (px[y * w + x] != 0) {
                    l = Math.min(l, x); t = Math.min(t, y); r = Math.max(r, x + 1); b = Math.max(b, y + 1);
                }
                if (r > l && b > t) { x0 = l; y0 = t; x1 = r; y1 = b; }
            }
            int[] o = new int[(x1 - x0) * (y1 - y0)];
            for (int y = y0; y < y1; y++) System.arraycopy(px, y * w + x0, o, (y - y0) * (x1 - x0), x1 - x0);
            return new Sprite(x1 - x0, y1 - y0, o);
        }
    }

    /** Letters in cells, 21 a row: 2 a letter's body, 1 its shadow. */
    static final class Letters {
        final int cell, capTop;
        final byte[] px;                 // 21 * cell wide
        final int[] adv;
        final int stride;
        Letters(int cell, int stride, byte[] px) {
            this.cell = cell; this.stride = stride; this.px = px;
            adv = new int[210];
            for (int c = 0; c < adv.length; c++) {
                int w = 0;
                for (int y = 0; y < cell; y++) for (int x = 0; x < cell; x++) if (at(c, x, y) != 0) w = Math.max(w, x + 1);
                adv[c] = w == 0 ? c == 0 ? cell / 3 : 4 : w + 1;
            }
            int top = 0;
            find: for (int y = 0; y < cell; y++) for (int x = 0; x < cell; x++) if (at('H' - 32, x, y) == 2) { top = y; break find; }
            capTop = top;
            int d = 0;
            for (int c = 0x10; c <= 0x19; c++) d = Math.max(d, adv[c]);
            digit = d;
        }
        final int digit;                 // digits share a width, so a number that ticks stands still
        int at(int c, int x, int y) {
            int i = (c / 21 * cell + y) * stride + c % 21 * cell + x;
            return i < px.length ? px[i] : 0;
        }
        int width(String s) {
            int w = 0;
            for (int i = 0; i < s.length(); i++) {
                int c = GameFont.code(s.charAt(i));
                if (c >= 0) w += c >= 0x10 && c <= 0x19 ? digit : adv[c];
            }
            return w;
        }
    }

    Letters big, small;
    Sprite hand, handSmall, ring, bag, sword, bangle;
    final Sprite[] orb = new Sprite[5], orbSmall = new Sprite[5], star = new Sprite[5], starOff = new Sprite[5];
    final Sprite[] face = new Sprite[Portraits.FILES.length];

    /** The pieces, or null when the files lack one. Call off the UI thread. */
    static DsArt load(File game) {
        File lgp = new File(game, "data/menu/menu_us.lgp");
        try (RandomAccessFile f = new RandomAccessFile(lgp, "r")) {
            DsArt a = new DsArt();
            byte[] fa = indices(f, "usfont_a_h.tex"), fb = indices(f, "usfont_b_h.tex"), fs = indices(f, "usfont_h.tex");
            byte[] wide = new byte[512 * 256];
            for (int y = 0; y < 256; y++) for (int x = 0; x < 256; x++) {
                wide[y * 512 + x] = ink(fa[y * 256 + x]);
                wide[y * 512 + 256 + x] = ink(fb[y * 256 + x]);
            }
            a.big = new Letters(24, 512, wide);
            byte[] low = new byte[256 * 256];
            for (int i = 0; i < low.length; i++) low[i] = ink(fs[i]);
            a.small = new Letters(12, 256, low);
            // btl_win's sheets: each 16 palettes of 16 colours. Materia: independent, command, support, magic, summon
            int[] pal = { 9, 8, 5, 4, 10 };
            for (int k = 0; k < 5; k++) {
                Sprite s = sheet(f, "btl_win_b_h.tex", pal[k]);
                a.orb[k] = s.cut(0, 64, 32, 94, false);
                a.star[k] = s.cut(32, 64, 64, 94, false);
                a.starOff[k] = s.cut(32, 96, 64, 126, false);
                a.orbSmall[k] = sheet(f, "btl_win_h.tex", pal[k]).cut(128, 32, 144, 47, true);
            }
            Sprite b = sheet(f, "btl_win_b_h.tex", 1), l = sheet(f, "btl_win_h.tex", 1);
            a.ring = b.cut(0, 94, 32, 126, false);
            // the right-pointing hand alone: the up arrow ends on the row above it, the other hand's shadow below
            a.hand = b.cut(191, 16, 232, 42, true);
            a.handSmall = l.cut(225, 8, 246, 21, true);
            a.bag = sheet(f, "btl_win_h.tex", 13).cut(96, 112, 112, 128, false);
            a.sword = sheet(f, "btl_win_a_h.tex", 1).cut(224, 224, 256, 256, false);
            a.bangle = sheet(f, "btl_win_c_h.tex", 13).cut(192, 128, 224, 160, false);
            for (int i = 0; i < a.face.length; i++) {
                ByteBuffer t = entry(f, Portraits.FILES[i] + ".tex");
                if (t != null) a.face[i] = colours(t, 0, false).cut(0, 0, 84, 96, false);
            }
            return a;
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "menu art: " + e);
            return null;
        }
    }

    /** The mods' letters in place of the game's (a language mod draws its own into the font, #129). */
    void letters(GameFont font) {
        int[] px = font.pixels();
        byte[] w = new byte[512 * 256], s = new byte[256 * 256];
        for (int i = 0; i < w.length; i++) w[i] = GameFont.body(px[i]) ? (byte) 2 : GameFont.used(px[i]) ? (byte) 1 : 0;
        for (int y = 0; y < 128; y++) for (int x = 0; x < 256; x++) {
            int n = 0, d = 0;
            for (int k = 0; k < 4; k++) { int v = w[(2 * y + k / 2) * 512 + 2 * x + k % 2]; if (v == 2) n++; else if (v == 1) d++; }
            s[y * 256 + x] = n >= 2 ? (byte) 2 : n + d >= 2 ? (byte) 1 : 0;
        }
        big = new Letters(24, 512, w);
        // the game's own small letters stay: halved, a mod's are a blur. Only what they lack comes from the mod's
        Letters own = small, half = new Letters(12, 256, s);
        byte[] m = new byte[256 * 256];
        for (int c = 0; c < 210; c++) {
            boolean mine = c >= 0x60 || own.adv[c] == 4 && half.adv[c] != 4;
            for (int y = 0; y < 12; y++) for (int x = 0; x < 12; x++) {
                int i = (c / 21 * 12 + y) * 256 + c % 21 * 12 + x;
                if (i < m.length) m[i] = (byte) (mine ? half : own).at(c, x, y);
            }
        }
        small = new Letters(12, 256, m);
    }

    private static byte ink(byte v) { return v == 3 ? (byte) 2 : v == 1 ? (byte) 1 : 0; }

    private static Sprite sheet(RandomAccessFile f, String name, int pal) throws IOException {
        ByteBuffer t = entry(f, name);
        if (t == null) throw new IOException(name + " is missing");
        return colours(t, pal, true);
    }

    static Sprite colours(ByteBuffer t, int pal, boolean blackClear) throws IOException {
        int w = t.getInt(0x3C), h = t.getInt(0x40), per = t.getInt(0x34), all = t.getInt(0x58), at = 0xEC + all * 4;
        if (w <= 0 || h <= 0 || w > 1024 || h > 1024 || all <= 0 || all > 4096 || t.capacity() < at + w * h) throw new IOException("texture " + w + "x" + h);
        int[] o = new int[w * h];
        for (int i = 0; i < o.length; i++) {
            int c = Math.min(all - 1, (t.get(at + i) & 0xFF) + pal * per), p = 0xEC + 4 * c;
            int rgb = (t.get(p + 2) & 0xFF) << 16 | (t.get(p + 1) & 0xFF) << 8 | (t.get(p) & 0xFF);
            o[i] = blackClear && rgb == 0 ? 0 : 0xFF000000 | rgb;
        }
        return new Sprite(w, h, o);
    }

    private static byte[] indices(RandomAccessFile f, String name) throws IOException {
        ByteBuffer t = entry(f, name);
        if (t == null || t.getInt(0x3C) != 256 || t.getInt(0x40) != 256) throw new IOException(name);
        byte[] o = new byte[256 * 256];
        t.position(0xEC + t.getInt(0x58) * 4);
        t.get(o);
        return o;
    }

    /** An entry of an open LGP archive, or null. */
    static ByteBuffer entry(RandomAccessFile f, String name) throws IOException {
        ByteBuffer head = read(f, 0, 16);
        int n = head.getInt(12);
        if (n <= 0 || n > 100000) return null;
        ByteBuffer toc = read(f, 16, n * 27);
        for (int i = 0; i < n; i++) {
            if (!cString(toc, i * 27, 20).equalsIgnoreCase(name)) continue;
            long off = toc.getInt(i * 27 + 20) & 0xFFFFFFFFL;
            int size = read(f, off + 20, 4).getInt(0);
            return size <= 0 || size > 8 << 20 ? null : read(f, off + 24, size);
        }
        return null;
    }

    static ByteBuffer read(RandomAccessFile f, long off, int n) throws IOException {
        byte[] b = new byte[n];
        f.seek(off);
        f.readFully(b);
        return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
    }

    static String cString(ByteBuffer b, int off, int max) {
        int n = 0;
        while (n < max && b.get(off + n) != 0) n++;
        byte[] s = new byte[n];
        for (int i = 0; i < n; i++) s[i] = b.get(off + i);
        return new String(s, StandardCharsets.US_ASCII);
    }
}
