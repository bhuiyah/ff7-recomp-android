package com.ff7recomp;

import android.content.ContentResolver;
import android.content.Context;
import android.content.res.AssetManager;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The game's files in app storage (files/game): the 2026 Steam release's ff7_en (as
 * ff7_en.exe) and its data folder, imported once from a folder the player picks; FFNx's
 * run-time files from the APK; FFNx.toml written from the launcher's settings.
 */
final class GameInstall {
    interface Progress { void update(String what); }

    final Context ctx;
    final File files, game;

    GameInstall(Context ctx) {
        this.ctx = ctx;
        files = Storage.root(ctx);   // internal storage or the SD card (Settings > Storage)
        game = new File(files, "game");
    }

    boolean hasGame() {
        return new File(game, "ff7_en.exe").isFile() && new File(game, "data/field").isDirectory() && !steamDownloading().exists();
    }

    /**
     * GitHub #127: game files copied by hand (over USB) into the app's own folder,
     * Android/data/com.ff7recomp/files (on this device or its SD card), which Android's folder
     * picker will not open. Returns the folder to import from as a file:// URI, or null.
     */
    String copiedIntoAppFolder() {
        if (hasGame() || steamDownloading().exists()) return null;
        List<File> roots = new ArrayList<>();
        roots.add(files);
        File[] ext = ctx.getExternalFilesDirs(null);
        if (ext != null) for (File f : ext) if (f != null && !roots.contains(f)) roots.add(f);
        for (File r : roots) {
            boolean[] found = new boolean[2];   // an ff7_en, a data folder with field
            int[] budget = { 20000 };
            look(r, 0, found, budget);
            if (found[0] && found[1]) return Uri.fromFile(r).toString();
        }
        return null;
    }

