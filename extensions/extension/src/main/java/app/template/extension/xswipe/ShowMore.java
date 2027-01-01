package app.template.extension.xswipe;

import android.animation.ValueAnimator;
import android.content.res.Resources;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.os.SystemClock;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayDeque;

/** Values and drawing for the "Smooth show more" patch. */
public final class ShowMore {
    private static final float SLOWER = 1.5f;
    private static final float EDGE_DP = 64f;
    // Line cascade: the expand node carries no text or line metrics (its fields are the
    // animated height, target height, expanded flag, animation and graphics layers; the
    // text is an opaque Compose child), so exact per-line alpha is not reachable at draw
    // time. The mask is therefore cut into bands one typical line high, snapped so the
    // collapsed height divides evenly, and each band fades in after the one above it.
    // The mask starts exactly at the collapsed-height boundary, so the last collapsed
    // line (the one carrying "Show more") is never masked or shaded in either
    // direction: those words were already on screen and stay fully clear. Its
    // transform back to "Show more" on collapse is timed by the swap crossfade over
    // the cascade's last fade (see open()), which is the topmost new line's fade, so
    // it changes in sequence with the lines below it instead of lingering alone on
    // the height spring's slow tail.
    // Only the first SEQ_BANDS bands take sequential slots (about a screenful); bands
    // below share the last slot, so a long post neither drags nor squeezes the stagger
    // of the bands actually on screen.
    private static final float LINE_DP = 20.5f;
    private static final int SEQ_BANDS = 18;
    private static final float STAGGER_MS = 50f;
    private static final float BAND_FADE_MS = 350f;
    private static final float CASCADE_CAP_MS = 1200f;
    // Collapse runs the cascade backwards and faster.
    private static final float COLLAPSE_STAGGER_MS = 30f;
    private static final float COLLAPSE_FADE_MS = 240f;
    private static final float COLLAPSE_CAP_MS = 750f;
    // Last part of the collapse, over which the old line turns into "Show more".
    private static final float SWAP_DP = 56f;

    // Draw runs on the UI thread only.
    private static final ArrayDeque<Frame> frames = new ArrayDeque<>();
    private static Object animation;
    private static boolean expanding;
    private static long start;
    private static float startHeight, boundary;

    private static final class Frame {
        Canvas canvas;
        int save;
        float width, height, edge, top;
        // Alpha at the very bottom of the edge gradient, as a share of alpha. Zero while the
        // bottom is a clip edge with more text under it; rises to one as the expanding height
        // reaches its target, so the shade is gone before the animation ends instead of being
        // dropped in the first frame after it.
        float bottom;
        // Cascade state for this draw: band height, count, per-band delay and fade, and
        // the cascade clock (ms), floored by height progress so it ends with the spring.
        float band, stagger, fade, clock, total;
        int bands, seq;
        boolean cascadeDown;
        Object scope;
        float swap = -1f;
    }

    private static final Frame NONE = new Frame();
    // Reused every draw; the mask path allocates nothing per frame.
    private static final Paint MASK = new Paint();
    private static final PorterDuffXfermode DST_IN =
            new PorterDuffXfermode(PorterDuff.Mode.DST_IN);

    private ShowMore() { }

    /** X's own spring stiffness in, ours out. Read at each animation, so the switch acts at once. */
    public static float stiffness(float original) {
        return adjust(original, systemScale(), SwipeSettings.enabled(SwipeSettings.SHOW_MORE));
    }

    /** X only animates when its own flag is on; the switch turns it on too. */
    public static boolean animate(boolean original) {
        return original || SwipeSettings.enabled(SwipeSettings.SHOW_MORE);
    }

