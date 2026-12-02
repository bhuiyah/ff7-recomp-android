package com.ff7recomp;

import android.util.Log;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.xml.parsers.DocumentBuilderFactory;
import org.json.JSONArray;
import org.json.JSONObject;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * The mods the launcher manages: every .iro archive and folder in files/mods, in the
 * player's priority order (first wins, as in 7th Heaven), each enabled or not, with its
 * option choices. Saved as files/mods/profile.xml, which the game's mod overlay reads at
 * boot (src/mods/mods.h); disabled mods stay in the file so order and options survive.
 */
final class ModLibrary {
    private static final String TAG = "FF7Recomp";

    static { System.loadLibrary("ff7launcher"); }
    private static native String nativeModInfo(String path);
    private static native String nativeConflicts(String profilePath);
    private static native byte[] nativeModFile(String path, String name);

    static final class Option {
        String id, name, type, description;
        int defaultValue;
        final List<Integer> valueIds = new ArrayList<>();
        final List<String> valueNames = new ArrayList<>();
        final List<String> valuePreviews = new ArrayList<>();   // each choice's picture in the mod ("" = none; #94)
        boolean hasPreviews() { for (String p : valuePreviews) if (!p.isEmpty()) return true; return false; }
        /** The picture for a value, or "". */
        String previewFor(int value) {
            for (int k = 0; k < valueIds.size() && k < valuePreviews.size(); k++) if (valueIds.get(k) == value) return valuePreviews.get(k);
            return "";
        }
    }

    static final class Mod {
        String file;                 // name in files/mods (archive or folder)
        boolean enabled;
        final Map<String, Integer> chosen = new LinkedHashMap<>();   // option id -> value
        // from mod.xml
        String name, author, version, category, description, kind, error;
        /** mod.xml's category says it restyles the user interface (fonts, menus, windows). */
        boolean isUi() { return error == null && category != null && category.trim().equalsIgnoreCase("User Interface"); }
        final List<Option> options = new ArrayList<>();
        final List<String> unsupported = new ArrayList<>();
        final List<String[]> ffnx = new ArrayList<>();        // [key, value, conditions "id=v;id=v"]
        String id = "";                                        // mod.xml ID (lower case)
        final List<String[]> requires = new ArrayList<>();    // <Compatibility>: [mod id, why]
        final List<String[]> forbids = new ArrayList<>();
        // <OrderConstraints>: mod ids this one must be above / below (lower case)
        final List<String> orderBefore = new ArrayList<>(), orderAfter = new ArrayList<>();
        // hext patches as the last game run applied them (mods/hext_status.txt, written by
        // src/host/ff7_hext.cpp); null if the mod had none or the game has not run with it
        String hext;
        boolean hextProblem;
        // mod.xml not read yet: load(true) left it for the background read (GitHub #57)
        boolean pending;                                   // a file stopped, or a code patch had no effect

        /** Trimmed (ModTrimmer, GitHub #106): the option values its files were cut down to, which
         *  stay chosen whatever a profile or setup says; null if not trimmed. */
        Map<String, Integer> locked;
        void lock(Map<String, Integer> values) {
            locked = values;
            if (values != null) { chosen.clear(); chosen.putAll(values); }
        }

        String title() { return name != null && !name.isEmpty() ? name : file; }
        int value(Option o) {
            Integer v = chosen.get(o.id.toLowerCase(Locale.ROOT));
            return v != null ? v : o.defaultValue;
        }
        /** An FFNxConfig entry's conditions ("id=v;id=v", from its attributes) all hold, as
         *  7th Heaven applies them: an option that does not exist never matches. */
        boolean optionsMatch(String when) {
            if (when == null || when.isEmpty()) return true;
            for (String c : when.split(";")) {
                int eq = c.indexOf('=');
                if (eq <= 0) continue;
                String id = c.substring(0, eq).trim(), want = c.substring(eq + 1).trim();
                Option found = null;
                for (Option o : options) if (o.id.equalsIgnoreCase(id)) found = o;
                if (found == null) return false;
                try { if (value(found) != Integer.parseInt(want)) return false; }
                catch (NumberFormatException e) { return false; }
            }
            return true;
        }
    }