    private static void look(File dir, int depth, boolean[] found, int[] budget) {
        if (depth > 6 || found[0] && found[1]) return;
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File k : kids) {
            if (--budget[0] < 0) return;
            String lower = k.getName().toLowerCase(Locale.ROOT);
            if (!k.isDirectory()) {
                if ((lower.equals("ff7_en") || lower.equals("ff7_en.exe")) && k.length() > 0) found[0] = true;
                continue;
            }
            if (lower.equals("data")) {
                if (new File(k, "field").isDirectory() || new File(k, "lang-en").isDirectory()) found[1] = true;
                continue;
            }
            if (SKIP.contains(lower) || lower.equals("savestates") || lower.equals("build")) continue;
            look(k, depth + 1, found, budget);
        }
    }

    /** Present while a download from Steam is unfinished (SteamFiles): the game is not complete. */
    File steamDownloading() { return new File(game, ".steam-download"); }

    /** Files under data/ the game opens at start-up and cannot run without: one missing (a copy
     *  cut short, another release's layout) stopped it on a black screen (GitHub #18, #22). */
    static final String[] REQUIRED = {
        "field/char.lgp", "field/flevel.lgp", "battle/battle.lgp", "battle/magic.lgp", "menu/menu_us.lgp",
        "minigame/chocobo.lgp", "minigame/condor.lgp", "wm/world_us.lgp", "cd/moviecam.lgp",
        "sound/audio.fmt", "sound/audio.dat",
    };

    /** The REQUIRED files missing or empty in the imported data folder (names matched ignoring
     *  case, as the game does), or an empty list. */
    List<String> missingFiles() {
        List<String> out = new ArrayList<>();
        for (String rel : REQUIRED) {
            File f = new File(game, "data");
            for (String part : rel.split("/")) {
                File next = new File(f, part);
                if (!next.exists()) {
                    String[] names = f.list();
                    if (names != null) for (String n : names) if (n.equalsIgnoreCase(part)) { next = new File(f, n); break; }
                }
                f = next;
            }
            if (!f.isFile() || f.length() == 0) out.add("data/" + rel);
        }
        return out;
    }

    /** What to tell the player when files are missing, or null. */
    String missingMessage() {
        List<String> m = missingFiles();
        if (m.isEmpty()) return null;
        return "Some of the game's files are missing from the imported copy, so it can't start: "
                + String.join(", ", m) + ".\n\nThe copy may have been cut short, or the folder picked holds an incomplete "
                + "install. Check that the game is fully installed (in Steam or GameNative: verify the game files), then "
                + "import it again: Game files → Import again from another folder.";
    }

    // ---------------------------------------------------------------- import from a folder
    /** A document in the picked tree. */
    private static final class Doc { String id, name; boolean dir; long size = -1; }

    /** An import continued after a pause or a stop (JobService): files already copied whole
     *  (same size) are kept. A new import copies everything, so it also repairs damaged files. */
    boolean skipCopied;

    /** A folder inside the app's own storage (GitHub #127), given as a file:// URI: Android's folder
     *  picker refuses Android/data, but the app reads its own folder directly. Doc ids are paths. */
    private static boolean local(Uri tree) { return "file".equals(tree.getScheme()); }

    private List<Doc> children(Uri tree, String parentId) {
        List<Doc> out = new ArrayList<>();
        if (local(tree)) {
            File[] kids = new File(parentId).listFiles();
            if (kids == null) return out;
            java.util.Arrays.sort(kids);
            for (File k : kids) {
                Doc d = new Doc();
                d.id = k.getPath();
                d.name = k.getName();
                d.dir = k.isDirectory();
                if (!d.dir) d.size = k.length();
                out.add(d);
            }
            return out;
        }
        Uri u = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId);
        String[] cols = { DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                          DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE };
        try (Cursor c = ctx.getContentResolver().query(u, cols, null, null, null)) {
            while (c != null && c.moveToNext()) {
                Doc d = new Doc();
                d.id = c.getString(0);
                d.name = c.getString(1);
                d.dir = DocumentsContract.Document.MIME_TYPE_DIR.equals(c.getString(2));
                if (!c.isNull(3)) d.size = c.getLong(3);
                out.add(d);
            }
        }
        return out;
    }

    private Doc child(Uri tree, String parentId, String name) {
        for (Doc d : children(tree, parentId)) if (d.name.equalsIgnoreCase(name)) return d;
        return null;
    }

    private Doc path(Uri tree, String rootId, String... names) {
        String id = rootId;
        Doc d = null;
        for (String n : names) {
            d = child(tree, id, n);
            if (d == null) return null;
            id = d.id;
        }
        return d;
    }

    /** What to pick, said when the exe found is not the one the game is built from. */
    /** SHA-1 of the Steam ff7_en after a text-mode copy (every CR LF and lone CR made LF, as an
     *  FTP transfer in ASCII mode does; GitHub #31). */
    static final String TEXT_MODE_SHA1 = "31fe8ea66cc70fe01b75b07cce0060bfd0d6347b";

    static final String WHICH_FOLDER = "FF7Recomp needs FINAL FANTASY VII as sold today (Steam), unpatched: pick "
            + "the game's main folder, \"FINAL FANTASY VII Steam Edition\" on Steam (the one that holds \"ff7\"). No "
            + "patch or older version is needed; patched game files are not supported. Own the 2013 version? Steam "
            + "gives you the new one free: it is \"FINAL FANTASY VII\" in your library, next to \"FINAL FANTASY VII "
            + "- 2013 Edition\"";

    /** ff7_en.exe of the 2013 Steam release (FINAL FANTASY VII - 2013 Edition), as reported. */
    static final String SHA1_2013_PREFIX = "1c9a6f4b6f55";

    static final String FROM_2013 = "this is FINAL FANTASY VII - 2013 Edition, the older Steam version. FF7Recomp is "
            + "built from the new version, which Steam gives free to everyone who owns the 2013 one: in your Steam "
            + "library (on a PC, or in an Android Steam app such as GameNative or DroidDeck) install \"FINAL FANTASY "
            + "VII\" (the one without \"2013 Edition\"), then pick its folder here: \"FINAL FANTASY VII Steam Edition\", "
            + "the one that holds \"ff7\". Your 2013 saves stay where they are";

    /**
     * Import from the folder the player picked: the Steam "FINAL FANTASY VII" folder, its ff7
     * folder, or any folder holding the 1.02 ff7_en(.exe) and data/. The exe is checked before
     * anything is copied. The Japanese data folder is skipped. Returns null on success,
     * else what is wrong.
     */
    String importGame(Uri tree, Progress p) throws IOException {
        String root = local(tree) ? tree.getPath() : DocumentsContract.getTreeDocumentId(tree);
        // the Steam release keeps the original 1.02 exe in ff7/resources/ff7_1.02; its
        // ff7/workingdir/ff7_en.exe is the re-release's own exe
        // Steam's places first, then a search of the picked folder (other stores, such as GOG,
        // may lay the same files out differently): every ff7_en(.exe) is checked by its SHA-1.
        List<Doc> exes = new ArrayList<>();
        List<String> exeWhere = new ArrayList<>();
        for (String[] at : new String[][] { { "ff7", "resources", "ff7_1.02", "ff7_en" }, { "resources", "ff7_1.02", "ff7_en" },
                                            { "ff7_en.exe" }, { "ff7_en" } }) {
            Doc d = path(tree, root, at);
            if (d != null) { exes.add(d); exeWhere.add(String.join("/", at)); }
        }
        List<Doc> datas = new ArrayList<>();
        for (String[] at : new String[][] { { "ff7", "workingdir", "data" }, { "workingdir", "data" }, { "data" } }) {
            Doc d = path(tree, root, at);
            if (d != null) datas.add(d);
        }
        p.update("Looking for the game files");
        scan(tree, root, "", 0, exes, exeWhere, datas);
        if (exes.isEmpty()) return "no ff7_en game file was found in this folder (Steam keeps it in ff7/resources/ff7_1.02). " + WHICH_FOLDER;
        if (datas.isEmpty()) return "the game's data folder (with field, menu, ...) was not found in this folder. " + WHICH_FOLDER;
        Doc data = datas.get(0);
        game.mkdirs();
        p.update("Checking ff7_en");
        File tmp = new File(game, "ff7_en.exe.new");
        StringBuilder seen = new StringBuilder();
        boolean ok = false, textMode = false, is2013 = path(tree, root, new String[] { "FF7_Launcher.exe" }) != null;
        java.util.Set<String> tried = new java.util.HashSet<>();
        for (int i = 0; i < exes.size() && !ok; i++) {
            if (!tried.add(exes.get(i).id)) continue;
            copyDoc(tree, exes.get(i).id, tmp);
            String sha = GameBuild.sha1(tmp);
            ok = GameBuild.EXE_SHA1.equals(sha);
            if (TEXT_MODE_SHA1.equals(sha)) textMode = true;
            if (sha.startsWith(SHA1_2013_PREFIX)) is2013 = true;
            if (!ok) seen.append(seen.length() > 0 ? ", " : "").append(exeWhere.get(i)).append(" (SHA-1 ").append(sha, 0, 12).append("…)");
        }
        if (!ok) {
            tmp.delete();
            if (textMode)
                return "ff7_en here is the right file, but it was damaged while being copied: it was sent as text, "
                        + "which changes its line endings (FTP programs such as FileZilla do this to files without an "
                        + "extension). Copy the game folder again in binary mode (FileZilla: Transfer > Transfer type > "
                        + "Binary), or over USB, then import again";
            if (is2013) return FROM_2013;
            return "none of the game files found here is the one the game is built from: " + seen + ". " + WHICH_FOLDER
                    + " (If you have the game from another store, please report these names and numbers.)";
        }
        File exeOut = new File(game, "ff7_en.exe");
        exeOut.delete();
        if (!tmp.renameTo(exeOut)) throw new IOException("cannot write " + exeOut);
        File dataOut = new File(game, "data");
        if (local(tree) && new File(data.id).getCanonicalPath().equals(dataOut.getCanonicalPath())) {
            // the data folder was copied straight into place: nothing to move
        } else if (local(tree) && !dataOut.exists() && new File(data.id).renameTo(dataOut)) {
            // same storage (#127): moved in a moment, without a second copy of 3 GB
            p.update("Moved the data folder");
        } else {
            copyTree(tree, data.id, dataOut, p, "data");
        }
        fixFontWidths();
        List<String> missing = missingFiles();
        if (!missing.isEmpty())
            return "the game's data folder here is incomplete, these files are missing: " + String.join(", ", missing)
                    + ". Check that the game is fully installed (in Steam or GameNative: verify the game files), then import again";
        // a complete copy is in: an unfinished Steam download (or a repair cut short in 2.0.57 and
        // older, #152) no longer stands for the game
        steamDownloading().delete();
        return null;
    }

    /**
     * Downloads the game from Steam (SteamFiles) into the game folder, as importGame would copy it.
     * Returns null on success, else what is wrong. exeChanged[0]: ff7_en.exe is new (build again).
     */
    String downloadFromSteam(SteamLink link, Progress p, java.util.concurrent.atomic.AtomicBoolean cancel, boolean[] exeChanged) throws Exception {
        game.mkdirs();
        File exe = new File(game, "ff7_en.exe");
        String before = exe.isFile() ? GameBuild.sha1(exe) : null;
        File mark = steamDownloading();
        // GitHub #152: only a first download marks the game as incomplete. A repair of a game
        // already here replaces each file whole (written aside, then renamed), so a repair cut
        // short leaves a playable game; marking it hid the game until the download finished.
        if (!mark.isFile() && !hasGame()) new FileOutputStream(mark).close();
        String err = new SteamFiles(link).downloadGame(game, p::update, cancel);
        if (err != null) return err;
        String sha = GameBuild.sha1(exe);
        if (!GameBuild.EXE_SHA1.equals(sha))
            return "Steam's copy of ff7_en (SHA-1 " + sha.substring(0, 12) + "…) is not the one the game is built from. Please report this";
        exeChanged[0] = !sha.equals(before);
        fixFontWidths();
        List<String> missing = missingFiles();
        if (!missing.isEmpty()) return "these files did not come with the download: " + String.join(", ", missing) + ". Please report this";
        mark.delete();
        return null;
    }

    /** Folders the search skips: the game's own data (searched as a whole), and big unrelated ones. */
    private static final java.util.Set<String> SKIP = new java.util.HashSet<>(java.util.Arrays.asList(
            "data", "movies", "music", "music_ogg", "shaders", "mods", "direct", "textures", "voice", "sfx", "ambient",
            "redist", "__support", "_commonredist", "lang-en", "lang-fr", "lang-de", "lang-es", "lang-ja"));

    /**
     * Search the picked folder, 5 levels deep, for ff7_en / ff7_en.exe files and the game's data
     * folder (a "data" folder holding "field" or "lang-en"), appended after the known places.
     */
    private void scan(Uri tree, String id, String rel, int depth, List<Doc> exes, List<String> exeWhere, List<Doc> datas) {
        if (depth > 5) return;
        for (Doc d : children(tree, id)) {
            String lower = d.name.toLowerCase(Locale.ROOT);
            String here = rel.isEmpty() ? d.name : rel + "/" + d.name;
            if (!d.dir) {
                if (lower.equals("ff7_en") || lower.equals("ff7_en.exe")) { exes.add(d); exeWhere.add(here); }
                continue;
            }
            if (lower.equals("data")) {
                for (Doc k : children(tree, d.id)) {
                    String kl = k.name.toLowerCase(Locale.ROOT);
                    if (k.dir && (kl.equals("field") || kl.equals("lang-en"))) { datas.add(d); break; }
                }
                continue;
            }
            if (SKIP.contains(lower)) continue;
            scan(tree, d.id, here, depth + 1, exes, exeWhere, datas);
        }
    }

    private void copyTree(Uri tree, String id, File dst, Progress p, String rel) throws IOException {
        dst.mkdirs();
        for (Doc d : children(tree, id)) {
            String lower = d.name.toLowerCase(Locale.ROOT);
            // English, French, German and Spanish (the Japanese edition is another exe)
            if (rel.equals("data") && d.dir && lower.startsWith("lang-")
                    && !java.util.Arrays.asList("lang-en", "lang-fr", "lang-de", "lang-es").contains(lower)) continue;
            File out = new File(dst, d.name);
            if (d.dir) copyTree(tree, d.id, out, p, rel + "/" + d.name);
            else {
                JobService.checkPause();       // Pause (#53): what is copied stays
                // copied whole before a pause or a stop (copy() writes .part, then renames)
                if (skipCopied && d.size > 0 && out.isFile() && out.length() == d.size) continue;
                p.update("Copying " + rel + "/" + d.name);
                copyDoc(tree, d.id, out);
            }
        }
    }

    private void copyDoc(Uri tree, String id, File dst) throws IOException {
        if (local(tree)) {
            try (InputStream in = new java.io.FileInputStream(id)) { copy(in, dst); }
            return;
        }
        Uri u = DocumentsContract.buildDocumentUriUsingTree(tree, id);
        try (InputStream in = ctx.getContentResolver().openInputStream(u)) {
            if (in == null) throw new IOException("cannot read " + id);
            copy(in, dst);
        }
    }

    /** Copy a picked file (a mod archive) into dir, keeping its display name. */
    File importFile(Uri uri, File dir) throws IOException {
        String name = "mod.iro";
        ContentResolver cr = ctx.getContentResolver();
        try (Cursor c = cr.query(uri, new String[] { android.provider.OpenableColumns.DISPLAY_NAME }, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) name = c.getString(0);
        }
        File out = new File(dir, new File(name).getName());
        try (InputStream in = cr.openInputStream(uri)) {
            if (in == null) throw new IOException("cannot read " + uri);
            copy(in, out);
        }
        return out;
    }

    /** Copy a picked folder (a mod folder) into dir. */
    File importFolder(Uri tree, File dir, Progress p) throws IOException {
        String root = DocumentsContract.getTreeDocumentId(tree);
        String name = "mod";
        try (Cursor c = ctx.getContentResolver().query(DocumentsContract.buildDocumentUriUsingTree(tree, root),
                new String[] { DocumentsContract.Document.COLUMN_DISPLAY_NAME }, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) name = c.getString(0);
        }
        File out = new File(dir, name);
        copyTree(tree, root, out, p, name);
        return out;
    }

    private static void copy(InputStream in, File dst) throws IOException {
        File tmp = new File(dst.getPath() + ".part");
        dst.getParentFile().mkdirs();
        try (OutputStream out = new FileOutputStream(tmp)) {
            byte[] buf = new byte[1 << 20];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
        if (dst.exists() && !dst.delete()) throw new IOException("cannot replace " + dst);
        if (!tmp.renameTo(dst)) throw new IOException("cannot write " + dst);
    }

    // ------------------------------------------------------------ FFNx run-time files
    /** FFNx's shaders and data tables from the APK (assets/ffnx), once per app version. */
    void installRuntime() throws IOException {
        long version;
        try {
            version = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).lastUpdateTime;
        } catch (Exception e) {
            version = 0;
        }
        File marker = new File(game, ".ffnx-runtime");
        String want = Long.toString(version);
        if (marker.isFile() && want.equals(new String(readAll(new java.io.FileInputStream(marker)), StandardCharsets.UTF_8))) return;
        game.mkdirs();
        copyAssets(ctx.getAssets(), "ffnx", game);
        // 7th Heaven's variable aliases for mods' run-time conditions, next to the profile.
        File mods = new File(Storage.modsRoot(ctx), "mods");   // #120: maybe its own folder
        mods.mkdirs();
        try (InputStream in = ctx.getAssets().open("modsdata/7thHeaven.var")) { copy(in, new File(mods, "7thHeaven.var")); }
        try (OutputStream o = new FileOutputStream(marker)) { o.write(want.getBytes(StandardCharsets.UTF_8)); }
    }

    private static void copyAssets(AssetManager am, String path, File dst) throws IOException {
        String[] kids = am.list(path);
        if (kids == null || kids.length == 0) {                 // a file
            if (path.endsWith("FFNx.toml")) {                    // the template; the real one is written by writeFfnxToml
                try (InputStream in = am.open(path)) { copy(in, new File(dst.getParentFile(), "FFNx.template.toml")); }
                return;
            }
            try (InputStream in = am.open(path)) { copy(in, dst); }
            return;
        }
        dst.mkdirs();
        for (String k : kids) copyAssets(am, path + "/" + k, new File(dst, k));
    }

    private static byte[] readAll(InputStream in) throws IOException {
        try (InputStream i = in) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            int n;
            while ((n = i.read(buf)) > 0) b.write(buf, 0, n);
            return b.toByteArray();
        }
    }

    /**
     * FFNx.toml from FFNx's own defaults (the template in the APK) with the Android settings,
     * the launcher's choices, then each enabled mod's FFNxConfig (later mods first, so the
     * highest-priority mod's values win, as files do).
     */
    /** FFNx's Steam achievement code on (signed in to Steam: SteamLink.java). */
    boolean steamAchievements;
    boolean openGl;             // Settings > Display > Renderer: OpenGL ES instead of Vulkan
    boolean crtFilter;          // Settings > Display > CRT filter (FFNx crt_filter, an FF7Recomp edit)
    int sharpen;                // Settings > Display > Sharpen (#132): 0 off .. 10 (FFNx sharpen, an FF7Recomp edit)
    int crtStyle;               // its style (#114): 0 classic, 1 TV, 2 sharp monitor, 3 soft TV (FFNx crt_style)
    boolean crtCurvature;       // its switches (#114 follow-up): a curved tube (FFNx crt_curvature)
    boolean crtVignette;        // and darker edges (FFNx crt_vignette)
    boolean analogControls;     // Settings > Controller > Analog stick (FFNx's analogue controls and auto run)
    int resolutionScale;        // Settings > Display > Resolution: 1-4 times the original, 0 automatic
    /** Settings > Sound and Game options (FfnxOptions): changed FFNx.toml keys, over the mods' values. */
    java.util.Map<String, String> ffnxOptions = new java.util.HashMap<>();

    /** The game's languages: FFNx's game_language, the launcher's name, the data/lang-* folder. */
    static final String[][] LANGUAGES = {
        { "1", "English", "en" }, { "2", "Français", "fr" }, { "3", "Deutsch", "de" }, { "4", "Español", "es" },
    };

    /** FFNx game_language (1 English, 2 French, 3 German, 4 Spanish). */
    int gameLanguage = 1;

    /**
     * The current Steam release's kernel/window.bin (English, French, German, Spanish) gives the
     * letters m, M, w and W 8 pixels where the font image draws them 11 wide (its own new text
     * renderer draws another font): the classic game's text runs those letters into the next
     * ("newcorner", "Followme"). Their widths go back to 11, as in the classic table (and this
     * release's Japanese file). Idempotent; run at import and before each Play.
     */
    void fixFontWidths() {
        for (String l : new String[] { "en", "fr", "de", "es" }) {
            File f = new File(game, "data/lang-" + l + "/kernel/window.bin");
            if (!f.isFile()) continue;
            try { fixFontWidths(f); } catch (IOException e) { android.util.Log.w("FF7Launcher", "window.bin " + l + ": " + e); }
        }
    }

    private static final int[] WIDE = { 0x2D, 0x37, 0x4D, 0x57 };   // M, W, m, w (FF7 text codes)

    static void fixFontWidths(File f) throws IOException {
        byte[] d = readAll(new java.io.FileInputStream(f));
        // sections: u16 compressed size, u16 size, u16 type, then gzip data; the widths are the 3rd
        int at = 0;
        for (int s = 0; s < 2; s++) {
            if (at + 6 > d.length) return;
            at += 6 + ((d[at] & 0xFF) | (d[at + 1] & 0xFF) << 8);
        }
        if (at + 6 > d.length) return;
        int csize = (d[at] & 0xFF) | (d[at + 1] & 0xFF) << 8;
        if (at + 6 + csize > d.length) return;
        byte[] widths;
        try (java.util.zip.GZIPInputStream in = new java.util.zip.GZIPInputStream(new java.io.ByteArrayInputStream(d, at + 6, csize))) {
            widths = readAll(in);
        }
        boolean changed = false;
        for (int c : WIDE) {
            if (c >= widths.length) return;
            if ((widths[c] & 31) == 8) { widths[c] = (byte) ((widths[c] & 0xE0) | 11); changed = true; }
        }
        if (!changed) return;
        java.io.ByteArrayOutputStream z = new java.io.ByteArrayOutputStream();
        try (java.util.zip.GZIPOutputStream out = new java.util.zip.GZIPOutputStream(z)) { out.write(widths); }
        byte[] packed = z.toByteArray();
        if (packed.length > 0xFFFF) return;
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        o.write(d, 0, at);
        o.write(packed.length & 0xFF); o.write(packed.length >> 8);
        o.write(d, at + 2, 4);                                // size and type unchanged
        o.write(packed, 0, packed.length);
        o.write(d, at + 6 + csize, d.length - (at + 6 + csize));
        File tmp = new File(f.getPath() + ".new");
        try (OutputStream w = new FileOutputStream(tmp)) { w.write(o.toByteArray()); }
        if (!tmp.renameTo(f)) { tmp.delete(); throw new IOException("cannot replace " + f); }
    }

    /** The data/lang-xx code of a game_language (en when unknown). */
    static String languageCode(int language) {
        for (String[] l : LANGUAGES) if (Integer.parseInt(l[0]) == language) return l[2];
        return "en";
    }

    /** Whether the imported game files hold that language's data folder (data/lang-xx). */
    boolean hasLanguage(int language) {
        for (String[] l : LANGUAGES)
            if (Integer.parseInt(l[0]) == language) return new File(game, "data/lang-" + l[2]).isDirectory();
        return false;
    }

    void writeFfnxToml(int fpsLimiter, boolean turbo, int aspectRatio, boolean showFps, List<ModLibrary.Mod> mods, int scaleCap) throws IOException {
        File template = new File(game, "FFNx.template.toml");
        String toml = new String(readAll(new java.io.FileInputStream(template)), StandardCharsets.UTF_8);
        toml = set(toml, "renderer_backend", openGl ? "1" : "5");   // 1: OpenGL ES on Android (an FF7Recomp edit), 5: Vulkan
        toml = set(toml, "fullscreen", "true");
        // 2x speed: FFNx's speedhack at 2x from the start (L3 then L2/R2 toggles it). With 60 or 120
        // FPS chosen the game keeps its 60 FPS timing, which at 2x is shown at 120 FPS.
        if (turbo && fpsLimiter > 3) fpsLimiter = 3;
        toml = set(toml, "ff7_fps_limiter", Integer.toString(fpsLimiter));
        toml = set(toml, "speedhack_min", turbo ? "2.0" : "1.0");
        toml = set(toml, "show_fps", showFps ? "true" : "false");
        toml = set(toml, "crt_filter", crtFilter ? "true" : "false");
        toml = set(toml, "crt_style", Integer.toString(crtStyle));
        toml = set(toml, "sharpen", Integer.toString(sharpen));
        toml = set(toml, "crt_curvature", crtCurvature ? "true" : "false");
        toml = set(toml, "crt_vignette", crtVignette ? "true" : "false");
        // FFNx's version and renderer lines: debug text drawn every frame, not worth the work
        toml = set(toml, "show_version", "false");
        toml = set(toml, "show_renderer_backend", "false");
        toml = set(toml, "enable_steam_achievements", steamAchievements ? "true" : "false");
        toml = set(toml, "trace_achievement", steamAchievements ? "true" : "false");
        // the re-release's English exe in French, German or Spanish (FFNx's multilanguage patches)
        toml = set(toml, "game_language", Integer.toString(hasLanguage(gameLanguage) ? gameLanguage : 1));
        // 1: the 4:3 picture stretched to the window.
        // 16:9 (FFNx aspect_ratio 2) also uncrops: the Thor's screen is 16:9 top to bottom.
        toml = set(toml, "aspect_ratio", Integer.toString(aspectRatio));
        toml = set(toml, "enable_uncrop", aspectRatio > 1 ? "true" : "false");
        // FFNx's analogue controls: the left stick walks when tilted a little and runs when tilted
        // all the way; the right stick and L2/R2 move the camera in battles (GitHub #25). Off: as
        // the template or a mod sets them.
        if (analogControls) {
            toml = set(toml, "enable_analogue_controls", "true");
            toml = set(toml, "enable_auto_run", "true");
        }
        for (int i = mods.size() - 1; i >= 0; i--) {
            ModLibrary.Mod m = mods.get(i);
            if (!m.enabled || m.error != null) continue;
            for (String[] kv : m.ffnx) {
                // The frame rate is Settings > Frame rate's, whatever a mod asks for (60/30 FPS
                // Gameplay sets ff7_fps_limiter from its FPS Mode; GitHub #63, #70). The game
                // matches the mod's option to it instead (src/mods/mods.cpp).
                if (kv[0].equalsIgnoreCase("ff7_fps_limiter")) continue;
                if (m.optionsMatch(kv.length > 2 ? kv[2] : null)) toml = set(toml, kv[0], tomlValue(kv[1]));
            }
        }
        for (java.util.Map.Entry<String, String> o : ffnxOptions.entrySet()) {
            if (o.getKey().equals(FfnxOptions.SHADOW_KEY)) continue;   // lighting/config.toml's (writeLightingConfig)
            toml = set(toml, o.getKey(), o.getValue());
        }
        // Settings > Display > Resolution: a chosen multiple of the original resolution, whatever
        // the mods or Performance would pick (0 = automatic, below)
        if (resolutionScale > 0) {
            toml = set(toml, "internal_resolution_scale", Integer.toString(resolutionScale));
        } else
        // Performance: the internal resolution at most scaleCap times 640x480 (mods ask for 4x,
        // which on a 1080p screen renders 2.4 times the pixels shown; 0 = as the mods set it)
        if (scaleCap > 0) {
            java.util.regex.Matcher sm = java.util.regex.Pattern.compile("(?m)^internal_resolution_scale\\s*=\\s*(\\d+)").matcher(toml);
            int cur = sm.find() ? Integer.parseInt(sm.group(1)) : 0;
            if (cur == 0 || cur > scaleCap) toml = set(toml, "internal_resolution_scale", Integer.toString(scaleCap));
        }
        File out = new File(game, "FFNx.toml");
        try (OutputStream o = new FileOutputStream(out)) { o.write(toml.getBytes(StandardCharsets.UTF_8)); }
        writeLightingConfig();
    }

    /**
     * FFNx reads its advanced-lighting table from lighting/config.toml (external_lighting_path),
     * where its own release installs FFNx.lighting.toml. Ours stayed in the game folder as
     * FFNx.lighting.toml, so FFNx never read it: no per-field shadow fade (shadows fell through
     * to the floors below in stacked rooms, GitHub #96) and no battle-stage exclusions. Written
     * before each start from that copy, with Settings > Game options > Shadow detail.
     */
    void writeLightingConfig() throws IOException {
        File template = new File(game, "FFNx.lighting.toml");
        if (!template.isFile()) return;
        String toml = new String(readAll(new java.io.FileInputStream(template)), StandardCharsets.UTF_8);
        String res = ffnxOptions.get(FfnxOptions.SHADOW_KEY);
        if (res != null && NUMBER.matcher(res).matches()) toml = set(toml, "shadowmap_resolution", res);
        File out = new File(game, "lighting/config.toml");
        byte[] want = toml.getBytes(StandardCharsets.UTF_8);
        if (out.isFile() && java.util.Arrays.equals(want, readAll(new java.io.FileInputStream(out)))) return;
        out.getParentFile().mkdirs();
        try (OutputStream o = new FileOutputStream(out)) { o.write(want); }
    }

    /** files/companion.txt for src/ffnx_port/companion_render.cpp: the bottom screen's battle windows. */
    void writeCompanion(String battleWindows) throws IOException {
        String s = "battlewindows=" + battleWindows + "\n";
        try (OutputStream o = new FileOutputStream(new File(files, "companion.txt"))) { o.write(s.getBytes(StandardCharsets.UTF_8)); }
    }

    /** files/boosters.txt for src/ffnx_port/boosters.cpp: the game boosters a game starts with. */
    void writeBoosters(String speed, int speedSteps, boolean noEncounters, boolean battlePlus, boolean frameSkip, boolean saveAnywhere, int gil,
                       int exp, int ap, boolean autofire, int rumble, boolean alwaysRun, boolean catchUp, boolean benchExp,
                       boolean benchAp, boolean partySwap) throws IOException {
        String s = "speed=" + speed + "\nspeedsteps=" + speedSteps + "\nencounters=" + (noEncounters ? "off" : "on") + "\nbattle=" + (battlePlus ? "on" : "off")
                + "\nframeskip=" + (frameSkip ? "on" : "off") + "\n"
                + "saveanywhere=" + (saveAnywhere ? "on" : "off") + "\n"   // src/host/ff7_hext.cpp, at boot
                + "gil=" + gil + "\n"                                       // gil from battles times this
                + "exp=" + exp + "\n" + "ap=" + ap + "\n"               // EXP and AP too (src/ffnx_port/boosters.cpp)
                + "benchexp=" + (benchExp ? "full" : "half") + "\n"      // those not in the party (#171)
                + "benchap=" + (benchAp ? "on" : "off") + "\n"            // ... and AP for their materia (#177)
                + "partyswap=" + (partySwap ? "on" : "off") + "\n"        // members changed in battle (party_swap.cpp, #177)
                + "autofire=" + (autofire ? "on" : "off") + "\n"          // battles: confirm held repeats (#33)
                + "rumble=" + rumble + "\n"                               // 0 off, 1 light, 2 strong (rumble.cpp)
                + "alwaysrun=" + (alwaysRun ? "on" : "off") + "\n"       // field: moving runs, run button walks (#72)
                + "catchup=" + (catchUp ? "on" : "off") + "\n";          // normal speed: skip frames to keep it (#124)
        try (OutputStream o = new FileOutputStream(new File(files, "boosters.txt"))) { o.write(s.getBytes(StandardCharsets.UTF_8)); }
    }

    /** files/modcache.txt for src/mods/mods.cpp: the mod cache's size limit in MB, 0 = none (#75). */
    void writeModCacheLimit(int mb) throws IOException {
        String s = "limit_mb=" + Math.max(0, mb) + "\n";
        try (OutputStream o = new FileOutputStream(new File(files, "modcache.txt"))) { o.write(s.getBytes(StandardCharsets.UTF_8)); }
    }

    /** files/quickboot.txt for src/ffnx_port/quickboot.cpp: "newgame", "continue", or none. */
    void writeQuickboot(String mode) throws IOException {
        File f = new File(files, "quickboot.txt");
        if (mode == null || mode.isEmpty()) { if (f.exists() && !f.delete()) throw new IOException("cannot remove " + f); return; }
        try (OutputStream o = new FileOutputStream(f)) { o.write(mode.getBytes(StandardCharsets.UTF_8)); }
    }

    private static final Pattern NUMBER = Pattern.compile("-?\\d+(\\.\\d+)?");

    /** A mod's FFNxConfig value as TOML. Mods write lists bare (dds,png) or with each item quoted
     *  ("dds", "png", Shinra Archaeology Cut; GitHub #138): both become an array. One bad line
     *  makes FFNx drop the whole file, so a lone or unbalanced quote is escaped as text. */
    static String tomlValue(String v) {
        String t = v.trim().replaceAll("\\s*[\\r\\n]+\\s*", " ");
        if (NUMBER.matcher(t).matches() || t.equalsIgnoreCase("true") || t.equalsIgnoreCase("false")) return t.toLowerCase(Locale.ROOT);
        if (t.startsWith("[") || QUOTED.matcher(t).matches()) return t;
        java.util.List<String> items = splitList(t);
        if (items.size() > 1) {
            StringBuilder b = new StringBuilder("[");
            for (String s : items) b.append(b.length() > 1 ? ", " : "").append(tomlValue(s));
            return b.append("]").toString();
        }
        return "\"" + t.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    /** One whole TOML string: no bare quote inside. */
    private static final Pattern QUOTED = Pattern.compile("\"(?:[^\"\\\\]|\\\\.)*\"");

    /** Split at the commas outside quotes; empty items (a trailing comma) are dropped. */
    private static java.util.List<String> splitList(String t) {
        java.util.List<String> out = new java.util.ArrayList<>();
        boolean quoted = false;
        int from = 0;
        for (int i = 0; i <= t.length(); i++) {
            char ch = i < t.length() ? t.charAt(i) : ',';
            if (ch == '"' && i < t.length()) quoted = !quoted;
            if (i < t.length() && (ch != ',' || quoted)) continue;
            if (!t.substring(from, i).trim().isEmpty()) out.add(t.substring(from, i).trim());
            from = i + 1;
        }
        return out;
    }

    /** Replace `key = ...` (uncommented, at line start) or append it. */
    private static String set(String toml, String key, String value) {
        Pattern p = Pattern.compile("(?m)^" + Pattern.quote(key) + "\\s*=.*$");
        Matcher m = p.matcher(toml);
        if (m.find()) return m.replaceFirst(Matcher.quoteReplacement(key + " = " + value));
        return toml + "\n" + key + " = " + value + "\n";
    }
}
