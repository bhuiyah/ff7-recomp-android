package com.ff7recomp;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.FilterInputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * RetroArch shader presets (.slangp) for the Vulkan (GitHub #114) and OpenGL ES (#125) renderers. The game runs them
 * through librashader (src/ffnx_port/slang.cpp), which reads slang/settings.txt:
 *   preset=&lt;absolute path&gt;
 *   param &lt;name&gt;=&lt;value&gt;
 * Presets live under files/shaders: libretro's own pack (downloaded here, into shaders/slang) and
 * any folder the player copies in (Android/data/com.ff7recomp/files/shaders/...).
 */
final class SlangShaders {
    /** libretro's slang shader pack, the one RetroArch's online updater downloads. */
    static final String PACK_URL = "https://buildbot.libretro.com/assets/frontend/shaders_slang.zip";

    private SlangShaders() {}

    static File dir(File files) { return new File(files, "slang"); }
    static File root(File files) { return new File(files, "shaders"); }
    static File pack(File files) { return new File(root(files), "slang"); }
    static boolean havePack(File files) { return new File(pack(files), "crt").isDirectory(); }

    /** One parameter a preset's shaders declare (#pragma parameter). */
    static final class Param {
        final String name, desc;
        final float initial, min, max, step;
        Param(String name, String desc, float initial, float min, float max, float step) {
            this.name = name; this.desc = desc; this.initial = initial; this.min = min; this.max = max; this.step = step;
        }
    }

    /** Every .slangp under shaders/, as paths relative to it, sorted. */
    static List<String> presets(File files) {
        List<String> out = new ArrayList<>();
        File r = root(files);
        walk(r, r.getAbsolutePath().length() + 1, out, 0);
        Collections.sort(out, String.CASE_INSENSITIVE_ORDER);
        return out;
    }

    private static void walk(File d, int cut, List<String> out, int depth) {
        File[] l = d.listFiles();
        if (l == null || depth > 8) return;
        for (File f : l) {
            if (f.isDirectory()) walk(f, cut, out, depth + 1);
            else if (f.getName().toLowerCase(Locale.ROOT).endsWith(".slangp")) out.add(f.getAbsolutePath().substring(cut));
        }
    }

    /** A short name for a preset path: "crt / crt-royale". */
    static String label(String rel) {
        String s = rel.replace('\\', '/');
        if (s.startsWith("slang/")) s = s.substring(6);
        if (s.toLowerCase(Locale.ROOT).endsWith(".slangp")) s = s.substring(0, s.length() - 7);
        return s.replace("/", " / ");
    }

    // ---- download ----

    /** Downloads and unpacks libretro's pack into shaders/slang. Returns null, or what went wrong. */
    static String download(File files, Consumer<String> progress) {
        File dest = pack(files);
        File tmp = new File(root(files), "slang.part");
        deleteTree(tmp);
        if (!tmp.mkdirs()) return "could not make " + tmp;
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(PACK_URL).openConnection();
            c.setConnectTimeout(20000);
            c.setReadTimeout(60000);
            c.setRequestProperty("User-Agent", "FF7Recomp");
            int code = c.getResponseCode();
            if (code != 200) return "the server answered " + code;
            final long total = c.getContentLengthLong();
            final long[] got = {0};
            final long[] shown = {0};
            InputStream counted = new FilterInputStream(c.getInputStream()) {
                @Override public int read(byte[] b, int off, int len) throws IOException {
                    int n = super.read(b, off, len);
                    if (n > 0) {
                        got[0] += n;
                        if (got[0] - shown[0] > (1 << 20)) {
                            shown[0] = got[0];
                            progress.accept("Downloading RetroArch shaders: " + (got[0] >> 20) + (total > 0 ? " of " + (total >> 20) : "") + " MB");
                        }
                    }
                    return n;
                }
            };
            String base = tmp.getCanonicalPath() + File.separator;
            int count = 0;
            try (ZipInputStream z = new ZipInputStream(counted)) {
                byte[] buf = new byte[65536];
                for (ZipEntry e; (e = z.getNextEntry()) != null; ) {
                    File out = new File(tmp, e.getName());
                    if (!out.getCanonicalPath().startsWith(base)) continue;   // no paths out of the folder
                    if (e.isDirectory()) { out.mkdirs(); continue; }
                    File p = out.getParentFile();
                    if (p != null) p.mkdirs();
                    try (OutputStream o = new FileOutputStream(out)) {
                        for (int n; (n = z.read(buf)) > 0; ) o.write(buf, 0, n);
                    }
                    count++;
                }
            }
            if (count == 0) return "the download was empty";
            // the zip may hold the pack at its top or in one folder
            File top = tmp;
            File[] l = tmp.listFiles();
            if (!new File(tmp, "crt").isDirectory() && l != null && l.length == 1 && l[0].isDirectory()) top = l[0];
            deleteTree(dest);
            if (!top.renameTo(dest)) return "could not move the shaders into place";
            deleteTree(tmp);
            return null;
        } catch (IOException e) {
            return e.getMessage() == null ? e.toString() : e.getMessage();
        } finally {
            if (c != null) c.disconnect();
            deleteTree(tmp);
        }
    }

    static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        File[] l = f.listFiles();
        if (l != null) for (File x : l) deleteTree(x);
        f.delete();
    }

    // ---- parameters ----

    private static final Pattern PRAGMA = Pattern.compile(
        "^\\s*#pragma\\s+parameter\\s+(\\w+)\\s+\"([^\"]*)\"\\s+([-+0-9.eE]+)\\s+([-+0-9.eE]+)\\s+([-+0-9.eE]+)(?:\\s+([-+0-9.eE]+))?");
    private static final Pattern INCLUDE = Pattern.compile("^\\s*#include\\s+\"([^\"]+)\"");
    private static final Pattern KEYVAL = Pattern.compile("^\\s*(\\w+)\\s*=\\s*\"?([^\"#;]*)\"?");

    /** The preset's parameters, in its shaders' order, with the preset's own values as initial. */
    static List<Param> params(File preset) {
        Map<String, String> keys = new LinkedHashMap<>();
        Map<String, File> from = new java.util.HashMap<>();
        readPreset(preset, keys, from, 0);
        Map<String, Param> found = new LinkedHashMap<>();
        Set<String> seen = new HashSet<>();
        int n = parseInt(keys.get("shaders"), 0);
        for (int i = 0; i < n; i++) {
            String s = keys.get("shader" + i);
            File base = from.get("shader" + i);
            if (s == null || base == null) continue;
            scan(resolve(base.getParentFile(), s), found, seen, 0);
        }
        List<Param> out = new ArrayList<>();
        for (Param p : found.values()) {
            String v = keys.get(p.name);
            float init = p.initial;
            if (v != null) try { init = Float.parseFloat(v.trim()); } catch (NumberFormatException ignored) {}
            out.add(new Param(p.name, p.desc, init, p.min, p.max, p.step));
        }
        return out;
    }

    // keys of a preset and the presets it #references (theirs first, its own override them), and
    // the preset file each key came from (shader paths are relative to it)
    private static void readPreset(File f, Map<String, String> keys, Map<String, File> from, int depth) {
        if (depth > 8) return;
        List<String> lines = lines(f);
        for (String line : lines) {
            Matcher r = Pattern.compile("^\\s*#reference\\s+\"([^\"]+)\"").matcher(line);
            if (r.find()) readPreset(resolve(f.getParentFile(), r.group(1)), keys, from, depth + 1);
        }
        for (String line : lines) {
            if (line.trim().startsWith("#")) continue;
            Matcher m = KEYVAL.matcher(line);
            if (m.find()) {
                keys.put(m.group(1), m.group(2).trim());
                from.put(m.group(1), f);
            }
        }
    }

    private static void scan(File shader, Map<String, Param> found, Set<String> seen, int depth) {
        if (depth > 16 || !seen.add(shader.getAbsolutePath())) return;
        for (String line : lines(shader)) {
            Matcher m = PRAGMA.matcher(line);
            if (m.find()) {
                if (found.containsKey(m.group(1))) continue;
                try {
                    float step = m.group(6) != null ? Float.parseFloat(m.group(6)) : 0f;
                    found.put(m.group(1), new Param(m.group(1), m.group(2).trim(), Float.parseFloat(m.group(3)),
                                                     Float.parseFloat(m.group(4)), Float.parseFloat(m.group(5)), step));
                } catch (NumberFormatException ignored) {}
                continue;
            }
            Matcher inc = INCLUDE.matcher(line);
            if (inc.find()) scan(resolve(shader.getParentFile(), inc.group(1)), found, seen, depth + 1);
        }
    }

    private static File resolve(File dir, String rel) {
        File f = new File(rel);
        return f.isAbsolute() ? f : new File(dir, rel);
    }

    private static int parseInt(String s, int d) {
        try { return s == null ? d : Integer.parseInt(s.trim()); } catch (NumberFormatException e) { return d; }
    }

    private static List<String> lines(File f) {
        List<String> out = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            for (String l; (l = r.readLine()) != null; ) out.add(l);
        } catch (IOException ignored) {}
        return out;
    }

    // ---- what the game reads ----

    /** Writes slang/settings.txt for the next run: the preset and the changed parameters, or nothing. */
    static void write(File files, String presetRel, Map<String, Float> changed) {
        File d = dir(files);
        d.mkdirs();
        File s = new File(d, "settings.txt");
        new File(d, "status.txt").delete();
        if (presetRel == null || presetRel.isEmpty()) { s.delete(); return; }
        File preset = new File(root(files), presetRel);
        if (!preset.isFile()) { s.delete(); return; }
        StringBuilder b = new StringBuilder("preset=").append(preset.getAbsolutePath()).append('\n');
        if (changed != null) for (Map.Entry<String, Float> e : changed.entrySet())
            b.append("param ").append(e.getKey()).append('=').append(e.getValue()).append('\n');
        try (OutputStream o = new FileOutputStream(s)) { o.write(b.toString().getBytes(StandardCharsets.UTF_8)); }
        catch (IOException ignored) {}
    }

    /** What the game said about the preset last time ("on", or why it is off), or null. */
    static String[] lastStatus(File files) {
        List<String> l = lines(new File(dir(files), "status.txt"));
        if (l.isEmpty()) return null;
        return new String[] { l.get(0), l.size() > 1 ? l.get(1) : "", l.size() > 2 ? l.get(2) : "" };
    }

    // changed parameters are kept in prefs as "name=value;name=value" per preset
    static Map<String, Float> decode(String s) {
        Map<String, Float> m = new LinkedHashMap<>();
        if (s == null) return m;
        for (String kv : s.split(";")) {
            int i = kv.indexOf('=');
            if (i <= 0) continue;
            try { m.put(kv.substring(0, i), Float.parseFloat(kv.substring(i + 1))); } catch (NumberFormatException ignored) {}
        }
        return m;
    }

    static String encode(Map<String, Float> m) {
        StringBuilder b = new StringBuilder();
        for (Map.Entry<String, Float> e : m.entrySet()) {
            if (b.length() > 0) b.append(';');
            b.append(e.getKey()).append('=').append(e.getValue());
        }
        return b.toString();
    }
}
