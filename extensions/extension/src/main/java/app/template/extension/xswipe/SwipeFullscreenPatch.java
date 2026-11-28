package app.template.extension.xswipe;

import android.app.Activity;
import android.app.Application;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.Configuration;
import android.media.AudioManager;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.PixelCopy;
import android.view.MotionEvent;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewGroupOverlay;
import android.view.ViewParent;
import android.widget.ImageView;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.view.Window;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/**
 * One-finger vertical swipe in the X video viewer (the video follows the finger):
 *   portrait  + swipe up   -> same action as the fullscreen button (enter landscape)
 *   landscape + swipe down -> same action as the fullscreen button (back to portrait)
 *   portrait  + swipe down -> a frozen frame of the video is thrown down and the viewer closes,
 *                            revealing the timeline behind it
 *
 * Called from bytecode injected by SwipeFullscreenPatch.kt. Never throws into the app.
 */
@SuppressWarnings("unused")
public final class SwipeFullscreenPatch {

    private static volatile WeakReference<Object> handlerRef;
    private static volatile Object fullscreenEvent;
    private static Method function1Invoke;

    // ---- called from injected smali ----

    /** XApplication.onCreate start. */
    public static void install(Application app) {
        try {
            app.registerActivityLifecycleCallbacks(new Lifecycle());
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
        @Override public void onActivityResumed(Activity a) { wrap(a); }
        @Override public void onActivityCreated(Activity a, Bundle b) { }
        @Override public void onActivityStarted(Activity a) { }
        @Override public void onActivityPaused(Activity a) { }
        @Override public void onActivityStopped(Activity a) { }
        @Override public void onActivitySaveInstanceState(Activity a, Bundle b) { }
        @Override public void onActivityDestroyed(Activity a) { }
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

    private static final int NONE = 0, ENTER = 1, EXIT = 2, DISMISS = 3;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    // ------------------------------------------------------------------ haptics

    private static final int H_TICK = 0, H_CLICK = 1, H_HEAVY = 2;

    private static void haptic(Context c, int kind) {
        try {
            Vibrator v = (Vibrator) c.getSystemService(Context.VIBRATOR_SERVICE);
            if (v == null || !v.hasVibrator()) return;
            VibrationEffect fx;
            if (android.os.Build.VERSION.SDK_INT >= 29) {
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

    // ------------------------------------------------------------------ audio fade

    /** Fades the media volume while the video is thrown away; always restored afterwards. */
    private static final class Fader {
        private static AudioManager am;
        private static int orig = -1;

        static void begin(Context c) {
            try {
                if (orig >= 0) return;
                am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
                orig = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            } catch (Throwable t) {
                orig = -1;
            }
        }

        static void set(float fade) {
            try {
                if (orig < 0 || am == null) return;
                float f = Math.max(0f, Math.min(1f, fade));
                am.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(orig * (1f - f)), 0);
            } catch (Throwable ignored) {
            }
        }

        static void restore() {
            try {
                if (orig >= 0 && am != null) am.setStreamVolume(AudioManager.STREAM_MUSIC, orig, 0);
            } catch (Throwable ignored) {
            }
            orig = -1;
        }

        static void restoreLater(long ms) {
            MAIN.postDelayed(new Runnable() { @Override public void run() { restore(); } }, ms);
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

        void set(float ty, float scale) {
            for (View v : views) {
                v.setTranslationY(ty);
                v.setScaleX(scale);
                v.setScaleY(scale);
            }
        }

        void restoreClips() {
            for (ClipState c : clips) c.restore();
        }

        void animateBack(int ms) {
            for (int i = 0; i < views.size(); i++) {
                final boolean last = i == views.size() - 1;
                views.get(i).animate().translationY(0f).scaleX(1f).scaleY(1f).setDuration(ms)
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

    /** State of one swipe-down-to-close gesture. */
    private static final class Dismiss {
        Activity activity;
        Group group;
        ImageView frame;
        Bitmap bufferA, bufferB;
        boolean mirroring;
        boolean committing, committed, released, failed;
        float ty, height;
    }

    // ------------------------------------------------------------------ touch handling

    private static final class Interceptor implements InvocationHandler {
        private final WeakReference<Activity> activity;
        private final Window.Callback original;

        private float downX, downY;
        private boolean tracking;
        private boolean dragging;
        private int mode = NONE;
        private Group group;
        private Dismiss dis;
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
                if (group != null) { group.set(0f, 1f); group.restoreClips(); }
                Fader.restore();
            } catch (Throwable ignored) { }
            cleanup();
        }

        private void cleanup() {
            tracking = false;
            dragging = false;
            mode = NONE;
            group = null;
            dis = null;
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
                    need = height * 0.10f;
                    tickStep = 0;
                    thresholdFelt = false;
                    tracking = false;
                    dragging = true;
                    g.cancelAnimations();
                    for (View v : g.views) g.clips.add(new ClipState(v));
                    if (mode == DISMISS) {
                        dis = new Dismiss();
                        dis.activity = a;
                        dis.group = g;
                        dis.height = height;
                        Fader.begin(a);
                    }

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
            if (mode == ENTER || mode == EXIT) {
                float dist = mode == ENTER ? Math.max(-dy, 0f) : Math.max(dy, 0f);
                float p = Math.min(1f, dist / (height * 0.25f));
                float move = Math.min(dist * 0.4f, height * 0.12f);
                if (mode == ENTER) group.set(-move, 1f + 0.12f * p);   // rises and zooms in
                else group.set(move, 1f - 0.10f * p);                  // sinks and zooms out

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
            } else if (dis != null) {
                float ty = Math.min(Math.max(dy, 0f), height);
                dis.ty = ty;
                Fader.set(ty / height);
                int step = (int) (ty / (height * 0.08f));
                if (step > tickStep) { tickStep = step; haptic(c, H_TICK); }
                else if (step < tickStep) tickStep = step;
                if (dis.committed) {
                    if (dis.frame != null) dis.frame.setTranslationY(ty);
                } else {
                    group.set(ty, 1f);
                    if (!dis.committing && !dis.failed && ty >= height * 0.06f) {
                        haptic(c, H_CLICK);
                        startCommit(dis);
                    }
                }
            }
        }

        private void finishDrag(Activity a, float dy, float vy, boolean canceled) {
            final Group g = group;
            if (g == null) return;

            if (mode == DISMISS) {
                Dismiss d = dis;
                if (d == null) return;
                if (d.committed) { throwOut(d); return; }
                if (d.committing) { d.released = true; return; }
                boolean fling = !canceled && vy >= 1500f;
                if (fling && !d.failed) { d.released = true; startCommit(d); return; }
                if (d.failed && (fling || dy >= height * 0.18f)) { slideOffAndClose(d); return; }
                Fader.restore();
                g.animateBack(200);
                return;
            }

            boolean passed;
            if (mode == ENTER) passed = !canceled && (-dy >= need || -vy >= 1200f);
            else passed = !canceled && (dy >= need || vy >= 1200f);

            if (passed) {
                haptic(a, H_HEAVY);
                toggleFullscreen();
            }
            g.animateBack(passed ? 300 : 200);
        }
    }

    /** Fallback when no frame could be captured: slide the real video off and press back. */
    private static void slideOffAndClose(final Dismiss d) {
        final Group g = d.group;
        for (int i = 0; i < g.views.size(); i++) {
            final boolean last = i == g.views.size() - 1;
            g.views.get(i).animate().translationY(d.height).setDuration(200)
                    .setInterpolator(new AccelerateInterpolator())
                    .setUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                        @Override public void onAnimationUpdate(ValueAnimator a) {
                            Fader.set(a.getAnimatedFraction());
                        }
                    })
                    .withEndAction(last ? new Runnable() {
                        @Override public void run() {
                            try { d.activity.onBackPressed(); } catch (Throwable ignored) { }
                            haptic(d.activity, H_HEAVY);
                            MAIN.postDelayed(new Runnable() {
                                @Override public void run() {
                                    g.set(0f, 1f);
                                    g.restoreClips();
                                    Fader.restore();
                                }
                            }, 700);
                        }
                    } : null).start();
        }
    }

    // ------------------------------------------------------------------ frame mirroring

    /** Copies the current video frame so it can keep moving (and keep updating) after the viewer closes. */
    private static void startCommit(final Dismiss d) {
        d.committing = true;
        try {
            final View s = d.group.primary;
            final int w = s.getWidth(), h = s.getHeight();
            if (w <= 0 || h <= 0) { fail(d); return; }
            int[] loc = new int[2];
            s.getLocationInWindow(loc);
            final int left = loc[0];
            final int top = loc[1] - Math.round(s.getTranslationY());
            d.bufferA = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            d.bufferB = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);

            copyFrame(s, d.bufferA, new Runnable() {
                @Override public void run() { onCaptured(d, left, top); }
            }, new Runnable() {
                @Override public void run() { fail(d); }
            });
        } catch (Throwable t) {
            fail(d);
        }
    }

    private static void copyFrame(View s, Bitmap into, final Runnable ok, final Runnable bad) {
        try {
            if (s instanceof TextureView) {
                ((TextureView) s).getBitmap(into);
                ok.run();
            } else if (s instanceof SurfaceView) {
                if (!s.isAttachedToWindow() || !((SurfaceView) s).getHolder().getSurface().isValid()) {
                    bad.run();
                    return;
                }
                PixelCopy.request((SurfaceView) s, into, new PixelCopy.OnPixelCopyFinishedListener() {
                    @Override public void onPixelCopyFinished(int result) {
                        if (result == PixelCopy.SUCCESS) ok.run(); else bad.run();
                    }
                }, MAIN);
            } else {
                bad.run();
            }
        } catch (Throwable t) {
            bad.run();
        }
    }

    private static void fail(Dismiss d) {
        d.committing = false;
        d.failed = true;
        if (d.released) slideOffAndClose(d);
    }

    private static void onCaptured(Dismiss d, int left, int top) {
        try {
            Activity a = d.activity;
            ViewGroup decor = (ViewGroup) a.getWindow().getDecorView();
            ImageView iv = new ImageView(a);
            iv.setImageBitmap(d.bufferA);
            iv.setScaleType(ImageView.ScaleType.FIT_XY);
            ViewGroupOverlay overlay = decor.getOverlay();
            overlay.add(iv);
            iv.layout(left, top, left + d.bufferA.getWidth(), top + d.bufferA.getHeight());
            iv.setTranslationY(d.ty);
            d.frame = iv;

            d.group.set(0f, 1f);                    // the real views go away with the viewer
            d.group.restoreClips();
            d.committing = false;
            d.committed = true;

            a.onBackPressed();                      // close the viewer: timeline appears behind the frame
            startMirror(d);                         // keep the frame alive for as long as the video is
            if (d.released) throwOut(d);
        } catch (Throwable t) {
            fail(d);
        }
    }

    /** Keeps refreshing the thrown frame from the real surface so the video does not freeze. */
    private static void startMirror(final Dismiss d) {
        d.mirroring = true;
        final View s = d.group.primary;
        final Runnable[] loop = new Runnable[1];
        loop[0] = new Runnable() {
            boolean useA;
            @Override public void run() {
                if (!d.mirroring || d.frame == null) return;
                final Bitmap target = useA ? d.bufferA : d.bufferB;
                copyFrame(s, target, new Runnable() {
                    @Override public void run() {
                        if (!d.mirroring || d.frame == null) return;
                        d.frame.setImageBitmap(target);
                        useA = !useA;
                        MAIN.postDelayed(loop[0], 16);
                    }
                }, new Runnable() {
                    @Override public void run() { d.mirroring = false; } // surface gone: keep last frame
                });
            }
        };
        MAIN.post(loop[0]);
    }

    private static void throwOut(final Dismiss d) {
        final ImageView iv = d.frame;
        if (iv == null) return;
        final int[] lastTick = {0};
        iv.animate().translationY(d.height).setDuration(260)
                .setInterpolator(new AccelerateInterpolator())
                .setUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                    @Override public void onAnimationUpdate(ValueAnimator a) {
                        float f = a.getAnimatedFraction();
                        Fader.set(Math.max(f, d.ty / d.height));     // volume reaches zero as the throw ends
                        int step = (int) (f * 5f);
                        if (step > lastTick[0]) { lastTick[0] = step; haptic(d.activity, H_TICK); }
                    }
                })
                .withEndAction(new Runnable() {
                    @Override public void run() {
                        d.mirroring = false;
                        haptic(d.activity, H_HEAVY);
                        try {
                            ((ViewGroup) d.activity.getWindow().getDecorView()).getOverlay().remove(iv);
                        } catch (Throwable ignored) { }
                        Fader.restoreLater(700);
                    }
                }).start();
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