    final File dir, profile;
    /** Named mod lists (2.0): files/profiles/<name>.xml; the active one is mirrored as profile.xml. */
    final File profilesDir;
    // Replaced whole (never emptied and refilled) and copy-on-write: the conflict check reads it
    // on a background thread while the launcher reloads it.
    volatile List<Mod> mods = new java.util.concurrent.CopyOnWriteArrayList<>();

    ModLibrary(File filesDir) {
        dir = new File(filesDir, "mods");
        profile = new File(dir, "profile.xml");
        profilesDir = new File(filesDir, "profiles");   // not under mods/: a folder there is a mod
        dir.mkdirs();
    }

    // Each mod's nativeModInfo answer, by path, with the size and time it was read at (GitHub #57).
    // Opening every archive again on each launcher refresh took many seconds with a large library
    // on an SD card, on the UI thread (Android's "isn't responding"). Process-wide: every
    // ModLibrary (launcher, download queue) shares it.
    private static final Map<String, String[]> INFO = new java.util.concurrent.ConcurrentHashMap<>();

    /** What changes when a mod is replaced: an archive's size and time; a folder's own time
     *  (entries added or removed) and its mod.xml's. */
    static String stamp(File f) {
        if (f.isDirectory()) {
            File x = new File(f, "mod.xml");
            if (!x.isFile()) x = new File(f, "Mod.xml");
            return "d" + f.lastModified() + "/" + x.length() + "/" + x.lastModified();
        }
        return "f" + f.length() + "/" + f.lastModified();
    }

    /** The mod's info JSON: from the cache when the file is unchanged, else read (slow: it
     *  opens the archive) unless `onlyCached`, which returns null instead. */
    private static String info(File f, boolean onlyCached) {
        String key = f.getAbsolutePath(), st = stamp(f);
        String[] c = INFO.get(key);
        if (c != null && c[0].equals(st)) return c[1];
        if (onlyCached) return null;
        String json = nativeModInfo(key);
        INFO.put(key, new String[] { st, json });
        return json;
    }

    /** Read every mod in the folder that is not cached yet (on a background thread). */
    void warm() {
        File[] files = dir.listFiles();
        if (files != null) for (File f : files) {
            String n = f.getName();
            if (f.isDirectory() || n.toLowerCase(Locale.ROOT).endsWith(".iro")) info(f, false);
        }
    }

    /** Re-read the folder and the saved profile. New mods are added at the end, disabled. */
    void load() { load(false); }

