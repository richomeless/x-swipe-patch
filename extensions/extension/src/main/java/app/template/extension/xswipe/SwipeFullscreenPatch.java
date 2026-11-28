package app.template.extension.xswipe;

import android.app.Activity;
import android.app.Application;
import android.content.res.Configuration;
import android.os.Bundle;
import android.view.MotionEvent;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.Window;

import java.lang.ref.WeakReference;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/**
 * One-finger vertical swipe in the X video viewer:
 *   portrait  + swipe up   -> same action as the fullscreen button (enter landscape)
 *   landscape + swipe down -> same action as the fullscreen button (back to portrait)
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

    private static final class Interceptor implements InvocationHandler {
        private final WeakReference<Activity> activity;
        private final Window.Callback original;

        private float downX, downY;
        private boolean tracking;
        private boolean consumed;
        private boolean viewerChecked, viewerOk;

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
                } catch (Throwable ignored) {
                    tracking = false;
                    consumed = false;
                }
            }
            try {
                return m.invoke(original, args);
            } catch (InvocationTargetException e) {
                throw e.getCause() != null ? e.getCause() : e;
            }
        }

        private boolean onTouch(MotionEvent e) {
            Activity a = activity.get();
            if (a == null) return false;

            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    tracking = false;
                    consumed = false;
                    viewerChecked = false;
                    if (handlerRef == null || handlerRef.get() == null || fullscreenEvent == null) {
                        return false;
                    }
                    downX = e.getX();
                    downY = e.getY();
                    tracking = true;
                    return false;

                case MotionEvent.ACTION_POINTER_DOWN:
                    if (!consumed) tracking = false;
                    return consumed;

                case MotionEvent.ACTION_MOVE: {
                    if (consumed) return true;
                    if (!tracking || e.getPointerCount() != 1) return false;

                    View decor = a.getWindow().getDecorView();
                    float dy = e.getY() - downY;
                    float dx = e.getX() - downX;
                    int slop = ViewConfiguration.get(a).getScaledTouchSlop();
                    float need = Math.max(slop * 4f, decor.getHeight() * 0.10f);

                    if (Math.abs(dy) < need || Math.abs(dy) < Math.abs(dx) * 2f) return false;

                    boolean landscape = a.getResources().getConfiguration().orientation
                            == Configuration.ORIENTATION_LANDSCAPE;
                    boolean wanted = (dy < 0 && !landscape) || (dy > 0 && landscape);
                    if (!wanted) { tracking = false; return false; }

                    if (!viewerChecked) {
                        viewerChecked = true;
                        viewerOk = viewerVisible(decor);
                    }
                    if (!viewerOk) { tracking = false; return false; }

                    tracking = false;
                    consumed = true;
                    // Stop whatever was scrolling/dragging underneath.
                    MotionEvent cancel = MotionEvent.obtain(e);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    try { original.dispatchTouchEvent(cancel); } finally { cancel.recycle(); }
                    toggleFullscreen();
                    return true;
                }

                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    boolean was = consumed;
                    tracking = false;
                    consumed = false;
                    return was;
                }
                default:
                    return consumed;
            }
        }
    }

    /**
     * The viewer shows the video on a surface that fills the screen width (portrait)
     * or fills width/height (landscape). Inline feed videos are narrower than that.
     */
    private static boolean viewerVisible(View decor) {
        int[] budget = {4000};
        return findSurface(decor, decor.getWidth(), decor.getHeight(), budget);
    }

    private static boolean findSurface(View v, int dw, int dh, int[] budget) {
        if (v == null || budget[0]-- <= 0 || v.getVisibility() != View.VISIBLE) return false;
        if ((v instanceof SurfaceView || v instanceof TextureView) && v.isShown()) {
            if (v.getWidth() >= dw * 0.98f || v.getHeight() >= dh * 0.98f) return true;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                if (findSurface(g.getChildAt(i), dw, dh, budget)) return true;
            }
        }
        return false;
    }
}
