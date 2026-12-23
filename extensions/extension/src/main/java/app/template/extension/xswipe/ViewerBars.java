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
import java.lang.reflect.Field;
import java.lang.reflect.Method;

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
 * Showing at FeedDismissed creation (dev.11) was still too late for
 * single-video posts: that event is only created by the dismiss callback
 * after the flight, and a single video's flight to its large inline rect is
 * short, so the returning inset landed after it and shifted the timeline.
 * Multi-media posts masked it with a longer flight to a small grid cell.
 *
 * So show the bars at the release decision itself: the merged onReleased
 * handler (tray/i, tag 18) sets the pull state's dismissing flag
 * (d4.j.g) only when the throw will dismiss, then launches the flight.
 * Checking that flag as the handler returns lets us restore the bars before
 * the flight starts, masked by the whole animation — and a snap-back
 * (flag false) is left completely alone. FeedDismissed stays as a backup
 * for back/close exits. No hide logic and no state here, so nothing can
 * get stuck.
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

    /**
     * Called as the merged onReleased handler returns. Only tag 18 with a
     * d4 receiver is the video pull release; restore the bars only if the
     * pull state says this release dismisses (snap-backs do nothing).
     */
    public static void onPullReleased(Object handler) {
        try {
            Field tag = handler.getClass().getDeclaredField("f");
            tag.setAccessible(true);
            if (tag.getByte(handler) != 18) return;
            Field receiverField = handler.getClass().getSuperclass().getDeclaredField("receiver");
            receiverField.setAccessible(true);
            Object receiver = receiverField.get(handler);
            if (receiver == null || !receiver.getClass().getName().equals("com.x.video.tab.d4")) return;
            Field pullStateField = receiver.getClass().getDeclaredField("j");
            pullStateField.setAccessible(true);
            Object pullState = pullStateField.get(receiver);
            Field dismissingField = pullState.getClass().getDeclaredField("g");
            dismissingField.setAccessible(true);
            Object dismissing = dismissingField.get(pullState);
            Method getValue = dismissing.getClass().getMethod("getValue");
            if (Boolean.TRUE.equals(getValue.invoke(dismissing))) {
                showBarsEarly();
            }
        } catch (Throwable ignored) {
            // Reflection mismatch on a future X version: FeedDismissed backup
            // and X's own onDispose restore still apply.
        }
    }

    /** Restore the bars now, on the main thread without a frame of delay. */
    public static void showBarsEarly() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            showBars();
        } else {
            MAIN.post(ViewerBars::showBars);
        }
    }

    private static void showBars() {
        Activity a = resumed.get();
        if (a == null) return;
        Window window = a.getWindow();
        if (window == null) return;
        WindowInsetsController c = window.getInsetsController();
        if (c != null) c.show(WindowInsets.Type.systemBars());
    }
}
