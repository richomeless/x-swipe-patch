package app.template.extension.xswipe;

import android.app.Activity;
import android.app.Application;
import android.app.PictureInPictureParams;
import android.content.ComponentCallbacks;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.util.Rational;
import android.os.Vibrator;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.PixelCopy;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewGroupOverlay;
import android.view.ViewParent;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.animation.AccelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.Toast;
import android.view.animation.DecelerateInterpolator;

import java.lang.ref.WeakReference;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;

/**
 * One-finger vertical swipe in the X video viewer (the video follows the finger):
 *   portrait  + swipe up   -> same action as the fullscreen button (enter landscape)
 *   landscape + swipe down -> same action as the fullscreen button (back to portrait)
 *   portrait  + swipe down -> the video shrinks away quickly and the viewer closes
 * System bars are hidden while the video is fullscreen in landscape.
 *
 * Called from bytecode injected by SwipeFullscreenPatch.kt. Never throws into the app.
 */
@SuppressWarnings("unused")
public final class SwipeFullscreenPatch {

    private static volatile WeakReference<Object> handlerRef;
    private static volatile Object fullscreenEvent;
    private static Method function1Invoke;

    private static WeakReference<Activity> currentActivity = new WeakReference<>(null);
    private static boolean barsHiddenByUs;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    // ---- called from injected smali ----

    /** XApplication.onCreate start. */
    public static void install(Application app) {
        try {
            app.registerActivityLifecycleCallbacks(new Lifecycle());
        } catch (Throwable ignored) {
        }
        try {
            app.registerComponentCallbacks(new ComponentCallbacks() {
                @Override public void onConfigurationChanged(Configuration c) {
                    onOrientationChanged(c.orientation == Configuration.ORIENTATION_LANDSCAPE);
                }
                @Override public void onLowMemory() { }
            });
        } catch (Throwable ignored) {
        }
    }

    /** Constructor of the viewer's event handler lambda (androidx.compose.material3.m3). */
    public static void register(Object handler) {
        handlerRef = new WeakReference<>(handler);
    }

    /** The "fullscreen button clicked" event singleton (com.x.video.tab.d5.a). */
    public static void setEvent(Object event) {
        fullscreenEvent = event;
    }

    // ---- internals ----

