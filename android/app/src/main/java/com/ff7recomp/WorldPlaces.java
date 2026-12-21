package com.ff7recomp;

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
    static final int TOWN = 0, PLACE = 1, HIDDEN = 2;

    static final class Place {
        final String name; final int x, z, kind;          // world units, as WorldMap; no name: a second way in
        Place(String name, int x, int z, int kind) { this.name = name; this.x = x; this.z = z; this.kind = kind; }
    }

    /** By importance: the first have the first choice of where their name goes. */
    static final Place[] ALL = {
        new Place("Costa del Sol", 140866, 124836, TOWN),
        new Place("North Corel", 109336, 125402, TOWN),
        new Place("Nibelheim", 92529, 136291, TOWN),
        new Place("Midgar", 185586, 120033, TOWN),
        new Place("Kalm", 201654, 112270, TOWN),
        new Place("Junon", 169850, 146365, TOWN),
        new Place("Gold Saucer", 120632, 153561, TOWN),
        new Place("Gongaga", 112913, 182638, TOWN),
        new Place("Cosmo Canyon", 87246, 170237, TOWN),
        new Place("Rocket Town", 83785, 120734, TOWN),
        new Place("Wutai", 37926, 88475, TOWN),
        new Place("Icicle Inn", 129008, 72361, TOWN),
        new Place("Bone Village", 156388, 89287, TOWN),
        new Place("Mideel", 220157, 201688, TOWN),
        new Place("Chocobo Farm", 239232, 137552, TOWN),
        new Place("Fort Condor", 203335, 169535, TOWN),
        new Place("Temple of the Ancients", 169980, 182279, PLACE),
        new Place("Forgotten Capital", 162051, 81136, PLACE),
        new Place("Mythril Mine", 209488, 157305, PLACE),
        new Place("Northern Crater", 131073, 36767, PLACE),
        new Place("Mt. Nibel", 94085, 125896, PLACE),
        new Place("Mt. Corel", 112984, 121747, PLACE),
        new Place("Great Glacier", 136857, 53522, PLACE),
        new Place("Ancient Forest", 92960, 179731, PLACE),
        new Place("Chocobo Sage", 146134, 70381, HIDDEN),
        new Place("Corel Valley Cave", 158238, 71426, HIDDEN),
        new Place("Weapon Seller", 129280, 173309, HIDDEN),
        new Place("Old Man's House", 198725, 133446, HIDDEN),
        new Place("Waterfall Cave", 102194, 141174, HIDDEN),
        new Place("Materia Cave", 263725, 13193, HIDDEN),
        new Place("Materia Cave", 116259, 109022, HIDDEN),
        new Place("Materia Cave", 53675, 128295, HIDDEN),
        new Place("Materia Cave", 274268, 140114, HIDDEN),
        new Place("", 214150, 153661, PLACE),              // the Mythril Mine's other end
        new Place("", 88079, 132445, PLACE),               // Mt. Nibel's
    };

    private WorldPlaces() {}

    /**
     * Where each name goes: {left, top} beside its mark (right, left, above, below, then the corners and slid along), null for no
     * mark in view, no name, or no room. sx, sy: the marks on the screen; w: the names' widths;
     * h: their height; r: a mark's radius; box: what may be drawn in; busy: what must stay free.
     */
    static float[][] names(float[] sx, float[] sy, float[] w, float h, float r, float[] box, List<float[]> busy) {
        int n = ALL.length;
        float[][] at = new float[n][];
        List<float[]> taken = new ArrayList<>(busy);
        for (int i = 0; i < n; i++) if (in(sx[i], sy[i], box)) taken.add(new float[] { sx[i] - r, sy[i] - r, sx[i] + r, sy[i] + r, i });
        for (int i = 0; i < n; i++) {
            if (!in(sx[i], sy[i], box) || ALL[i].name.isEmpty()) continue;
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
