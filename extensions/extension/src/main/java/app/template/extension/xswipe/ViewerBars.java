package app.template.extension.xswipe;

import android.app.Activity;
import android.app.Application;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;

import java.lang.ref.WeakReference;

/** Hides the status bar while the video viewer's controls are hidden. */
public final class ViewerBars {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static WeakReference<Activity> resumed = new WeakReference<>(null);
    private static WeakReference<Window> hiddenIn = new WeakReference<>(null);
    private static boolean chromeHidden;
    private static int misses;
    // Exit latch: after FeedDismissed/CloseClicked, the exiting viewer can still
    // recompose and report chrome HIDDEN; without this, that late read re-hides
    // the bar in the main UI and restarts the watch (icons only returned on scroll).
    private static volatile long suppressHideUntil;

    private ViewerBars() {
    }

    public static void install(Application app) {
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityResumed(Activity a) { resumed = new WeakReference<>(a); }
            @Override public void onActivityPaused(Activity a) { chromeHidden = false; show(); }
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
        if (hide && System.currentTimeMillis() < suppressHideUntil) return;
        MAIN.post(() -> {
            if (hide && System.currentTimeMillis() < suppressHideUntil) return;
            chromeHidden = hide;
            if (hide) {
                misses = 0;
                hide();
                MAIN.removeCallbacks(WATCH);
                MAIN.postDelayed(WATCH, 300);
            } else {
                show();
            }
        });
    }

    /** Viewer exit events (FeedDismissed s8 / CloseClicked q8, X 12.53): restore at once. */
    public static void onViewerEvent(Object event) {
        if (event == null) return;
        String name = event.getClass().getName();
        if ("com.x.video.tab.s8".equals(name) || "com.x.video.tab.q8".equals(name)) {
            suppressHideUntil = System.currentTimeMillis() + 2500;
            MAIN.post(() -> { chromeHidden = false; misses = 0; show(); });
        }
    }

    private static void hide() {
        Activity a = resumed.get();
        if (a == null) return;
        Window window = a.getWindow();
        hiddenIn = new WeakReference<>(window);
        // Belt and braces: insets controller alone did not hide the icons on the
        // test device, so also set the legacy fullscreen flag + systemUiVisibility,
        // applied on the decor view once it is attached/focused.
        window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        View decor = window.getDecorView();
        decor.post(() -> {
            decor.setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
            WindowInsetsController c = window.getInsetsController();
            if (c != null) {
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                c.hide(WindowInsets.Type.statusBars());
            }
        });
    }

    private static void show() {
        MAIN.removeCallbacks(WATCH);
        Window window = hiddenIn.get();
        hiddenIn = new WeakReference<>(null);
        if (window == null) return;
        window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        View decor = window.getDecorView();
        decor.post(() -> {
            decor.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
            WindowInsetsController c = window.getInsetsController();
            if (c != null) c.show(WindowInsets.Type.statusBars());
        });
    }

    /**
     * While the chrome stays hidden, keep re-hiding: the system or X can bring the bar
     * back, and the chrome read that told us HIDDEN may not fire again until it changes.
     * The viewer can also close while its controls are hidden; then no VISIBLE ever
     * arrives, so restore the bar once no large video surface has been seen for ~1.2s. Both dimensions must
     * be large: a full-width timeline video after swipe-dismiss must not count as the viewer.
     */
    private static final Runnable WATCH = new Runnable() {
        @Override public void run() {
            if (!chromeHidden) return;
            if (System.currentTimeMillis() < suppressHideUntil) {
                chromeHidden = false;
                show();
                return;
            }
            Activity a = resumed.get();
            if (a == null) return;
            View decor = a.getWindow().getDecorView();
            misses = hasVideoSurface(decor, decor.getWidth(), decor.getHeight()) ? 0 : misses + 1;
            if (misses >= 4) {
                chromeHidden = false;
                show();
                return;
            }
            hide();
            MAIN.postDelayed(this, 300);
        }
    };

    /** Any large shown video surface; deliberately looser than ViewerRules' viewer test. */
    private static boolean hasVideoSurface(View v, int width, int height) {
        if ((v instanceof SurfaceView || v instanceof TextureView) && v.isShown()
                && v.getWidth() >= width * 0.9f && v.getHeight() >= height * 0.6f) {
            return true;
        }
        if (v instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) v;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (hasVideoSurface(group.getChildAt(i), width, height)) return true;
            }
        }
        return false;
    }
}
