package com.ff7recomp;

import android.content.SharedPreferences;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Settings > Sound and Settings > Game options (FF9Recomp parity: its Memoria settings page):
 * FFNx.toml keys a player would otherwise have to edit by hand, which the launcher could not
 * keep (FFNx.toml is written again before every start). Each is kept as "ffnx.KEY" in the
 * launcher's preferences only once it is changed; until then the template's value, or a mod's,
 * stands. A changed one wins over the mods (GameInstall.writeFfnxToml).
 */
final class FfnxOptions {
    static final String PREFIX = "ffnx.";
    /** Not an FFNx.toml key: GameInstall.writeLightingConfig puts it in lighting/config.toml. */
    static final String SHADOW_KEY = "ff7r_shadowmap_resolution";

    static final class Opt {
        final String key, label, help;
        final String[] values, names;   // a choice; null for an on/off switch
        final boolean defOn;            // a switch's value until it is changed (FFNx's template)
        Opt(String key, String label, String help, String[] values, String[] names) {
            this.key = key; this.label = label; this.help = help; this.values = values; this.names = names; this.defOn = false;
        }
        Opt(String key, String label, String help, boolean defOn) {
            this.key = key; this.label = label; this.help = help; this.values = null; this.names = null; this.defOn = defOn;
        }
        boolean isSwitch() { return values == null; }
    }

    private static final String[] VOL = { "-1", "100", "90", "80", "70", "60", "50", "40", "30", "20", "10", "0" };
    private static final String[] VOL_NAMES = { "Default", "100%", "90%", "80%", "70%", "60%", "50%", "40%", "30%", "20%", "10%", "Off" };

    // above 100%: a boost (src/hle/ff7_dsound.c and FFNx's engine; GitHub #80)
    private static final String[] BOOST = { "-1", "400", "300", "250", "200", "175", "150", "125", "100", "90", "80", "70", "60", "50", "40", "30", "20", "10", "0" };
    private static final String[] BOOST_NAMES = { "Default", "400%", "300%", "250%", "200%", "175%", "150%", "125%", "100%", "90%", "80%", "70%", "60%", "50%", "40%", "30%", "20%", "10%", "Off" };

    private static Opt boostable(String key, String label, String help) { return new Opt(key, label, help, BOOST, BOOST_NAMES); }
    private static Opt volume(String key, String label, String help) { return new Opt(key, label, help, VOL, VOL_NAMES); }

    static final Opt[] SOUND = {
        volume("external_music_volume", "Music", null),
        boostable("external_sfx_volume", "Sound effects", "Up to 400%: raise it if the music drowns out the effects"),
        boostable("ffmpeg_video_volume", "Movies", null),
        volume("external_voice_volume", "Voices", "With a voice-acting mod"),
        volume("external_ambient_volume", "Ambient sounds", "With an ambient-sound mod"),
        new Opt("ff7_footsteps", "Footsteps", "A footstep sound as you walk in fields", false),
        new Opt("enable_voice_music_fade", "Quieter music while a voice plays", "With a voice-acting mod", false),
        new Opt("enable_voice_auto_text", "Voiced text boxes close by themselves", "With a voice-acting mod: when the line has been spoken", true),
    };

    /** GitHub #174: 1, 2: PlayStation symbols, A as Cross or as Circle (tools/ffnx_edit_android.py, TouchControls.setSymbols). */
    static final String PROMPTS_KEY = "ff7r_button_prompts";

    static final Opt[] GAME = {
        new Opt(PROMPTS_KEY, "Button symbols",
                "The buttons shown in the game's texts and on the on-screen controls. PlayStation: \u2715 confirms for a PlayStation or Xbox "
                + "controller; \u25CB confirms for a handheld with A on the right",
                new String[] { "-1", "1", "2" }, new String[] { "A B X Y (default)", "PlayStation, \u2715 confirms", "PlayStation, \u25CB confirms" }),
        new Opt("external_music_resume", "Music carries on where it left off",
                "Back on the world map (and other known areas) the music resumes instead of starting again", true),
        new Opt("mdef_fix", "Armor counts toward magic defense", "A fix to the original game's formula (FFNx's default)", true),
        new Opt("ff7_field_autosize_text_box", "Text boxes fit their text", "In fields, dialogue boxes are sized to the text", false),
        // GitHub #96: the shadow map's size (lighting/config.toml's shadowmap_resolution, 4096 by
        // default): smaller is lighter on the GPU, with softer, blockier shadow edges
        new Opt(SHADOW_KEY, "Shadow detail",
                "With Advanced lighting: Medium or Low draws the shadows faster, with blurrier edges",
                new String[] { "-1", "4096", "2048", "1024" }, new String[] { "Default (High)", "High", "Medium", "Low" }),
        new Opt("enable_bilinear", "Smooth 3D textures", "Bilinear filtering on models' and menus' textures (the original is sharp pixels)", false),
        // GitHub #96: FFNx's advanced lighting without a mod that turns it on (Cosmos Gaia does);
        // once changed it wins over the mods, so it can also be turned off with Gaia enabled
        new Opt("enable_lighting", "Advanced lighting",
                "FFNx's real-time lighting and shadows on 3D models. Heavier on the GPU: lower the resolution if it slows down", false),
        // GitHub #96 follow-up: lighting in fields and on the world map, off in battles (heavier there)
        new Opt("ff7r_lighting_off_in_battle", "Advanced lighting off in battles",
                "With Advanced lighting on: battles are drawn without it (they are the heaviest part), fields and the world map keep it", false),
    };

    private FfnxOptions() {}

    static Opt[] all() {
        Opt[] a = new Opt[SOUND.length + GAME.length];
        System.arraycopy(SOUND, 0, a, 0, SOUND.length);
        System.arraycopy(GAME, 0, a, SOUND.length, GAME.length);
        return a;
    }

    /** The options changed in the launcher: FFNx.toml key -> value. */
    static Map<String, String> chosen(SharedPreferences p) {
        Map<String, String> m = new LinkedHashMap<>();
        for (Opt o : all()) {
            String v = p.getString(PREFIX + o.key, null);
            if (v != null && !v.isEmpty()) m.put(o.key, v);
        }
        return m;
    }

    /** PROMPTS_KEY as a number: 0 letters, 1 or 2 PlayStation. */
    static int prompts(SharedPreferences p) {
        String v = p.getString(PREFIX + PROMPTS_KEY, "");
        return "1".equals(v) ? 1 : "2".equals(v) ? 2 : 0;
    }

    static boolean known(String key) {
        for (Opt o : all()) if (o.key.equals(key)) return true;
        return false;
    }

    /** A choice's name for its stored value (the first, "Default", when it is not set). */
    static int index(Opt o, String v) {
        if (v != null) for (int i = 0; i < o.values.length; i++) if (o.values[i].equals(v)) return i;
        return 0;
    }
}
