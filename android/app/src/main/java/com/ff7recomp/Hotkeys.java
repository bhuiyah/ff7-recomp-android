package com.ff7recomp;

import android.content.SharedPreferences;
import android.view.KeyEvent;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Settings > Controller > Hotkeys (GitHub #149): one button of the controller, handheld or keyboard
 * for what the panels' buttons do, without FFNx's hold-L3 combinations. Kept in the launcher
 * setting "hotkeys" as "ACTION=KEY,...". A key is Android's key code, or minus the scan code for a
 * button Android has no code for (some handhelds' extra buttons).
 */
final class Hotkeys {
    /** Open and close the panels; switch the second screen between the DS view and the panels
     *  (#152); the rest are companion.cpp's commands. */
    static final int PANELS = 100, DSVIEW = 101;
    static final int SPEED = 1, SAVE = 2, LOAD = 3, BATTLES = 4, BPLUS = 5, SLOW = 6, AUTO = 7, ESCAPE = 8, MEMBER = 9;
    static final int[] ACTIONS = { SPEED, SLOW, BATTLES, BPLUS, AUTO, ESCAPE, MEMBER, SAVE, LOAD, PANELS, DSVIEW };
    static final String[] NAMES = { "Speed up", "Slow motion", "Random battles on/off", "Battle+ on/off", "Auto battle on/off", "Auto escape on/off", "Swap member (in battle)",
            "Save state", "Load state", "Open or close the panels", "Second screen: DS view or panels" };

    static int id(KeyEvent e) { return e.getKeyCode() != KeyEvent.KEYCODE_UNKNOWN ? e.getKeyCode() : -e.getScanCode(); }

    /** Key -> action. */
    static Map<Integer, Integer> read(SharedPreferences prefs) {
        Map<Integer, Integer> m = new LinkedHashMap<>();
        for (String s : prefs.getString("hotkeys", "").split(",")) {
            int eq = s.indexOf('=');
            if (eq <= 0) continue;
            try {
                int action = Integer.parseInt(s.substring(0, eq).trim()), key = Integer.parseInt(s.substring(eq + 1).trim());
                boolean known = false;
                for (int a : ACTIONS) known |= a == action;
                if (known && key != 0) m.put(key, action);
            } catch (NumberFormatException ignored) { }   // a damaged entry: left out
        }
        return m;
    }

    static Integer keyOf(Map<Integer, Integer> keys, int action) {
        for (Map.Entry<Integer, Integer> k : keys.entrySet()) if (k.getValue() == action) return k.getKey();
        return null;
    }

    /** Gives the action this key (0: none). A key does one thing: it leaves the action it had. */
    static void set(SharedPreferences prefs, int action, int key) {
        Map<Integer, Integer> m = read(prefs);
        m.values().removeIf(a -> a == action);
        if (key != 0) m.put(key, action);
        StringBuilder s = new StringBuilder();
        for (Map.Entry<Integer, Integer> k : m.entrySet())
            s.append(s.length() > 0 ? "," : "").append(k.getValue()).append('=').append(k.getKey());
        prefs.edit().putString("hotkeys", s.toString()).apply();
    }

    /** The action of this event's button, or 0. */
    static int action(Map<Integer, Integer> keys, KeyEvent e) {
        if (keys.isEmpty()) return 0;
        Integer a = keys.get(id(e));
        return a == null ? 0 : a;
    }

    /** Buttons the game or Android cannot do without. L2 / R2 too: most pads send them as an axis
     *  beside the key, which would still reach the game. */
    static boolean reserved(KeyEvent e) {
        switch (e.getKeyCode()) {
            case KeyEvent.KEYCODE_UNKNOWN: return e.getScanCode() == 0;
            case KeyEvent.KEYCODE_BUTTON_L2: case KeyEvent.KEYCODE_BUTTON_R2:
            case KeyEvent.KEYCODE_BUTTON_START: case KeyEvent.KEYCODE_BUTTON_SELECT:
            case KeyEvent.KEYCODE_HOME: case KeyEvent.KEYCODE_POWER: case KeyEvent.KEYCODE_APP_SWITCH: return true;
            default: return dialogKey(e.getKeyCode());
        }
    }

    /** Moving about, confirming and cancelling. */
    static boolean dialogKey(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP: case KeyEvent.KEYCODE_DPAD_DOWN: case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT: case KeyEvent.KEYCODE_DPAD_CENTER: case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A: case KeyEvent.KEYCODE_BUTTON_B: case KeyEvent.KEYCODE_BACK: return true;
            default: return false;
        }
    }

    /** "BUTTON_THUMBL" as "L3", "BUTTON_C" as "C", "F5" as it is. */
    static String keyName(int key) {
        if (key < 0) return "button " + -key;
        switch (key) {
            case KeyEvent.KEYCODE_BUTTON_THUMBL: return "L3";
            case KeyEvent.KEYCODE_BUTTON_THUMBR: return "R3";
            default:
                String s = KeyEvent.keyCodeToString(key).replace("KEYCODE_", "").replace("BUTTON_", "").replace('_', ' ');
                return s.matches("\\d+") && key >= KeyEvent.KEYCODE_BUTTON_1 ? "button " + s : s;
        }
    }

    /** What to tell the player after it, from the game's state for the panels; null: nothing. */
    static String now(int action, String state) {
        if (action == SAVE) return "Saving state";
        if (action == LOAD) return "Loading state";
        try {
            org.json.JSONObject j = new org.json.JSONObject(state);
            if (!j.has("speed")) return null;   // the game is not that far yet
            switch (action) {
                case SPEED: case SLOW: {
                    int slow = j.optInt("slow");   // a percentage, 0 when not slowed down
                    return slow > 0 ? "Speed " + slow / 100f + "x" : "Speed " + j.optString("speedx", "1") + "x";
                }
                case BATTLES: return "Random battles " + (j.optInt("noenc") != 0 ? "off" : "on");
                case BPLUS: return "Battle+ " + (j.optInt("bplus") != 0 ? "on" : "off");
                case AUTO: return "Auto battle " + (j.optInt("auto") != 0 ? "on" : "off");
                case ESCAPE: return "Auto escape " + (j.optInt("esc") != 0 ? "on" : "off");
                default: return null;
            }
        } catch (org.json.JSONException e) { return null; }
    }
}
