package com.ff7recomp;

import android.graphics.Path;
import android.graphics.RectF;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * The area map's geometry for the bottom screen (src/ffnx_port/areamap.cpp makes it on the device
 * from the field the game has loaded; the same JSON as the FF8 / FF9 ports):
 * {"rev":N,"id":"md1stin","name":"Platform","s":[[kind,sub,v...,"label"],...]}, kinds 0 floor
 * polygon, 4 exit box (x,z,w,d), 5 item (sub 0 item, 1 materia, 2 gil), 6 chest, 7 save point,
 * 8 exit line (x1,z1,x2,z2), 9 wall (x1,z1,x2,z2), 10 hidden find, 11 something to look at, 12 a ladder's end
 * (sub 1 up from here, 2 down), 13 a scene of the story waiting there. Exits are labelled with where they lead.
 * "lv" gives each shape's level and "levels" their heights: the floor in pieces that meet only by ladders or
 * jumps. Levels at about the same height make a group; the map draws the player's group, the rest faint.
 * Map units: x right, z up. Read once per revision; CompanionView draws it every frame.
 */
final class AreaMap {
    static final class Mark {
        final int kind, sub, index; final float x, z, w, d; final String label;
        int group = -1;                                  // its level's group, -1 none
        Mark(int kind, int sub, int index, float x, float z, float w, float d, String label) {
            this.kind = kind; this.sub = sub; this.index = index; this.x = x; this.z = z; this.w = w; this.d = d; this.label = label;
        }
    }

    int rev;
    String id = "", name = "";
    final Path floor = new Path(), walls = new Path();
    final List<Mark> marks = new ArrayList<>();
    final List<float[]> polys = new ArrayList<>();     // the floor's polygons (x, z pairs), for DsView
    final List<Integer> polyGroup = new ArrayList<>();  // each one's group
    /** Groups of levels at about the same height (one group: a flat map, as before). */
    int groups = 1;
    float[] groupMid = { 0 };                           // each group's middle height
    final List<Path> floors = new ArrayList<>(), wallsOf = new ArrayList<>();   // each group's floor and walls
    /** Whether group g is above (1), below (-1) or with (0) group of. */
    int above(int g, int of) {
        if (g < 0 || of < 0 || g == of) return 0;
        return groupMid[g] > groupMid[of] ? 1 : -1;
    }
    final RectF bounds = new RectF();
    long loadedAt;
    int[] levelGroup = new int[0];
    /** The group of the player's level (the snapshot's map.lv), -1 when not known. */
    int groupOf(int level) { return level >= 0 && level < levelGroup.length ? levelGroup[level] : -1; }

