package com.ff7recomp;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Locale;

/**
 * The game's save files, game/save/save00.ff7 ... save09.ff7 ("Save 1" ... "Save 10" in the
 * Continue menu): a short description of each, moving one to another number (swapping when
 * that number is in use) and deleting one. A deleted file is kept as the last copy in
 * {@code trash} (save-trash/saveNN.ff7) rather than lost outright.
 */
final class SaveFiles {
    static final int FILES = PsxSaves.FILES;

    private SaveFiles() {}

    static File file(File saveDir, int n) {
        return new File(saveDir, String.format(Locale.ROOT, "save%02d.ff7", n - 1));
    }

    /** "3 saves · Cloud · Sector 7 Slums", or null when Save n does not exist. */
    static String describe(File saveDir, int n) {
        File f = file(saveDir, n);
        if (!f.isFile()) return null;
        byte[] b;
        try { b = Files.readAllBytes(f.toPath()); } catch (IOException e) { return "Cannot be read"; }
        if (!PsxSaves.isPcSave(b)) return "Not a FINAL FANTASY VII save file (" + b.length + " bytes)";
        int used = 0, first = -1;
        for (int s = 0; s < 15; s++) if (PsxSaves.slotUsed(b, s)) { used++; if (first < 0) first = s; }
        if (used == 0) return "Empty";
        StringBuilder sb = new StringBuilder(used + (used == 1 ? " save" : " saves"));
        int at = PsxSaves.PC_HEADER + first * PsxSaves.SLOT;
        String name = text(b, at + 0x08, 16), place = text(b, at + 0x28, 32);
        int level = b[at + 0x04] & 0xFF;
        if (!name.isEmpty()) sb.append("  ·  ").append(name).append(level > 0 ? " Lv " + level : "");
        if (!place.isEmpty()) sb.append("  ·  ").append(place);
        return sb.toString();
    }

    /** FF7 text (0x00 = ' ', ASCII less 0x20; 0xFF ends it), printable ASCII only. */
    static String text(byte[] b, int at, int len) {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < len && at + i < b.length; i++) {
            int c = b[at + i] & 0xFF;
            if (c == 0xFF) break;
            if (c + 0x20 < 0x7F) s.append((char) (c + 0x20));
        }
        return s.toString().trim();
    }

    /** Moves Save from to Save to; when Save to exists the two swap. */
    static void move(File saveDir, int from, int to) throws IOException {
        if (from == to) return;
        check(from); check(to);
        File a = file(saveDir, from), b = file(saveDir, to);
        if (!a.isFile()) throw new IOException("Save " + from + " does not exist");
        if (b.exists()) {
            File tmp = new File(saveDir, "swap.tmp");
            tmp.delete();
            if (!b.renameTo(tmp)) throw new IOException("cannot move Save " + to);
            if (!a.renameTo(b)) { tmp.renameTo(b); throw new IOException("cannot move Save " + from); }
            if (!tmp.renameTo(a)) throw new IOException("cannot move Save " + to + " to Save " + from);
        } else if (!a.renameTo(b)) {
            throw new IOException("cannot move Save " + from);
        }
        long now = System.currentTimeMillis();   // both count as changed for Steam Cloud saves
        a.setLastModified(now);
        b.setLastModified(now);
    }

    /** Deletes Save n, keeping it as trash/saveNN.ff7 (replacing an older deleted copy). */
    static void delete(File saveDir, int n, File trash) throws IOException {
        check(n);
        File f = file(saveDir, n);
        if (!f.isFile()) return;
        trash.mkdirs();
        File keep = new File(trash, f.getName());
        keep.delete();
        if (!f.renameTo(keep)) {
            Files.copy(f.toPath(), keep.toPath());
            if (!f.delete()) throw new IOException("cannot delete Save " + n);
        }
    }

    private static void check(int n) throws IOException {
        if (n < 1 || n > FILES) throw new IOException("no Save " + n);
    }
}
