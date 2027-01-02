package app.template.extension.xswipe;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.graphics.Color;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.VibrationAttributes;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.view.Choreographer;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;

/**
 * Undo scroll to top: when a large visible list is programmatically scrolled
 * to item 0 from deeper than item 3 (the Home-tab tap), remember where it was
 * and offer a floating "↓ Return" pill, styled like X's own Show less pill,
 * that glides back to the saved index and pixel offset.
 *
 * The patch hooks the entry of LazyListState's three scroll-to-item entry
 * points (animate / instant / request; f, k and j in both 12.53 lazy/o0 and
 * 12.54 lazy/q0, verified in dex for 12.53.0, 12.54.3 and 12.54.4). Position
 * is read reflectively: field e is the scroll-position holder (b = first
 * visible index int state, c = first visible offset int state, read via the
 * int-state getter j()), field f is the layout-info state (q = total items,
 * n = visible items), field j is the scrollable state (a() =
 * isScrollInProgress). Same field letters SmoothScroll already relies on.
 *
 * The glide snaps with l() (not hooked), so it cannot re-trigger.
 *
 * Known limit: the hook cannot prove the list is the Home timeline, only
 * that it is large, on screen and was jumped to the top from below item 3.
 * A programmatic scroll-to-top in another large list (e.g. a refresh) can
 * therefore also offer the pill; tapping it only restores that list, and it
 * dismisses itself on manual scroll, pause or after ~6 seconds.
 */
public final class UndoScrollToTop {
    private static final int MIN_INDEX = 3;
    private static final int MIN_TOTAL = 20;
    private static final long SHOW_MS = 6000;
    private static final long POLL_MS = 100;

    private static volatile boolean installed;
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static WeakReference<Activity> resumed = new WeakReference<>(null);

    // Saved snapshot for the currently offered pill.
    private static WeakReference<Object> savedState = new WeakReference<>(null);
    private static int savedIndex;
    private static int savedOffset;
    private static TextView pill;
    private static boolean armed;       // scroll-to-top finished; manual scroll dismisses
    private static int armedIndex;
    private static long shownAt;

    private UndoScrollToTop() {
    }