    void load(String json) {
        JSONObject g;
        try { g = new JSONObject(json); } catch (JSONException e) { return; }
        int r = g.optInt("rev");
        if (r == 0) return;
        rev = r;
        id = g.optString("id");
        name = g.optString("name");
        floor.reset();
        walls.reset();
        marks.clear();
        polys.clear();
        polyGroup.clear();
        floors.clear();
        wallsOf.clear();
        // levels into groups: height ranges that overlap (with 120 units to spare) are one group
        JSONArray lvs = g.optJSONArray("levels"), lvOf = g.optJSONArray("lv");
        int nl = lvs == null ? 0 : lvs.length();
        int[] grp = new int[nl];
        float[][] rg = new float[nl][2];
        for (int i = 0; i < nl; i++) { JSONArray r2 = lvs.optJSONArray(i); rg[i][0] = r2 == null ? 0 : r2.optInt(0); rg[i][1] = r2 == null ? 0 : r2.optInt(1); grp[i] = i; }
        for (boolean ch = true; ch; ) {
            ch = false;
            for (int i = 0; i < nl; i++) for (int j = 0; j < nl; j++)
                if (grp[i] != grp[j] && rg[i][0] - 120 <= rg[j][1] && rg[j][0] - 120 <= rg[i][1]) {
                    int a = Math.min(grp[i], grp[j]), b2 = Math.max(grp[i], grp[j]);
                    for (int k = 0; k < nl; k++) if (grp[k] == b2) grp[k] = a;
                    ch = true;
                }
        }
        java.util.Map<Integer, Integer> num = new java.util.HashMap<>();
        for (int i = 0; i < nl; i++) { Integer n = num.get(grp[i]); if (n == null) num.put(grp[i], n = num.size()); grp[i] = n; }
        groups = Math.max(1, num.size());
        groupMid = new float[groups];
        float[] lo = new float[groups], hi = new float[groups];
        java.util.Arrays.fill(lo, Float.MAX_VALUE); java.util.Arrays.fill(hi, -Float.MAX_VALUE);
        for (int i = 0; i < nl; i++) { lo[grp[i]] = Math.min(lo[grp[i]], rg[i][0]); hi[grp[i]] = Math.max(hi[grp[i]], rg[i][1]); }
        for (int k = 0; k < groups && nl > 0; k++) groupMid[k] = (lo[k] + hi[k]) / 2;
        levelGroup = grp;
        for (int k = 0; k < groups; k++) { floors.add(new Path()); wallsOf.add(new Path()); }
        float x0 = Float.MAX_VALUE, z0 = Float.MAX_VALUE, x1 = -Float.MAX_VALUE, z1 = -Float.MAX_VALUE;
        JSONArray s = g.optJSONArray("s");
        for (int i = 0; s != null && i < s.length(); i++) {
            JSONArray e = s.optJSONArray(i);
            if (e == null || e.length() < 2) continue;
            int kind = e.optInt(0), sub = e.optInt(1);
            String label = e.opt(e.length() - 1) instanceof String ? e.optString(e.length() - 1) : "";
            int nv = e.length() - 2 - (label.isEmpty() ? 0 : 1);
            int lv = lvOf == null ? -1 : lvOf.optInt(i, -1), gr = lv >= 0 && lv < nl ? grp[lv] : -1;
            if (kind == 0 && nv >= 6) {
                float[] poly = new float[nv / 2 * 2];
                polys.add(poly);
                polyGroup.add(gr);
                Path fp = floors.get(Math.max(0, gr));
                for (int j = 0; j + 1 < nv; j += 2) {
                    poly[j] = e.optInt(2 + j);
                    poly[j + 1] = e.optInt(3 + j);
                    float x = e.optInt(2 + j), z = e.optInt(3 + j);
                    if (j == 0) { floor.moveTo(x, z); fp.moveTo(x, z); } else { floor.lineTo(x, z); fp.lineTo(x, z); }
                    x0 = Math.min(x0, x); x1 = Math.max(x1, x); z0 = Math.min(z0, z); z1 = Math.max(z1, z);
                }
                floor.close();
                fp.close();
            } else if (kind == 9 && nv >= 4) {
                walls.moveTo(e.optInt(2), e.optInt(3));
                walls.lineTo(e.optInt(4), e.optInt(5));
                Path wp = wallsOf.get(Math.max(0, gr));
                wp.moveTo(e.optInt(2), e.optInt(3));
                wp.lineTo(e.optInt(4), e.optInt(5));
            } else if (nv >= 4) {
                Mark mk = new Mark(kind, sub, i, e.optInt(2), e.optInt(3), e.optInt(4), e.optInt(5), label);
                mk.group = gr;
                marks.add(mk);
            }
        }
        if (x0 > x1) { x0 = -500; x1 = 500; z0 = -500; z1 = 500; }
        // exits just off the walkmesh still in view
        for (Mark m : marks)
            if (m.kind == 4) { x0 = Math.min(x0, m.x); x1 = Math.max(x1, m.x + m.w); z0 = Math.min(z0, m.z); z1 = Math.max(z1, m.z + m.d); }
            else if (m.kind == 8) { x0 = Math.min(x0, Math.min(m.x, m.w)); x1 = Math.max(x1, Math.max(m.x, m.w)); z0 = Math.min(z0, Math.min(m.z, m.d)); z1 = Math.max(z1, Math.max(m.z, m.d)); }
        bounds.set(x0, z0, x1, z1);
        loadedAt = android.os.SystemClock.uptimeMillis();
    }
}
