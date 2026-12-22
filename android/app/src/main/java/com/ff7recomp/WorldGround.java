package com.ff7recomp;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;

/**
 * The world map painted with the game's own ground textures, for the DS view (DsView): every
 * triangle of data/wm/wm0.map seen from above, with its texture from world_us.lgp and light from
 * the north-west. Made once on the device from the player's files (some seconds, in the
 * background) and kept in files/worldground-<v>.png; nothing from the game ships with the app.
 *
 * A triangle (12 bytes): three vertex numbers, the walkmap type, three u,v pairs, and the texture's
 * number (9 bits). The numbers' names are a table in the exe (282 pointers, the first to
 * "pond.tim"); the u,v count from the texture's place in the PSX's video memory, so a texture's own
 * corner is the smallest u and v any triangle uses. The sea, rivers, marshes and quicksand have no
 * name there: the game animates them, and the first picture of each stands in.
 */
final class WorldGround {
    private static final String TAG = "FF7WorldGround";
    static final int PX = 46;                                     // pixels a mesh (8192 units)
    private static final int W = 36 * PX, H = 28 * PX, SS = 2, VERSION = 1, NAMES = 282,
            SEA_AT = 390, SEA_NAMES = 8;                          // the under-water map's textures, further down the same table

    private WorldGround() {}

    private static final int[] ANIM = { 56, 57, 205, 206, 275, 264, 276, 265, 235, 234, 188, 236, 129, 196, 257, 192, 208, 67, 53, 61, 58, 253 };
    private static final String[] ANIM_TEX = { "ds_s1", "dsee1", "sh_s1", "sse_s1", "sse_s1", "ssee1", "sse_s1", "sse_s1", "sse_s1", "sse_s1",
        "riv_l1", "riv_l1", "riv_l1", "riv_l1", "riv_l1", "riv_l1", "riv_l1", "fall1", "des01", "edes01", "sh_s1", "swp1" };

    /** The picture, or null when the files lack something. Call off the UI thread. */
    static Bitmap get(File filesDir, File game) { return get(filesDir, game, false); }

    /** The sea's floor (wm2.map, 3 x 4 blocks) in its place, the land around it dark: the under-water map counts its meshes from
     *  12, 8 of the world's (its one floor function, mesh 17, 11 in wm2.ev, is on its mesh 5, 3). */
    static Bitmap sea(File filesDir, File game) {
        Bitmap land = get(filesDir, game, false), floor = land == null ? null : get(filesDir, game, true);
        if (floor == null) return null;
        Bitmap b = Bitmap.createBitmap(W, H, Bitmap.Config.RGB_565);
        android.graphics.Canvas c = new android.graphics.Canvas(b);
        c.drawBitmap(land, 0, 0, null);
        c.drawColor(0xC0081020);
        int w = floor.getWidth(), h = floor.getHeight(), none = floor.getPixel(0, 0);   // no floor there: the land shows
        int[] p = new int[w * h];
        floor.getPixels(p, 0, w, 0, 0, w, h);
        for (int i = 0; i < p.length; i++) if (p[i] == none) p[i] = 0;
        c.drawBitmap(Bitmap.createBitmap(p, w, h, Bitmap.Config.ARGB_8888), 12 * PX, 8 * PX, null);
        return b;
    }

