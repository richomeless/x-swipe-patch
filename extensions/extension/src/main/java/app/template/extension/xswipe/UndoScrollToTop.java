package app.template.extension.xswipe;

import android.app.Activity;
import android.app.Application;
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
 * that flies back to the saved index and pixel offset with a
 * velocity-based vertical motion blur (see animated return below).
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
 * Restore uses the synchronous requestScrollToItem(index, offset) (j(II)V),
 * so no coroutine is needed and the jump is exact. Our own restore passes
 * through the same hook with a non-zero target, so it cannot re-trigger.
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
            // X's Home tap is an instant scrollToItem(0,0) (urt/ui/p2 ->
            // s.I wrapper -> LazyListState.k, verified in 12.54.4 dex): it
            // snaps to the top in the same main-thread task, right after
            // this entry hook returns. Claim the flight synchronously so
            // X's internal calls cannot re-enter, capture the position
            // here (re-reading it later sees index 0 and no flight ever
            // starts -- the dev.20 bug), and start on the next frame's
            // animation phase, before traversal draws the snapped top.
            flying = true;
            dismiss();
            final int fromIndex = pos[0], fromOffset = pos[1];
            main.post(() -> Choreographer.getInstance().postFrameCallback(
                    frameTime -> fly(state, fromIndex, fromOffset, 0, 0,
                            UndoScrollToTop::showPill)));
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
    // Motion blur modelled on AndroidHarness by Sanuu7 (MIT licence,
    // github.com/Sanuu7/AndroidHarness, ui/theme/MotionBlur.kt): a camera
    // shutter. Radius from real content velocity: nothing below 260dp/s,
    // shutter 1/200s..1/45s by strength (0.5 here -> ~1/62s), radius capped
    // at (2 + 12*strength)dp = 8dp, velocity smoothed with a fast attack
    // (tau 22ms) and slower release (tau 85ms), radius quantised to 0.5px.
    // Their blur is a Compose graphicsLayer RenderEffect on the list; here
    // the same vertical RenderEffect goes on the activity content view for
    // the duration of the return flight only.
    //
    // The flight itself is driven frame by frame with raw scroll deltas
    // on our own clock (animateScrollToItem needs a coroutine continuation
    // we cannot fabricate from the extension). Item heights are unknown, so
    // distance is estimated from the average visible item height and each
    // frame's pixel position is converted back to index+offset; the final
    // frame lands on the exact saved index and offset. Duration grows with
    // distance (450..1100ms), ease-out cubic so it decelerates and settles.
    private static int flightToken;
    private static volatile boolean flying;
    private static long lastBlurAt;

    private static void restore() {
        Object state = savedState.get();
        int index = savedIndex, offset = savedOffset;
        dismiss();
        if (state != null) {
            int[] pos = readPosition(state);
            fly(state, pos == null ? 0 : pos[0], pos == null ? 0 : pos[1],
                    index, offset, null);
        }
    }

    /** Frame flight to target index+offset, either direction, with blur. */
    private static void fly(final Object state, int fromIndex, int fromOffset,
                            int index, final int offset, final Runnable onLand) {
        try {
            Activity activity = resumed.get();
            if (state == null) { flying = false; if (onLand != null) onLand.run(); return; }
            int[] size = readSize(state);
            if (size != null && size[0] > 0) index = Math.min(index, size[0] - 1);
            final int targetIndex = index;
            final Method request = state.getClass().getMethod("j", int.class, int.class);
            int[] pos = new int[]{fromIndex, fromOffset};
            // Undo X's instant snap before the first flight frame draws.
            try { request.invoke(state, fromIndex, fromOffset); }
            catch (Throwable ignored) { }
            View content = activity == null ? null
                    : activity.findViewById(android.R.id.content);
            if (pos == null || content == null || size == null || size[1] == 0) {
                request.invoke(state, targetIndex, offset);
                flying = false;
                if (onLand != null) onLand.run();
                return;
            }
            final float density = activity.getResources().getDisplayMetrics().density;
            final float avgItem = Math.max(1f, (float) content.getHeight() / Math.max(1, size[1] - 1));
            final float startPx = pos[0] * avgItem + pos[1];
            final float distancePx = targetIndex * avgItem + offset - startPx;
            if (Math.abs(distancePx) < avgItem * 0.5f) {
                request.invoke(state, targetIndex, offset);
                flying = false;
                if (onLand != null) onLand.run();
                return;
            }
            // Raw delta scrolling (LazyListState.b(F)F = dispatchRawDelta,
            // delegating to the scrollable state; same letter in 12.53 o0
            // and 12.54 q0, verified in dex) moves the real layout each
            // frame instead of snapping to an estimated index+offset,
            // which cut visibly whenever item heights varied. Sign is
            // self-calibrated with a 2px probe so a convention flip in a
            // future Compose version cannot send the flight backwards.
            final Method rawDelta = state.getClass().getMethod("b", float.class);
            final float[] deltaSign = {1f};
            try {
                int[] before = readPosition(state);
                rawDelta.invoke(state, Math.signum(distancePx) * 2f);
                int[] after = readPosition(state);
                if (before != null && after != null) {
                    int moved = after[0] != before[0]
                            ? Integer.compare(after[0], before[0])
                            : Integer.compare(after[1], before[1]);
                    if (moved != 0 && moved != (int) Math.signum(distancePx)) {
                        deltaSign[0] = -1f;
                        rawDelta.invoke(state, Math.signum(distancePx) * 4f);
                    }
                }
            } catch (Throwable ignored) { }
            final long durationMs = Math.max(450,
                    Math.min(1100, (long) (Math.abs(distancePx) / density * 0.55f)));
            final int token = ++flightToken;
            flying = true;
            final long start = SystemClock.elapsedRealtime();
            final float[] velocity = {0f};
            final float[] lastPx = {startPx};
            final float[] prevPx = {startPx};
            final long[] lastAt = {start};
            final float[] lastRadius = {-1f};
            Choreographer.FrameCallback step = new Choreographer.FrameCallback() {
                @Override public void doFrame(long frameTimeNanos) {
                    if (token != flightToken) { flying = false; clearBlur(content); return; }
                    try {
                        long now = SystemClock.elapsedRealtime();
                        float t = Math.min(1f, (now - start) / (float) durationMs);
                        float eased = 1f - (1f - t) * (1f - t) * (1f - t);
                        float px = startPx + distancePx * eased;
                        float dt = Math.max(1f, now - lastAt[0]) / 1000f;
                        float sample = Math.abs(px - lastPx[0]) / dt;
                        float tau = sample > velocity[0] ? 0.022f : 0.085f;
                        velocity[0] += (sample - velocity[0]) * (1f - (float) Math.exp(-dt / tau));
                        lastPx[0] = px;
                        lastAt[0] = now;
                        applyBlur(content, velocity[0], density, lastRadius);
                        if (t >= 1f) {
                            request.invoke(state, targetIndex, offset);
                            flying = false;
                            clearBlur(content);
                           
                            if (onLand != null) onLand.run();
                            return;
                        }
                        float delta = px - prevPx[0];
                        prevPx[0] = px;
                        if (delta != 0f) {
                            rawDelta.invoke(state, delta * deltaSign[0]);
                        }
                        Choreographer.getInstance().postFrameCallback(this);
                    } catch (Throwable ignored) {
                        flying = false;
                        clearBlur(content);
                       
                        try { request.invoke(state, targetIndex, offset); }
                        catch (Throwable ignored2) { }
                        if (onLand != null) onLand.run();
                    }
                }
            };
            Choreographer.getInstance().postFrameCallback(step);
        } catch (Throwable ignored) {
            flying = false;
        }
    }

    private static void applyBlur(View content, float velocityPxPerSec,
                                  float density, float[] lastRadius) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return;
        float strength = 0.5f;
        float threshold = 260f * density;
        float shutter = 1f / 200f + (1f / 45f - 1f / 200f) * strength;
        float maxRadius = 5f * density; // capped below AndroidHarness 8dp for frame rate
        float radius = Math.max(0f, Math.min(maxRadius,
                (velocityPxPerSec - threshold) * shutter * 0.5f));
        // Coarse 3px steps and at most one rebuild per 50ms:
        // RenderEffect rebuilds were costing frames.
        radius = (float) Math.floor(radius / 3f) * 3f;
        long nowMs = SystemClock.elapsedRealtime();
        if (Math.abs(radius - lastRadius[0]) < 3f) return;
        if (lastRadius[0] >= 0f && nowMs - lastBlurAt < 50) return;
        lastBlurAt = nowMs;
        lastRadius[0] = radius;
        content.setRenderEffect(radius <= 0f ? null
                : RenderEffect.createBlurEffect(0f, radius, Shader.TileMode.CLAMP));
    }

    private static void clearBlur(View content) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && content != null) {
            try { content.setRenderEffect(null); } catch (Throwable ignored) { }
        }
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
