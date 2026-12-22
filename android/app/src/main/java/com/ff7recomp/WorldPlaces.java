package com.ff7recomp;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * The towns and other places on the world map, for both world map views (DsView, CompanionView).
 * Where each is entered: the world map's script (world_us.lgp wm0.ev) gives, for a mesh and a
 * trigger, the entry of field.tbl it opens; the floor triangles of that mesh with that trigger
 * (wm0.map, bits 5-7 of the type byte, less 3) say where it is (docs/NOTES.md, 2.0.66).
 */
final class WorldPlaces {
    /** TOWN: named first; PLACE; HIDDEN: caves and huts off the road. */
    static final int TOWN = 0, PLACE = 1, HIDDEN = 2, SEA = 3, STORY = 4;   // SEA: under water; STORY: only when the story leads there

    static final class Place {
        final String name, key; final int x, z, kind;     // world units, as WorldMap; no name: a second way in
        final int from;                                   // the story's progress ("gm") by which everyone has been there; -1: optional
        final java.util.regex.Pattern fields;             // the fields that are the place (null: none of its own here)
        Place(String name, String key, int x, int z, int kind, int from, String fields) {
            this.name = name; this.key = key; this.x = x; this.z = z; this.kind = kind; this.from = from;
            this.fields = fields.isEmpty() ? null : java.util.regex.Pattern.compile("(?:" + fields + ").*");
        }
    }

    /** By importance: the first have the first choice of where their name goes. */
    static final Place[] ALL = {
        new Place("Costa del Sol", "costa", 140866, 124836, TOWN, 415, "del[1-3]"),
        new Place("North Corel", "ncorel", 109336, 125402, TOWN, 427, "ncorel"),
        new Place("Nibelheim", "nibel", 92529, 136291, TOWN, 535, "niv_|nivl_3"),
        new Place("Midgar", "midgar", 185586, 120033, TOWN, 0, ""),
        new Place("Kalm", "kalm", 201654, 112270, TOWN, 344, "elm"),
        new Place("Junon", "junon", 169850, 146365, TOWN, 388, "ujunon|jun"),
        new Place("Gold Saucer", "saucer", 120632, 153561, TOWN, 436, "gldst|gldgate"),
        new Place("Gongaga", "gongaga", 112913, 182638, TOWN, -1, "gonjun|gongaga"),
        new Place("Cosmo Canyon", "cosmo", 87246, 170237, TOWN, 493, "cos_btm|cosin"),
        new Place("Rocket Town", "rocket", 83785, 120734, TOWN, 535, "rckt"),
        new Place("Wutai", "wutai", 37926, 88475, TOWN, -1, "uutai"),
        new Place("Icicle Inn", "icicle", 129008, 72361, TOWN, 770, "snow$|snmin"),
        new Place("Bone Village", "bone", 156388, 89287, TOWN, 652, "bonevil"),
        new Place("Mideel", "mideel", 220157, 201688, TOWN, 1100, "itown"),
        new Place("Chocobo Farm", "farm", 239232, 137552, TOWN, -1, "farm|frcyo"),
        new Place("Fort Condor", "condor", 203335, 169535, TOWN, 1116, "condor|convil"),
        new Place("Temple of the Ancients", "temple", 169980, 182279, PLACE, 609, "jtempl$|jtmpin|kuro_"),
        new Place("Forgotten Capital", "capital", 162051, 81136, PLACE, 664, "lost|losin|loslake"),
        new Place("Mythril Mine", "mythril", 209488, 157305, PLACE, 387, "psdun"),
        new Place("Northern Crater", "crater", 131073, 36767, PLACE, 770, "trnad"),
        new Place("Mt. Nibel", "mtnibel", 94085, 125896, PLACE, 535, "mtnvl"),
        new Place("Mt. Corel", "mtcorel", 112984, 121747, PLACE, 422, "mtcrl"),
        new Place("Great Glacier", "glacier", 136857, 53522, PLACE, 770, "hyou|move_"),
        new Place("Ancient Forest", "forest", 92960, 179731, PLACE, -1, "anfrst"),
        new Place("Chocobo Sage", "sage", 146134, 70381, HIDDEN, -1, "zz3$"),
        new Place("Corel Valley Cave", "corelv", 158238, 71426, HIDDEN, 770, "sandun"),
        new Place("Weapon Seller", "weapon", 129280, 173309, HIDDEN, -1, "zz2$"),
        new Place("Old Man's House", "oldman", 198725, 133446, HIDDEN, -1, "zz1$"),
        new Place("Waterfall Cave", "water", 102194, 141174, HIDDEN, -1, "zz4$"),
        new Place("Materia Cave", "c8", 263725, 13193, HIDDEN, -1, "zz8$"),
        new Place("Materia Cave", "c6", 116259, 109022, HIDDEN, -1, "zz6$"),
        new Place("Materia Cave", "c5", 53675, 128295, HIDDEN, -1, "zz5$"),
        new Place("Materia Cave", "c7", 274268, 140114, HIDDEN, -1, "zz7$"),
        new Place("", "mythril", 214150, 153661, PLACE, 387, ""),              // the Mythril Mine's other end
        new Place("", "mtnibel", 88079, 132445, PLACE, 535, ""),               // Mt. Nibel's
        new Place("Sunken Gelnika", "gelnika", 132894, 154192, SEA, -1, "q[a-d]$"),
        new Place("", "key", 143996, 94815, STORY, -1, ""),
    };