    /** As load(); with `onlyCached` (the UI thread), mods whose info is not cached are listed
     *  by file name and marked pending instead of opened. False if any is pending: warm() and
     *  load again. */
    boolean load(boolean onlyCached) {
        List<Mod> loaded = new ArrayList<>();
        Map<String, Mod> saved = new LinkedHashMap<>();
        if (profile.exists()) {
            try {
                Document doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(profile);
                NodeList list = doc.getElementsByTagName("Mod");
                for (int i = 0; i < list.getLength(); i++) {
                    Element e = (Element) list.item(i);
                    Mod m = new Mod();
                    m.file = e.getAttribute("Path");
                    m.enabled = !"false".equalsIgnoreCase(e.getAttribute("Enabled")) && !"0".equals(e.getAttribute("Enabled"));
                    NodeList opts = e.getElementsByTagName("Option");
                    for (int k = 0; k < opts.getLength(); k++) {
                        Element o = (Element) opts.item(k);
                        try { m.chosen.put(o.getAttribute("ID").toLowerCase(Locale.ROOT), Integer.parseInt(o.getAttribute("Value"))); }
                        catch (NumberFormatException ignored) { }
                    }
                    saved.put(m.file.toLowerCase(Locale.ROOT), m);
                }
            } catch (Exception ex) {
                Log.w(TAG, "profile.xml unreadable, starting fresh: " + ex);
            }
        }
        List<String> present = new ArrayList<>();
        File[] files = dir.listFiles();
        if (files != null) for (File f : files) {
            String n = f.getName();
            if (f.isDirectory() || n.toLowerCase(Locale.ROOT).endsWith(".iro")) present.add(n);
        }
        for (Mod m : saved.values()) {                        // saved order first
            for (String p : present) if (p.equalsIgnoreCase(m.file)) { m.file = p; loaded.add(m); break; }
        }
        List<Mod> added = new ArrayList<>();
        for (String p : present) {                             // then anything new
            if (saved.containsKey(p.toLowerCase(Locale.ROOT))) continue;
            Mod m = new Mod();
            m.file = p;
            loaded.add(m);
            added.add(m);
        }
        boolean complete = true;
        for (Mod m : loaded) if (!readInfo(m, onlyCached)) complete = false;
        // A new user interface mod goes above the content loaded: its fonts and menu textures
        // pair with its own hext (the letter widths), so a content mod above it that ships the
        // game's fonts too (Echo-S) would draw them with the wrong widths. 7th Heaven's
        // catalog order puts interface loaded first as well.
        for (Mod m : added) {
            if (!m.isUi()) continue;
            int at = firstContent(loaded);
            if (at < 0 || at >= loaded.indexOf(m)) continue;
            loaded.remove(m);
            loaded.add(at, m);
        }
        ModTrimmer.lockAll(dir, loaded);
        mods = new java.util.concurrent.CopyOnWriteArrayList<>(loaded);
        readHextStatus();
        return complete;
    }