    public static void install(Application app) {
        if (installed) return;
        installed = true;
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityResumed(Activity a) { resumed = new WeakReference<>(a); }
            @Override public void onActivityPaused(Activity a) { dismiss(); }
            @Override public void onActivityCreated(Activity a, Bundle b) { }
            @Override public void onActivityStarted(Activity a) { }
            @Override public void onActivityStopped(Activity a) { }
            @Override public void onActivitySaveInstanceState(Activity a, Bundle b) { }
            @Override public void onActivityDestroyed(Activity a) { }
        });
    }

    /**
     * Entry hook for LazyListState scroll-to-item calls. Runs on whatever
     * thread X calls them from; only reads state here and posts UI work.
     */
    public static void onScrollRequest(Object state, int index, int offset) {
        try {
            if (index != 0 || state == null || flying) return;
            if (!SwipeSettings.enabled(SwipeSettings.UNDO_SCROLL)) return;
            int[] pos = readPosition(state);
            if (pos == null || pos[0] <= MIN_INDEX) return;
            int[] size = readSize(state);
            if (size == null || size[0] < MIN_TOTAL || size[1] == 0) return;
            savedState = new WeakReference<>(state);
            savedIndex = pos[0];
            savedOffset = pos[1];
            // X's Home tap is an instant scrollToItem(0,0) right after this
            // hook returns; the glide starts on the next frame.
            flying = true;
            dismiss();
            main.post(() -> fly(state, 0, 0, false, UndoScrollToTop::showPill));
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ pill

    private static void showPill() {
        try {
            Activity activity = resumed.get();
            if (activity == null || activity.isFinishing()) return;
            dismiss();
            float density = activity.getResources().getDisplayMetrics().density;

            TextView view = new TextView(activity);
            view.setText("↓ Return");
            view.setTextColor(Color.WHITE);
            view.setTypeface(Typeface.DEFAULT_BOLD);
            view.setTextSize(15);
            int padH = (int) (18 * density);
            int padV = (int) (10 * density);
            view.setPadding(padH, padV, padH, padV);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0xE622252A);
            bg.setCornerRadius(999 * density);
            bg.setStroke(Math.max(1, (int) density), 0x33FFFFFF);
            view.setBackground(bg);
            view.setElevation(6 * density);
            view.setOnClickListener(v -> restore());

            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            // Same height above the navigation bar as X's Show less pill:
            // its placement (showless f.b) centres the pill 44dp above the
            // bottom-bar top (56/2 + 16), i.e. its bottom edge sits ~24dp
            // above the bar. On the floating glass nav (bar top ~85dp from
            // the screen bottom) that is a 109dp bottom margin; verified
            // against device screenshots of both pills.
            lp.bottomMargin = (int) (109 * density);
            ViewGroup decor = (ViewGroup) activity.getWindow().getDecorView();
            decor.addView(view, lp);
            pill = view;
            armed = false;
            shownAt = SystemClock.elapsedRealtime();
            animateIn(view, density);
            main.postDelayed(poll, POLL_MS);
        } catch (Throwable ignored) {
        }
    }

    /** Manual fade/slide so the device animator scale cannot speed it up. */
    private static void animateIn(View view, float density) {
        final long start = SystemClock.elapsedRealtime();
        final float fromY = 16 * density;
        view.setAlpha(0f);
        view.setTranslationY(fromY);
        Runnable step = new Runnable() {
            @Override public void run() {
                if (pill != view) return;
                float t = Math.min(1f, (SystemClock.elapsedRealtime() - start) / 220f);
                float eased = 1f - (1f - t) * (1f - t);
                view.setAlpha(eased);
                view.setTranslationY(fromY * (1f - eased));
                if (t < 1f) main.postDelayed(this, 16);
            }
        };
        main.post(step);
    }

    private static final Runnable poll = new Runnable() {
        @Override public void run() {
            if (pill == null) return;
            try {
                if (SystemClock.elapsedRealtime() - shownAt > SHOW_MS) {
                    dismiss();
                    return;
                }
                Object state = savedState.get();
                if (state == null) {
                    dismiss();
                    return;
                }
                int[] pos = readPosition(state);
                if (pos == null) {
                    dismiss();
                    return;
                }
                if (!armed) {
                    // Wait for the scroll-to-top itself to land before treating
                    // movement as the user scrolling away manually.
                    if (pos[0] <= 1 && !isScrollInProgress(state)) {
                        armed = true;
                        armedIndex = pos[0];
                    }
                } else if (pos[0] > armedIndex + 1) {
                    dismiss();
                    return;
                }
                main.postDelayed(this, POLL_MS);
            } catch (Throwable ignored) {
                dismiss();
            }
        }
    };

    // ------------------------------------------------------- animated return
    //
    // No distance estimate: snap to the exact destination, step back about
    // one and a half screens with a raw delta in the same frame (so it is
    // never drawn), then glide forward by exactly the consumed pixels.
    private static int flightToken;
    private static volatile boolean flying;

    private static void restore() {
        Object state = savedState.get();
        int index = savedIndex, offset = savedOffset;
        dismiss();
        if (state != null) fly(state, index, offset, true, null);
    }

    /** Glide into index+offset; down = the target is deeper than we are. */
    private static void fly(final Object state, final int index, final int offset,
                            final boolean down, final Runnable onLand) {
        flying = true;
        final int token = ++flightToken;
        Choreographer.getInstance().postFrameCallback(new Choreographer.FrameCallback() {
            private long start;
            private float total;
            private float done;
            private Method rawDelta;
            private View content;
            private RenderEffect[] blurs; // none, light, medium, strong
            private int level;
            private boolean ticked;

            private void blur(int next) {
                if (blurs == null || next == level) return;
                level = next;
                content.setRenderEffect(blurs[next]);
            }

            @Override public void doFrame(long now) {
                if (token != flightToken) { flying = false; blur(0); return; }
                try {
                    if (rawDelta == null) {
                        rawDelta = state.getClass().getMethod("b", float.class);
                        // l(index, offset, forceRemeasure): applies synchronously.
                        Method snap = state.getClass()
                                .getDeclaredMethod("l", int.class, int.class, boolean.class);
                        snap.setAccessible(true);
                        snap.invoke(state, index, offset, true);
                        Activity activity = resumed.get();
                        float screen = activity == null ? 2000f
                                : activity.getResources().getDisplayMetrics().heightPixels;
                        float back = (down ? -1.5f : 1.5f) * screen;
                        total = -(Float) rawDelta.invoke(state, back);
                        start = now;
                        haptic(activity, false);
                        content = activity == null ? null
                                : activity.findViewById(android.R.id.content);
                        if (content != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            float d = content.getResources().getDisplayMetrics().density;
                            blurs = new RenderEffect[]{null,
                                    verticalBlur(3f * d), verticalBlur(5.5f * d),
                                    verticalBlur(8f * d)};
                        }
                    } else {
                        float t = Math.min(1f, (now - start) / 650_000_000f);
                        float rest = 1f - t;
                        float target = total * (1f - rest * rest * rest);
                        rawDelta.invoke(state, target - done);
                        done = target;
                        // By t=0.85 the ease-out has visually settled.
                        if (!ticked && t >= 0.85f) {
                            ticked = true;
                            haptic(resumed.get(), true);
                        }
                        // Speed of the cubic ease-out is proportional to rest^2.
                        float speed = rest * rest;
                        blur(speed > 0.35f ? 3 : speed > 0.12f ? 2 : speed > 0.025f ? 1 : 0);
                        if (t >= 1f) {
                            flying = false;
                            if (onLand != null) onLand.run();
                            return;
                        }
                    }
                    Choreographer.getInstance().postFrameCallback(this);
                } catch (Throwable ignored) {
                    flying = false;
                    blur(0);
                    try {
                        state.getClass().getMethod("j", int.class, int.class)
                                .invoke(state, index, offset);
                    } catch (Throwable ignored2) { }
                    if (onLand != null) onLand.run();
                }
            }
        });
    }

    /** Soft rise as the glide starts, a click as it settles. */
    private static void haptic(Context context, boolean landing) {
        if (context == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return;
        try {
            Vibrator vibrator = (Vibrator) context.getSystemService(Context.VIBRATOR_SERVICE);
            if (vibrator == null || !vibrator.hasVibrator()) return;
            int primitive = landing ? VibrationEffect.Composition.PRIMITIVE_CLICK
                    : VibrationEffect.Composition.PRIMITIVE_QUICK_RISE;
            VibrationEffect effect;
            if (vibrator.areAllPrimitivesSupported(primitive)) {
                effect = VibrationEffect.startComposition()
                        .addPrimitive(primitive, landing ? 1f : 0.5f).compose();
            } else if (landing) {
                effect = VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK);
            } else {
                effect = VibrationEffect.createWaveform(
                        new long[]{35, 35, 35, 35}, new int[]{20, 45, 75, 110}, -1);
            }
            if (Build.VERSION.SDK_INT >= 33) {
                // Touch usage, so the system's touch-vibration setting applies.
                vibrator.vibrate(effect, VibrationAttributes.createForUsage(
                        VibrationAttributes.USAGE_TOUCH));
            } else {
                vibrator.vibrate(effect);
            }
        } catch (Throwable ignored) {
        }
    }

    /** Only called on Android 12+. */
    private static RenderEffect verticalBlur(float radius) {
        return RenderEffect.createBlurEffect(0f, radius, Shader.TileMode.CLAMP);
    }

    private static void dismiss() {
        flightToken++;
        main.removeCallbacks(poll);
        TextView view = pill;
        pill = null;
        armed = false;
        if (view != null) {
            try {
                ViewGroup parent = (ViewGroup) view.getParent();
                if (parent != null) parent.removeView(view);
            } catch (Throwable ignored) {
            }
        }
    }

    // ------------------------------------------------------------ reflection

    /** {firstVisibleIndex, firstVisibleOffset} or null. */
    private static int[] readPosition(Object state) {
        try {
            Object holder = state.getClass().getField("e").get(state);
            int index = intState(holder, "b");
            int offset = intState(holder, "c");
            return new int[]{index, offset};
        } catch (Throwable t) {
            return null;
        }
    }

    private static int intState(Object holder, String field) throws Exception {
        Object intState = holder.getClass().getField(field).get(holder);
        // MutableIntState getter, j()I in 12.53 (runtime/x1) and 12.54 (runtime/y1).
        Method getter = intState.getClass().getMethod("j");
        return (Integer) getter.invoke(intState);
    }

    /** {totalItems, visibleCount} or null. */
    private static int[] readSize(Object state) {
        try {
            Object infoState = state.getClass().getField("f").get(state);
            Object info = infoState.getClass().getMethod("getValue").invoke(infoState);
            if (info == null) return null;
            Field q = info.getClass().getField("q");
            Field n = info.getClass().getField("n");
            List<?> visible = (List<?>) n.get(info);
            return new int[]{q.getInt(info), visible == null ? 0 : visible.size()};
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean isScrollInProgress(Object state) {
        try {
            Object scrollable = state.getClass().getField("j").get(state);
            return Boolean.TRUE.equals(scrollable.getClass().getMethod("a").invoke(scrollable));
        } catch (Throwable t) {
            return false;
        }
    }
}
