package io.github.dreamgallery.idoly.localify;

import android.app.Activity;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.Layout;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.util.Locale;

/** A second, non-interactive line immediately above the Japanese pixels in a movie. */
final class MovieSubtitles {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile DialoguePack.Movie movie;
    private static volatile String caption = "";
    private static volatile float top, bottom;
    private static WeakReference<Activity> foreground = new WeakReference<>(null);
    private static TextView label;
    private static FrameLayout parent;

    static synchronized boolean select(String asset) {
        clear();
        movie = DialoguePack.movie(asset);
        return movie != null;
    }

    static synchronized void clear() {
        movie = null;
        show("", 0, 0);
    }

    static synchronized long position(long ms, float upper, float lower) {
        if (movie == null) return Long.MAX_VALUE;
        PhoneSubtitlePack.Cue[] track = movie.cues;
        int left = PhoneSubtitlePack.nextCue(track, ms);
        if (left == track.length) {
            show("", upper, lower);
            return Long.MAX_VALUE;
        }
        PhoneSubtitlePack.Cue cue = track[left];
        boolean active = cue.start <= ms;
        show(active ? cue.text : "", upper, lower);
        return active ? cue.end : cue.start;
    }

    private static void show(String text, float upper, float lower) {
        if (text.equals(caption) && top == upper && bottom == lower) return;
        top = upper;
        bottom = lower;
        caption = text;
        MAIN.post(MovieSubtitles::render);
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

    private static final View.OnLayoutChangeListener LAYOUT = (v, l, t, r, b, ol, ot, or, ob) -> place();

    private static void detach() {
        if (parent == null) return;
        parent.removeOnLayoutChangeListener(LAYOUT);
        parent.removeView(label);
        label = null;
        parent = null;
    }

    // Draw the stroke underneath the fill so the inner edge never thins a glyph.
    private static final class Caption extends TextView {
        static final float STROKE = 0.24f;

        Caption(Activity activity) {
            super(activity);
            setTextLocale(Locale.SIMPLIFIED_CHINESE);
            setTextColor(Color.WHITE);
            setTypeface(Typeface.DEFAULT_BOLD);
            setLetterSpacing(0.06f);
            setIncludeFontPadding(false);
            setGravity(Gravity.CENTER);
            getPaint().setStrokeJoin(Paint.Join.ROUND);
        }

        @Override protected void onDraw(Canvas canvas) {
            // A size change can invalidate the layout until TextView draws again.
            Layout layout = getLayout();
            if (layout != null) {
                Paint paint = getPaint();
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(getTextSize() * STROKE);
                paint.setColor(Color.BLACK);
                canvas.save();
                canvas.translate(getTotalPaddingLeft(), getTotalPaddingTop());
                layout.draw(canvas);
                canvas.restore();
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(getCurrentTextColor());
            }
            super.onDraw(canvas);
        }
    }

    private static void place() {
        if (parent == null) return;
        int w = parent.getWidth(), h = parent.getHeight();
        if (w <= 0 || h <= 0) return;
        DialoguePack.Movie layout = movie;
        if (layout == null) return;
        float height = Math.min(h, w / layout.aspect);
        float center = h / 2f;
        if (top >= 0 && bottom <= 1 && top < bottom) {
            height = Math.min(height, (bottom - top) * h);
            center = (top + bottom) * h / 2;
        }
        float frame = Math.min(w, height * layout.aspect);
        int width = Math.round(frame * 0.94f);
        float ems = label.getPaint().measureText(caption) / label.getTextSize();
        float size = Math.min(width * 0.05f, height * 0.046f);
        size = Math.min(size, width * 0.98f / ems);
        size = Math.max(Math.min(width * 0.037f, height * 0.032f), size);
        label.setTextSize(TypedValue.COMPLEX_UNIT_PX, size);
        // Layout measures the fill only. Reserve room for the outside half of the stroke.
        int inset = (int) Math.ceil(size * Caption.STROKE / 2) + 1;
        label.setPadding(inset, inset, inset, inset);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(width + inset * 2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        lp.topMargin = Math.round(center + height * (layout.baseline - 0.5f)) + inset;
        label.setLayoutParams(lp);
    }

    private static void render() {
        Activity activity = foreground.get();
        if (activity == null || movie == null || caption.isEmpty() || activity.isFinishing() || activity.isDestroyed()) {
            detach();
            return;
        }
        View decor = activity.getWindow().getDecorView();
        if (!(decor instanceof FrameLayout)) return;
        if (decor != parent) {
            detach();
            parent = (FrameLayout) decor;
            label = new Caption(activity);
            label.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> v.setTranslationY(t - b));
            parent.addView(label);
            parent.addOnLayoutChangeListener(LAYOUT);
        }
        label.setText(caption);
        place();
    }
}
