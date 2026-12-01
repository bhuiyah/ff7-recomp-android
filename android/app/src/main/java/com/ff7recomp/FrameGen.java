package com.ff7recomp;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;

/**
 * Frame generation (FF8Recomp #8): in-between frames made by Lossless Scaling's shaders, which come
 * from the player's own Lossless.dll (src/ffnx_port/framegen.cpp reads them). It is copied to
 * <files>/framegen and never part of FF7Recomp.
 */
final class FrameGen {
    static final int APP = 993090;                 // Lossless Scaling on Steam

    private FrameGen() {}

    static File dir(File files) { return new File(files, "framegen"); }
    static File dll(File files) { return new File(dir(files), "Lossless.dll"); }

    /** Where a file of Lossless Scaling's depot goes under framegen, or null when frame generation does not read it. */
    static String depotTarget(String depotName) {
        String n = depotName.replace('\\', '/').toLowerCase(java.util.Locale.ROOT);
        n = n.substring(n.lastIndexOf('/') + 1);
        return n.equals("lossless.dll") ? "Lossless.dll" : null;
    }

    /**
     * Lossless Scaling's branches on Steam, in the order tried (FF8Recomp #26). Its newer releases
     * (the beta in December 2026, and its Steam China copy) leave the Vulkan shaders out of
     * Lossless.dll: they went to lsfg-vk.dll, made for lsfg-vk 2's new engine, which this one is
     * not. The "lsfg-vk" and "legacy_3.1" branches still have a Lossless.dll with them.
     */
    static final String[] BRANCHES = { "public", "lsfg-vk", "legacy_3.1" };

    /** Lossless.dll from the player's Steam, from the first branch whose copy has the shaders. Returns what is wrong, or null. */
    static String fromSteam(SteamLink link, File files, SteamFiles.Progress p, String[] branches) throws Exception {
        File tmp = new File(dir(files), "steam");
        String first = null;
        try {
            for (String b : branches) {
                GameBuild.deleteTree(tmp);
                SteamFiles sf = new SteamFiles(link);
                sf.losslessBranch = b;
                String err;
                try { err = sf.downloadLossless(tmp, p, new java.util.concurrent.atomic.AtomicBoolean()); }
                catch (IOException e) { err = e.getMessage(); }
                if (err == null) try (InputStream in = new FileInputStream(new File(tmp, "Lossless.dll"))) { err = install(in, files); }
                android.util.Log.i("FF7FrameGen", "Lossless.dll from Steam's " + b + ": " + (err == null ? "added" : err));
                if (err == null) return null;
                if (first == null) first = err;
                if (err.startsWith("this Steam account")) break;
            }
            return first;
        } finally { GameBuild.deleteTree(tmp); }
    }

    /** Copies a picked file in, if it is a Lossless.dll with the Vulkan shaders. Returns what is wrong, or null. */
    static String install(InputStream in, File files) throws IOException {
        dir(files).mkdirs();
        File tmp = new File(dir(files), "Lossless.dll.new");
        try (OutputStream o = new FileOutputStream(tmp)) {
            byte[] b = new byte[1 << 16];
            long total = 0;
            for (int n; (n = in.read(b)) > 0; ) {
                if ((total += n) > 64L << 20) { o.close(); tmp.delete(); return "that file is too big to be Lossless.dll"; }
                o.write(b, 0, n);
            }
        }
        String bad = check(tmp);
        if (bad != null) { tmp.delete(); return bad; }
        File to = dll(files);
        to.delete();
        if (!tmp.renameTo(to)) throw new IOException("cannot write " + to.getName());
        return null;
    }

    /** null, or why this file cannot be used. */
    static String check(File f) {
        try (RandomAccessFile r = new RandomAccessFile(f, "r")) {
            if (u16(r, 0) != 0x5A4D) return "that is not Lossless.dll";
            long pe = u32(r, 0x3C);
            if (u32(r, pe) != 0x4550) return "that is not Lossless.dll";
            int sections = u16(r, pe + 6), opt = u16(r, pe + 20);
            long dir = pe + 24 + (u16(r, pe + 24) == 0x20B ? 112 : 96) + 16, sec = pe + 24 + opt;
            long rva = u32(r, dir), root = -1;
            for (int i = 0; i < sections && root < 0; i++) {
                long s = sec + 40L * i, va = u32(r, s + 12), raw = u32(r, s + 16);
                if (rva >= va && rva < va + raw) root = u32(r, s + 20) + rva - va;
            }
            if (rva == 0 || root < 0) return "that is not Lossless.dll (it has no resources)";
            boolean[] have = new boolean[48];
            int low = 0, old = 0;   // lsfg-vk.dll's shaders are numbered 1-98; Lossless.dll's resources start at 101
            int n = u16(r, root + 12) + u16(r, root + 14);
            for (int i = 0; i < n; i++) {
                long off = u32(r, root + 20 + 8L * i);
                if (u32(r, root + 16 + 8L * i) != 10 || off >> 31 == 0) continue;
                long d = root + (off & 0x7FFFFFFFL);
                int m = u16(r, d + 12) + u16(r, d + 14);
                for (int k = 0; k < m; k++) {
                    long id = u32(r, d + 16 + 8L * k);
                    if (id >= 353 && id <= 400) have[(int) id - 353] = true;
                    if (id >= 1 && id <= 98) low++;
                    if (id >= 101 && id <= 400) old++;
                }
            }
            if (low >= 90 && old == 0)
                return "that is lsfg-vk.dll. FF7Recomp needs Lossless.dll, from the same Lossless Scaling folder";
            for (boolean h : have)
                if (!h) return "this Lossless.dll is from a Lossless Scaling version without the Vulkan shaders FF7Recomp uses "
                        + "(they moved to lsfg-vk.dll, which FF7Recomp cannot use yet). Get Lossless.dll from your Steam here, "
                        + "which picks a version that has them, or in Steam on a PC set Lossless Scaling's Properties > Betas "
                        + "to \"lsfg-vk\" and import that Lossless.dll";
            return null;
        } catch (IOException e) {
            return "that is not Lossless.dll (" + e.getMessage() + ")";
        }
    }

    private static int u16(RandomAccessFile r, long at) throws IOException {
        r.seek(at);
        int a = r.read(), b = r.read();
        if ((a | b) < 0) throw new IOException("it ends early");
        return a | b << 8;
    }

    private static long u32(RandomAccessFile r, long at) throws IOException {
        return u16(r, at) | (long) u16(r, at + 2) << 16;
    }

    /** The frame rates it adds to: those where the game draws fewer than 60 a second somewhere. */
    static boolean useful(int fps) { return fps != 3 && fps != 4; }

    /** What the game reads when it starts. */
    static void write(File files, boolean on) {
        File d = dir(files);
        if (!on && !d.isDirectory()) return;
        d.mkdirs();
        try (OutputStream o = new FileOutputStream(new File(d, "settings.txt"))) {
            o.write(((on ? "on=1\n" : "on=0\n") + "flow=0.60\n").getBytes(StandardCharsets.US_ASCII));
        } catch (IOException e) {
            android.util.Log.w("FF7FrameGen", "settings: " + e);
        }
    }
}
