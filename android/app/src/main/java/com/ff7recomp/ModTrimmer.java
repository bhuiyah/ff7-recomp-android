package com.ff7recomp;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import org.json.JSONObject;

/**
 * Mod Trimmer (GitHub #106): deletes, for good, the files of a mod that its chosen options never
 * use (src/android/mod_trim.cpp decides which and rewrites an .iro safely). A trimmed mod's
 * options are locked to the values it was trimmed with: they are kept in files/mods/trimmed.json
 * with the mod's stamp, so a mod installed again (updated, or replaced by hand) is no longer
 * marked trimmed and its options are free again.
 */
final class ModTrimmer {
    static { System.loadLibrary("ff7launcher"); }
    private static native String nativeTrim(String path, String[] ids, int[] values, String modsDir, boolean run);
    private static native long[] nativeProgress();
    static native void nativeCancel();

    /** What trimming the mod with these options would remove (run = false), or remove it. Slow. */
    static JSONObject trim(File mod, Map<String, Integer> options, boolean run) {
        String[] ids = new String[options.size()];
        int[] vals = new int[options.size()];
        int i = 0;
        for (Map.Entry<String, Integer> e : options.entrySet()) { ids[i] = e.getKey(); vals[i] = e.getValue(); i++; }
        File tmp = new File(mod.getPath() + ".trimming");      // left by a trim the system stopped
        if (run && tmp.isFile()) tmp.delete();
        try {
            return new JSONObject(nativeTrim(mod.getAbsolutePath(), ids, vals, mod.getParentFile().getAbsolutePath(), run));
        } catch (Exception e) {
            JSONObject j = new JSONObject();
            try { j.put("error", String.valueOf(e)); } catch (Exception ignored) { }
            return j;
        }
    }

    /** { done, total } of the running trim. */
    static long[] progress() { return nativeProgress(); }

    // ------------------------------------------------------------------ trimmed.json
    private static File store(File modsDir) { return new File(modsDir, "trimmed.json"); }

    private static JSONObject read(File modsDir) {
        try {
            File f = store(modsDir);
            if (!f.isFile()) return new JSONObject();
            return new JSONObject(new String(java.nio.file.Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private static void write(File modsDir, JSONObject j) throws Exception {
        File tmp = new File(modsDir, "trimmed.json.part");
        java.nio.file.Files.write(tmp.toPath(), j.toString(1).getBytes(StandardCharsets.UTF_8));
        if (!tmp.renameTo(store(modsDir))) throw new java.io.IOException("cannot write trimmed.json");
    }

    /** The option values the mod was trimmed with, or null if it is not trimmed (or was
     *  installed again since). */
    static Map<String, Integer> locked(File modsDir, String file) { return locked(read(modsDir), modsDir, file); }

    /** locked() for every mod of the list, reading trimmed.json once. */
    static void lockAll(File modsDir, java.util.List<ModLibrary.Mod> mods) {
        if (!store(modsDir).isFile()) { for (ModLibrary.Mod m : mods) m.locked = null; return; }
        JSONObject all = read(modsDir);
        for (ModLibrary.Mod m : mods) m.lock(locked(all, modsDir, m.file));
    }

    private static Map<String, Integer> locked(JSONObject all, File modsDir, String file) {
        JSONObject j = all.optJSONObject(file.toLowerCase(Locale.ROOT));
        if (j == null || !j.optString("stamp").equals(ModLibrary.stamp(new File(modsDir, file)))) return null;
        Map<String, Integer> out = new LinkedHashMap<>();
        JSONObject o = j.optJSONObject("options");
        if (o != null) for (Iterator<String> it = o.keys(); it.hasNext(); ) {
            String k = it.next();
            out.put(k, o.optInt(k));
        }
        return out;
    }

    /** Mark the mod trimmed with these (full: every option's value) options. */
    static synchronized void mark(File modsDir, String file, Map<String, Integer> options, long bytes) throws Exception {
        JSONObject all = read(modsDir), j = new JSONObject(), o = new JSONObject();
        for (Map.Entry<String, Integer> e : options.entrySet()) o.put(e.getKey().toLowerCase(Locale.ROOT), (int) e.getValue());
        j.put("stamp", ModLibrary.stamp(new File(modsDir, file)));
        j.put("options", o);
        j.put("bytes", bytes);
        j.put("when", System.currentTimeMillis());
        all.put(file.toLowerCase(Locale.ROOT), j);
        write(modsDir, all);
    }

    /** Drop the mod's mark (it was removed). */
    static synchronized void forget(File modsDir, String file) {
        JSONObject all = read(modsDir);
        if (all.remove(file.toLowerCase(Locale.ROOT)) == null) return;
        try {
            if (all.length() == 0) store(modsDir).delete();
            else write(modsDir, all);
        } catch (Exception ignored) { }
    }

    static String size(long b) {
        if (b >= 1_000_000_000L) return String.format(Locale.ROOT, "%.1f GB", b / 1e9);
        if (b >= 1_000_000L) return String.format(Locale.ROOT, "%.0f MB", b / 1e6);
        return String.format(Locale.ROOT, "%.0f KB", Math.max(1, b / 1e3));
    }
}
