package com.tvshortcuts.launcher;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

/** Records remote presses or tap spots in another app and repeats them. */
public class MacroService extends AccessibilityService {

    static volatile MacroService instance;

    private static final String PREFS = "tv_macros";
    private static final String KEY = "items";
    private static final int MAX_STEPS = 100;
    private static final long HOLD_MS = 900;

    private final Handler h = new Handler(Looper.getMainLooper());
    private WindowManager wm;
    private TextView pill;
    private Cross cross;

    private JSONObject rec;
    private JSONArray steps;
    private long last;
    private boolean leftSelf;

    private boolean playing;
    private int playId;
    private String front = "";
    private long lastRun;
    private boolean backHeld;

    static JSONArray load(Context c) {
        try {
            SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            return new JSONArray(p.getString(KEY, "[]"));
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    static void save(Context c, JSONArray a) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, a.toString()).apply();
    }

    static JSONObject find(Context c, String id) {
        JSONArray a = load(c);
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null && o.optString("id").equals(id)) return o;
        }
        return null;
    }

    @Override
    protected void onServiceConnected() {
        instance = this;
        wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
    }

    @Override
    public boolean onUnbind(Intent intent) {
        cancelPlay();
        hideOverlay();
        instance = null;
        return super.onUnbind(intent);
    }

    @Override
    public void onInterrupt() {
        cancelPlay();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent e) {
        if (e.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || e.getPackageName() == null) return;
        String pkg = e.getPackageName().toString();
        if (pkg.equals("android") || pkg.equals("com.android.systemui") || isKeyboard(pkg)) return;
        // Only the real home screen counts for this app, not its own overlays.
        if (pkg.equals(getPackageName()) && !String.valueOf(e.getClassName()).endsWith(".MainActivity")) return;
        String before = front;
        front = pkg;
        if (rec != null) {
            if (!pkg.equals(getPackageName())) leftSelf = true;
            else if (leftSelf) finishRecording();
            return;
        }
        if (playing || pkg.equals(before) || SystemClock.uptimeMillis() - lastRun < 10000) return;
        JSONArray a = load(this);
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null && o.optBoolean("auto") && pkg.equals(o.optString("pkg"))) {
                play(o, false);
                return;
            }
        }
    }

    private boolean isKeyboard(String pkg) {
        String ime = Settings.Secure.getString(getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
        return ime != null && ime.startsWith(pkg + "/");
    }

    private boolean launch(String pkg) {
        PackageManager pm = getPackageManager();
        Intent i = pm.getLeanbackLaunchIntentForPackage(pkg);
        if (i == null) i = pm.getLaunchIntentForPackage(pkg);
        if (i == null) {
            toast("That app is not installed");
            return false;
        }
        // Start fresh, so every run begins on the same screen.
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        startActivity(i);
        return true;
    }

    /* ---------- recording ---------- */

    void record(final String pkg, final String name, final String mode) {
        h.post(new Runnable() {
            @Override
            public void run() {
                cancelPlay();
                hideOverlay();
                try {
                    rec = new JSONObject();
                    rec.put("id", String.valueOf(System.currentTimeMillis()));
                    rec.put("pkg", pkg);
                    rec.put("name", name);
                    rec.put("mode", mode);
                    rec.put("auto", false);
                    steps = new JSONArray();
                    leftSelf = false;
                    if (!launch(pkg)) {
                        rec = null;
                        return;
                    }
                    front = pkg;
                    last = SystemClock.uptimeMillis();
                    showOverlay("tap".equals(mode));
                } catch (Exception e) {
                    rec = null;
                    hideOverlay();
                    toast("Could not start recording");
                }
            }
        });
    }

    private void addStep(String type, float x, float y) {
        try {
            long now = SystemClock.uptimeMillis();
            JSONObject s = new JSONObject();
            s.put("t", type);
            s.put("d", Math.min(15000, now - last));
            if ("tap".equals(type)) {
                s.put("x", (double) x);
                s.put("y", (double) y);
            }
            steps.put(s);
            last = now;
            updatePill();
            if (steps.length() >= MAX_STEPS) finishRecording();
        } catch (Exception e) {
            toast("Could not record that step");
        }
    }

    private void finishRecording() {
        if (rec == null) return;
        JSONObject done = rec;
        rec = null;
        hideOverlay();
        if (steps.length() == 0) {
            toast("Nothing recorded");
            return;
        }
        try {
            done.put("steps", steps);
            JSONArray a = load(this);
            a.put(done);
            save(this, a);
            toast("Saved: " + done.optString("name"));
        } catch (Exception e) {
            toast("Could not save");
        }
    }

    /* ---------- playing ---------- */

    void run(final JSONObject m) {
        h.post(new Runnable() {
            @Override
            public void run() {
                if (rec == null) play(m, true);
            }
        });
    }

    private void play(final JSONObject m, boolean open) {
        cancelPlay();
        final JSONArray list = m.optJSONArray("steps");
        if (list == null) return;
        if (open && !launch(m.optString("pkg"))) return;
        front = m.optString("pkg");
        playing = true;
        lastRun = SystemClock.uptimeMillis();
        toast("Running " + m.optString("name") + " (Back to stop)");
        next(list, 0, playId);
    }

    private void next(final JSONArray list, final int i, final int id) {
        if (i >= list.length()) {
            playing = false;
            lastRun = SystemClock.uptimeMillis();
            return;
        }
        final JSONObject s = list.optJSONObject(i);
        h.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (id != playId) return;
                perform(s);
                next(list, i + 1, id);
            }
        }, Math.max(250, s.optLong("d")));
    }

    private void cancelPlay() {
        playId++;
        playing = false;
    }

    private void perform(JSONObject s) {
        String t = s.optString("t");
        if ("back".equals(t)) {
            performGlobalAction(GLOBAL_ACTION_BACK);
        } else if ("tap".equals(t)) {
            tap((float) s.optDouble("x"), (float) s.optDouble("y"));
        } else if (Build.VERSION.SDK_INT >= 33) {
            if ("up".equals(t)) performGlobalAction(GLOBAL_ACTION_DPAD_UP);
            else if ("down".equals(t)) performGlobalAction(GLOBAL_ACTION_DPAD_DOWN);
            else if ("left".equals(t)) performGlobalAction(GLOBAL_ACTION_DPAD_LEFT);
            else if ("right".equals(t)) performGlobalAction(GLOBAL_ACTION_DPAD_RIGHT);
            else if ("ok".equals(t)) performGlobalAction(GLOBAL_ACTION_DPAD_CENTER);
        }
    }

    /** x and y are fractions of the screen. */
    private void tap(float x, float y) {
        if (Build.VERSION.SDK_INT < 24) return;
        DisplayMetrics m = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(m);
        Path p = new Path();
        p.moveTo(x * m.widthPixels, y * m.heightPixels);
        dispatchGesture(new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(p, 0, 60)).build(), null, null);
    }

    /* ---------- remote keys ---------- */

    private final Runnable holdBack = new Runnable() {
        @Override
        public void run() {
            backHeld = true;
            finishRecording();
        }
    };

    @Override
    protected boolean onKeyEvent(KeyEvent e) {
        // Ignore the presses this service sends itself.
        if (e.getDeviceId() < 0) return false;
        int k = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        if (k == KeyEvent.KEYCODE_BACK) {
            if (rec != null) {
                if (down) {
                    if (e.getRepeatCount() == 0) {
                        backHeld = false;
                        h.postDelayed(holdBack, HOLD_MS);
                    }
                } else {
                    h.removeCallbacks(holdBack);
                    if (!backHeld) {
                        addStep("back", 0, 0);
                        performGlobalAction(GLOBAL_ACTION_BACK);
                    }
                }
                return true;
            }
            if (backHeld) {
                if (!down) backHeld = false;
                return true;
            }
            if (playing && down) {
                cancelPlay();
                toast("Stopped");
            }
            return false;
        }
        if (rec == null) return false;
        String dir = k == KeyEvent.KEYCODE_DPAD_UP ? "up" : k == KeyEvent.KEYCODE_DPAD_DOWN ? "down"
                : k == KeyEvent.KEYCODE_DPAD_LEFT ? "left" : k == KeyEvent.KEYCODE_DPAD_RIGHT ? "right" : null;
        boolean ok = k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER
                || k == KeyEvent.KEYCODE_NUMPAD_ENTER;
        if (dir == null && !ok) return false;
        if (cross != null) {
            if (down && dir != null) cross.move(dir, e.getRepeatCount());
            if (down && ok && e.getRepeatCount() == 0) {
                addStep("tap", cross.x, cross.y);
                if (cross != null) tap(cross.x, cross.y);
            }
            return true;
        }
        if (down && (dir != null || e.getRepeatCount() == 0)) addStep(dir != null ? dir : "ok", 0, 0);
        return false;
    }

    /* ---------- overlay ---------- */

    private WindowManager.LayoutParams params(int w, int hgt) {
        return new WindowManager.LayoutParams(w, hgt,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
    }

    private void showOverlay(boolean tapMode) {
        if (tapMode) {
            cross = new Cross(this);
            wm.addView(cross, params(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT));
        }
        pill = new TextView(this);
        pill.setTextColor(Color.WHITE);
        pill.setTextSize(14);
        pill.setBackgroundColor(0xE60A0F1E);
        pill.setPadding(32, 16, 32, 16);
        WindowManager.LayoutParams p = params(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT);
        p.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        p.y = 24;
        wm.addView(pill, p);
        updatePill();
    }

    private void updatePill() {
        if (pill == null) return;
        pill.setText("\u25CF REC  " + steps.length() + " steps  |  "
                + (cross != null ? "Arrows move, OK taps  |  " : "") + "Hold Back to save");
    }

    private void hideOverlay() {
        h.removeCallbacks(holdBack);
        try {
            if (pill != null) wm.removeView(pill);
            if (cross != null) wm.removeView(cross);
        } catch (Exception ignored) {
        }
        pill = null;
        cross = null;
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private static class Cross extends View {
        float x = 0.5f, y = 0.5f;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        Cross(Context c) {
            super(c);
        }

        void move(String dir, int repeat) {
            float step = repeat > 4 ? 0.04f : 0.012f;
            if (dir.equals("left")) x -= step;
            else if (dir.equals("right")) x += step;
            else if (dir.equals("up")) y -= step * 1.6f;
            else y += step * 1.6f;
            x = Math.max(0.01f, Math.min(0.99f, x));
            y = Math.max(0.01f, Math.min(0.99f, y));
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            // Match the full-screen fractions used by tap().
            DisplayMetrics m = new DisplayMetrics();
            ((WindowManager) getContext().getSystemService(Context.WINDOW_SERVICE)).getDefaultDisplay().getRealMetrics(m);
            int[] at = new int[2];
            getLocationOnScreen(at);
            float px = x * m.widthPixels - at[0], py = y * m.heightPixels - at[1];
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(8);
            p.setColor(Color.BLACK);
            draw(c, px, py);
            p.setStrokeWidth(4);
            p.setColor(0xFFFFC247);
            draw(c, px, py);
        }

        private void draw(Canvas c, float px, float py) {
            c.drawCircle(px, py, 26, p);
            c.drawLine(px - 46, py, px - 10, py, p);
            c.drawLine(px + 10, py, px + 46, py, p);
            c.drawLine(px, py - 46, px, py - 10, p);
            c.drawLine(px, py + 10, px, py + 46, p);
        }
    }
}
