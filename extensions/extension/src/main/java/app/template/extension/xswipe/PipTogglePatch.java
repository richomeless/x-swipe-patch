package app.template.extension.xswipe;

import android.app.Activity;
import android.app.Application;
import android.app.PictureInPictureParams;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Rational;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.Toast;

import java.lang.ref.WeakReference;
import java.util.ArrayList;

/**
 * Independent patch: a round button in the X video viewer's top bar that toggles between
 * picture-in-picture and background play, plus automatic PiP when the user goes Home.
 * Does not depend on the swipe patch. Never throws into the app.
 */
@SuppressWarnings("unused")
public final class PipTogglePatch {

    private static final String PREFS = "xswipe_prefs";
    private static final String KEY_BG = "bg_mode";

    // Button position measured from the screenshot: fractions of the window (centre of the button).
    private static final float BTN_CX = 0.798f, BTN_CY = 0.0804f, BTN_SIZE = 0.0915f;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static WeakReference<Activity> current = new WeakReference<>(null);
    private static Boolean bgMode;
    private static ModeButton modeButton;
    private static WeakReference<Activity> modeButtonHost = new WeakReference<>(null);
    private static int modeButtonW;
    private static Boolean lastAuto;
    private static int lastAspectKey;
    private static int tickCount;
    private static boolean polling;

    /** XApplication.onCreate start. */
    public static void install(Application app) {
        try {
            app.registerActivityLifecycleCallbacks(new Lifecycle());
        } catch (Throwable ignored) {
        }
    }

    private static final class Lifecycle implements Application.ActivityLifecycleCallbacks {
        @Override public void onActivityResumed(Activity a) {
            current = new WeakReference<>(a);
            startPoll();
        }
        @Override public void onActivityStopped(Activity a) {
            if (a == current.get()) stopPoll();
        }
        @Override public void onActivityDestroyed(Activity a) {
            try {
                if (modeButtonHost.get() == a && modeButton != null) {
                    if (modeButton.getParent() instanceof ViewGroup) {
                        ((ViewGroup) modeButton.getParent()).removeView(modeButton);
                    }
                    modeButton = null;
                }
            } catch (Throwable ignored) {
            }
        }
        @Override public void onActivityCreated(Activity a, Bundle b) { }
        @Override public void onActivityStarted(Activity a) { }
        @Override public void onActivityPaused(Activity a) { }
        @Override public void onActivitySaveInstanceState(Activity a, Bundle b) { }
    }

    private static final Runnable TICK = new Runnable() {
        @Override public void run() {
            if (!polling) return;
            try {
                Activity a = current.get();
                if (a != null) tick(a);
            } catch (Throwable ignored) {
            }
            MAIN.postDelayed(this, 500);
        }
    };

    private static void startPoll() {
        if (polling) return;
        polling = true;
        MAIN.postDelayed(TICK, 300);
    }

    private static void stopPoll() {
        polling = false;
        MAIN.removeCallbacks(TICK);
    }

