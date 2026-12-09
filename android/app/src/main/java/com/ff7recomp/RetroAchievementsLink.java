package com.ff7recomp;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * RetroAchievements online, Casual mode only (GitHub #128). RetroAchievements lets recomps and
 * decomps use an existing set (Dec 2026, forum topic 38675) when they: use the set as it is,
 * never submit Hardcore unlocks, and send a User-Agent of their own. So:
 *  - the player signs in to their own RA account (the token is kept, the password never is),
 *  - before each start the launcher downloads RA's FINAL FANTASY VII (PlayStation) set, as RA
 *    publishes it, by its game id (no disc hash is claimed: this is not the disc),
 *  - every request says "FF7Recomp/<version> ..." and every unlock is sent with h=0.
 * The set reads PS1 RAM; this port mirrors the savemap at its PS1 address
 * (src/ffnx_port/achievements.cpp). An achievement only runs here when every address it reads
 * is inside that mirror (and it reads no pointers), so nothing can unlock from memory the port
 * does not fill in. The rest show as "not yet in this port". The game appends unlocks to
 * achievements/ra-pending.txt; GameActivity sends them (sync()) while you play, the launcher
 * at the next start.
 */
final class RetroAchievementsLink {
    static final String TAG = "FF7RA";
    static final int GAME_ID = 11242;          // Final Fantasy VII (PlayStation) on retroachievements.org (14416 etc. are subsets)
    static final int CONSOLE_PS1 = 12;
    // RA adds a notice "achievement" (101000001, 'Warning: Unknown Emulator', 1=1) for clients it
    // does not list; rcheevos treats ids from here up as such notices
    static final long WARNING_IDS = 101000000L;
    private static final String HOST = "https://retroachievements.org/dorequest.php";
    private static final String RCHEEVOS = "12.5.0";
    // the PS1 RAM the game mirrors (achievements.cpp): {start, end} pairs. The savemap
    // (k_ps1_savemap, 0x10F4 bytes), the current field id (k_ps1_field_id), the music playing
    // (k_ps1_music), the battle formation (k_ps1_formation) and "in a battle" (k_ps1_in_battle)
    static final long[][] MIRRORS = { { 0x9C6E4, 0x9C6E4 + 0x10F4 }, { 0x9A05C, 0x9A05C + 2 }, { 0x9A14E, 0x9A14E + 2 },
                                      { 0x62F54, 0x62F54 + 2 }, { 0x62FF9, 0x62FF9 + 2 } };

    private final Context ctx;
    private final File account, dir;

    RetroAchievementsLink(Context c, File files) {
        ctx = c;
        account = new File(c.getFilesDir(), "retroachievements.txt");   // app-private storage
        dir = new File(files, "achievements");
    }

    // ------------------------------------------------------------------ account
    String user() { String[] a = readAccount(); return a == null ? null : a[0]; }
    boolean signedIn() { return readAccount() != null; }

    private String[] readAccount() {
        try {
            String[] t = new String(Files.readAllBytes(account.toPath()), StandardCharsets.UTF_8).trim().split("\t");
            return t.length == 2 && !t[0].isEmpty() && !t[1].isEmpty() ? t : null;
        } catch (Exception e) { return null; }
    }

    /** Sign in with the player's own username and password; only the token is stored. */
    String signIn(String user, String password) throws Exception {
        JSONObject r = post("login2", "u", user.trim(), "p", password);
        if (!r.optBoolean("Success")) throw new Exception(error(r, "RetroAchievements did not accept the sign-in."));
        String name = r.optString("User", user.trim()), token = r.optString("Token");
        if (token.isEmpty()) throw new Exception("RetroAchievements sent no token.");
        Files.write(account.toPath(), (name + "\t" + token).getBytes(StandardCharsets.UTF_8));
        return name;
    }

    void signOut() {
        account.delete();
        new File(dir, "ra-set.txt").delete();   // the game goes back to the local set
    }

    // ------------------------------------------------------------------ before a start
    /** Downloads the set and your unlocks; writes the runnable part for the game
     *  (achievements/ra-set.txt) and all of it for the launcher (ra-all.txt). Returns a summary. */
    String prepare() throws Exception {
        String[] a = readAccount();
        if (a == null) { new File(dir, "ra-set.txt").delete(); return null; }
        dir.mkdirs();
        sync();                                                    // anything still waiting
        JSONObject r = post("patch", "u", a[0], "t", a[1], "g", String.valueOf(GAME_ID));
        if (!r.optBoolean("Success", r.has("PatchData"))) throw new Exception(error(r, "Could not get the achievement set."));
        JSONObject p = r.getJSONObject("PatchData");
        if (p.optInt("ConsoleID") != CONSOLE_PS1 || !p.optString("Title").trim().equalsIgnoreCase("final fantasy vii"))
            throw new Exception("RetroAchievements game " + GAME_ID + " is \"" + p.optString("Title") + "\", not FINAL FANTASY VII.");
        JSONArray list = p.optJSONArray("Achievements");
        StringBuilder run = new StringBuilder("1.0\nFinal Fantasy VII (RetroAchievements)\n");
        StringBuilder all = new StringBuilder("1.0\nFinal Fantasy VII (RetroAchievements)\n");
        int core = 0, active = 0;
        for (int i = 0; list != null && i < list.length(); i++) {
            JSONObject o = list.getJSONObject(i);
            if (o.optInt("Flags") != 3) continue;                  // core only (5 = unofficial)
            if (o.optLong("ID") >= WARNING_IDS) continue;          // RA's own "Unknown Emulator" notice, not FF7's
            core++;
            String mem = o.optString("MemAddr");
            boolean ok = runnable(mem);
            if (ok) active++;
            String line = o.optLong("ID") + ":" + q(mem) + ":" + q(o.optString("Title")) + ":" + q(o.optString("Description"))
                    + "::::" + q(o.optString("Author")) + ":" + o.optInt("Points") + ":::::" + q(o.optString("BadgeName")) + "\n";
            all.append(line);
            if (ok) run.append(line);
        }
        // your unlocks (Casual and Hardcore both count as done here)
        Set<Long> done = new LinkedHashSet<>();
        JSONObject s = post("startsession", "u", a[0], "t", a[1], "g", String.valueOf(GAME_ID), "l", RCHEEVOS);
        for (String k : new String[] { "Unlocks", "HardcoreUnlocks" }) {
            JSONArray u = s.optJSONArray(k);
            for (int i = 0; u != null && i < u.length(); i++) { long id = u.getJSONObject(i).optLong("ID"); if (id < WARNING_IDS) done.add(id); }
        }
        StringBuilder un = new StringBuilder();
        Map<Long, String> local = unlockTimes();
        for (long id : done) un.append(id).append('\t').append(local.getOrDefault(id, "1")).append('\n');
        for (String line : lines(new File(dir, "ra-pending.txt"))) un.append(line).append('\n');   // not sent yet
        write(new File(dir, "ra-unlocks.txt"), un.toString());
        write(new File(dir, "ra-all.txt"), all.toString());
        write(new File(dir, "ra-set.txt"), run.toString());
        Log.i(TAG, "set " + GAME_ID + ": " + core + " achievements, " + active + " can unlock in this port, " + done.size() + " already yours");
        return active + " of " + core;
    }

    /** True when every memory read is a fixed address inside the mirrored savemap. A read may
     *  carry a d (delta), p (prior), b (BCD) or ~ (inverted) prefix. */
    static boolean runnable(String mem) {
        if (mem.isEmpty()) return false;
        if (Pattern.compile("(^|[_S])I:").matcher(mem).find()) return false;   // AddAddress: a pointer
        Matcher m = Pattern.compile("(?<![0-9A-Za-z])[dpb~]?(0x[ HXLUMNOPQRSTKWIJG]?|f[FBHIMX])([0-9a-fA-F]+)").matcher(mem);
        boolean any = false;
        while (m.find()) {
            String k = m.group(1);
            char size = k.length() > 2 ? k.charAt(2) : k.startsWith("f") ? 'X' : ' ';
            int bytes = "HMNOPQRSTLUK".indexOf(size) >= 0 ? 1 : "WJ".indexOf(size) >= 0 ? 3 : "XG".indexOf(size) >= 0 || k.startsWith("f") ? 4 : 2;
            long addr;
            try { addr = Long.parseLong(m.group(2), 16); } catch (NumberFormatException e) { return false; }
            boolean in = false;
            for (long[] r : MIRRORS) in |= addr >= r[0] && addr + bytes <= r[1];
            if (!in) return false;
            any = true;
        }
        return any;
    }

    // ------------------------------------------------------------------ unlocks
    int waiting() { return lines(new File(dir, "ra-pending.txt")).size() + lines(new File(dir, "ra-sending.txt")).size(); }

    /** Sends the game's unlocks (ra-pending.txt, "id TAB unix time"), always as Casual (h=0). */
    synchronized List<String> sync() throws Exception {
        String[] a = readAccount();
        List<String> sent = new ArrayList<>();
        File pending = new File(dir, "ra-pending.txt"), sending = new File(dir, "ra-sending.txt");
        if (a == null) return sent;
        // taken whole (a rename): the game's next unlock starts a new ra-pending.txt
        if (!sending.isFile() && pending.isFile() && !pending.renameTo(sending)) return sent;
        List<String> left = new ArrayList<>(), todo = lines(sending);
        if (todo.isEmpty()) { sending.delete(); return sent; }
        Exception failed = null;
        for (String line : todo) {
            String id = line.split("\t")[0].trim();
            if (id.isEmpty()) continue;
            if (failed != null) { left.add(line); continue; }
            try {
                JSONObject r = post("awardachievement", "u", a[0], "t", a[1], "a", id, "h", "0",
                        "v", md5(id + a[0] + "0"));
                String err = r.optString("Error");
                Log.i(TAG, "unlock " + id + " (Casual): " + (r.optBoolean("Success") ? "sent" : err));
                if (r.optBoolean("Success") || err.toLowerCase().contains("already")) sent.add(id);
                else { Log.w(TAG, "unlock " + id + " refused: " + err); sent.add(id); }   // refused for good: don't retry forever
            } catch (Exception e) { failed = e; left.add(line); }
        }
        // what could not be sent goes back (appended, as the game does)
        if (!left.isEmpty()) {
            try (java.io.FileOutputStream o = new java.io.FileOutputStream(pending, true)) {
                o.write((String.join("\n", left) + "\n").getBytes(StandardCharsets.UTF_8));
            }
        }
        sending.delete();
        if (failed != null && sent.isEmpty()) throw failed;
        return sent;
    }

    private Map<Long, String> unlockTimes() {
        Map<Long, String> m = new HashMap<>();
        for (String line : lines(new File(dir, "ra-unlocks.txt"))) {
            String[] t = line.split("\t");
            try { m.put(Long.parseLong(t[0].trim()), t.length > 1 ? t[1].trim() : "1"); } catch (NumberFormatException ignored) { }
        }
        return m;
    }

    // ------------------------------------------------------------------ http
    static String userAgent(Context c) {
        String v = "0";
        try { v = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName; } catch (Exception ignored) { }
        return "FF7Recomp/" + v + " (Android " + android.os.Build.VERSION.RELEASE + ") rcheevos/" + RCHEEVOS;
    }

    private JSONObject post(String request, String... kv) throws Exception {
        StringBuilder body = new StringBuilder("r=").append(request);
        for (int i = 0; i + 1 < kv.length; i += 2)
            body.append('&').append(kv[i]).append('=').append(URLEncoder.encode(kv[i + 1], "UTF-8"));
        HttpURLConnection c = (HttpURLConnection) new URL(HOST).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setRequestProperty("User-Agent", userAgent(ctx));
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
        try (OutputStream o = c.getOutputStream()) { o.write(body.toString().getBytes(StandardCharsets.UTF_8)); }
        int code = c.getResponseCode();
        InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
        String text = in == null ? "" : new String(readAll(in), StandardCharsets.UTF_8);
        c.disconnect();
        try { return new JSONObject(text); }
        catch (Exception e) { throw new Exception("RetroAchievements answered " + code + (text.isEmpty() ? "" : ": " + text.substring(0, Math.min(120, text.length())))); }
    }

    private static String error(JSONObject r, String fallback) {
        String e = r.optString("Error");
        return e.isEmpty() ? fallback : e;
    }

    private static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        for (int n; (n = in.read(buf)) > 0; ) b.write(buf, 0, n);
        in.close();
        return b.toByteArray();
    }

    static String md5(String s) throws Exception {
        byte[] d = MessageDigest.getInstance("MD5").digest(s.getBytes(StandardCharsets.UTF_8));
        StringBuilder h = new StringBuilder();
        for (byte x : d) h.append(String.format("%02x", x & 0xFF));
        return h.toString();
    }

    /** A field of RA's local-achievements format: quoted, with \" and \\ escaped. */
    private static String q(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ").replace("\r", "") + "\"";
    }

    private static List<String> lines(File f) {
        List<String> out = new ArrayList<>();
        if (!f.isFile()) return out;
        try {
            for (String l : new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).split("\n")) {
                l = l.replace("\r", "");
                if (!l.trim().isEmpty()) out.add(l);
            }
        } catch (Exception ignored) { }
        return out;
    }

    private static void write(File f, String s) throws Exception {
        File tmp = new File(f.getPath() + ".tmp");
        Files.write(tmp.toPath(), s.getBytes(StandardCharsets.UTF_8));
        if (!tmp.renameTo(f)) { f.delete(); if (!tmp.renameTo(f)) throw new Exception("could not write " + f.getName()); }
    }
}