    /**
     * Replaces X's own "Show more" crossfade, which jumps in one frame: while this is on, the old
     * text is kept until the height animation ends, and {@link #end()} does the crossfade.
     */
    public static boolean handOver(Object node) {
        if (!SwipeSettings.enabled(SwipeSettings.SHOW_MORE)) return false;
        try {
            if (get(node, "u") == null) {
                Method release = node.getClass().getDeclaredMethod("F1");
                release.setAccessible(true);
                release.invoke(node);
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Called before the post body draws. */
    public static void begin(Object node, Object scope) {
        Frame frame = NONE;
        try {
            Object current = SwipeSettings.enabled(SwipeSettings.SHOW_MORE) ? get(node, "u") : null;
            if (current != null) frame = open(node, scope, current);
        } catch (Throwable ignored) {
            // Unknown X build: draw as X does.
        }
        frames.push(frame);
    }

    /** Called after the post body drew: fades what is appearing or disappearing. */
    public static void end() {
        Frame f = frames.poll();
        if (f == null || f == NONE) return;
        if (f.swap >= 0f) drawNew(f);
        MASK.setXfermode(DST_IN);
        MASK.setShader(null);
        float edgeTop = f.height - f.edge;
        // One rect per band quarter: solid colours only, no shader allocation. The
        // quartering carries both the within-band settle gradient and the edge shade.
        for (int i = 0; i < f.bands; i++) {
            float bandTop = f.top + i * f.band;
            if (bandTop >= f.height) break;
            // Expand sequences top-down from the first new line; collapse sequences
            // back up to it, and the boundary line above the mask transforms over
            // that same last fade. Bands past the sequence window share end slots.
            int order = f.cascadeDown
                    ? Math.min(i, f.seq - 1)
                    : (i < f.seq ? f.seq - 1 - i : 0);
            float t = (f.clock - order * f.stagger) / f.fade;
            t = Math.max(0f, Math.min(1f, t));
            float bandAlpha = t * t * (3f - 2f * t);
            if (!f.cascadeDown) bandAlpha = 1f - bandAlpha;
            for (int q = 0; q < 4; q++) {
                float y0 = bandTop + f.band * q / 4f;
                float y1 = Math.min(f.height, bandTop + f.band * (q + 1) / 4f);
                if (y1 <= y0) continue;
                // Settle: the top of a band leads its bottom while it fades in, so the
                // line reads as dropping into place instead of only brightening.
                float settle = f.cascadeDown
                        ? 1f - (1f - bandAlpha) * (q / 3f) * 0.45f
                        : bandAlpha;
                float a = bandAlpha * settle;
                float mid = (y0 + y1) / 2f;
                if (f.edge > 0f && mid > edgeTop) {
                    float k = Math.max(0f, Math.min(1f, (mid - edgeTop) / f.edge));
                    a *= 1f - k * (1f - f.bottom);
                }
                MASK.setColor(Math.round(Math.max(0f, Math.min(1f, a)) * 255f) << 24);
                f.canvas.drawRect(0, y0, f.width, y1, MASK);
            }
        }
        f.canvas.restoreToCount(f.save);
    }

    // The old text was just drawn; add the collapsed one on top. Adding (not covering) keeps the
    // lines both have in common steady, so only the end of the last line visibly changes.
    private static void drawNew(Frame f) {
        f.canvas.restore();
        Paint add = new Paint();
        add.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.ADD));
        add.setAlpha(Math.round(f.swap * 255f));
        int save = f.canvas.saveLayer(0, 0, f.width, f.height, add);
        try {
            f.scope.getClass().getMethod("a").invoke(f.scope);
        } catch (Throwable ignored) {
            // Unknown X build: the new text shows when the animation ends.
        } finally {
            f.canvas.restoreToCount(save);
        }
    }

    private static Frame open(Object node, Object scope, Object current) throws Exception {
        float height = (Integer) get(node, "w");
        float target = (Integer) get(node, "s");
        boolean expanded = (Boolean) get(node, "p");
        if (current != animation || expanded != expanding) {
            animation = current;
            expanding = expanded;
            start = SystemClock.uptimeMillis();
            startHeight = height;
            boundary = Math.min(height, target);
        }
        boolean collapsing = !expanded && get(node, "y") != null;
        // An expand starts exactly at the boundary; open the frame there so the
        // cascade clock and the first new line start together.
        if (!collapsing && (height < boundary || (height <= boundary && !expanded))) {
            return NONE;
        }

        Object drawScope = get(get(scope, "a"), "b");
        Method canvasGetter = drawScope.getClass().getMethod("E");
        Canvas canvas = (Canvas) get(canvasGetter.invoke(drawScope), "a");

        Frame f = new Frame();
        f.canvas = canvas;
        f.width = canvas.getWidth();
        f.height = height;
        float density = Resources.getSystem().getDisplayMetrics().density;
        f.edge = Math.max(0f, Math.min(EDGE_DP * density, height - boundary));
        float elapsed = SystemClock.uptimeMillis() - start;
        float region = Math.max(1f, (expanded ? target : startHeight) - boundary);
        float fontScale = Resources.getSystem().getConfiguration().fontScale;
        float nominal = LINE_DP * density * Math.max(0.85f, Math.min(1.3f, fontScale));
        // Snap the band to a divisor of the collapsed height when it is close to a whole
        // number of lines, so bands stay aligned with real lines down a long post.
        float collapsedLines = boundary / nominal;
        float snapped = collapsedLines >= 2f
                ? boundary / Math.round(collapsedLines) : nominal;
        f.band = Math.abs(snapped - nominal) <= nominal * 0.15f ? snapped : nominal;
        // Start at the boundary: everything above it, including the last collapsed
        // line, is outside the mask and stays fully clear.
        f.top = boundary;
        f.bands = Math.max(1, (int) Math.ceil(region / f.band));
        f.seq = Math.min(f.bands, SEQ_BANDS);
        f.cascadeDown = expanded;
        float stagger = expanded ? STAGGER_MS : COLLAPSE_STAGGER_MS;
        f.fade = expanded ? BAND_FADE_MS : COLLAPSE_FADE_MS;
        float cap = expanded ? CASCADE_CAP_MS : COLLAPSE_CAP_MS;
        // Cap the sequence window, not the post: bands past the window share its
        // last slot, so the on-screen stagger stays full on a long post.
        f.stagger = f.seq > 1
                ? Math.min(stagger, Math.max(0f, cap - f.fade) / (f.seq - 1)) : 0f;
        float total = f.fade + f.stagger * (f.seq - 1);
        f.total = total;
        if (expanded) {
            // The cascade must also be finished when the height is, even if the spring
            // settles first: floor its clock by the height's own progress.
            float span = target - startHeight;
            float progress = span > 0f
                    ? Math.max(0f, Math.min(1f, (height - startHeight) / span)) : 1f;
            f.clock = Math.max(elapsed, progress * total);
            // While more than an edge of height is still to come, the bottom stays a soft
            // clip (bottom = 0). Over the last edge of travel the shade lifts with the
            // height, reaching solid exactly at the target (and staying solid on overshoot),
            // so the end of the animation removes nothing.
            float remaining = target - height;
            f.bottom = f.edge > 0f
                    ? Math.max(0f, Math.min(1f, 1f - remaining / f.edge)) : 1f;
        } else {
            float left = Math.max(0f, Math.min(1f,
                    (height - boundary) / Math.max(1f, startHeight - boundary)));
            f.clock = Math.max(elapsed, (1f - left) * total);
            f.bottom = 0f;
        }
        f.save = canvas.saveLayer(0, 0, f.width, height, null);
        if (collapsing) {
            float span = Math.max(1f, Math.min(SWAP_DP * density, startHeight - target));
            float t = 1f - Math.max(0f, Math.min(1f, (height - target) / span));
            // The height spring's tail is slow, so a swap keyed to height alone left
            // the boundary line solid and alone long after the cascade finished.
            // Run the swap over the cascade's last fade instead, whichever is ahead:
            // the line transforms while the topmost new line below it fades, in
            // sequence, without the mask ever shading it. The crossfade itself adds
            // the collapsed text over the old, so words both states share stay at
            // full strength throughout.
            float byClock = (f.clock - (f.total - f.fade)) / f.fade;
            t = Math.max(t, Math.max(0f, Math.min(1f, byClock)));
            f.swap = t * t * (3f - 2f * t);
            f.scope = scope;
            canvas.saveLayerAlpha(0, 0, f.width, height, Math.round((1f - f.swap) * 255f));
        }
        return f;
    }

    private static Object get(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    // Spring time grows with 1/sqrt(stiffness), and Android multiplies it by the system scale:
    // dividing by that scale keeps the same speed at 0.5x. Scale 0 (animations off) is left alone.
    static float adjust(float original, float scale, boolean on) {
        if (!on || scale <= 0f) return original;
        float k = scale / SLOWER;
        return original * k * k;
    }

    private static float systemScale() {
        try {
            return (Float) ValueAnimator.class.getMethod("getDurationScale").invoke(null);
        } catch (Throwable t) {
            return 1f;
        }
    }
}
