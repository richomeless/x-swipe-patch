package app.template.extension.xswipe;

import android.app.Activity;
import android.app.Application;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;

import java.lang.ref.WeakReference;

/**
 * Early system-bar restore for the video viewer.
 *
 * Hiding/showing itself is done by X's own immersive chrome effect (the patch
 * flips its "hide system bars" flag like the photo viewer). That effect only
 * restores the bars when the viewer leaves composition — for video that is
 * after the swipe-dismiss flight lands, so the timeline behind it jumps down
 * when the status-bar inset returns. The photo viewer leaves composition as
 * the dismiss starts, so its restore is masked by the animation.
 *
 * To match the photo viewer, show the bars the moment FeedDismissed is
 * created (dismiss decision, start of the flight). The later onDispose show
 * is then a no-op. No hide logic and no state here, so nothing can get stuck.
 */
public final class ViewerBars {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static WeakReference<Activity> resumed = new WeakReference<>(null);

    private ViewerBars() {
    }

    public static void install(Application app) {
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityResumed(Activity a) { resumed = new WeakReference<>(a); }
            @Override public void onActivityCreated(Activity a, Bundle b) { }
            @Override public void onActivityStarted(Activity a) { }
            @Override public void onActivityPaused(Activity a) { }
            @Override public void onActivityStopped(Activity a) { }
            @Override public void onActivitySaveInstanceState(Activity a, Bundle b) { }
            @Override public void onActivityDestroyed(Activity a) { }
        });
    }

    /** Called when FeedDismissed is created: restore the bars at flight start. */
    public static void showBarsEarly() {
        MAIN.post(() -> {
          try {
            Activity a = resumed.get();
            if (a == null) return;
            Window window = a.getWindow();
            if (window == null) return;
            WindowInsetsController c = window.getInsetsController();
            if (c != null) c.show(WindowInsets.Type.systemBars());
          } catch (Throwable ignored) {
            // Never crash the host app for a cosmetic bar restore.
          }
        });
    }
}