    /** One line per mod from the last run's hext_status.txt (TSV: mod, file, state, data,
     *  lifted, interpreted, without effect). */
    private void readHextStatus() {
        File f = new File(dir, "hext_status.txt");
        if (!f.isFile()) return;
        Map<String, int[]> sums = new LinkedHashMap<>();       // mod -> files, data, lifted, interpreted, none, problems
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(
                new java.io.FileInputStream(f), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                String[] t = line.split("\t");
                if (t.length < 7) continue;
                int[] s = sums.computeIfAbsent(t[0].toLowerCase(Locale.ROOT), k -> new int[6]);
                s[0]++;
                for (int i = 0; i < 4; i++) {
                    try { s[1 + i] += Integer.parseInt(t[3 + i]); } catch (NumberFormatException ignored) { }
                }
                if (!t[2].equals("applied") && !t[2].equals("delayed")) s[5]++;
            }
        } catch (Exception ex) {
            Log.w(TAG, "hext_status.txt unreadable: " + ex);
            return;
        }
        for (Mod m : mods) {
            int[] s = sums.get(m.file.toLowerCase(Locale.ROOT));
            if (s == null) continue;
            StringBuilder b = new StringBuilder();
            b.append(s[0]).append(s[0] == 1 ? " hext patch" : " hext patches");
            List<String> parts = new ArrayList<>();
            if (s[1] > 0) parts.add(s[1] + " data");
            if (s[2] > 0) parts.add(s[2] + " code lifted");
            if (s[3] > 0) parts.add(s[3] + " code interpreted");
            if (s[4] > 0) parts.add(s[4] + " code without effect");
            if (s[5] > 0) parts.add(s[5] + (s[5] == 1 ? " file stopped early" : " files stopped early"));
            if (!parts.isEmpty()) b.append(": ").append(String.join(", ", parts));
            b.append(" (last run)");
            m.hext = b.toString();
            m.hextProblem = s[4] > 0 || s[5] > 0;
        }
    }

    /** False if `onlyCached` and the info is not cached (the mod is left pending). */
    private boolean readInfo(Mod m, boolean onlyCached) {
        try {
            String info = info(new File(dir, m.file), onlyCached);
            if (info == null) { m.pending = true; return false; }
            JSONObject j = new JSONObject(info);
            m.error = j.optString("error", null);
            if (m.error != null) return true;
            m.kind = j.optString("kind");
            m.name = j.optString("name");
            m.author = j.optString("author");
            m.version = j.optString("version");
            m.category = j.optString("category");
            m.description = j.optString("description");
            m.id = j.optString("id").toLowerCase(Locale.ROOT);
            JSONArray rq = j.optJSONArray("requires");
            for (int i = 0; rq != null && i < rq.length(); i++)
                m.requires.add(new String[] { rq.getJSONObject(i).optString("id"), rq.getJSONObject(i).optString("why") });
            JSONArray fb = j.optJSONArray("forbids");
            for (int i = 0; fb != null && i < fb.length(); i++)
                m.forbids.add(new String[] { fb.getJSONObject(i).optString("id"), fb.getJSONObject(i).optString("why") });
            JSONArray ob = j.optJSONArray("before"), oa = j.optJSONArray("after");
            for (int i = 0; ob != null && i < ob.length(); i++) m.orderBefore.add(ob.optString(i).toLowerCase(Locale.ROOT));
            for (int i = 0; oa != null && i < oa.length(); i++) m.orderAfter.add(oa.optString(i).toLowerCase(Locale.ROOT));
            JSONArray opts = j.optJSONArray("options");
            for (int i = 0; opts != null && i < opts.length(); i++) {
                JSONObject o = opts.getJSONObject(i);
                Option op = new Option();
                op.id = o.optString("id");
                op.name = o.optString("name", op.id);
                op.type = o.optString("type");
                op.description = o.optString("description");
                op.defaultValue = o.optInt("default");
                JSONArray vals = o.optJSONArray("values");
                for (int k = 0; vals != null && k < vals.length(); k++) {
                    op.valueIds.add(vals.getJSONObject(k).optInt("value"));
                    op.valueNames.add(vals.getJSONObject(k).optString("name"));
                    op.valuePreviews.add(vals.getJSONObject(k).optString("preview"));
                }
                m.options.add(op);
            }
            JSONArray un = j.optJSONArray("unsupported");
            for (int i = 0; un != null && i < un.length(); i++) m.unsupported.add(un.getString(i));
            JSONArray fx = j.optJSONArray("ffnx");
            for (int i = 0; fx != null && i < fx.length(); i++)
                m.ffnx.add(new String[] { fx.getJSONObject(i).optString("key"), fx.getJSONObject(i).optString("value"),
                                          fx.getJSONObject(i).optString("when") });
        } catch (Exception ex) {
            m.error = ex.toString();
        }
        return true;
    }

    /** The saved profile's enabled mods loaded as the game loads them: the game files two of
     *  them both replace, and their Compatibility declarations (src/mods ff7_mods_conflicts_json). */
    JSONObject conflicts() {
        try { return new JSONObject(nativeConflicts(profile.getAbsolutePath())); }
        catch (Exception e) { Log.w(TAG, "conflict check failed: " + e); return null; }
    }

    /** A file from inside a mod (e.g. an option's preview picture, #94), or null. Slow: it opens
     *  the archive; not on the UI thread. */
    byte[] modFile(Mod m, String name) {
        try { return nativeModFile(new File(dir, m.file).getAbsolutePath(), name); }
        catch (Throwable t) { Log.w(TAG, "mod file " + name + ": " + t); return null; }
    }

    Mod byFile(String file) {
        for (Mod m : mods) if (m.file.equalsIgnoreCase(file)) return m;
        return null;
    }

    /** The first mod that is not a user interface mod, or -1. */
    private static int firstContent(List<Mod> mods) {
        for (int i = 0; i < mods.size(); i++) if (!mods.get(i).isUi()) return i;
        return -1;
    }

    /** User interface mods above all others, each group keeping its order. True if it changed. */
    boolean interfaceFirst() {
        List<Mod> ui = new ArrayList<>(), rest = new ArrayList<>();
        for (Mod m : mods) (m.isUi() ? ui : rest).add(m);
        List<Mod> now = new ArrayList<>(ui);
        now.addAll(rest);
        if (now.equals(mods)) return false;
        mods = new java.util.concurrent.CopyOnWriteArrayList<>(now);
        return true;
    }

    void move(int index, int delta) {
        int to = index + delta;
        if (index < 0 || index >= mods.size() || to < 0 || to >= mods.size()) return;
        mods.add(to, mods.remove(index));
    }

    // 7th Heaven's category load order (AppCore ModLoadOrder.Orders); anything else is "Unknown"
    private static final String[] CATEGORY_ORDER = { "Miscellaneous", "Animations", "Battle Models", "Battle Textures",
            "Field Models", "Field Textures", "Gameplay", "Media", "Minigames", "Spell Textures", "User Interface",
            "World Models", "World Textures", "Shaders", "Unknown" };

    static int categoryRank(String category) {
        if (category != null)
            for (int i = 0; i < CATEGORY_ORDER.length; i++)
                if (CATEGORY_ORDER[i].equalsIgnoreCase(category.trim())) return i;
        return CATEGORY_ORDER.length - 1;
    }

    /** 7th Heaven's Auto-sort (MyModsViewModel.AutoSortBasedOnCategory): by category in its load
     *  order, then by name; then each mod in turn moved below the mods its mod.xml says it goes
     *  after and above the ones it goes before. `catalogCategory` fills in a category mod.xml lacks.
     *  True if the order changed. */
    boolean autoSort(java.util.function.Function<Mod, String> catalogCategory) {
        List<Mod> sorted = new ArrayList<>(mods);
        java.util.function.Function<Mod, String> cat = m -> {
            String c = m.category;
            if ((c == null || c.trim().isEmpty()) && catalogCategory != null) c = catalogCategory.apply(m);
            return c;
        };
        sorted.sort((a, b) -> {
            int c = Integer.compare(categoryRank(cat.apply(a)), categoryRank(cat.apply(b)));
            return c != 0 ? c : a.title().compareToIgnoreCase(b.title());
        });
        for (Mod m : new ArrayList<>(sorted)) {
            if (m.id == null || m.id.isEmpty()) continue;
            for (String after : m.orderAfter) {
                int other = indexOfId(sorted, after), me = sorted.indexOf(m);
                if (other < 0 || other <= me) continue;
                sorted.remove(me);
                sorted.add(other, m);                  // the other shifted up one: m lands below it
            }
            for (String before : m.orderBefore) {
                int other = indexOfId(sorted, before), me = sorted.indexOf(m);
                if (other < 0 || other >= me) continue;
                sorted.remove(me);
                sorted.add(other, m);                  // m lands just above it
            }
        }
        if (sorted.equals(new ArrayList<>(mods))) return false;
        mods = new java.util.concurrent.CopyOnWriteArrayList<>(sorted);
        return true;
    }

    private static int indexOfId(List<Mod> list, String id) {
        for (int i = 0; i < list.size(); i++) if (id.equalsIgnoreCase(list.get(i).id)) return i;
        return -1;
    }

    int enabledCount() {
        int n = 0;
        for (Mod m : mods) if (m.enabled && m.error == null) n++;
        return n;
    }

    /** The game language (en, fr, de, es): mods pick their files for it (7th Heaven's Language). */
    String language = "en";

    /** Write profile.xml and the active profile's own copy. */
    void save() throws Exception {
        writeMods();
        saveActiveProfile();
    }

    /** Write profile.xml (atomically: a half-written profile would drop every mod). */
    private void writeMods() throws Exception {
        File tmp = new File(dir, "profile.xml.part");
        try (Writer w = new OutputStreamWriter(new FileOutputStream(tmp), StandardCharsets.UTF_8)) {
            w.write("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<Profile Language=\"" + xml(language) + "\">\n");
            for (Mod m : mods) {
                w.write("  <Mod Path=\"" + xml(m.file) + "\" Enabled=\"" + (m.enabled ? "true" : "false") + "\"");
                if (m.chosen.isEmpty()) { w.write("/>\n"); continue; }
                w.write(">\n");
                for (Map.Entry<String, Integer> e : m.chosen.entrySet())
                    w.write("    <Option ID=\"" + xml(e.getKey()) + "\" Value=\"" + e.getValue() + "\"/>\n");
                w.write("  </Mod>\n");
            }
            w.write("</Profile>\n");
        }
        if (!tmp.renameTo(profile)) throw new java.io.IOException("cannot replace " + profile);
    }

    // ------------------------------------------------------------------ profiles (2.0)
    static final String DEFAULT_PROFILE = "Default";

    /** One line of a profile: an installed mod (path), or one a ready-made setup is still
     *  waiting to download (catalog id and name, no path yet). */
    static final class Entry {
        String path = "", id = "", name = "";
        boolean enabled;
        final Map<String, Integer> chosen = new LinkedHashMap<>();
        boolean waiting() { return path.isEmpty(); }
    }

    String activeProfile() {
        try {
            String n = new String(java.nio.file.Files.readAllBytes(new File(profilesDir, "active.txt").toPath()), StandardCharsets.UTF_8).trim();
            if (!n.isEmpty()) return n;
        } catch (Exception ignored) { }
        return DEFAULT_PROFILE;
    }

    private void setActive(String name) throws Exception {
        profilesDir.mkdirs();
        writeAtomic(new File(profilesDir, "active.txt"), name + "\n");
    }

    File profileFile(String name) {
        String f = name.replaceAll("[^\\p{L}\\p{N} _.()\\[\\]-]", "_").trim();
        if (f.isEmpty() || f.startsWith(".")) f = "_" + f;
        return new File(profilesDir, f + ".xml");
    }

    /** Every profile's name, the active one included (it may not be written yet). */
    List<String> profileNames() {
        List<String> out = new ArrayList<>();
        File[] fs = profilesDir.listFiles();
        if (fs != null) for (File f : fs) {
            if (!f.getName().endsWith(".xml")) continue;
            String n = profileName(f);
            if (n != null && !containsIgnoreCase(out, n)) out.add(n);
        }
        String a = activeProfile();
        if (!containsIgnoreCase(out, a)) out.add(a);
        out.sort(String::compareToIgnoreCase);
        return out;
    }

    static boolean containsIgnoreCase(List<String> l, String s) {
        for (String x : l) if (x.equalsIgnoreCase(s)) return true;
        return false;
    }

    private static String profileName(File f) {
        try {
            Document doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(f);
            String n = doc.getDocumentElement().getAttribute("Name");
            return n.isEmpty() ? null : n;
        } catch (Exception e) {
            return null;
        }
    }

    static List<Entry> readProfile(File f) {
        List<Entry> out = new ArrayList<>();
        if (!f.isFile()) return out;
        try {
            Document doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(f);
            NodeList list = doc.getElementsByTagName("Mod");
            for (int i = 0; i < list.getLength(); i++) {
                Element e = (Element) list.item(i);
                Entry x = new Entry();
                x.path = e.getAttribute("Path");
                x.id = e.getAttribute("ID").toLowerCase(Locale.ROOT);
                x.name = e.getAttribute("Name");
                x.enabled = "true".equalsIgnoreCase(e.getAttribute("Enabled"));
                NodeList opts = e.getElementsByTagName("Option");
                for (int k = 0; k < opts.getLength(); k++) {
                    Element o = (Element) opts.item(k);
                    try { x.chosen.put(o.getAttribute("ID").toLowerCase(Locale.ROOT), Integer.parseInt(o.getAttribute("Value"))); }
                    catch (NumberFormatException ignored) { }
                }
                if (!x.path.isEmpty() || !x.id.isEmpty()) out.add(x);
            }
        } catch (Exception e) {
            Log.w(TAG, "profile " + f.getName() + " unreadable: " + e);
        }
        return out;
    }

    void writeProfile(String name, List<Entry> entries) throws Exception {
        profilesDir.mkdirs();
        StringBuilder w = new StringBuilder("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<Profile Name=\"" + xml(name) + "\">\n");
        for (Entry e : entries) {
            w.append("  <Mod");
            if (!e.path.isEmpty()) w.append(" Path=\"").append(xml(e.path)).append('"');
            if (!e.id.isEmpty()) w.append(" ID=\"").append(xml(e.id)).append('"');
            if (!e.name.isEmpty()) w.append(" Name=\"").append(xml(e.name)).append('"');
            w.append(" Enabled=\"").append(e.enabled ? "true" : "false").append('"');
            if (e.chosen.isEmpty()) { w.append("/>\n"); continue; }
            w.append(">\n");
            for (Map.Entry<String, Integer> o : e.chosen.entrySet())
                w.append("    <Option ID=\"").append(xml(o.getKey())).append("\" Value=\"").append(o.getValue()).append("\"/>\n");
            w.append("  </Mod>\n");
        }
        w.append("</Profile>\n");
        writeAtomic(profileFile(name), w.toString());
    }

    private static void writeAtomic(File f, String text) throws Exception {
        File tmp = new File(f.getPath() + ".part");
        try (Writer w = new OutputStreamWriter(new FileOutputStream(tmp), StandardCharsets.UTF_8)) { w.write(text); }
        if (!tmp.renameTo(f)) throw new java.io.IOException("cannot replace " + f);
    }

    private static Entry entryOf(Mod m) {
        Entry e = new Entry();
        e.path = m.file;
        e.enabled = m.enabled;
        e.chosen.putAll(m.chosen);
        return e;
    }

    /** The active profile's file from the mod list as it is now; the mods it still waits for
     *  keep their place (after the line that was above them). */
    void saveActiveProfile() throws Exception {
        String name = activeProfile();
        List<Entry> old = readProfile(profileFile(name));
        List<Entry> now = new ArrayList<>();
        for (Mod m : mods) now.add(entryOf(m));
        for (int i = 0; i < old.size(); i++) {
            Entry w = old.get(i);
            if (!w.waiting()) continue;
            int at = 0;
            for (int k = i - 1; k >= 0; k--) {
                int idx = indexOf(now, old.get(k));
                if (idx >= 0) { at = idx + 1; break; }
            }
            now.add(at, w);
        }
        writeProfile(name, now);
    }

    private static int indexOf(List<Entry> l, Entry e) {
        for (int i = 0; i < l.size(); i++) {
            Entry x = l.get(i);
            if (!e.path.isEmpty() ? e.path.equalsIgnoreCase(x.path) : (x.waiting() && e.id.equalsIgnoreCase(x.id))) return i;
        }
        return -1;
    }

    /** The mods a profile still waits for (a ready-made setup's downloads). */
    List<Entry> waitingFor(String name) {
        List<Entry> out = new ArrayList<>();
        for (Entry e : readProfile(profileFile(name))) if (e.waiting()) out.add(e);
        return out;
    }

    /** Puts the list in a profile's order, states and options. A waiting entry whose mod is
     *  installed now (idToFile: catalog id -> file, may be null) takes its place and is written
     *  back with its file. Mods the profile never had go last, off. */
    private void apply(String name, List<Entry> entries, java.util.function.Function<String, String> idToFile) throws Exception {
        List<Mod> rest = new ArrayList<>(mods), placed = new ArrayList<>();
        boolean resolved = false;
        for (Entry e : entries) {
            String file = e.path;
            if (e.waiting() && idToFile != null && !e.id.isEmpty()) {
                String f = idToFile.apply(e.id);
                if (f != null) file = f;
            }
            if (file.isEmpty()) continue;
            Mod m = null;
            for (Mod x : rest) if (x.file.equalsIgnoreCase(file)) { m = x; break; }
            if (m == null) continue;
            boolean wasWaiting = e.waiting();
            if (wasWaiting) { e.path = m.file; resolved = true; }
            rest.remove(m);
            m.enabled = e.enabled;
            // a setup that sets no options leaves the mod's own; a saved profile has them all
            if (!wasWaiting || !e.chosen.isEmpty()) { m.chosen.clear(); m.chosen.putAll(e.chosen); }
            if (m.locked != null) m.lock(m.locked);           // trimmed: its options can't change (#106)
            placed.add(m);
        }
        for (Mod m : rest) { m.enabled = false; placed.add(m); }
        mods = new java.util.concurrent.CopyOnWriteArrayList<>(placed);
        if (resolved) writeProfile(name, entries);
    }

    /** Switches to another profile (the one left keeps its changes); a name with no file yet
     *  starts with every mod off. */
    void switchProfile(String name, java.util.function.Function<String, String> idToFile) throws Exception {
        saveActiveProfile();
        setActive(name);
        apply(name, readProfile(profileFile(name)), idToFile);
        save();
    }

    /** A new profile: a copy of the active one, or every mod off. Then it is the active one. */
    void newProfile(String name, boolean copy) throws Exception {
        saveActiveProfile();
        List<Entry> es = copy ? readProfile(profileFile(activeProfile())) : new ArrayList<>();
        if (!copy) for (Mod m : mods) { Entry e = entryOf(m); e.enabled = false; es.add(e); }
        writeProfile(name, es);
        setActive(name);
        apply(name, es, null);
        save();
    }

    void renameProfile(String from, String to) throws Exception {
        boolean active = from.equalsIgnoreCase(activeProfile());
        if (active) saveActiveProfile();
        File old = profileFile(from);
        writeProfile(to, readProfile(old));
        if (!old.equals(profileFile(to))) old.delete();
        if (active) setActive(to);
    }

    /** Deletes a profile that is not the active one. */
    void deleteProfile(String name) {
        if (name.equalsIgnoreCase(activeProfile())) return;
        profileFile(name).delete();
    }

    /** Writes a profile from a ready-made setup and switches to it: its mods first, in its
     *  order (installed ones by file, the rest waiting for their downloads), every other mod off. */
    void useSetup(String name, List<Entry> entries, java.util.function.Function<String, String> idToFile) throws Exception {
        saveActiveProfile();
        List<Entry> es = new ArrayList<>(entries);
        for (Mod m : mods) {
            boolean listed = false;
            for (Entry e : entries) {
                String f = !e.path.isEmpty() ? e.path : idToFile == null || e.id.isEmpty() ? null : idToFile.apply(e.id);
                if (f != null && f.equalsIgnoreCase(m.file)) listed = true;
            }
            if (listed) continue;
            Entry off = entryOf(m);
            off.enabled = false;
            es.add(off);
        }
        writeProfile(name, es);
        setActive(name);
        apply(name, es, idToFile);
        save();
    }

    /** A mod the download queue just installed. If the active profile waits for it (a
     *  setup), it takes that place, state and options: true. If another profile waits for
     *  it, it stays off here: true. Otherwise false (the caller switches it on). */
    boolean placeDownloaded(String catalogId, String file) throws Exception {
        String active = activeProfile();
        List<Entry> es = readProfile(profileFile(active));
        for (Entry e : es) if (e.waiting() && e.id.equalsIgnoreCase(catalogId)) {
            apply(active, es, id -> id.equalsIgnoreCase(catalogId) ? file : null);
            save();
            return true;
        }
        File[] fs = profilesDir.listFiles();
        if (fs != null) for (File f : fs) {
            if (!f.getName().endsWith(".xml") || f.equals(profileFile(active))) continue;
            for (Entry e : readProfile(f)) if (e.waiting() && e.id.equalsIgnoreCase(catalogId)) return true;
        }
        return false;
    }

    private static String xml(String s) {
        return s.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
