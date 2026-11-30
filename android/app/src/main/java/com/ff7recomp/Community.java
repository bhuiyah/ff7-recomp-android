package com.ff7recomp;

import android.content.SharedPreferences;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Community setups (2.0): profiles players shared, from FF7Recomp's own small server
 * (server/ in the repository: a Cloudflare Worker). Shared setups name catalog mods only and
 * are published after review. The phone is known to the server only by a random install ID
 * made here (never the player's name or accounts), stored there as a keyed hash.
 */
final class Community {
    /** The server's address comes with the ready-made setups (setups.json "community"), so it
     *  can be set or moved without a release; files/community_url.txt overrides it (testing). */
    volatile String serverUrl = "";

    static final class Shared {
        String id, name, description, status = "approved";
        int uses, votes;
        boolean voted;
        final List<Setups.Item> mods = new ArrayList<>();

        /** As a ready-made setup, so it is used the same way. */
        Setups.Setup asSetup() {
            Setups.Setup s = new Setups.Setup();
            s.id = "community:" + id;
            s.name = name;
            s.summary = description;
            s.description = description.isEmpty() ? "Shared by a player." : description;
            s.tested = "";
            s.mods.addAll(mods);
            return s;
        }
    }

    final List<Shared> list = new ArrayList<>();   // published, in the order asked for
    final List<Shared> mine = new ArrayList<>();   // shared from this phone, any status
    String error;                                  // the last load's problem, or null
    boolean loaded;
    private final SharedPreferences prefs;
    private final File filesDir;

    Community(SharedPreferences prefs, File filesDir) {
        this.prefs = prefs;
        this.filesDir = filesDir;
    }

    String base() {
        try {
            File f = new File(filesDir, "community_url.txt");
            if (f.isFile()) {
                String u = new String(java.nio.file.Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).trim();
                if (u.startsWith("http")) return u.replaceAll("/+$", "");
            }
        } catch (Exception ignored) { }
        // only https from the setups list (a testing override may be a local http server)
        return serverUrl.startsWith("https://") ? serverUrl.replaceAll("/+$", "") : "";
    }

    /** A server to talk to is known. */
    boolean available() { return base().startsWith("http"); }

    /** This phone's random ID for the server (made once). */
    String install() {
        String id = prefs.getString("community_install", "");
        if (id.isEmpty()) {
            id = java.util.UUID.randomUUID().toString();
            prefs.edit().putString("community_install", id).apply();
        }
        return id;
    }

    /** Loads the published list (popular or new) and this phone's own; network, off the UI thread. */
    void load(boolean newest) {
        try {
            JSONObject r = call("GET", "/v1/setups?game=ff7&sort=" + (newest ? "new" : "popular"), null);
            List<Shared> got = new ArrayList<>();
            JSONArray a = r.getJSONArray("setups");
            for (int i = 0; i < a.length(); i++) got.add(parse(a.getJSONObject(i)));
            JSONObject m = call("GET", "/v1/mine?game=ff7", null);
            List<Shared> own = new ArrayList<>();
            JSONArray sa = m.getJSONArray("shared");
            for (int i = 0; i < sa.length(); i++) {
                Shared s = parse(sa.getJSONObject(i));
                s.status = sa.getJSONObject(i).optString("status", "pending");
                own.add(s);
            }
            java.util.Set<String> voted = new java.util.HashSet<>();
            JSONArray va = m.getJSONArray("voted");
            for (int i = 0; i < va.length(); i++) voted.add(va.getString(i));
            for (Shared s : got) s.voted = voted.contains(s.id);
            synchronized (this) {
                list.clear(); list.addAll(got);
                mine.clear(); mine.addAll(own);
                error = null;
                loaded = true;
            }
        } catch (Exception e) {
            synchronized (this) { error = message(e); loaded = true; }
        }
    }

    /** Shares a profile; null, or why not. mods: [catalog id, options] in load order. */
    String share(String name, String description, List<Map.Entry<String, Map<String, Integer>>> mods, String appVersion) {
        try {
            JSONObject b = new JSONObject();
            b.put("game", "ff7");
            b.put("name", name);
            b.put("description", description);
            b.put("app", appVersion);
            JSONArray a = new JSONArray();
            for (Map.Entry<String, Map<String, Integer>> m : mods) {
                JSONObject o = new JSONObject();
                o.put("id", m.getKey());
                JSONObject opts = new JSONObject();
                for (Map.Entry<String, Integer> e : m.getValue().entrySet()) opts.put(e.getKey(), e.getValue());
                o.put("options", opts);
                a.put(o);
            }
            b.put("mods", a);
            call("POST", "/v1/setups", b);
            return null;
        } catch (Exception e) {
            return message(e);
        }
    }

    /** Counts a use (once per phone). */
    void used(String id) {
        try { call("POST", "/v1/setups/" + id + "/use", null); } catch (Exception ignored) { }
    }

    /** Votes or takes the vote back; null, or why not. */
    String vote(Shared s, boolean on) {
        try {
            JSONObject r = call("POST", "/v1/setups/" + s.id + "/vote", new JSONObject().put("on", on));
            s.votes = r.optInt("votes", s.votes);
            s.uses = r.optInt("uses", s.uses);
            s.voted = r.optBoolean("voted", on);
            return null;
        } catch (Exception e) {
            return message(e);
        }
    }

    /** Withdraws one this phone shared; null, or why not. */
    String withdraw(Shared s) {
        try {
            call("DELETE", "/v1/setups/" + s.id, null);
            return null;
        } catch (Exception e) {
            return message(e);
        }
    }

    private static Shared parse(JSONObject o) throws Exception {
        Shared s = new Shared();
        s.id = o.getString("id");
        s.name = o.optString("name", "");
        s.description = o.optString("description", "");
        s.uses = o.optInt("uses", 0);
        s.votes = o.optInt("votes", 0);
        JSONArray mods = o.optJSONArray("mods");
        if (mods != null) for (int i = 0; i < mods.length(); i++) {
            JSONObject m = mods.getJSONObject(i);
            Setups.Item it = new Setups.Item();
            it.catalogId = m.getString("id").toLowerCase(java.util.Locale.ROOT);
            it.name = m.optString("name", it.catalogId);
            JSONObject opts = m.optJSONObject("options");
            if (opts != null) for (Iterator<String> k = opts.keys(); k.hasNext(); ) {
                String key = k.next();
                it.options.put(key, opts.getInt(key));
            }
            s.mods.add(it);
        }
        return s;
    }

    private static final class ServerError extends Exception {
        ServerError(String m) { super(m); }
    }

    private static String message(Exception e) {
        if (e instanceof ServerError) return e.getMessage();
        if (e instanceof java.net.UnknownHostException || e instanceof java.net.ConnectException || e instanceof java.net.SocketTimeoutException)
            return "the community server can't be reached (no internet?)";
        return e.getMessage() != null ? e.getMessage() : e.toString();
    }

    private JSONObject call(String method, String path, JSONObject body) throws Exception {
        if (!available()) throw new ServerError("community setups are not open yet");
        HttpURLConnection c = (HttpURLConnection) new URL(base() + path).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(15000);
        c.setRequestMethod(method);
        c.setRequestProperty("User-Agent", "FF7Recomp");
        c.setRequestProperty("Accept", "application/json");
        c.setRequestProperty("X-Install", install());   // never in the URL
        if (body != null) {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            try (OutputStream o = c.getOutputStream()) { o.write(body.toString().getBytes(StandardCharsets.UTF_8)); }
        }
        int code = c.getResponseCode();
        InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream();
        String text = "";
        if (in != null) try (InputStream i = in) {
            java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = i.read(buf)) > 0; ) b.write(buf, 0, n);
            text = b.toString("UTF-8");
        }
        c.disconnect();
        JSONObject r;
        try { r = new JSONObject(text); } catch (Exception e) { r = new JSONObject(); }
        if (code >= 400) throw new ServerError(r.optString("error", "the community server answered " + code));
        return r;
    }
}
