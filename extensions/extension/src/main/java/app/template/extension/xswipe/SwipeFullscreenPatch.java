package app.template.extension.xswipe;

import android.app.Activity;
import android.app.Application;
import android.content.res.Configuration;
import android.os.Bundle;
import android.view.MotionEvent;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.view.Window;

import java.lang.ref.WeakReference;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/**
 * One-finger vertical swipe in the X video viewer (the video follows the finger):
 *   portrait  + swipe up   -> same action as the fullscreen button (enter landscape)
 *   landscape + swipe down -> same action as the fullscreen button (back to portrait)
 *   portrait  + swipe down -> video slides down and the viewer closes (back to timeline)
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

    private static final class Interceptor implements InvocationHandler {
        private final WeakReference<Activity> activity;
        private final Window.Callback original;

        private float downX, downY;
        private boolean tracking;
        private boolean dragging;
        private int mode = NONE;
        private View target;
        private float height;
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
            try { if (target != null) target.setTranslationY(0f); } catch (Throwable ignored) { }
            cleanup();
        }

        private void cleanup() {
            tracking = false;
            dragging = false;
            mode = NONE;
            target = null;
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
                        applyDrag(e.getY() - downY);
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

                    View surface = findViewerSurface(decor);
                    if (surface == null) { cleanup(); return false; }

                    mode = m;
                    target = animationTarget(surface);
                    height = Math.max(1f, decor.getHeight());
                    tracking = false;
                    dragging = true;
                    target.animate().cancel();

                    // Stop whatever was scrolling/dragging underneath.
                    MotionEvent cancel = MotionEvent.obtain(e);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    try { original.dispatchTouchEvent(cancel); } finally { cancel.recycle(); }

                    applyDrag(dy);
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

        /** Video follows the finger: damped for fullscreen enter/exit, 1:1 for dismiss. */
        private void applyDrag(float dy) {
            if (target == null) return;
            float ty;
            if (mode == ENTER) ty = -Math.min(Math.max(-dy, 0f) * 0.4f, height * 0.12f);
            else if (mode == EXIT) ty = Math.min(Math.max(dy, 0f) * 0.4f, height * 0.12f);
            else ty = Math.min(Math.max(dy, 0f), height);
            target.setTranslationY(ty);
        }

        private void finishDrag(final Activity a, float dy, float vy, boolean canceled) {
            final View v = target;
            if (v == null) return;
            final boolean passed;
            if (mode == ENTER) passed = !canceled && (-dy >= height * 0.10f || -vy >= 1200f);
            else if (mode == EXIT) passed = !canceled && (dy >= height * 0.10f || vy >= 1200f);
            else passed = !canceled && (dy >= height * 0.18f || vy >= 1500f);

            if (mode == DISMISS && passed) {
                v.animate().translationY(height).setDuration(180)
                        .setInterpolator(new AccelerateInterpolator())
                        .withEndAction(new Runnable() {
                            @Override public void run() {
                                try { a.onBackPressed(); } catch (Throwable ignored) { }
                                // If the view is still alive afterwards (viewer did not close), restore it.
                                v.postDelayed(new Runnable() {
                                    @Override public void run() { v.setTranslationY(0f); }
                                }, 600);
                            }
                        }).start();
                return;
            }

            if (passed) toggleFullscreen();
            v.animate().translationY(0f).setDuration(passed ? 300 : 200)
                    .setInterpolator(new DecelerateInterpolator()).start();
        }
    }

    /**
     * The view to move: the top-most ancestor of the video surface that is still below the
     * Compose root, so the parent does not clip it while it slides.
     */
    private static View animationTarget(View surface) {
        View best = surface;
        ViewParent p = surface.getParent();
        while (p instanceof View) {
            View pv = (View) p;
            if (pv.getClass().getName().contains("AndroidComposeView")) break;
            best = pv;
            p = pv.getParent();
            if (p instanceof View && ((View) p).getParent() == null) break; // reached decor
        }
        return best;
    }

    /**
     * The viewer shows the video on a surface that fills the screen width (portrait)
     * or fills width/height (landscape). Inline feed videos are narrower than that.
     */
    private static View findViewerSurface(View decor) {
        int[] budget = {4000};
        return findSurface(decor, decor.getWidth(), decor.getHeight(), budget);
    }

    private static View findSurface(View v, int dw, int dh, int[] budget) {
        if (v == null || budget[0]-- <= 0 || v.getVisibility() != View.VISIBLE) return null;
        if ((v instanceof SurfaceView || v instanceof TextureView) && v.isShown()) {
            if (v.getWidth() >= dw * 0.98f || v.getHeight() >= dh * 0.98f) return v;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View r = findSurface(g.getChildAt(i), dw, dh, budget);
                if (r != null) return r;
            }
        }
        return null;
    }
}
