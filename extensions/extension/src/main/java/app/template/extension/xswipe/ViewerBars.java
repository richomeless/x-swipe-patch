package app.template.extension.xswipe;

import android.app.Activity;
import android.app.Application;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;

import java.lang.ref.WeakReference;

/** Hides the status bar while the video viewer's controls are hidden. */
public final class ViewerBars {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static WeakReference<Activity> resumed = new WeakReference<>(null);
    private static WeakReference<Window> hiddenIn = new WeakReference<>(null);
    private static int misses;

    private ViewerBars() {
    }

    public static void install(Application app) {
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityResumed(Activity a) { resumed = new WeakReference<>(a); }
            @Override public void onActivityPaused(Activity a) { show(); }
            @Override public void onActivityCreated(Activity a, Bundle b) { }
            @Override public void onActivityStarted(Activity a) { }
            @Override public void onActivityStopped(Activity a) { }
            @Override public void onActivitySaveInstanceState(Activity a, Bundle b) { }
            @Override public void onActivityDestroyed(Activity a) { }
        });
    }

    /** Called with X's chrome visibility (HIDDEN or VISIBLE) whenever the viewer re-reads it. */
    public static void onChrome(Object visibility) {
        final boolean hide = visibility instanceof Enum && "HIDDEN".equals(((Enum<?>) visibility).name());
        MAIN.post(() -> {
            if (hide) hide(); else show();
        });
    }

    private static void hide() {
        Activity a = resumed.get();
        if (a == null || hiddenIn.get() != null) return;
        Window window = a.getWindow();
        WindowInsetsController c = window.getInsetsController();
        if (c == null) return;
        c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        c.hide(WindowInsets.Type.statusBars());
        hiddenIn = new WeakReference<>(window);
        misses = 0;
        MAIN.removeCallbacks(WATCH);
        MAIN.postDelayed(WATCH, 300);
    }

    private static void show() {
        MAIN.removeCallbacks(WATCH);
        Window window = hiddenIn.get();
        hiddenIn = new WeakReference<>(null);
        if (window == null) return;
        WindowInsetsController c = window.getInsetsController();
        if (c != null) c.show(WindowInsets.Type.statusBars());
    }

    /** The viewer can close while its controls are hidden; then no VISIBLE ever arrives. */
    private static final Runnable WATCH = new Runnable() {
        @Override public void run() {
            Window window = hiddenIn.get();
            if (window == null) return;
            View decor = window.getDecorView();
            // Two misses in a row: the video surface is briefly gone while paging between videos.
            misses = hasViewer(decor, decor.getWidth(), decor.getHeight()) ? 0 : misses + 1;
            if (misses >= 2) show(); else MAIN.postDelayed(this, 300);
        }
    };

    private static boolean hasViewer(View v, int width, int height) {
        if (ViewerRules.isViewerSurface(v, width, height)) return true;
        if (v instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) v;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (hasViewer(group.getChildAt(i), width, height)) return true;
            }
        }
        return false;
    }
}
