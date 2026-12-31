package com.ff7recomp;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Do mods get in each other's way?
 *
 * Before a download only the catalog is known (no file lists), so {@link #beforeInstall}
 * guesses from what the mods are: the same kind of replacement (two field model packs, two
 * soundtracks, two gameplay overhauls, ...), and the Forbid entries in the mod.xml of mods
 * already installed. After a download the real answer comes from {@link #report}: the
 * profile loaded exactly as the game loads it (ModLibrary.conflicts, src/mods), listing the
 * game files two enabled mods both replace -- the one higher in the list wins, as in the
 * game and in 7th Heaven -- and the mods' own Compatibility Require/Forbid declarations.
 */
final class ConflictChecker {

    static final class Warning {
        final String text;
        final boolean serious;     // declared incompatible, or two gameplay overhauls
        Warning(String text, boolean serious) { this.text = text; this.serious = serious; }
    }

    // ---- before downloading -----------------------------------------------------------------

    /** One side of a comparison: a catalog mod or an installed one. */
    private static final class Who {
        String id = "", name = "", category = "";
        final List<String> tags = new ArrayList<>();
        final List<String[]> forbids = new ArrayList<>();
        final Set<String> needs = new LinkedHashSet<>();
        boolean installed;
    }

    private static Who of(ModCatalog.Mod m) {
        Who w = new Who();
        w.id = m.id.toLowerCase(Locale.ROOT);
        w.name = m.name;
        w.category = m.category;
        w.tags.addAll(m.tags);
        for (String[] r : m.requirements) w.needs.add(r[0].toLowerCase(Locale.ROOT));
        return w;
    }

    private static Who of(ModLibrary.Mod m, ModCatalog catalog) {
        Who w = new Who();
        w.installed = true;
        w.id = m.id == null ? "" : m.id;
        w.name = m.title();
        w.category = m.category == null ? "" : m.category;
        ModCatalog.Installed in = catalog.installedByFile(m.file);
        ModCatalog.Mod cm = in == null ? null : catalog.byId(in.id);
        if (cm != null) {
            if (w.id.isEmpty()) w.id = cm.id.toLowerCase(Locale.ROOT);
            if (w.category.isEmpty()) w.category = cm.category;
            w.tags.addAll(cm.tags);
            for (String[] r : cm.requirements) w.needs.add(r[0].toLowerCase(Locale.ROOT));
        }
        w.forbids.addAll(m.forbids);
        for (String[] r : m.requires) w.needs.add(r[0].toLowerCase(Locale.ROOT));
        return w;
    }

    /** What a mod replaces, as far as its category, tags and name say. */
    private static Set<String> slots(Who w) {
        Set<String> s = new LinkedHashSet<>();
        String cat = w.category.toLowerCase(Locale.ROOT);
        StringBuilder words = new StringBuilder(w.name.toLowerCase(Locale.ROOT));
        for (String t : w.tags) words.append(' ').append(t.toLowerCase(Locale.ROOT));
        String k = words.toString();
        switch (cat) {
            case "gameplay": s.add("gameplay"); break;
            case "field models": s.add("field models"); break;
            case "battle models": s.add("battle models"); break;
            case "animations": s.add("animations"); break;
            case "field textures": s.add("field textures"); break;
            case "world textures": s.add("world map textures"); break;
            case "battle textures": s.add("battle textures"); break;
            case "spell textures": s.add(k.contains("limit") ? "limit break effects" : "spell effects"); break;
            case "minigames": s.add("minigames"); break;
            case "shaders": s.add("shaders"); break;
            default: break;
        }
        if (cat.equals("media") || cat.equals("miscellaneous") || cat.equals("user interface")) {
            if (k.matches(".*\\b(music|soundtrack|ost|arranged|remake|orchestra)\\b.*")) s.add("music");
            if (k.matches(".*\\b(fmv|movies?|videos?|cutscenes?)\\b.*")) s.add("movies");
            if (k.matches(".*\\b(voice|voices|voiced)\\b.*")) s.add("voices");
            if (k.matches(".*\\b(sfx|sounds?)\\b.*")) s.add("sound effects");
            if (k.matches(".*\\bavatars?\\b.*")) s.add("character portraits");
            if (k.matches(".*\\bfonts?\\b.*")) s.add("the font");
            if (k.matches(".*\\b(backgrounds?|menu)\\b.*") && cat.equals("user interface")) s.add("menu graphics");
        }
        return s;
    }

    private static String what(String slot) {
        switch (slot) {
            case "gameplay": return "game data (stats, enemies, items)";
            default: return slot;
        }
    }

    /**
     * Warnings for installing `wanted` (in order; requirements included) next to the enabled
     * mods in `lib`. A new mod goes to the bottom of the Mods list, so where files overlap the
     * mods already there win.
     */
    static List<Warning> beforeInstall(ModCatalog catalog, ModLibrary lib, List<ModCatalog.Mod> wanted) {
        List<Who> have = new ArrayList<>();
        for (ModLibrary.Mod m : lib.mods) if (m.enabled && m.error == null) have.add(of(m, catalog));
        List<Warning> out = new ArrayList<>();
        Set<String> said = new LinkedHashSet<>();
        for (ModCatalog.Mod cm : wanted) {
            Who c = of(cm);
            boolean update = false;
            for (Who h : have) if (!h.id.isEmpty() && h.id.equals(c.id)) update = true;
            if (update) continue;                               // an update replaces itself
            for (Who h : have) {
                if (h.needs.contains(c.id) || c.needs.contains(h.id)) continue;   // meant to go together
                for (String[] f : h.forbids)
                    if (f[0].equalsIgnoreCase(c.id) && said.add("F" + h.id + c.id))
                        out.add(new Warning(h.name + " says it does not work with " + c.name
                                + (f[1].isEmpty() ? "." : ": " + f[1]), true));
                Set<String> both = slots(c);
                both.retainAll(slots(h));
                for (String s : both) {
                    if (!said.add(s + h.id + c.id)) continue;
                    if (s.equals("gameplay"))
                        out.add(new Warning(c.name + " and " + h.name + " both change the " + what(s)
                                + ". Two gameplay mods usually replace the same files, so one of them will mostly not apply"
                                + " -- use one unless " + c.name + "'s page says it works with " + h.name + ".", true));
                    else
                        out.add(new Warning(c.name + " and " + h.name + " both replace " + what(s) + ". "
                                + c.name + " goes to the bottom of your Mods list, so " + h.name
                                + "'s files win where they overlap (move " + c.name + " up to prefer it).", false));
                }
            }
            c.installed = true;
            have.add(c);                                        // the rest of the batch sees it
        }
        return out;
    }

    // ---- after downloading: the real file overlaps -------------------------------------------

    /** Friendly names for the folders the game's files live in (keys' first part). */
    static String area(String a) {
        switch (a.toLowerCase(Locale.ROOT)) {
            case "char": return "field models";
            case "battle": return "battle models and data";
            case "flevel": return "field maps";
            case "field": return "field files";
            case "kernel": return "game data";
            case "vgmstream": case "music": return "music";
            case "movies": return "movies";
            case "magic": return "spell effects";
            case "wm": case "world": return "world map";
            case "menu": return "menus";
            case "cr": return "credits";
            case "disc": return "disc change screens";
            case "snowboard-us": case "high-us": return "minigames";
            case "sfx": return "sound effects";
            case "voice": return "voice acting";
            case "ambient": return "ambient sound";
            case "textures": return "textures";
            case "high": case "chocobo": case "condor": case "coaster": case "snowboard": case "sub": case "minigame":
                return "minigames";
            case "exe": return "engine data";
            case "time": return "day/night";
            case "shaders": return "shaders";
            case "(root)": return "game folder files";
            default: return a;
        }
    }

    static final class Report {
        final List<Warning> lines = new ArrayList<>();
        int overlaps, problems;
        /** A content mod above a user interface mod hides that mod's menu textures. */
        boolean interfaceBelow;
        /** Overlaps by library file: winner, loser, friendly areas. */
        final List<String[]> pairs = new ArrayList<>();
        final List<List<String>> pairAreas = new ArrayList<>();
        /** Per library file: short notes for its row on the Mods page. */
        final java.util.Map<String, List<String>> perMod = new java.util.HashMap<>();
        void note(String file, String s) { perMod.computeIfAbsent(file.toLowerCase(Locale.ROOT), k -> new ArrayList<>()).add(s); }
    }

    /**
     * Options that need another mod, as their description says ("Full ESUI Theme. Enhanced
     * Stock UI mod required."): an option that is on while that mod is not enabled. Mods
     * write this only in prose, so the catalog's mod names are looked for in the text.
     * (Finishing Touch's UI Theme without Enhanced Stock UI jumps into code that mod supplies:
     * the game crashed at the New Game screen.)
     */
    static void optionNeeds(Report r, ModLibrary lib, ModCatalog catalog) {
        for (ModLibrary.Mod m : lib.mods) {
            if (!m.enabled || m.error != null) continue;
            for (ModLibrary.Option o : m.options) {
                if (m.value(o) == 0 || o.description == null) continue;
                String d = o.description.toLowerCase(Locale.ROOT);
                if (!d.contains("required") && !d.contains("requires") && !d.contains("needs ")) continue;
                for (ModCatalog.Mod cm : catalog.mods) {
                    String n = cm.name.toLowerCase(Locale.ROOT).replaceAll("\\[[^\\]]*\\]\\s*", "").trim();
                    if (n.length() < 6 || !d.contains(n)) continue;
                    // only a sentence that names it as a need, not one choice of several ("Requires
                    // either ESUI Field Icons enabled, or ECHOS or New Threat 2.0 for ...")
                    boolean needed = false;
                    for (String sentence : d.split("[.\\n*]+(\\s|$)")) {
                        if (!sentence.contains(n)) continue;
                        if (!sentence.contains("requir") && !sentence.contains("needs ")) continue;
                        if (sentence.contains("either") || sentence.contains(" or ")) continue;
                        needed = true;
                    }
                    if (!needed) continue;
                    ModCatalog.Installed in = catalog.installedOf(cm);
                    boolean on = false;
                    if (in != null) for (ModLibrary.Mod x : lib.mods) if (x.enabled && x.file.equalsIgnoreCase(in.file)) on = true;
                    if (on) continue;
                    r.lines.add(0, new Warning(m.title() + ": the option \"" + o.name + "\" needs " + cm.name
                            + (in == null ? ", which is not installed" : ", which is not enabled")
                            + ". Turn the option off (Options) or " + (in == null ? "install" : "enable") + " it; without it the game may crash.", true));
                    r.note(m.file, "Option \"" + o.name + "\" needs " + cm.name);
                    r.problems++;
                }
            }
        }
    }

    /**
     * A user interface mod below a content mod whose menu textures win over its own (Echo-S
     * ships the game's fonts too): the interface mod's hext still sets the letter widths for
     * its own font, so the text is drawn squeezed. Interface mods belong above.
     */
    static void interfaceOrder(Report r, ModLibrary lib) {
        for (int i = 0; i < r.pairs.size(); i++) {
            String[] p = r.pairs.get(i);
            ModLibrary.Mod w = lib.byFile(p[0]), l = lib.byFile(p[1]);
            if (w == null || l == null || w.isUi() || !l.isUi()) continue;
            List<String> a = r.pairAreas.get(i);
            if (!a.contains("menus") && !a.contains("textures")) continue;
            r.lines.add(0, new Warning(p[2] + " is above " + p[3] + ", so its font replaces " + p[3]
                    + "'s while the letter spacing stays " + p[3] + "'s: text looks squeezed. Put interface mods first.", true));
            r.note(p[1], "Its menu textures are hidden by " + p[2] + ": move it up");
            r.problems++;
            r.interfaceBelow = true;
        }
    }

    private static final String ESUI = "2b49d831-6556-41df-9ddb-d1a6e937f548";
    private static final String CALEDOR = "72afef73-f6b8-43a4-9713-38efabb4de09";

    /**
     * Enhanced Stock UI with Caledor's Italian ReTranslation, whose stockUI option brings a menu
     * patch of its own (GitHub #172). Both keep code at 0x913A90 and change the same call: the
     * Italian patch puts `call 0x913A96` at 0x7152ED, then ESUI's 05-Item.txt writes 0x12 into its
     * address (0x7152EE), and the inventory calls into the middle of another routine and crashes.
     */
    static void menuPatches(Report r, ModLibrary lib) {
        ModLibrary.Mod ui = null, it = null;
        for (ModLibrary.Mod m : lib.mods) {
            if (!m.enabled || m.error != null) continue;
            if (ESUI.equalsIgnoreCase(m.id)) ui = m;
            if (CALEDOR.equalsIgnoreCase(m.id) && m.optionsMatch("stockUI=1")) it = m;
        }
        if (ui == null || it == null) return;
        r.lines.add(0, new Warning(ui.title() + " and " + it.title() + " both rewrite the game's menus, and the game crashes"
                + " when you open the inventory. Turn " + ui.title() + " off: " + it.title() + " has menus of its own.", true));
        r.note(ui.file, "Crashes the inventory together with " + it.title() + ": turn one of them off");
        r.note(it.file, "Crashes the inventory together with " + ui.title() + ": turn one of them off");
        r.problems++;
    }

    static Report report(JSONObject j, ModCatalog catalog) {
        Report r = new Report();
        if (j == null) return r;
        JSONArray mods = j.optJSONArray("mods");
        if (mods == null) return r;
        String[] file = new String[mods.length()], name = new String[mods.length()];
        for (int i = 0; i < mods.length(); i++) {
            file[i] = mods.optJSONObject(i).optString("file");
            name[i] = mods.optJSONObject(i).optString("name", file[i]);
        }
        JSONArray fb = j.optJSONArray("forbids");
        for (int i = 0; fb != null && i < fb.length(); i++) {
            JSONObject f = fb.optJSONObject(i);
            int a = f.optInt("mod"), b = f.optInt("other");
            String why = f.optString("why");
            r.lines.add(new Warning(name[a] + " says it does not work with " + name[b] + (why.isEmpty() ? "." : ": " + why), true));
            r.note(file[a], "Does not work with " + name[b]);
            r.note(file[b], name[a] + " does not work with it");
            r.problems++;
        }
        JSONArray rq = j.optJSONArray("requires");
        for (int i = 0; rq != null && i < rq.length(); i++) {
            JSONObject q = rq.optJSONObject(i);
            int a = q.optInt("mod");
            ModCatalog.Mod need = catalog.byId(q.optString("id"));
            String needName = need != null ? need.name : "another mod (" + q.optString("id") + ")";
            String why = q.optString("why");
            r.lines.add(new Warning(name[a] + " needs " + needName + ", which is not enabled" + (why.isEmpty() ? "." : ": " + why), true));
            r.note(file[a], "Needs " + needName);
            r.problems++;
        }
        // mods whose mod.xml says where they go relative to another (Finishing Touch above
        // Enhanced Stock UI): the game loads them that way whatever the list says, as 7th Heaven's sort does
        JSONArray ro = j.optJSONArray("reordered");
        for (int i = 0; ro != null && i < ro.length(); i++) {
            JSONObject o = ro.optJSONObject(i);
            int a = o.optInt("mod"), b = o.optInt("other");
            String where = o.optBoolean("below") ? "below " : "above ";
            r.lines.add(new Warning(name[a] + " must be " + where + name[b] + " (its own load order), so the game loads it there."
                    + " Move it " + where + name[b] + " in the list to match.", false));
            r.note(file[a], "Loaded " + where + name[b] + " (its load order)");
        }
        // options another mod's mod.xml sets for compatibility (as 7th Heaven does at launch)
        JSONArray st = j.optJSONArray("settings");
        for (int i = 0; st != null && i < st.length(); i++) {
            JSONObject o = st.optJSONObject(i);
            int a = o.optInt("mod");
            r.lines.add(new Warning(name[a] + ": \"" + o.optString("option") + "\" is set to \"" + o.optString("value")
                    + "\" in game, as another enabled mod asks for compatibility.", false));
            r.note(file[a], o.optString("option") + ": " + o.optString("value") + " (set by another mod)");
        }
        JSONArray ov = j.optJSONArray("overlaps");
        for (int i = 0; ov != null && i < ov.length(); i++) {
            JSONObject o = ov.optJSONObject(i);
            int w = o.optInt("winner"), l = o.optInt("loser"), n = o.optInt("files");
            List<String> areas = new ArrayList<>();
            JSONArray as = o.optJSONArray("areas");
            for (int k = 0; as != null && k < as.length(); k++) {
                String a = area(as.optJSONObject(k).optString("area"));
                if (!areas.contains(a)) areas.add(a);
            }
            String where = areas.isEmpty() ? "" : " (" + String.join(", ", areas) + ")";
            r.lines.add(new Warning(name[w] + " and " + name[l] + " both replace " + n + (n == 1 ? " game file" : " game files")
                    + where + ". " + name[w] + " is higher in the list, so its version is used"
                    + (o.optBoolean("conditional") ? " (some only at certain times)" : "") + ".", false));
            r.pairs.add(new String[] { file[w], file[l], name[w], name[l] });
            r.pairAreas.add(areas);
            r.note(file[w], "Overrides " + name[l] + " in " + n + (n == 1 ? " file" : " files"));
            r.note(file[l], n + (n == 1 ? " file" : " files") + " overridden by " + name[w]);
            r.overlaps++;
        }
        return r;
    }
}
