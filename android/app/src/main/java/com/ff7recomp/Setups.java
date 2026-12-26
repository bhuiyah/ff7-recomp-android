package com.ff7recomp;

import android.content.Context;
import android.util.Log;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Ready-made setups (2.0): mod lists put together and tested on our device, each one a tap
 * away. A setup names catalog mods (7th Heaven catalog IDs) in load order, top first, with
 * option choices; using it makes a profile and downloads what is missing.
 *
 * The list ships in the app (assets/setups.json) and is refreshed from the repository with
 * the mod catalogs, so a new setup does not need a new release. Only catalog mods can be
 * named: a setup never points at a download of its own.
 */
final class Setups {
    private static final String TAG = "FF7Recomp";
    static final String URL = "https://raw.githubusercontent.com/bhuiyah/ff7-recomp-android/main/setups/setups.json";
    static final int FORMAT = 1;

    static final class Item {
        String catalogId, name;
        final java.util.Map<String, Integer> options = new java.util.LinkedHashMap<>();
    }

    static final class Setup {
        String id, name, summary, description, tested;
        final List<Item> mods = new ArrayList<>();
    }

    /** Replaced whole, never changed in place: the pages read it while refresh() runs on another thread (GitHub #165). */
    volatile List<Setup> list = java.util.Collections.emptyList();
    /** The community server's address (setups.json "community"), "" until it is open. */
    volatile String communityUrl = "";
    private final File cache;
    private final Context ctx;

    Setups(Context c, File filesDir) {
        ctx = c;
        cache = new File(new File(filesDir, "catalogs"), "setups.json");
        load();
    }

    /** The cached copy if it parses, else the one in the app. */
    void load() {
        List<Setup> next = new ArrayList<>();
        if (cache.isFile()) {
            try {
                String json = new String(java.nio.file.Files.readAllBytes(cache.toPath()), StandardCharsets.UTF_8);
                parse(json, next);
                if (!next.isEmpty()) { communityUrl = new JSONObject(json).optString("community", ""); list = next; return; }
            } catch (Exception e) {
                Log.w(TAG, "cached setups unreadable: " + e);
                next.clear();
            }
        }
        try (InputStream in = ctx.getAssets().open("setups.json")) {
            String json = new String(readAll(in), StandardCharsets.UTF_8);
            parse(json, next);
            communityUrl = new JSONObject(json).optString("community", "");
        } catch (Exception e) {
            Log.w(TAG, "bundled setups unreadable: " + e);
        }
        list = next;
    }

    /** Fetches the repository's list (with the catalogs' refresh). Null, or what went wrong. */
    String refresh() {
        try {
            String json = new String(ModDownloader.get(URL), StandardCharsets.UTF_8);
            List<Setup> check = new ArrayList<>();
            parse(json, check);                       // only a list that parses replaces the cache
            if (check.isEmpty()) return "the setups list is empty";
            cache.getParentFile().mkdirs();
            File tmp = new File(cache.getPath() + ".part");
            try (FileOutputStream o = new FileOutputStream(tmp)) { o.write(json.getBytes(StandardCharsets.UTF_8)); }
            if (!tmp.renameTo(cache)) return "cannot write the setups cache";
            load();
            return null;
        } catch (Exception e) {
            return e.getMessage() != null ? e.getMessage() : e.toString();
        }
    }

    static void parse(String json, List<Setup> out) throws Exception {
        JSONObject root = new JSONObject(json);
        if (root.optInt("format", 0) > FORMAT) throw new Exception("a newer setups format: update FF7Recomp");
        JSONArray a = root.getJSONArray("setups");
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.getJSONObject(i);
            Setup s = new Setup();
            s.id = o.getString("id");
            s.name = o.getString("name");
            s.summary = o.optString("summary", "");
            s.description = o.optString("description", "");
            s.tested = o.optString("tested", "");
            JSONArray mods = o.optJSONArray("mods");
            if (mods != null) for (int k = 0; k < mods.length(); k++) {
                JSONObject m = mods.getJSONObject(k);
                Item it = new Item();
                it.catalogId = m.getString("id").toLowerCase(Locale.ROOT);
                it.name = m.optString("name", it.catalogId);
                JSONObject opts = m.optJSONObject("options");
                if (opts != null) for (Iterator<String> keys = opts.keys(); keys.hasNext(); ) {
                    String key = keys.next();
                    it.options.put(key.toLowerCase(Locale.ROOT), opts.getInt(key));
                }
                s.mods.add(it);
            }
            out.add(s);
        }
    }

    private static byte[] readAll(InputStream in) throws Exception {
        java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        for (int n; (n = in.read(buf)) > 0; ) b.write(buf, 0, n);
        return b.toByteArray();
    }
}