    private static boolean toggleFullscreen() {
        try {
            Object handler = handlerRef == null ? null : handlerRef.get();
            Object event = fullscreenEvent;
            if (handler == null || event == null) return false;
            if (function1Invoke == null) {
                function1Invoke = Class.forName("kotlin.jvm.functions.Function1")
                        .getMethod("invoke", Object.class);
            }
            function1Invoke.invoke(handler, event);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static final class Lifecycle implements Application.ActivityLifecycleCallbacks {
        @Override public void onActivityResumed(Activity a) {
            currentActivity = new WeakReference<>(a);
            wrap(a);
            if (barsHiddenByUs) setBarsHidden(a, true); // the system may have shown them again
            startPoll();
        }
        @Override public void onActivityCreated(Activity a, Bundle b) { }
        @Override public void onActivityStarted(Activity a) { }
        @Override public void onActivityPaused(Activity a) { }
        @Override public void onActivityStopped(Activity a) {
            if (a == currentActivity.get()) stopPoll();
        }
        @Override public void onActivitySaveInstanceState(Activity a, Bundle b) { }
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
    }

    private static void wrap(Activity activity) {
        try {
            Window w = activity.getWindow();
            Window.Callback cb = w.getCallback();
            if (cb == null) return;
            if (Proxy.isProxyClass(cb.getClass())
                    && Proxy.getInvocationHandler(cb) instanceof Interceptor) return;
            Interceptor i = new Interceptor(activity, cb);
            w.setCallback((Window.Callback) Proxy.newProxyInstance(
                    Window.Callback.class.getClassLoader(),
                    new Class<?>[]{Window.Callback.class}, i));
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ system bars

    private static void onOrientationChanged(final boolean landscape) {
        MAIN.removeCallbacksAndMessages(BARS_TOKEN);
        if (!landscape) {
            Activity a = currentActivity.get();
            if (a != null && barsHiddenByUs) setBarsHidden(a, false);
            return;
        }
        attemptHideBars(0);
    }

    private static final Object BARS_TOKEN = new Object();

    /** Hide the bars once the viewer's video is on screen in landscape (retries while it lays out). */
    private static void attemptHideBars(final int tries) {
        Runnable r = new Runnable() {
            @Override public void run() {
                try {
                    Activity a = currentActivity.get();
                    if (a == null) return;
                    boolean landscape = a.getResources().getConfiguration().orientation
                            == Configuration.ORIENTATION_LANDSCAPE;
                    if (!landscape) return;
                    boolean viewer = handlerRef != null && handlerRef.get() != null
                            && findViewerSurfaces(a.getWindow().getDecorView()) != null;
                    if (viewer) setBarsHidden(a, true);
                    else if (tries < 6) attemptHideBars(tries + 1);
                } catch (Throwable ignored) {
                }
            }
        };
        android.os.Message m = android.os.Message.obtain(MAIN, r);
        m.obj = BARS_TOKEN;
        MAIN.sendMessageDelayed(m, tries == 0 ? 120 : 250);
    }

    @SuppressWarnings("deprecation")
    private static void setBarsHidden(Activity a, boolean hide) {
        try {
            Window w = a.getWindow();
            if (Build.VERSION.SDK_INT >= 30) {
                WindowInsetsController c = w.getInsetsController();
                if (c == null) return;
                if (hide) {
                    c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                    c.hide(WindowInsets.Type.systemBars());
                } else {
                    c.show(WindowInsets.Type.systemBars());
                }
            } else {
                View d = w.getDecorView();
                if (hide) {
                    d.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
                } else {
                    d.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
                }
            }
            barsHiddenByUs = hide;
        } catch (Throwable ignored) {
        }
    }


    // ------------------------------------------------------------------ PiP / background toggle

    private static final String PREFS = "xswipe_prefs";
    private static final String KEY_BG = "bg_mode";

    // Button position, measured from the screenshot: fractions of the window (centre of the button).
    private static final float BTN_CX = 0.798f, BTN_CY = 0.0804f, BTN_SIZE = 0.0915f;

    private static Boolean bgMode;
    private static ModeButton modeButton;
    private static WeakReference<Activity> modeButtonHost = new WeakReference<>(null);
    private static int modeButtonW;
    private static Boolean lastAuto;
    private static int lastAspectKey;
    private static int tickCount;
    private static boolean polling;

    private static final Runnable TICK = new Runnable() {
        @Override public void run() {
            if (!polling) return;
            try {
                Activity a = currentActivity.get();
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
        Group g = null;
        if (handlerRef != null && handlerRef.get() != null) {
            g = findViewerSurfaces(a.getWindow().getDecorView());
        }
        boolean viewer = g != null;
        boolean portrait = a.getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_PORTRAIT;
        updateButton(a, viewer && portrait);
        updatePip(a, g);
    }

    /**
     * PiP mode: while the video viewer is open, tell the system to enter picture-in-picture by itself
     * when the user goes Home (Android 12+). Outside the viewer (or in background mode) it is turned off.
     */
    private static void updatePip(Activity a, Group g) {
        if (Build.VERSION.SDK_INT < 31) return;
        boolean want = g != null && !isBackgroundMode(a);
        if (!want && !Boolean.TRUE.equals(lastAuto)) return;

        int key = 0;
        Rational ratio = null;
        if (want) {
            int w = g.primary.getWidth(), h = g.primary.getHeight();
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
                    haptic(a, H_CLICK);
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

    // ------------------------------------------------------------------ haptics

    private static final int H_TICK = 0, H_CLICK = 1, H_HEAVY = 2;

    private static void haptic(Context c, int kind) {
        try {
            Vibrator v = (Vibrator) c.getSystemService(Context.VIBRATOR_SERVICE);
            if (v == null || !v.hasVibrator()) return;
            VibrationEffect fx;
            if (Build.VERSION.SDK_INT >= 29) {
                fx = VibrationEffect.createPredefined(kind == H_TICK ? VibrationEffect.EFFECT_TICK
                        : kind == H_CLICK ? VibrationEffect.EFFECT_CLICK
                        : VibrationEffect.EFFECT_HEAVY_CLICK);
            } else {
                fx = VibrationEffect.createOneShot(kind == H_TICK ? 8 : kind == H_CLICK ? 15 : 25,
                        kind == H_TICK ? 40 : kind == H_CLICK ? 110 : 220);
            }
            v.vibrate(fx);
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ video surfaces

    /** Remembers and restores clipChildren of a surface's ancestors so a moving video is not clipped. */
    private static final class ClipState {
        final ArrayList<ViewGroup> groups = new ArrayList<>();
        final ArrayList<Boolean> old = new ArrayList<>();

        ClipState(View v) {
            ViewParent p = v.getParent();
            while (p instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) p;
                groups.add(g);
                old.add(g.getClipChildren());
                g.setClipChildren(false);
                if (g.getClass().getName().contains("AndroidComposeView")) break;
                p = g.getParent();
            }
        }

        void restore() {
            for (int i = 0; i < groups.size(); i++) {
                try { groups.get(i).setClipChildren(old.get(i)); } catch (Throwable ignored) { }
            }
        }
    }

    /** Every large video surface of the viewer, moved together so no copy stays behind. */
    private static final class Group {
        final ArrayList<View> views = new ArrayList<>();
        final ArrayList<ClipState> clips = new ArrayList<>();
        View primary;

        void set(float ty, float scale, float alpha) {
            for (View v : views) {
                v.setTranslationY(ty);
                v.setScaleX(scale);
                v.setScaleY(scale);
                v.setAlpha(alpha);
            }
        }

        void restoreClips() {
            for (ClipState c : clips) c.restore();
        }

        void animateBack(int ms) {
            for (int i = 0; i < views.size(); i++) {
                final boolean last = i == views.size() - 1;
                views.get(i).animate().translationY(0f).scaleX(1f).scaleY(1f).alpha(1f).setDuration(ms)
                        .setInterpolator(new DecelerateInterpolator())
                        .withEndAction(last ? new Runnable() {
                            @Override public void run() { restoreClips(); }
                        } : null).start();
            }
        }

        void cancelAnimations() {
            for (View v : views) v.animate().cancel();
        }
    }

    /**
     * Quick exit: the viewer closes right away so the timeline shows behind, while a copy of the
     * current video frame shrinks away on top of it. Falls back to shrinking the real video first.
     */
    private static void closeQuickly(final Activity a, final Group g, final float height) {
        haptic(a, H_CLICK);
        try {
            final View s = g.primary;
            final int w = s.getWidth(), h = s.getHeight();
            if (w <= 0 || h <= 0) { closeFallback(a, g, height); return; }

            // Untransformed position of the surface (the drag moved/scaled it).
            final float ty = s.getTranslationY(), sc = s.getScaleX(), al = s.getAlpha();
            g.set(0f, 1f, 1f);
            int[] loc = new int[2];
            s.getLocationInWindow(loc);
            g.set(ty, sc, al);
            final int left = loc[0], top = loc[1];
            final Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);

            final Runnable ok = new Runnable() {
                @Override public void run() { showFrameAndClose(a, g, bmp, left, top, ty, sc, al, height); }
            };
            final Runnable bad = new Runnable() {
                @Override public void run() { closeFallback(a, g, height); }
            };

            if (s instanceof TextureView) {
                ((TextureView) s).getBitmap(bmp);
                ok.run();
            } else if (s instanceof SurfaceView && s.isAttachedToWindow()
                    && ((SurfaceView) s).getHolder().getSurface().isValid()) {
                PixelCopy.request((SurfaceView) s, bmp, new PixelCopy.OnPixelCopyFinishedListener() {
                    @Override public void onPixelCopyFinished(int result) {
                        if (result == PixelCopy.SUCCESS) ok.run(); else bad.run();
                    }
                }, MAIN);
            } else {
                bad.run();
            }
        } catch (Throwable t) {
            closeFallback(a, g, height);
        }
    }

    private static void showFrameAndClose(final Activity a, final Group g, Bitmap bmp, int left, int top,
                                          float ty, float sc, float al, float height) {
        try {
            final ViewGroup decor = (ViewGroup) a.getWindow().getDecorView();
            final ImageView iv = new ImageView(a);
            iv.setImageBitmap(bmp);
            iv.setScaleType(ImageView.ScaleType.FIT_XY);
            ViewGroupOverlay overlay = decor.getOverlay();
            overlay.add(iv);
            iv.layout(left, top, left + bmp.getWidth(), top + bmp.getHeight());
            iv.setTranslationY(ty);
            iv.setScaleX(sc);
            iv.setScaleY(sc);
            iv.setAlpha(al);

            // The real video goes away with the viewer; the frame takes over.
            g.set(0f, 1f, 0f);

            a.onBackPressed();   // close the viewer now: the timeline appears behind the frame

            iv.animate().translationY(ty + height * 0.05f).scaleX(0f).scaleY(0f).alpha(0f)
                    .setDuration(170).setInterpolator(new AccelerateInterpolator())
                    .withEndAction(new Runnable() {
                        @Override public void run() {
                            haptic(a, H_HEAVY);
                            try { decor.getOverlay().remove(iv); } catch (Throwable ignored) { }
                        }
                    }).start();

            MAIN.postDelayed(new Runnable() {
                @Override public void run() {
                    g.set(0f, 1f, 1f);
                    g.restoreClips();
                }
            }, 700);
        } catch (Throwable t) {
            closeFallback(a, g, height);
        }
    }

    /** Fallback when no frame could be captured: shrink the real video, then close. */
    private static void closeFallback(final Activity a, final Group g, float height) {
        for (int i = 0; i < g.views.size(); i++) {
            final boolean last = i == g.views.size() - 1;
            View v = g.views.get(i);
            v.animate().translationY(v.getTranslationY() + height * 0.05f)
                    .scaleX(0f).scaleY(0f).alpha(0f).setDuration(170)
                    .setInterpolator(new AccelerateInterpolator())
                    .withEndAction(last ? new Runnable() {
                        @Override public void run() {
                            try { a.onBackPressed(); } catch (Throwable ignored) { }
                            haptic(a, H_HEAVY);
                            MAIN.postDelayed(new Runnable() {
                                @Override public void run() {
                                    g.set(0f, 1f, 1f);
                                    g.restoreClips();
                                }
                            }, 700);
                        }
                    } : null).start();
        }
    }

    // ------------------------------------------------------------------ touch handling

    private static final int NONE = 0, ENTER = 1, EXIT = 2, DISMISS = 3;

    private static final class Interceptor implements InvocationHandler {
        private final WeakReference<Activity> activity;
        private final Window.Callback original;

        private float downX, downY;
        private boolean tracking;
        private boolean dragging;
        private int mode = NONE;
        private Group group;
        private float height, need;
        private int tickStep;
        private boolean thresholdFelt;
        private VelocityTracker vt;

        Interceptor(Activity a, Window.Callback original) {
            this.activity = new WeakReference<>(a);
            this.original = original;
        }

        @Override
        public Object invoke(Object proxy, Method m, Object[] args) throws Throwable {
            if ("dispatchTouchEvent".equals(m.getName()) && args != null && args.length == 1
                    && args[0] instanceof MotionEvent) {
                try {
                    if (onTouch((MotionEvent) args[0])) return Boolean.TRUE;
                } catch (Throwable t) {
                    abort();
                }
            }
            try {
                return m.invoke(original, args);
            } catch (InvocationTargetException e) {
                throw e.getCause() != null ? e.getCause() : e;
            }
        }

        private void abort() {
            try {
                if (group != null) { group.set(0f, 1f, 1f); group.restoreClips(); }
            } catch (Throwable ignored) { }
            cleanup();
        }

        private void cleanup() {
            tracking = false;
            dragging = false;
            mode = NONE;
            group = null;
            if (vt != null) { vt.recycle(); vt = null; }
        }

        private boolean onTouch(MotionEvent e) {
            Activity a = activity.get();
            if (a == null) return false;

            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    cleanup();
                    if (handlerRef == null || handlerRef.get() == null || fullscreenEvent == null) {
                        return false;
                    }
                    downX = e.getX();
                    downY = e.getY();
                    tracking = true;
                    vt = VelocityTracker.obtain();
                    vt.addMovement(e);
                    return false;

                case MotionEvent.ACTION_POINTER_DOWN:
                    if (dragging) return true;
                    cleanup();
                    return false;

                case MotionEvent.ACTION_MOVE: {
                    if (vt != null) vt.addMovement(e);
                    if (dragging) {
                        applyDrag(a, e.getY() - downY);
                        return true;
                    }
                    if (!tracking || e.getPointerCount() != 1) return false;

                    View decor = a.getWindow().getDecorView();
                    float dy = e.getY() - downY;
                    float dx = e.getX() - downX;
                    int slop = ViewConfiguration.get(a).getScaledTouchSlop();
                    if (Math.abs(dy) < slop * 2f || Math.abs(dy) < Math.abs(dx) * 1.5f) return false;

                    boolean landscape = a.getResources().getConfiguration().orientation
                            == Configuration.ORIENTATION_LANDSCAPE;
                    int m;
                    if (!landscape) m = dy < 0 ? ENTER : DISMISS;
                    else m = dy > 0 ? EXIT : NONE;
                    if (m == NONE) { cleanup(); return false; }

                    Group g = findViewerSurfaces(decor);
                    if (g == null) { cleanup(); return false; }

                    mode = m;
                    group = g;
                    height = Math.max(1f, decor.getHeight());
                    need = height * (mode == DISMISS ? 0.12f : 0.10f);
                    tickStep = 0;
                    thresholdFelt = false;
                    tracking = false;
                    dragging = true;
                    g.cancelAnimations();
                    for (View v : g.views) g.clips.add(new ClipState(v));

                    // Stop whatever was scrolling/dragging underneath.
                    MotionEvent cancel = MotionEvent.obtain(e);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    try { original.dispatchTouchEvent(cancel); } finally { cancel.recycle(); }

                    applyDrag(a, dy);
                    return true;
                }

                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    if (!dragging) { cleanup(); return false; }
                    boolean canceled = e.getActionMasked() == MotionEvent.ACTION_CANCEL;
                    float vy = 0f;
                    if (vt != null) {
                        vt.addMovement(e);
                        vt.computeCurrentVelocity(1000);
                        vy = vt.getYVelocity();
                    }
                    finishDrag(a, e.getY() - downY, vy, canceled);
                    cleanup();
                    return true;
                }
                default:
                    return dragging;
            }
        }

        private void applyDrag(Context c, float dy) {
            if (group == null) return;
            float dist = mode == ENTER ? Math.max(-dy, 0f) : Math.max(dy, 0f);
            float p = Math.min(1f, dist / (height * 0.25f));
            float move = Math.min(dist * 0.4f, height * 0.12f);

            if (mode == ENTER) group.set(-move, 1f + 0.12f * p, 1f);          // rises and zooms in
            else if (mode == EXIT) group.set(move, 1f - 0.10f * p, 1f);       // sinks and zooms out
            else group.set(Math.min(dist * 0.5f, height * 0.25f), 1f - 0.08f * p, 1f - 0.4f * p);

            // Haptics: ticks on the way, a click when the threshold is reached.
            int step = (int) Math.min(4f, dist / (need / 4f));
            if (step > tickStep) {
                tickStep = step;
                if (step >= 4) { if (!thresholdFelt) { thresholdFelt = true; haptic(c, H_CLICK); } }
                else haptic(c, H_TICK);
            } else if (step < tickStep) {
                tickStep = step;
                if (step < 4) thresholdFelt = false;
            }
        }

        private void finishDrag(Activity a, float dy, float vy, boolean canceled) {
            final Group g = group;
            if (g == null) return;

            boolean passed;
            if (mode == ENTER) passed = !canceled && (-dy >= need || -vy >= 1200f);
            else passed = !canceled && (dy >= need || vy >= 1200f);

            if (mode == DISMISS) {
                if (passed) closeQuickly(a, g, height);
                else g.animateBack(200);
                return;
            }

            if (passed) {
                haptic(a, H_HEAVY);
                toggleFullscreen();
            }
            g.animateBack(passed ? 300 : 200);
        }
    }

    // ------------------------------------------------------------------ finding the video

    /**
     * Collects every large, visible video surface (the viewer can hold more than one, for example
     * when the controls are hidden) and picks the biggest one as the primary.
     */
    private static Group findViewerSurfaces(View decor) {
        int dw = decor.getWidth(), dh = decor.getHeight();
        ArrayList<View> found = new ArrayList<>();
        collect(decor, dw, dh, found, new int[]{4000});
        if (found.isEmpty()) return null;

        View primary = null;
        long best = -1;
        for (View v : found) {
            long area = (long) v.getWidth() * v.getHeight();
            if (area >= best) { best = area; primary = v; }
        }
        if (primary == null
                || !(primary.getWidth() >= dw * 0.98f || primary.getHeight() >= dh * 0.98f)) return null;

        Group g = new Group();
        g.primary = primary;
        for (View v : found) {
            if ((long) v.getWidth() * v.getHeight() >= best / 2) g.views.add(v);
        }
        return g;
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
