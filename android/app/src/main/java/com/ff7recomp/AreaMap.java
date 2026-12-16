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
 * 8 exit line (x1,z1,x2,z2), 9 wall (x1,z1,x2,z2), 10 hidden find, 11 something to look at. Exits are labelled with where they lead.
 * Map units: x right, z up. Read once per revision; CompanionView draws it every frame.
 */
final class AreaMap {
    static final class Mark {
        final int kind, sub, index; final float x, z, w, d; final String label;
        Mark(int kind, int sub, int index, float x, float z, float w, float d, String label) {
            this.kind = kind; this.sub = sub; this.index = index; this.x = x; this.z = z; this.w = w; this.d = d; this.label = label;
        }
    }

    int rev;
    String id = "", name = "";
    final Path floor = new Path(), walls = new Path();
    final List<Mark> marks = new ArrayList<>();
    final List<float[]> polys = new ArrayList<>();     // the floor's polygons (x, z pairs), for DsView
    final RectF bounds = new RectF();
    long loadedAt;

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
        float x0 = Float.MAX_VALUE, z0 = Float.MAX_VALUE, x1 = -Float.MAX_VALUE, z1 = -Float.MAX_VALUE;
        JSONArray s = g.optJSONArray("s");
        for (int i = 0; s != null && i < s.length(); i++) {
            JSONArray e = s.optJSONArray(i);
            if (e == null || e.length() < 2) continue;
            int kind = e.optInt(0), sub = e.optInt(1);
            String label = e.opt(e.length() - 1) instanceof String ? e.optString(e.length() - 1) : "";
            int nv = e.length() - 2 - (label.isEmpty() ? 0 : 1);
            if (kind == 0 && nv >= 6) {
                float[] poly = new float[nv / 2 * 2];
                polys.add(poly);
                for (int j = 0; j + 1 < nv; j += 2) {
                    poly[j] = e.optInt(2 + j);
                    poly[j + 1] = e.optInt(3 + j);
                    float x = e.optInt(2 + j), z = e.optInt(3 + j);
                    if (j == 0) floor.moveTo(x, z); else floor.lineTo(x, z);
                    x0 = Math.min(x0, x); x1 = Math.max(x1, x); z0 = Math.min(z0, z); z1 = Math.max(z1, z);
                }
                floor.close();
            } else if (kind == 9 && nv >= 4) {
                walls.moveTo(e.optInt(2), e.optInt(3));
                walls.lineTo(e.optInt(4), e.optInt(5));
            } else if (nv >= 4) {
                marks.add(new Mark(kind, sub, i, e.optInt(2), e.optInt(3), e.optInt(4), e.optInt(5), label));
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