    private static boolean isBackgroundMode(Context c) {
        if (bgMode == null) {
            try {
                bgMode = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_BG, false);
            } catch (Throwable t) {
                bgMode = false;
            }
        }
        return bgMode;
    }

    private static void setBackgroundMode(Context c, boolean v) {
        bgMode = v;
        try {
            c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_BG, v).apply();
        } catch (Throwable ignored) {
        }
    }

    /** Every 500 ms while X is on screen: shows/hides the button and keeps auto-PiP in sync. */
    private static void tick(Activity a) {
        boolean inPip = Build.VERSION.SDK_INT >= 26 && a.isInPictureInPictureMode();
        if (inPip) {
            updateButton(a, false);
            return;
        }
        View video = findVideoSurface(a.getWindow().getDecorView());
        boolean portrait = a.getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_PORTRAIT;
        updateButton(a, video != null && portrait);
        updatePip(a, video);
    }

    /**
     * PiP mode: while the video viewer is open, tell the system to enter picture-in-picture by itself
     * when the user goes Home (Android 12+). Outside the viewer (or in background mode) it is turned off.
     */
    private static void updatePip(Activity a, View video) {
        if (Build.VERSION.SDK_INT < 31) return;
        boolean want = video != null && !isBackgroundMode(a);
        if (!want && !Boolean.TRUE.equals(lastAuto)) return;

        int key = 0;
        Rational ratio = null;
        if (want) {
            int w = video.getWidth(), h = video.getHeight();
            float ar = h > 0 ? (float) w / h : 0.5625f;
            ar = Math.max(0.42f, Math.min(2.38f, ar));
            key = Math.round(ar * 1000f);
            ratio = new Rational(key, 1000);
        }
        boolean changed = lastAuto == null || lastAuto != want || key != lastAspectKey;
        // Re-apply every ~2 s in case the app replaced our params with its own.
        if (!changed && (++tickCount % 4) != 0) return;

        PictureInPictureParams.Builder b = new PictureInPictureParams.Builder();
        if (ratio != null) b.setAspectRatio(ratio);
        b.setAutoEnterEnabled(want);
        a.setPictureInPictureParams(b.build());
        lastAuto = want;
        lastAspectKey = key;
    }

    private static void updateButton(final Activity a, boolean show) {
        ViewGroup decor = (ViewGroup) a.getWindow().getDecorView();
        if (!show) {
            if (modeButton != null) modeButton.setVisibility(View.GONE);
            return;
        }
        int dw = decor.getWidth(), dh = decor.getHeight();
        if (dw <= 0 || dh <= 0) return;

        if (modeButton == null || modeButtonHost.get() != a || modeButton.getParent() != decor) {
            if (modeButton != null && modeButton.getParent() instanceof ViewGroup) {
                ((ViewGroup) modeButton.getParent()).removeView(modeButton);
            }
            modeButton = new ModeButton(a);
            modeButtonHost = new WeakReference<>(a);
            modeButtonW = 0;
            modeButton.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    boolean bg = !isBackgroundMode(a);
                    setBackgroundMode(a, bg);
                    try { v.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK); } catch (Throwable ignored) { }
                    try {
                        Toast.makeText(a, bg ? "Background play" : "Picture-in-picture",
                                Toast.LENGTH_SHORT).show();
                    } catch (Throwable ignored) {
                    }
                    try { tick(a); } catch (Throwable ignored) { }
                }
            });
            decor.addView(modeButton, new FrameLayout.LayoutParams(1, 1));
        }

        if (modeButtonW != dw) {
            modeButtonW = dw;
            int size = Math.round(dw * BTN_SIZE);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(size, size,
                    Gravity.TOP | Gravity.LEFT);
            lp.leftMargin = Math.round(dw * BTN_CX - size / 2f);
            lp.topMargin = Math.round(dh * BTN_CY - size / 2f);
            modeButton.setLayoutParams(lp);
        }
        modeButton.setBackgroundMode(isBackgroundMode(a));
        modeButton.setVisibility(View.VISIBLE);
    }

    /** Round button in the viewer's top bar: PiP icon, or headphones for background play. */
    private static final class ModeButton extends View {
        private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean background;

        ModeButton(Context c) {
            super(c);
            bg.setColor(0xD9262B33);
            fg.setColor(0xFFFFFFFF);
            fg.setStrokeCap(Paint.Cap.ROUND);
            setClickable(true);
            setContentDescription("Toggle picture-in-picture / background play");
        }

        void setBackgroundMode(boolean v) {
            if (v != background) {
                background = v;
                invalidate();
            }
        }

        @Override protected void onDraw(Canvas c) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            float r = Math.min(getWidth(), getHeight()) / 2f;
            float u = r / 12f;
            c.drawCircle(cx, cy, r, bg);
            fg.setStrokeWidth(u * 1.5f);
            if (!background) {
                fg.setStyle(Paint.Style.STROKE);
                c.drawRoundRect(new RectF(cx - 6.5f * u, cy - 5f * u, cx + 6.5f * u, cy + 5f * u),
                        u * 1.5f, u * 1.5f, fg);
                fg.setStyle(Paint.Style.FILL);
                c.drawRoundRect(new RectF(cx + 0.5f * u, cy + 0.5f * u, cx + 5f * u, cy + 3.5f * u),
                        u * 0.8f, u * 0.8f, fg);
            } else {
                fg.setStyle(Paint.Style.STROKE);
                c.drawArc(new RectF(cx - 6f * u, cy - 7f * u, cx + 6f * u, cy + 5f * u),
                        180f, 180f, false, fg);
                fg.setStyle(Paint.Style.FILL);
                c.drawRoundRect(new RectF(cx - 7.5f * u, cy - 0.5f * u, cx - 4f * u, cy + 6f * u), u, u, fg);
                c.drawRoundRect(new RectF(cx + 4f * u, cy - 0.5f * u, cx + 7.5f * u, cy + 6f * u), u, u, fg);
            }
        }
    }

    // ------------------------------------------------------------------ finding the video

    /** The biggest video surface if it fills the window (i.e. the viewer is open), else null. */
    private static View findVideoSurface(View decor) {
        int dw = decor.getWidth(), dh = decor.getHeight();
        if (dw <= 0 || dh <= 0) return null;
        ArrayList<View> found = new ArrayList<>();
        collect(decor, dw, dh, found, new int[]{4000});
        View primary = null;
        long best = -1;
        for (View v : found) {
            long area = (long) v.getWidth() * v.getHeight();
            if (area >= best) { best = area; primary = v; }
        }
        if (primary == null
                || !(primary.getWidth() >= dw * 0.98f || primary.getHeight() >= dh * 0.98f)) return null;
        return primary;
    }

    private static void collect(View v, int dw, int dh, ArrayList<View> out, int[] budget) {
        if (v == null || budget[0]-- <= 0 || v.getVisibility() != View.VISIBLE) return;
        if ((v instanceof SurfaceView || v instanceof TextureView) && v.isShown()
                && v.getWidth() > 0 && v.getHeight() > 0
                && (v.getWidth() >= dw * 0.9f || v.getHeight() >= dh * 0.9f)) {
            out.add(v);
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) collect(g.getChildAt(i), dw, dh, out, budget);
        }
    }
}
