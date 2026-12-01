package io.github.dreamgallery.idoly.localify;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

import org.json.JSONException;

import java.io.File;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.Locale;

final class PhoneSubtitles {
    private static final String TAG = "IdolyPhone";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static File dataRoot;
    private static PhoneSubtitlePack.Cue[] active;
    private static volatile Locale textLocale = Locale.JAPANESE;
    private static volatile String caption = "";

    // The view and the Activity are accessed only on the Android UI thread.
    private static WeakReference<Activity> foreground = new WeakReference<>(null);
    private static TextView label;
    private static FrameLayout parent;
    private static final float STANDARD_TOP = 0.563f, STANDARD_BOTTOM = 0.629f;
    private static float areaTop = STANDARD_TOP, areaBottom = STANDARD_BOTTOM;

    static synchronized void configure(File dataDir) {
        dataRoot = dataDir;
    }

    static synchronized boolean select(String asset) {
        active = null;
        if (asset != null && dataRoot != null) {
            try {
                PhoneSubtitlePack.Track track = PhoneSubtitlePack.load(new File(dataRoot, PhoneSubtitlePack.NAME), asset);
                if (track != null) {
                    active = track.cues;
                    textLocale = track.locale;
                }
            } catch (IOException | JSONException ex) {
                Log.w(TAG, "Cannot read telephone subtitles", ex);
            }
        }
        if (BuildConfig.DEBUG) Log.d(TAG, "Track " + asset + " matched=" + (active != null));
        setArea(STANDARD_TOP, STANDARD_BOTTOM);
        show("");
        return active != null;
    }

    static void setArea(float top, float bottom) {
        MAIN.post(() -> {
            if (top == areaTop && bottom == areaBottom) return;
            areaTop = top;
            areaBottom = bottom;
            if (BuildConfig.DEBUG) Log.d(TAG, "Subtitle area " + top + ".." + bottom);
            place();
        });
    }

    // The caller asks again at the next boundary (or immediately on a rewind).
    // Bounds are [start, end), so a silence never retains the preceding line.
    static synchronized long position(long ms) {
        int lo = 0, hi = active == null ? 0 : active.length;
        while (lo < hi) {
            int mid = lo + (hi - lo) / 2;
            if (active[mid].end <= ms) lo = mid + 1;
            else hi = mid;
        }
        if (active == null || lo == active.length) {
            show("");
            return Long.MAX_VALUE;
        }
        PhoneSubtitlePack.Cue cue = active[lo];
        boolean visible = ms >= cue.start;
        show(visible ? cue.text : "");
        return visible ? cue.end : cue.start;
    }

    private static void show(String text) {
        if (text.equals(caption)) return;
        caption = text;
        if (BuildConfig.DEBUG) Log.d(TAG, "Caption " + (text.isEmpty() ? "hidden" : "visible"));
        MAIN.post(PhoneSubtitles::render);
    }

    static void resume(Activity activity) {
        if (foreground.get() != activity) detach();
        foreground = new WeakReference<>(activity);
        render();
    }

    static void pause(Activity activity) {
        if (foreground.get() == activity) {
            foreground.clear();
            detach();
        }
    }

    private static final View.OnLayoutChangeListener LAYOUT =
            (view, l, t, r, b, oldL, oldT, oldR, oldB) -> {
                if (r - l != oldR - oldL || b - t != oldB - oldT) place();
            };

    private static void place() {
        if (parent == null || label == null) return;
        int w = parent.getWidth(), h = parent.getHeight();
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        lp.topMargin = Math.round(h * (areaTop + areaBottom) / 2);
        if (w > 0 && h > 0) {
            int maxWidth = Math.round(w * 0.90f);
            int maxHeight = Math.round(h * (areaBottom - areaTop));
            label.setMaxWidth(maxWidth);
            for (int size = 16; size >= 11; size--) {
                label.setTextSize(size);
                label.measure(View.MeasureSpec.makeMeasureSpec(maxWidth, View.MeasureSpec.AT_MOST),
                        View.MeasureSpec.UNSPECIFIED);
                if (label.getMeasuredHeight() <= maxHeight) break;
            }
        }
        label.setLayoutParams(lp);
    }

    private static void detach() {
        if (parent != null) {
            parent.removeOnLayoutChangeListener(LAYOUT);
            parent.removeView(label);
        }
        parent = null;
        label = null;
    }

    private static void render() {
        Activity activity = foreground.get();
        String text = caption;
        if (activity == null || text.isEmpty()) {
            detach();
            return;
        }
        View content = activity.getWindow().getDecorView();
        if (!(content instanceof FrameLayout) || activity.isFinishing() || activity.isDestroyed()) return;
        if (content != parent) {
            detach();
            parent = (FrameLayout) content;
            label = new TextView(activity);
            float dp = activity.getResources().getDisplayMetrics().density;
            int x = Math.round(10 * dp), y = Math.round(3 * dp);
            label.setPadding(x, y, x, y);
            label.setGravity(Gravity.CENTER);
            label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            label.setTextSize(16);
            label.setIncludeFontPadding(false);
            label.setTextColor(Color.WHITE);
            label.setClickable(false);
            label.setFocusable(false);
            GradientDrawable background = new GradientDrawable();
            background.setColor(0xB3202020);
            background.setCornerRadius(8 * dp);
            label.setBackground(background);
            label.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) ->
                    v.setTranslationY(-(b - t) * 0.5f));
            parent.addView(label);
            parent.addOnLayoutChangeListener(LAYOUT);
        }
        if (!label.getTextLocale().equals(textLocale)) label.setTextLocale(textLocale);
        label.setText(text);
        place();
    }
}