    // ---- been there ---------------------------------------------------------------------------
    // Three signs, all of the game being played: the story's progress, the save's own flags
    // (companion.cpp "been"), and the places entered while the app was looking, kept with the play
    // time then: a game with less time on its clock (a new one, an older save) hasn't been there.

    private static String lastField = "";
    private static JSONObject lastState;
    private static final boolean[] been = new boolean[ALL.length];

    /** Which places this game has been to. s: the live state; keep: where visits are kept. */
    static boolean[] been(JSONObject s, SharedPreferences keep) {
        if (s == lastState) return been;
        lastState = s;
        int gm = s.optInt("gm", 0);
        long now = s.optLong("time");
        java.util.Set<String> flags = new java.util.HashSet<>();
        JSONArray b = s.optJSONArray("been");
        for (int i = 0; b != null && i < b.length(); i++) flags.add(b.optString(i));
        for (int i = 0; i < ALL.length; i++) {
            Place p = ALL[i];
            been[i] = p.from >= 0 && gm >= p.from || flags.contains(p.key) || keep.getLong("been." + p.key, Long.MAX_VALUE) <= now;
        }
        return been;
    }

    /** Called with every state: remembers a place when one of its fields is entered. */
    static void visit(JSONObject s, SharedPreferences keep) {
        JSONObject m = s.optJSONObject("map");
        String f = m == null ? "" : m.optString("id");
        if (f.isEmpty() || f.equals(lastField)) return;
        lastField = f;
        int gm = s.optInt("gm", 0);
        long now = s.optLong("time");
        if (gm < 341 || gm >= 353 && gm < 385) return;     // Midgar; Cloud's story of Nibelheim
        for (Place p : ALL) if (p.fields != null && p.fields.matcher(f).matches() && keep.getLong("been." + p.key, Long.MAX_VALUE) > now)
            keep.edit().putLong("been." + p.key, now).apply();
    }

    // ---- where the story goes next ------------------------------------------------------------
    // The Game Moments the field scripts set, and where: the next one's place (NOTES, 2.0.67).

