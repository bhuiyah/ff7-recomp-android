package com.ff7recomp;

import android.app.Activity;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

/**
 * Settings > On-screen controls > Size and layout (GitHub #28): the touch controls full screen,
 * as they sit over the game. Drag the D-pad, the face buttons or a shoulder group to move it; the
 * sliders set the size and opacity. Saved to the launcher's "touch_layout" setting, which
 * GameActivity gets at Play (TouchControls.setLayout). A foldable's inner screen keeps its own
 * layout, "touch_layout_square" (GitHub #66, TouchControls.layoutKey).
 */
public class TouchLayoutActivity extends Activity {
    private TouchControls controls;
    private SharedPreferences prefs;
    private String key;   // the setting for this screen's shape (#66)

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("launcher", MODE_PRIVATE);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF10141C);

        controls = new TouchControls(this, (b, lt, rt, lx, ly, rx, ry) -> { });
        controls.setExtra(prefs.getBoolean("touch_extra", false));
        controls.setLeftStick(prefs.getBoolean("touch_lstick", false));
        applyFloating();
        key = TouchControls.layoutKey(this);
        controls.setLayout(TouchControls.savedLayout(prefs, key));
        controls.setHidden(prefs.getString("touch_hidden", ""));
        controls.setPadStyle(prefs.getInt("touch_dpad", 0));   // #147
        controls.setSymbols(FfnxOptions.prompts(prefs));       // #174
        controls.setEditing(true, this::save);
        root.addView(controls, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // the panel: size, opacity, reset, done (in the middle, clear of the controls)
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(16), dp(12), dp(16), dp(12));
        panel.setBackgroundColor(0xE0202A3A);
        TextView hint = new TextView(this);
        hint.setText("Drag the D-pad, the face buttons, a stick or a shoulder group to move it "
                + "(or each button on its own, below). Drag this panel aside if it is in the way.");
        hint.setTextColor(0xB0FFFFFF);
        hint.setTextSize(14);
        panel.addView(hint);
        panel.addView(slider("Size", 50, 200, Math.round(controls.scale() * 100), v -> controls.setScale(v / 100f)));
        panel.addView(slider("Opacity", 15, 100, Math.round(controls.getAlpha() * 100), v -> controls.setAlpha(v / 100f)));
        // GitHub #62: an analog right stick (the battle camera, with Settings > Controller > Analog
        // stick) and L3 / R3 (FFNx's L3 shortcuts)
        android.widget.CheckBox extra = new android.widget.CheckBox(this);
        extra.setText("Right stick, L3 and R3");
        extra.setTextColor(Color.WHITE);
        extra.setTextSize(15);
        extra.setChecked(controls.extra());
        extra.setOnCheckedChangeListener((cb, on) -> {
            controls.setExtra(on);
            prefs.edit().putBoolean("touch_extra", on).apply();
            save();
        });
        panel.addView(extra);
        // GitHub #95: an analog left stick (360-degree walking with Settings > Controller > Analog
        // stick), and floating sticks: the stick jumps to where the finger lands in its area
        android.widget.CheckBox left = check("Left stick", controls.leftStick());
        panel.addView(left);
        android.widget.CheckBox floating = check("Floating sticks (the stick appears where your finger lands in its blue area)",
                prefs.getBoolean("touch_float", false));
        panel.addView(floating);
        LinearLayout areas = new LinearLayout(this);
        areas.setOrientation(LinearLayout.VERTICAL);
        LinearLayout leftArea = slider("Left area", 50, 400, prefs.getInt("touch_float_l", 100), v -> {
            prefs.edit().putInt("touch_float_l", v).apply();
            applyFloating();
        });
        LinearLayout rightArea = slider("Right area", 50, 400, prefs.getInt("touch_float_r", 100), v -> {
            prefs.edit().putInt("touch_float_r", v).apply();
            applyFloating();
        });
        areas.addView(leftArea);
        areas.addView(rightArea);
        panel.addView(areas);
        Runnable showAreas = () -> {
            boolean on = floating.isChecked();
            areas.setVisibility(on && (controls.leftStick() || controls.extra()) ? android.view.View.VISIBLE : android.view.View.GONE);
            leftArea.setVisibility(controls.leftStick() ? android.view.View.VISIBLE : android.view.View.GONE);
            rightArea.setVisibility(controls.extra() ? android.view.View.VISIBLE : android.view.View.GONE);
        };
        showAreas.run();
        left.setOnCheckedChangeListener((cb, on) -> {
            controls.setLeftStick(on);
            prefs.edit().putBoolean("touch_lstick", on).apply();
            showAreas.run();
            save();
        });
        floating.setOnCheckedChangeListener((cb, on) -> {
            prefs.edit().putBoolean("touch_float", on).apply();
            applyFloating();
            showAreas.run();
        });
        extra.setOnCheckedChangeListener((cb, on) -> {
            controls.setExtra(on);
            prefs.edit().putBoolean("touch_extra", on).apply();
            showAreas.run();
            save();
        });
        // GitHub #98: move and size each button on its own, and a snap grid for neat rows
        android.widget.CheckBox single = check("Move buttons one by one (tap one, then drag it or set its size)",
                prefs.getBoolean("touch_single", false));
        panel.addView(single);
        LinearLayout one = new LinearLayout(this);
        one.setOrientation(LinearLayout.VERTICAL);
        TextView picked = new TextView(this);
        picked.setTextColor(0xB0FFFFFF);
        picked.setTextSize(14);
        picked.setText("Tap a button to pick it");
        one.addView(picked);
        LinearLayout sizeRow = slider("Its size", 50, 200, 100, v -> controls.setSelectedSize(v / 100f));
        SeekBar sizeBar = (SeekBar) sizeRow.getChildAt(1);
        one.addView(sizeRow);
        Button back = new Button(this);
        back.setText("Put it back in its group");
        back.setOnClickListener(v -> { controls.resetSelected(); save(); });
        one.addView(back);
        panel.addView(one);
        java.util.function.BiConsumer<String, Float> onPick = (name, size) -> {
            picked.setText("Picked: " + controls.selectedTitle());
            sizeBar.setProgress(Math.round(size * 100) - 50);
        };
        Runnable showOne = () -> {
            boolean on = single.isChecked();
            controls.setSingle(on, onPick);
            one.setVisibility(on ? android.view.View.VISIBLE : android.view.View.GONE);
            if (!on) picked.setText("Tap a button to pick it");
        };
        showOne.run();
        single.setOnCheckedChangeListener((cb, on) -> { prefs.edit().putBoolean("touch_single", on).apply(); showOne.run(); });
        TextView gridLabel = new TextView(this);
        gridLabel.setText("Snap to a grid");
        gridLabel.setTextColor(Color.WHITE);
        gridLabel.setTextSize(15);
        panel.addView(gridLabel);
        android.widget.RadioGroup gridGroup = new android.widget.RadioGroup(this);
        gridGroup.setOrientation(android.widget.RadioGroup.HORIZONTAL);
        String[] gridNames = { "Off", "Extra fine", "Fine", "Medium", "Coarse" };   // Extra fine: #99
        int[] gridCells = { 0, 64, 32, 16, 8 };
        int curGrid = prefs.getInt("touch_grid", 0);
        controls.setGrid(curGrid);
        for (int gi = 0; gi < gridNames.length; gi++) {
            android.widget.RadioButton rb = new android.widget.RadioButton(this);
            rb.setId(android.view.View.generateViewId());
            rb.setText(gridNames[gi]);
            rb.setTextColor(Color.WHITE);
            rb.setTextSize(14);
            rb.setSingleLine(true);   // five options (#99): never squeeze one into a column of letters
            final int cells = gridCells[gi];
            rb.setOnClickListener(v -> { prefs.edit().putInt("touch_grid", cells).apply(); controls.setGrid(cells); });
            gridGroup.addView(rb);
            if (cells == curGrid) rb.setChecked(true);
        }
        // in a sideways scroller, so a narrow panel scrolls the options instead of wrapping one (#99)
        android.widget.HorizontalScrollView gridScroll = new android.widget.HorizontalScrollView(this);
        gridScroll.addView(gridGroup);
        panel.addView(gridScroll);
        // GitHub #147: the D-pad as a ring, a cross or four buttons (also in Settings)
        TextView padLabel = new TextView(this);
        padLabel.setText("D-pad style");
        padLabel.setTextColor(Color.WHITE);
        padLabel.setTextSize(15);
        panel.addView(padLabel);
        android.widget.RadioGroup padGroup = new android.widget.RadioGroup(this);
        padGroup.setOrientation(android.widget.RadioGroup.HORIZONTAL);
        for (int pi = 0; pi < TouchControls.PAD_STYLES.length; pi++) {
            android.widget.RadioButton rb = new android.widget.RadioButton(this);
            rb.setId(android.view.View.generateViewId());
            rb.setText(TouchControls.PAD_STYLES[pi]);
            rb.setTextColor(Color.WHITE);
            rb.setTextSize(14);
            rb.setSingleLine(true);
            final int style = pi;
            rb.setOnClickListener(v -> { prefs.edit().putInt("touch_dpad", style).apply(); controls.setPadStyle(style); });
            padGroup.addView(rb);
            if (pi == prefs.getInt("touch_dpad", 0)) rb.setChecked(true);
        }
        panel.addView(padGroup);
        Button shown = new Button(this);
        shown.setText("Buttons shown…");
        shown.setOnClickListener(v -> buttonsShown(this, prefs, () -> controls.setHidden(prefs.getString("touch_hidden", ""))));
        panel.addView(shown);
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER);
        Button reset = new Button(this);
        reset.setText("Reset");
        reset.setOnClickListener(v -> {
            // reset the controls themselves: recreate() runs onPause(), whose save() would
            // otherwise write the old layout straight back over the removed setting (#54)
            controls.setLayout("");
            prefs.edit().putString(key, "").apply();   // "": the default, not the other screen's (#66)
            recreate();
        });
        Button done = new Button(this);
        done.setText("Done");
        done.setOnClickListener(v -> { save(); finish(); });
        row.addView(reset);
        row.addView(done);
        panel.addView(row);
        FrameLayout.LayoutParams pp = new FrameLayout.LayoutParams(dp(360), ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER);
        pp.topMargin = dp(40);
        pp.bottomMargin = dp(8);
        // scrolls when the screen is too short for it (#95 made it taller)
        android.widget.ScrollView box = new android.widget.ScrollView(this);
        box.addView(panel);
        root.addView(box, pp);
        // the panel moves with a finger on its background (the controls under it stay reachable)
        final float[] last = new float[2];
        panel.setOnTouchListener((v, e) -> {
            if (e.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) { last[0] = e.getRawX(); last[1] = e.getRawY(); return true; }
            if (e.getActionMasked() == android.view.MotionEvent.ACTION_MOVE) {
                box.setTranslationX(box.getTranslationX() + e.getRawX() - last[0]);
                box.setTranslationY(box.getTranslationY() + e.getRawY() - last[1]);
                last[0] = e.getRawX(); last[1] = e.getRawY();
            }
            return true;
        });

        setContentView(root);
        Compat.hideSystemBars(getWindow());
    }

    /** Buttons shown (GitHub #88): every on-screen button with a tick; untick one to hide it. Kept
     *  at once in "touch_hidden"; changed runs after each change. */
    static void buttonsShown(Activity a, SharedPreferences prefs, Runnable changed) {
        int n = prefs.getBoolean("touch_extra", false) ? TouchControls.NAMES.length : TouchControls.NAMES_BASE;
        String[] titles = java.util.Arrays.copyOf(TouchControls.TITLES, n);
        java.util.Set<String> hidden = TouchControls.hiddenSet(prefs.getString("touch_hidden", ""));
        boolean[] on = new boolean[n];
        for (int i = 0; i < n; i++) on[i] = !hidden.contains(TouchControls.NAMES[i]);
        android.app.AlertDialog d = new android.app.AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Buttons shown")
                .setMultiChoiceItems(titles, on, (dlg, i, checked) -> {
                    if (checked) hidden.remove(TouchControls.NAMES[i]); else hidden.add(TouchControls.NAMES[i]);
                    prefs.edit().putString("touch_hidden", android.text.TextUtils.join(",", hidden)).apply();
                    changed.run();
                })
                .setNeutralButton("Show all", null)
                .setPositiveButton("Done", null)
                .create();
        d.show();
        // Show all leaves the list open, so that its ticks show it worked
        d.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
            hidden.clear();
            prefs.edit().putString("touch_hidden", "").apply();
            for (int i = 0; i < n; i++) { on[i] = true; d.getListView().setItemChecked(i, true); }
            changed.run();
        });
    }

    interface IntListener { void set(int v); }

    private android.widget.CheckBox check(String label, boolean on) {
        android.widget.CheckBox cb = new android.widget.CheckBox(this);
        cb.setText(label);
        cb.setTextColor(Color.WHITE);
        cb.setTextSize(15);
        cb.setChecked(on);
        return cb;
    }

    /** Floating sticks and their areas (#95), from the settings. */
    private void applyFloating() {
        controls.setFloating(prefs.getBoolean("touch_float", false),
                prefs.getInt("touch_float_l", 100) / 100f, prefs.getInt("touch_float_r", 100) / 100f);
    }

    private LinearLayout slider(String name, int min, int max, int value, IntListener l) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView label = new TextView(this);
        label.setTextColor(Color.WHITE);
        label.setTextSize(15);
        label.setMinWidth(dp(110));
        SeekBar bar = new SeekBar(this);
        bar.setMax(max - min);
        bar.setProgress(Math.max(0, Math.min(max - min, value - min)));
        label.setText(name + " " + (bar.getProgress() + min) + "%");
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean user) {
                label.setText(name + " " + (p + min) + "%");
                if (user) l.set(p + min);
            }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) { save(); }
        });
        row.addView(label);
        row.addView(bar, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return row;
    }

    private void save() { prefs.edit().putString(key, controls.layout()).apply(); }

    /** Folded or unfolded while editing (#66): this screen's layout is kept, the other
     *  screen's is shown (recreate() saves this one first, in onPause). */
    @Override
    public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        if (!TouchControls.layoutKey(this).equals(key)) recreate();
    }

    @Override
    protected void onPause() { save(); super.onPause(); }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
}
