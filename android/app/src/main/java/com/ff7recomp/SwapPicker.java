package com.ff7recomp;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;

/**
 * Who takes the member's place? (Swap members in battle, GitHub #177.) The game is paused and
 * src/ffnx_port/party_swap.cpp keeps the list and the choice ("pick" in the snapshot): the D-pad,
 * OK and Cancel work there, a tap here sends a command. This draws it for the second screen's
 * panels (CompanionView) and, without them, as a window over the game (Over). The DS view has a page of its own.
 */
final class SwapPicker {
    static final int CANCEL = 10, CHOOSE = 20;             // nativeCommand: CHOOSE + the character's id

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), line = new Paint(Paint.ANTI_ALIAS_FLAG), text = new Paint(Paint.ANTI_ALIAS_FLAG),
            pic = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final RectF[] cells = new RectF[6];
    private final RectF back = new RectF(), box = new RectF(), r = new RectF();
    private JSONArray list;
    private volatile GameFont font;
    private volatile Bitmap[] faces;
    private int down = -1;

    private static final int WHITE = 0xFFFFFFFF, TEAL = 0xFF40DCE2, GOLD = 0xFFFFD65A, GREY = 0xFF8A92AE;

    SwapPicker(Context c) {
        for (int i = 0; i < cells.length; i++) cells[i] = new RectF();
        line.setStyle(Paint.Style.STROKE);
        text.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        final Context app = c.getApplicationContext();
        new Thread(() -> {
            File game = new File(Storage.root(app), "game");
            faces = Portraits.load(game);
            font = GameFont.load(game);
        }, "swap-picker").start();
    }

    /** The question in the middle of (0, 0, w, h); own: a portrait to use instead of the game's, or null. */
    void draw(Canvas c, float w, float h, JSONObject pick, java.util.function.IntFunction<Bitmap> own) {
        list = pick.optJSONArray("list");
        final int n = list == null ? 0 : Math.min(6, list.length()), rows = Math.max(1, (n + 1) / 2);
        fill.setShader(null);
        fill.setColor(0xA0000000);
        c.drawRect(0, 0, w, h, fill);
        // 1180 x (118 + 210 a row), as large as fits
        final float s = Math.min(w * 0.96f / 1180f, h * 0.96f / (118 + 3 * 210)), bw = 1180 * s, bh = (118 + rows * 210) * s;
        box.set((w - bw) / 2, (h - bh) / 2, (w + bw) / 2, (h + bh) / 2);
        window(c, box, s, false);
        label(c, "Swap " + pick.optString("who") + " for...", box.left + 34 * s, box.top + 66 * s, 44 * s, bw - 300 * s, WHITE, Paint.Align.LEFT);
        back.set(box.right - 214 * s, box.top + 16 * s, box.right - 18 * s, box.top + 92 * s);
        window(c, back, s, down == 6);
        label(c, "Back", back.centerX(), back.centerY() + 15 * s, 40 * s, 170 * s, WHITE, Paint.Align.CENTER);
        for (int i = 0; i < 6; i++) {
            if (i >= n) { cells[i].setEmpty(); continue; }
            JSONObject m = list.optJSONObject(i);
            float x = box.left + (18 + i % 2 * 577) * s, y = box.top + (106 + i / 2 * 210) * s;
            RectF b = cells[i];
            b.set(x, y, x + 567 * s, y + 200 * s);
            boolean ok = m.optInt("ok") == 1, on = i == pick.optInt("sel");
            window(c, b, s, on || down == i);
            if (on) {
                line.setColor(GOLD);
                line.setStrokeWidth(5 * s);
                r.set(b);
                r.inset(3 * s, 3 * s);
                c.drawRoundRect(r, 12 * s, 12 * s, line);
            }
            Bitmap f = own.apply(m.optInt("id"));
            if (f == null && faces != null && m.optInt("id") < faces.length) f = faces[m.optInt("id")];
            r.set(b.left + 14 * s, b.top + 14 * s, b.left + 164 * s, b.top + 186 * s);
            if (f != null) {
                pic.setAlpha(ok ? 255 : 90);
                float k = Math.min(r.width() / f.getWidth(), r.height() / f.getHeight()), fw = f.getWidth() * k, fh = f.getHeight() * k;
                r.set(r.centerX() - fw / 2, r.centerY() - fh / 2, r.centerX() + fw / 2, r.centerY() + fh / 2);
                c.drawBitmap(f, null, r, pic);
            }
            float tx = b.left + 184 * s, rx = b.right - 24 * s;
            label(c, m.optString("name"), tx, b.top + 56 * s, 42 * s, 220 * s, ok ? WHITE : GREY, Paint.Align.LEFT);
            label(c, "LV " + m.optInt("lv"), rx, b.top + 56 * s, 36 * s, 130 * s, ok ? WHITE : GREY, Paint.Align.RIGHT);
            stat(c, "HP", m.optInt("hp"), m.optInt("mhp"), tx, rx, b.top + 112 * s, 0xFF5AAAFA, ok, s);
            stat(c, "MP", m.optInt("mp"), m.optInt("mmp"), tx, rx, b.top + 168 * s, 0xFF5AD28C, ok, s);
        }
    }

    private void stat(Canvas c, String k, int now, int max, float x, float rx, float y, int color, boolean ok, float s) {
        label(c, k, x, y, 34 * s, 80 * s, ok ? TEAL : GREY, Paint.Align.LEFT);
        label(c, now + " / " + max, rx, y, 36 * s, 270 * s, ok ? WHITE : GREY, Paint.Align.RIGHT);
        fill.setShader(null);
        fill.setColor(0xFF14162C);
        r.set(x, y + 8 * s, rx, y + 15 * s);
        c.drawRect(r, fill);
        fill.setColor(ok ? color : GREY);
        r.right = x + (rx - x) * Math.min(1f, now / (float) Math.max(1, max));
        c.drawRect(r, fill);
    }

    /** One of the game's windows: blue, darker to the lower right, in a pale frame. */
    private void window(Canvas c, RectF b, float s, boolean lit) {
        fill.setColor(0xFF000000);                              // the gradient goes by its alpha
        fill.setShader(new LinearGradient(b.left, b.top, b.right, b.bottom, lit ? 0xFF4A6CD8 : 0xFF2850A8, lit ? 0xFF1C2C88 : 0xFF000040, Shader.TileMode.CLAMP));
        c.drawRoundRect(b, 12 * s, 12 * s, fill);
        fill.setShader(null);
        line.setColor(0xFFD4D8E4);
        line.setStrokeWidth(4 * s);
        c.drawRoundRect(b, 12 * s, 12 * s, line);
    }

    private void label(Canvas c, String t, float x, float y, float size, float max, int color, Paint.Align a) {
        GameFont f = font;
        text.setTextSize(size);
        float w = f != null ? f.measure(t, size, text) : text.measureText(t);
        if (w > max) size *= max / w;
        for (int k = 0; k < 2; k++) {
            float d = k == 0 ? Math.max(1.5f, size / 14) : 0;
            int col = k == 0 ? 0xFF101020 : color;
            if (f != null) { f.draw(c, t, x + d, y + d, size, col, a, text); continue; }
            text.setTextSize(size);
            text.setColor(col);
            text.setTextAlign(a);
            c.drawText(t, x + d, y + d, text);
        }
    }

    /** A touch while it is open; what is under it answers when the finger goes up there. */
    boolean touch(View v, MotionEvent e) {
        int at = -1;
        for (int i = 0; i < 6; i++) if (cells[i].contains(e.getX(), e.getY())) at = i;
        if (back.contains(e.getX(), e.getY())) at = 6;
        switch (e.getActionMasked()) {
        case MotionEvent.ACTION_DOWN: down = at; break;
        case MotionEvent.ACTION_UP:
            JSONObject m = at >= 0 && at < 6 && list != null ? list.optJSONObject(at) : null;
            if (at == down && (at == 6 || m != null && m.optInt("ok") == 1)) {
                Haptics.tap(v, HapticFeedbackConstants.VIRTUAL_KEY);
                CompanionView.nativeCommand(at == 6 ? CANCEL : CHOOSE + m.optInt("id"));
            }
            down = -1;
            break;
        case MotionEvent.ACTION_CANCEL: down = -1; break;
        default: if (at != down) down = -1; break;
        }
        v.invalidate();
        return true;
    }

    /** Over the game, on top of the on-screen controls, when no panels show it. */
    static final class Over extends View {
        private final Handler handler = new Handler(Looper.getMainLooper());
        private SwapPicker picker;
        private JSONObject pick;
        private final Runnable poll = new Runnable() {
            @Override public void run() {
                boolean battle = false;
                JSONObject now = null;
                try {
                    JSONObject s = new JSONObject(CompanionView.snapshot());
                    battle = "battle".equals(s.optString("mode"));
                    if (battle && s.optInt("swap") == 1) {
                        if (picker == null) picker = new SwapPicker(getContext());      // its pictures, before they are asked for
                        now = CompanionView.onScreen() ? null : s.optJSONObject("pick");
                    }
                } catch (org.json.JSONException | RuntimeException e) { /* no picture this time */ }
                pick = now;
                setVisibility(pick != null ? VISIBLE : GONE);
                if (pick != null) invalidate();
                handler.postDelayed(this, pick != null ? 33 : battle ? 80 : 400);
            }
        };

        Over(Context c) { super(c); setVisibility(GONE); }
        @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); handler.post(poll); }
        @Override protected void onDetachedFromWindow() { handler.removeCallbacks(poll); super.onDetachedFromWindow(); }
        @Override protected void onDraw(Canvas c) { if (pick != null && picker != null) picker.draw(c, getWidth(), getHeight(), pick, id -> null); }
        @Override public boolean onTouchEvent(MotionEvent e) { return pick != null && picker != null && picker.touch(this, e); }
    }
}
