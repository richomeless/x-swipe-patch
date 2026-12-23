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
    private static volatile long lastChromeAt;
    private static volatile long lastVisibleAt;
    // The exact surface that was fullscreen when we hid. On swipe-dismiss with
    // lean flights the same surface flies back into the post and is resized to
    // the inline rect (or detached); either way it leaves its recorded bounds,
    // which is a reliable exit signal that does not depend on viewer events.
    private static WeakReference<View> trackedSurface = new WeakReference<>(null);
    private static int recW, recH, recLeft, recTop, recWinW, recWinH;
    private static int rechecksLeft;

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
        lastChromeAt = System.currentTimeMillis();
        if (!hide) lastVisibleAt = lastChromeAt;
        if (hide && System.currentTimeMillis() < suppressHideUntil) return;
        MAIN.post(() -> {
            if (hide && System.currentTimeMillis() < suppressHideUntil) return;
            if (hide) {
                // Stale HIDDEN read after exit: we already restored and the tracked
                // surface is no longer at its fullscreen bounds. Do not re-hide.
                if (!chromeHidden && trackedSurface.get() != null && !surfaceAtRecordedBounds()) return;
                if (!chromeHidden) recordSurface();
                chromeHidden = true;
                misses = 0;
                hide();
                MAIN.removeCallbacks(WATCH);
                MAIN.postDelayed(WATCH, 250);
            } else {
                chromeHidden = false;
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

    /** Restore because the viewer is gone; keep a short recheck for snap-back cancels. */
    private static void restoreAfterExit() {
        chromeHidden = false;
        misses = 0;
        suppressHideUntil = System.currentTimeMillis() + 800;
        show();
        rechecksLeft = 10;
        MAIN.removeCallbacks(RECHECK);
        MAIN.postDelayed(RECHECK, 900);
    }

    // If the swipe was cancelled and the video snapped back to fullscreen with
    // controls still hidden, hide again. A VISIBLE chrome read cancels this.
    private static final Runnable RECHECK = new Runnable() {
        @Override public void run() {
            if (chromeHidden) return;
            if (lastVisibleAt > suppressHideUntil - 800) return;
            if (surfaceAtRecordedBounds()) {
                chromeHidden = true;
                misses = 0;
                hide();
                MAIN.removeCallbacks(WATCH);
                MAIN.postDelayed(WATCH, 250);
                return;
            }
            if (--rechecksLeft > 0) MAIN.postDelayed(this, 300);
        }
    };

    /**
     * While the chrome stays hidden, keep re-hiding, and watch for the viewer
     * closing while its controls are hidden (then no VISIBLE ever arrives).
     * Exit is detected from the tracked surface leaving its recorded fullscreen
     * bounds for two consecutive checks, or from chrome reads going silent while
     * no viewer surface is present. A full-width timeline video must not count
     * as the viewer: ViewerRules requires ~full width and centred, which an
     * inset inline video fails.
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
            boolean viewerPresent = hasViewerSurface(decor, decor.getWidth(), decor.getHeight());
            boolean hasTracked = trackedSurface.get() != null;
            boolean trackedHome = hasTracked && surfaceAtRecordedBounds();
            // Tracked surface at its fullscreen bounds is decisive: still in the
            // viewer even if the stricter ViewerRules test fails for this video.
            if (trackedHome || (!hasTracked && viewerPresent)) {
                misses = 0;
            } else {
                misses++;
            }
            long silentFor = System.currentTimeMillis() - lastChromeAt;
            if (misses >= 2 || (silentFor > 2500 && !viewerPresent)) {
                restoreAfterExit();
                return;
            }
            hide();
            MAIN.postDelayed(this, 250);
        }
    };

    private static boolean hasViewerSurface(View v, int width, int height) {
        if (ViewerRules.isViewerSurface(v, width, height)) return true;
        if (v instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) v;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (hasViewerSurface(group.getChildAt(i), width, height)) return true;
            }
        }
        return false;
    }

    private static void recordSurface() {
        Activity a = resumed.get();
        if (a == null) return;
        View decor = a.getWindow().getDecorView();
        View best = largestSurface(decor);
        if (best == null) {
            trackedSurface = new WeakReference<>(null);
            return;
        }
        int[] loc = new int[2];
        best.getLocationInWindow(loc);
        trackedSurface = new WeakReference<>(best);
        recW = best.getWidth();
        recH = best.getHeight();
        recLeft = loc[0];
        recTop = loc[1];
        recWinW = decor.getWidth();
        recWinH = decor.getHeight();
    }

    private static View largestSurface(View v) {
        View best = null;
        if ((v instanceof SurfaceView || v instanceof TextureView) && v.isShown()) best = v;
        if (v instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) v;
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = largestSurface(group.getChildAt(i));
                if (child != null && (best == null
                        || (long) child.getWidth() * child.getHeight()
                                > (long) best.getWidth() * best.getHeight())) {
                    best = child;
                }
            }
        }
        return best;
    }

    private static boolean surfaceAtRecordedBounds() {
        View v = trackedSurface.get();
        if (v == null || !v.isShown() || v.getWindowToken() == null) return false;
        if (recWinW <= 0 || recWinH <= 0) return false;
        int[] loc = new int[2];
        v.getLocationInWindow(loc);
        return Math.abs(v.getWidth() - recW) <= recWinW * 0.05f
                && Math.abs(v.getHeight() - recH) <= recWinH * 0.05f
                && Math.abs(loc[0] - recLeft) <= recWinW * 0.05f
                && Math.abs(loc[1] - recTop) <= recWinH * 0.05f;
    }
}