    private static synchronized Bitmap get(File filesDir, File game, boolean sea) {
        final int W = sea ? 12 * PX : WorldGround.W;
        File png = new File(filesDir, (sea ? "sea-floor-" : "worldground-") + VERSION + ".png");
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inPreferredConfig = Bitmap.Config.RGB_565;
        if (png.isFile()) {
            Bitmap b = BitmapFactory.decodeFile(png.getAbsolutePath(), o);
            if (b != null && b.getWidth() == W) return b;
        }
        try {
            long t0 = System.currentTimeMillis();
            Bitmap b = paint(game, sea);
            File tmp = new File(filesDir, "worldground.tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) { b.compress(Bitmap.CompressFormat.PNG, 100, out); }
            if (!tmp.renameTo(png)) Log.w(TAG, "not kept");
            Log.i(TAG, "world painted in " + (System.currentTimeMillis() - t0) + " ms");
            return b;
        } catch (Exception | OutOfMemoryError e) {
            Log.w(TAG, "world: " + e);
            return null;
        }
    }

    private static String[] names(File exe, boolean sea) throws Exception {
        byte[] b = Files.readAllBytes(exe.toPath());
        ByteBuffer x = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
        byte[] first = "pond.tim\0".getBytes("US-ASCII");
        int at = find(b, first, 0, 1);
        if (at < 0) throw new Exception("no texture names in the exe");
        int pe = x.getInt(0x3C), n = x.getShort(pe + 6), opt = x.getShort(pe + 20), base = x.getInt(pe + 52), delta = 0;
        for (int i = 0; i < n; i++) {
            int s = pe + 24 + opt + 40 * i, va = x.getInt(s + 12), size = x.getInt(s + 16), raw = x.getInt(s + 20);
            if (at >= raw && at < raw + size) delta = base + va - raw;
        }
        byte[] ptr = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(at + delta).array();
        int t = find(b, ptr, 0, 4);
        if (delta == 0 || t < 0) throw new Exception("no texture table in the exe");
        String[] out = new String[NAMES];
        for (int i = 0; i < NAMES; i++) {
            int p = x.getInt(t + 4 * (sea ? SEA_AT + i % SEA_NAMES : i)) - delta;
            String s = p > 0 && p < b.length - 24 ? DsArt.cString(x, p, 20) : "";
            int dot = s.indexOf('.');
            out[i] = dot > 0 ? s.substring(0, dot) : "";
        }
        for (int i = 0; !sea && i < ANIM.length; i++) if (out[ANIM[i]].isEmpty()) out[ANIM[i]] = ANIM_TEX[i];
        return out;
    }

    private static int find(byte[] b, byte[] w, int from, int step) {
        outer: for (int i = from; i + w.length <= b.length; i += step) {
            for (int k = 0; k < w.length; k++) if (b[i + k] != w[k]) continue outer;
            return i;
        }
        return -1;
    }

    private static byte[][] meshes(File map, int blocks) throws Exception {
        byte[][] mesh = new byte[blocks * 16][];
        byte[] blk = new byte[WorldMap.BLOCK];
        try (RandomAccessFile f = new RandomAccessFile(map, "r")) {
            for (int b = 0; b < blocks; b++) {
                f.seek((long) b * WorldMap.BLOCK);
                f.readFully(blk);
                for (int m = 0; m < 16; m++) {
                    int off = WorldMap.le32(blk, 4 * m);
                    mesh[b * 16 + m] = WorldMap.lzs(blk, off + 4, Math.min(WorldMap.le32(blk, off), WorldMap.BLOCK - off - 4));
                }
            }
        }
        return mesh;
    }

    private static Bitmap paint(File game, boolean sea) throws Exception {
        final int BX = sea ? 3 : 9, BZ = sea ? 4 : 7, W = BX * 4 * PX, H = BZ * 4 * PX;
        String[] name = names(new File(game, "ff7_en.exe"), sea);
        byte[][] mesh = meshes(new File(game, sea ? "data/wm/wm2.map" : "data/wm/wm0.map"), BX * BZ);
        int[] u0 = new int[512], v0 = new int[512], u1 = new int[512], v1 = new int[512];
        java.util.Arrays.fill(u0, 255);
        java.util.Arrays.fill(v0, 255);
        for (byte[] m : mesh) {
            int nt = m.length < 4 ? 0 : WorldMap.le16(m, 0);
            for (int t = 0; t < nt && 16 + 12 * t <= m.length; t++) {
                int p = 4 + 12 * t, tx = WorldMap.le16(m, p + 10) & 511;
                for (int k = 0; k < 3; k++) {
                    int u = m[p + 4 + 2 * k] & 0xFF, v = m[p + 5 + 2 * k] & 0xFF;
                    u0[tx] = Math.min(u0[tx], u); u1[tx] = Math.max(u1[tx], u);
                    v0[tx] = Math.min(v0[tx], v); v1[tx] = Math.max(v1[tx], v);
                }
            }
        }
        DsArt.Sprite[] tex = new DsArt.Sprite[NAMES];
        File lgp = new File(game, "data/wm/world_us.lgp");
        try (RandomAccessFile f = new RandomAccessFile(lgp, "r")) {
            for (int i = 0; i < NAMES; i++) {
                ByteBuffer t = u1[i] == 0 && u0[i] == 255 || name[i].isEmpty() ? null : DsArt.entry(f, name[i] + ".tex");
                if (t == null) continue;
                tex[i] = DsArt.colours(t, 0, false);
                if (sea) { u0[i] = u0[i] / 128 * 128; v0[i] = 0; continue; }          // they count from their own corner, and repeat
                if (u1[i] - u0[i] / 8 * 8 <= tex[i].w) u0[i] = u0[i] / 8 * 8;
                if (v1[i] - v0[i] / 8 * 8 <= tex[i].h) v0[i] = v0[i] / 8 * 8;
            }
        }
        Bitmap out = Bitmap.createBitmap(W, H, Bitmap.Config.RGB_565);
        final int bw = W * SS, bh = 4 * PX * SS;                  // a row of blocks at a time
        int[] row = new int[bw * bh], line = new int[W * 4 * PX];
        for (int bz = 0; bz < BZ; bz++) {
            java.util.Arrays.fill(row, sea ? 0x080E1E : 0x183060);
            for (int bx = 0; bx < BX; bx++)
                for (int m = 0; m < 16; m++)
                    draw(row, bw, bh, mesh[(bz * BX + bx) * 16 + m], (bx * 4 + m % 4) * PX * SS, m / 4 * PX * SS, tex, u0, v0, sea);
            for (int y = 0; y < 4 * PX; y++)
                for (int x = 0; x < W; x++) {
                    int r = 0, g = 0, b = 0;
                    for (int k = 0; k < SS * SS; k++) {
                        int c = row[(y * SS + k / SS) * bw + x * SS + k % SS];
                        r += c >> 16 & 0xFF; g += c >> 8 & 0xFF; b += c & 0xFF;
                    }
                    line[y * W + x] = 0xFF000000 | r / (SS * SS) << 16 | g / (SS * SS) << 8 | b / (SS * SS);
                }
            out.setPixels(line, 0, W, 0, bz * 4 * PX, W, 4 * PX);
        }
        return out;
    }

    private static void draw(int[] px, int W, int H, byte[] m, int ox, int oz, DsArt.Sprite[] tex, int[] u0, int[] v0, boolean sea) {
        if (m.length < 4) return;
        int nt = WorldMap.le16(m, 0), nv = WorldMap.le16(m, 2), vo = 4 + nt * 12;
        if (vo + nv * 8 > m.length) return;
        final float s = PX * SS / 8192f;
        if (sea) {                                                 // a mesh with no sea floor in it: filler, out of reach
            int low = 0;
            for (int v = 0; v < nv; v++) low = Math.min(low, WorldMap.s16(m, vo + 8 * v + 2));
            if (low > -1000) return;
        }
        float[] X = new float[3], Z = new float[3], Y = new float[3];
        for (int t = 0; t < nt; t++) {
            int p = 4 + 12 * t, id = WorldMap.le16(m, p + 10) & 511;
            DsArt.Sprite T = id < tex.length ? tex[id] : null;
            if (T == null) continue;
            boolean ok = true;
            for (int k = 0; k < 3; k++) {
                int v = m[p + k] & 0xFF;
                if (v >= nv) { ok = false; break; }
                X[k] = ox + WorldMap.s16(m, vo + 8 * v) * s; Z[k] = oz + WorldMap.s16(m, vo + 8 * v + 4) * s; Y[k] = WorldMap.s16(m, vo + 8 * v + 2) * s;
            }
            float d = ok ? (Z[1] - Z[2]) * (X[0] - X[2]) + (X[2] - X[1]) * (Z[0] - Z[2]) : 0;
            if (d == 0) continue;
            if (sea && Math.min(Y[0], Math.min(Y[1], Y[2])) > -60 * s) continue;       // the rock around, level with the water
            // light off the triangle's slope
            float ax = X[1] - X[0], az = Z[1] - Z[0], ay = Y[1] - Y[0], bx = X[2] - X[0], bz = Z[2] - Z[0], by = Y[2] - Y[0];
            float nx = az * by - ay * bz, nz = ay * bx - ax * by, ny = ax * bz - az * bx;
            float len = (float) Math.sqrt(nx * nx + ny * ny + nz * nz), sg = ny < 0 ? -1 : 1;
            float li = len == 0 ? 1 : (nx * -0.45f + nz * -0.45f + ny * 0.77f) * sg / len / 0.77f;
            li = Math.max(0.6f, Math.min(1.25f, li)) * 1.5f;
            float ua = (m[p + 4] & 0xFF) - u0[id], va = (m[p + 5] & 0xFF) - v0[id], ub = (m[p + 6] & 0xFF) - u0[id], vb = (m[p + 7] & 0xFF) - v0[id],
                  uc = (m[p + 8] & 0xFF) - u0[id], vc = (m[p + 9] & 0xFF) - v0[id];
            int x0 = Math.max(0, (int) Math.min(X[0], Math.min(X[1], X[2]))), x1 = Math.min(W - 1, (int) Math.max(X[0], Math.max(X[1], X[2])) + 1);
            int y0 = Math.max(0, (int) Math.min(Z[0], Math.min(Z[1], Z[2]))), y1 = Math.min(H - 1, (int) Math.max(Z[0], Math.max(Z[1], Z[2])) + 1);
            for (int y = y0; y <= y1; y++)
                for (int x = x0; x <= x1; x++) {
                    float qx = x + 0.5f, qy = y + 0.5f;
                    float a = ((Z[1] - Z[2]) * (qx - X[2]) + (X[2] - X[1]) * (qy - Z[2])) / d;
                    float b = ((Z[2] - Z[0]) * (qx - X[2]) + (X[0] - X[2]) * (qy - Z[2])) / d, c = 1 - a - b;
                    if (a < -0.002f || b < -0.002f || c < -0.002f) continue;
                    int u = (int) (a * ua + b * ub + c * uc), v = (int) (a * va + b * vb + c * vc);
                    if (sea) { u = Math.floorMod(u, T.w); v = Math.floorMod(v, T.h); }
                    else { u = Math.max(0, Math.min(T.w - 1, u)); v = Math.max(0, Math.min(T.h - 1, v)); }
                    int col = T.px[v * T.w + u];
                    if (sea) {                                     // the deeper the darker, and all of it blue
                        float f = Math.max(0, Math.min(1, ((a * Y[0] + b * Y[1] + c * Y[2]) / s + 5400) / 6400)) * 0.9f + 0.75f;
                        px[y * W + x] = Math.min(255, (int) ((col >> 16 & 0xFF) * f * 0.75f)) << 16 | Math.min(255, (int) ((col >> 8 & 0xFF) * f)) << 8
                                | Math.min(255, (int) ((col & 0xFF) * f * 1.3f));
                        continue;
                    }
                    px[y * W + x] = Math.min(255, (int) ((col >> 16 & 0xFF) * li)) << 16 | Math.min(255, (int) ((col >> 8 & 0xFF) * li)) << 8
                            | Math.min(255, (int) ((col & 0xFF) * li));
                }
        }
    }
}
