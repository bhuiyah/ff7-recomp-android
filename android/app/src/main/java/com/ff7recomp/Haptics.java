package com.ff7recomp;

import android.content.Context;
import android.os.Build;
import android.os.VibrationAttributes;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;
import android.view.View;

/**
 * Vibrate when pressed (Settings > On-screen controls, GitHub #98): the on-screen buttons and the
 * panels' buttons all tap through here. System: Android's own touch-vibration setting decides (it
 * is off on many phones). Always: a short click from the motor whatever that setting says. Off:
 * never.
 *
 * GitHub #99: View.performHapticFeedback and a vibration without attributes are touch / unknown
 * usage, which Android drops while Power saving is on (VibrationSettings: in battery saver only
 * ringtone, alarm, communication, hardware-feedback and physical-emulation usages vibrate), and
 * the reporter's phone runs with Power saving on. On Android 13+ the click is now played as
 * USAGE_PHYSICAL_EMULATION, the usage for virtual controls standing in for physical ones: it
 * plays in battery saver and follows the "hardware feedback" intensity. System still asks
 * Android's touch-vibration setting first.
 */
final class Haptics {
    static final int SYSTEM = 0, ALWAYS = 1, OFF = 2;
    private static volatile int mode = SYSTEM;
    private static Vibrator vibrator;

    static void setMode(int m) { mode = m == ALWAYS || m == OFF ? m : SYSTEM; }
    static int mode() { return mode; }

    /** GitHub #99: Settings > On-screen controls > Vibration strength. 0 Light, 1 Medium (the
     *  2.0.3 pulse), 2 Strong (the reporter's Galaxy A15 felt Medium as half of its own UI's),
     *  3 Firm (2.0.6: between Medium and Strong, asked for on #99; stored as 3 so saved choices
     *  keep their meaning, shown between them). */
    static final int LIGHT = 0, MEDIUM = 1, STRONG = 2, FIRM = 3;
    private static volatile int strength = MEDIUM;
    static void setStrength(int s) {
        int n = s == LIGHT || s == STRONG || s == FIRM ? s : MEDIUM;
        if (n != strength) { strength = n; click = null; }
    }

    private static Vibrator vibrator(Context app) {
        if (vibrator != null) return vibrator;
        Vibrator v = null;
        if (Build.VERSION.SDK_INT >= 31) {
            android.os.VibratorManager vm = (android.os.VibratorManager) app.getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
            if (vm != null) v = vm.getDefaultVibrator();
        }
        if (v == null) v = (Vibrator) app.getSystemService(Context.VIBRATOR_SERVICE);
        if (v != null && v.hasVibrator()) vibrator = v;
        return vibrator;
    }

    private static VibrationEffect click;

    /**
     * GitHub #99 (Galaxy A15): EFFECT_CLICK is only a crisp click on vibrators that play it
     * natively (the Thor's, Pixels'). Elsewhere Android falls back to a pulse of about 10 ms,
     * too short for a plain motor to spin up: one press was not felt, only several overlapping
     * presses. Those vibrators get a 35 ms pulse at full strength instead.
     */
    private static VibrationEffect clickFor(Vibrator vib) {
        if (click != null) return click;
        boolean nativeClick = false;
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                nativeClick = vib.areAllEffectsSupported(VibrationEffect.EFFECT_CLICK)
                        == Vibrator.VIBRATION_EFFECT_SUPPORT_YES;
            } catch (RuntimeException ignored) { }
        }
        int st = strength;
        VibrationEffect e = null;
        if (nativeClick) {
            // Light = a tick, Medium = a click, Firm and Strong = a heavy click (each the motor's
            // own effect; such motors have only these three)
            int effect = st == LIGHT ? VibrationEffect.EFFECT_TICK
                    : st == STRONG || st == FIRM ? VibrationEffect.EFFECT_HEAVY_CLICK : VibrationEffect.EFFECT_CLICK;
            try { e = VibrationEffect.createPredefined(effect); } catch (RuntimeException ignored) { }
        }
        if (e == null) {
            // Plain motors: Light 25 ms at about half strength, Medium 35 ms full, Firm 50 ms full,
            // Strong 70 ms full
            boolean amp = vib.hasAmplitudeControl();
            int ms = st == LIGHT ? 25 : st == STRONG ? 70 : st == FIRM ? 50 : 35;
            int a = !amp ? VibrationEffect.DEFAULT_AMPLITUDE : st == LIGHT ? 140 : 255;
            e = VibrationEffect.createOneShot(ms, a);
        }
        return click = e;
    }

    /** A press on v; constant: the HapticFeedbackConstants value for the system setting's way. */
    static void tap(View v, int constant) {
        if (v == null) return;
        int m = mode;
        if (m == OFF) return;
        Context app = v.getContext().getApplicationContext();
        if (m == SYSTEM) {
            if (Build.VERSION.SDK_INT < 33) { v.performHapticFeedback(constant); return; }
            int on = 1;
            try { on = Settings.System.getInt(app.getContentResolver(), Settings.System.HAPTIC_FEEDBACK_ENABLED, 1); }
            catch (RuntimeException ignored) { }
            if (on == 0) return;
        }
        Vibrator vib = vibrator(app);
        if (vib == null) { v.performHapticFeedback(constant); return; }
        VibrationEffect click = clickFor(vib);
        try {
            if (Build.VERSION.SDK_INT >= 33)
                vib.vibrate(click, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_PHYSICAL_EMULATION));
            else
                vib.vibrate(click);
        } catch (RuntimeException e) {
            try { vib.vibrate(VibrationEffect.createOneShot(35, VibrationEffect.DEFAULT_AMPLITUDE)); } catch (RuntimeException ignored) { }
        }
    }
}
