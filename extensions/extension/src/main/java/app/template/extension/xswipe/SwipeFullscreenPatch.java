package app.template.extension.xswipe;

import android.app.Activity;
import android.app.Application;
import android.content.res.Configuration;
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

    /** Remembers and restores clipChildren of the surface's ancestors so a moving video is not clipped. */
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

    /** State of one swipe-down-to-close gesture. */
    private static final class Dismiss {
        Activity activity;
        View surface;
        ClipState clip;
        ImageView frame;
        boolean committing, committed, released, failed;
        float ty, height;
    }

    private static final class Interceptor implements InvocationHandler {
        private final WeakReference<Activity> activity;
        private final Window.Callback original;

        private float downX, downY;
        private boolean tracking;
        private boolean dragging;
        private int mode = NONE;
        private View target;
        private ClipState clip;
        private Dismiss dis;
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
            try {
                if (target != null) { target.setTranslationY(0f); target.setScaleX(1f); target.setScaleY(1f); }
                if (clip != null) clip.restore();
            } catch (Throwable ignored) { }
            cleanup();
        }

        private void cleanup() {
            tracking = false;
            dragging = false;
            mode = NONE;
            target = null;
            clip = null;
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
                    target = surface;               // only the video moves
                    height = Math.max(1f, decor.getHeight());
                    tracking = false;
                    dragging = true;
                    target.animate().cancel();
                    clip = new ClipState(target);   // keep parents from clipping the moving video
                    if (mode == DISMISS) {
                        dis = new Dismiss();
                        dis.activity = a;
                        dis.surface = target;
                        dis.clip = clip;
                        dis.height = height;
                    }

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

        private void applyDrag(float dy) {
            if (target == null) return;
            if (mode == ENTER) {
                // Video rises slightly and zooms in a little, following the finger.
                float up = Math.max(-dy, 0f);
                target.setTranslationY(-Math.min(up * 0.4f, height * 0.12f));
                float scale = 1f + 0.06f * Math.min(1f, up / (height * 0.25f));
                target.setScaleX(scale);
                target.setScaleY(scale);
            } else if (mode == EXIT) {
                target.setTranslationY(Math.min(Math.max(dy, 0f) * 0.4f, height * 0.12f));
            } else if (dis != null) {
                float ty = Math.min(Math.max(dy, 0f), height);
                dis.ty = ty;
                if (dis.committed) {
                    if (dis.frame != null) dis.frame.setTranslationY(ty);
                } else {
                    target.setTranslationY(ty);
                    if (!dis.committing && !dis.failed && ty >= height * 0.06f) startCommit(dis);
                }
            }
        }

        private void finishDrag(Activity a, float dy, float vy, boolean canceled) {
            final View v = target;
            if (v == null) return;

            if (mode == DISMISS) {
                Dismiss d = dis;
                if (d == null) return;
                if (d.committed) { throwOut(d); return; }
                if (d.committing) { d.released = true; return; }
                boolean fling = !canceled && vy >= 1500f;
                if (fling && !d.failed) { d.released = true; startCommit(d); return; }
                if (d.failed && (fling || dy >= height * 0.18f)) { slideOffAndClose(d); return; }
                springBack(v, d.clip);
                return;
            }

            boolean passed;
            if (mode == ENTER) passed = !canceled && (-dy >= height * 0.10f || -vy >= 1200f);
            else passed = !canceled && (dy >= height * 0.10f || vy >= 1200f);

            if (passed) toggleFullscreen();
            springBack(v, clip, passed ? 300 : 200);
        }
    }

    private static void springBack(View v, ClipState clip) { springBack(v, clip, 200); }

    private static void springBack(final View v, final ClipState clip, int ms) {
        v.animate().translationY(0f).scaleX(1f).scaleY(1f).setDuration(ms)
                .setInterpolator(new DecelerateInterpolator())
                .withEndAction(new Runnable() {
                    @Override public void run() { if (clip != null) clip.restore(); }
                }).start();
    }

    /** Fallback when no frame could be captured: slide the real video off and press back. */
    private static void slideOffAndClose(final Dismiss d) {
        final View v = d.surface;
        v.animate().translationY(d.height).setDuration(180)
                .setInterpolator(new AccelerateInterpolator())
                .withEndAction(new Runnable() {
                    @Override public void run() {
                        try { d.activity.onBackPressed(); } catch (Throwable ignored) { }
                        v.postDelayed(new Runnable() {
                            @Override public void run() {
                                v.setTranslationY(0f);
                                if (d.clip != null) d.clip.restore();
                            }
                        }, 600);
                    }
                }).start();
    }

    /** Copies the current video frame so it can keep moving after the viewer is closed. */
    private static void startCommit(final Dismiss d) {
        d.committing = true;
        try {
            final View s = d.surface;
            final int w = s.getWidth(), h = s.getHeight();
            if (w <= 0 || h <= 0) { fail(d); return; }
            int[] loc = new int[2];
            s.getLocationInWindow(loc);
            final int left = loc[0];
            final int top = loc[1] - Math.round(s.getTranslationY());
            final Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);

            if (s instanceof TextureView) {
                ((TextureView) s).getBitmap(bmp);
                onCaptured(d, bmp, left, top);
            } else if (s instanceof SurfaceView) {
                PixelCopy.request((SurfaceView) s, bmp, new PixelCopy.OnPixelCopyFinishedListener() {
                    @Override public void onPixelCopyFinished(int result) {
                        if (result == PixelCopy.SUCCESS) onCaptured(d, bmp, left, top);
                        else fail(d);
                    }
                }, MAIN);
            } else {
                fail(d);
            }
        } catch (Throwable t) {
            fail(d);
        }
    }

    private static void fail(Dismiss d) {
        d.committing = false;
        d.failed = true;
        if (d.released) slideOffAndClose(d);
    }

    private static void onCaptured(Dismiss d, Bitmap bmp, int left, int top) {
        try {
            Activity a = d.activity;
            ViewGroup decor = (ViewGroup) a.getWindow().getDecorView();
            ImageView iv = new ImageView(a);
            iv.setImageBitmap(bmp);
            iv.setScaleType(ImageView.ScaleType.FIT_XY);
            ViewGroupOverlay overlay = decor.getOverlay();
            overlay.add(iv);
            iv.layout(left, top, left + bmp.getWidth(), top + bmp.getHeight());
            iv.setTranslationY(d.ty);
            d.frame = iv;

            d.surface.setTranslationY(0f);          // the real view goes away with the viewer
            if (d.clip != null) d.clip.restore();
            d.committing = false;
            d.committed = true;

            a.onBackPressed();                      // close the viewer: timeline appears behind the frame
            if (d.released) throwOut(d);
        } catch (Throwable t) {
            fail(d);
        }
    }

    private static void throwOut(final Dismiss d) {
        final ImageView iv = d.frame;
        if (iv == null) return;
        iv.animate().translationY(d.height).setDuration(200)
                .setInterpolator(new AccelerateInterpolator())
                .withEndAction(new Runnable() {
                    @Override public void run() {
                        try {
                            ((ViewGroup) d.activity.getWindow().getDecorView()).getOverlay().remove(iv);
                        } catch (Throwable ignored) { }
                    }
                }).start();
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