    /** The places the story leads to from the world map now, by key. */
    static String[] next(JSONObject s, boolean[] been) {
        int gm = s.optInt("gm", 0);
        if (gm < 341) return NONE;
        if (gm < 344) return new String[] { "kalm" };
        if (gm < 385) return NONE;
        if (gm < 387) return new String[] { is("farm", been) ? "mythril" : "farm" };
        if (gm < 409) return new String[] { "junon" };
        if (gm < 415) return NONE;
        if (gm < 422) return new String[] { "mtcorel" };
        if (gm < 469) return new String[] { "ncorel" };
        if (gm < 523) return new String[] { "cosmo" };
        if (gm < 535) return new String[] { is("nibel", been) ? "rocket" : "nibel" };
        if (gm < 557) return new String[] { "rocket" };
        if (gm < 604) return new String[] { "ncorel" };                    // the ropeway to the Gold Saucer
        if (gm < 641) return new String[] { "temple" };
        if (gm < 652) return new String[] { "bone" };
        if (gm < 677) return new String[] { "capital" };
        if (gm < 770) return new String[] { "icicle" };
        if (gm < 1022) return NONE;
        if (gm < 1106) return new String[] { "mideel" };
        if (gm < 1116) return new String[] { "mtcorel", "condor" };
        if (gm < 1197) return new String[] { "mideel" };
        if (gm < 1299) return new String[] { "junon" };
        if (gm < 1318) return new String[] { "rocket" };
        if (gm < 1391) return new String[] { "cosmo" };
        if (gm < 1400) return new String[] { gm >= 1392 && gm < 1396 && !hasKey(s) ? "key" : "capital" };
        if (gm < 1612) return new String[] { "midgar" };
        return new String[] { "crater" };
    }
    private static final String[] NONE = {};
    private static boolean is(String key, boolean[] been) {
        for (int i = 0; i < ALL.length; i++) if (ALL[i].key.equals(key)) return been[i];
        return false;
    }
    private static boolean hasKey(JSONObject s) {
        JSONArray k = s.optJSONArray("keys");
        for (int i = 0; k != null && i < k.length(); i++) if (k.optString(i).contains("Ancients") && k.optString(i).startsWith("Key")) return true;
        return false;
    }
    /** The place of a key: its first entry. */
    static Place of(String key) { for (Place p : ALL) if (p.key.equals(key)) return p; return null; }

    /** Whether a place's mark shows on this map (sea: under water). */
    static boolean shown(Place p, boolean sea, JSONObject s) {
        return p.kind == STORY ? false : p.kind == SEA ? sea || s.optInt("gm") >= 1299 : !sea;
    }

    private WorldPlaces() {}

    /**
     * Where each name goes: {left, top} beside its mark (right, left, above, below, then the corners and slid along), null for no
     * mark in view, no name, or no room. sx, sy: the marks on the screen; w: the names' widths;
     * shown: the marks there are; named: those that may have their name; h: its height; r: a mark's radius; box: what may be drawn in; busy: what must stay free.
     */
    static float[][] names(float[] sx, float[] sy, float[] w, float h, float r, float[] box, List<float[]> busy, boolean[] shown, boolean[] named) {
        int n = ALL.length;
        float[][] at = new float[n][];
        List<float[]> taken = new ArrayList<>(busy);
        for (int i = 0; i < n; i++) if (shown[i] && in(sx[i], sy[i], box)) taken.add(new float[] { sx[i] - r, sy[i] - r, sx[i] + r, sy[i] + r, i });
        for (int i = 0; i < n; i++) {
            if (!shown[i] || !named[i] || !in(sx[i], sy[i], box) || ALL[i].name.isEmpty()) continue;
            for (int k = 0; k < 12 && at[i] == null; k++) {
                float x, y;
                if (k < 2) { x = k == 0 ? sx[i] + r * 1.6f : sx[i] - r * 1.6f - w[i]; y = sy[i] - h / 2; }
                else if (k < 4) { x = sx[i] - w[i] / 2; y = k == 2 ? sy[i] - r * 1.4f - h : sy[i] + r * 1.4f; }
                else if (k < 8) { x = k < 6 ? sx[i] + r * 1.1f : sx[i] - r * 1.1f - w[i]; y = k % 2 == 0 ? sy[i] + r * 0.3f : sy[i] - r * 0.3f - h; }
                else { x = k < 10 ? sx[i] - r * 2 : sx[i] + r * 2 - w[i]; y = k % 2 == 0 ? sy[i] + r * 1.4f : sy[i] - r * 1.4f - h; }
                if (x < box[0] || y < box[1] || x + w[i] > box[2] || y + h > box[3]) continue;
                boolean free = true;
                for (float[] t : taken) if ((t.length < 5 || t[4] != i) && x < t[2] && x + w[i] > t[0] && y < t[3] && y + h > t[1]) { free = false; break; }
                if (!free) continue;
                at[i] = new float[] { x, y };
                taken.add(new float[] { x - r / 2, y, x + w[i] + r / 2, y + h });
            }
        }
        return at;
    }
    private static boolean in(float x, float y, float[] b) { return x >= b[0] && y >= b[1] && x <= b[2] && y <= b[3]; }
}
