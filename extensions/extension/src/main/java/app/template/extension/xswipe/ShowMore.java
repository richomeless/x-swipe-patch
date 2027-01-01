package app.template.extension.xswipe;

import android.animation.ValueAnimator;
import android.content.res.Resources;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Shader;
import android.os.SystemClock;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayDeque;

/** Values and drawing for the "Smooth show more" patch. */
public final class ShowMore {
    private static final float SLOWER = 1.5f;
    private static final float FADE_IN_MS = 350f;
    private static final float EDGE_DP = 64f;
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
        float width, height, edge, alpha, top;
        // Alpha at the very bottom of the edge gradient, as a share of alpha. Zero while the
        // bottom is a clip edge with more text under it; rises to one as the expanding height
        // reaches its target, so the shade is gone before the animation ends instead of being
        // dropped in the first frame after it.
        float bottom;
        Object scope;
        float swap = -1f;
    }

    private static final Frame NONE = new Frame();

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
        Paint paint = new Paint();
        paint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
        int solid = Math.round(f.alpha * 255f) << 24;
        float edgeTop = f.height - f.edge;
        if (edgeTop > f.top) {
            paint.setColor(solid);
            f.canvas.drawRect(0, f.top, f.width, edgeTop, paint);
        }
        if (f.edge > 0f) {
            paint.setColor(0xFF000000);
            int bottom = Math.round(f.alpha * f.bottom * 255f) << 24;
            paint.setShader(new LinearGradient(0, edgeTop, 0, f.height, solid, bottom, Shader.TileMode.CLAMP));
            f.canvas.drawRect(0, edgeTop, f.width, f.height, paint);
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
        if (height <= boundary && !collapsing) return NONE;

        Object drawScope = get(get(scope, "a"), "b");
        Method canvasGetter = drawScope.getClass().getMethod("E");
        Canvas canvas = (Canvas) get(canvasGetter.invoke(drawScope), "a");

        Frame f = new Frame();
        f.canvas = canvas;
        f.width = canvas.getWidth();
        f.height = height;
        f.top = boundary;
        float density = Resources.getSystem().getDisplayMetrics().density;
        f.edge = Math.max(0f, Math.min(EDGE_DP * density, height - boundary));
        if (expanded) {
            float t = Math.min(1f, (SystemClock.uptimeMillis() - start) / FADE_IN_MS);
            f.alpha = t * t * (3f - 2f * t);
            // The fade must also be finished when the height is, even if the spring settles
            // before FADE_IN_MS: floor it by the height's own progress to the target.
            float span = target - startHeight;
            float progress = span > 0f
                    ? Math.max(0f, Math.min(1f, (height - startHeight) / span)) : 1f;
            f.alpha = Math.max(f.alpha, progress * progress * (3f - 2f * progress));
            // While more than an edge of height is still to come, the bottom stays a soft
            // clip (bottom = 0). Over the last edge of travel the shade lifts with the
            // height, reaching solid exactly at the target (and staying solid on overshoot),
            // so the end of the animation removes nothing.
            float remaining = target - height;
            f.bottom = f.edge > 0f
                    ? Math.max(0f, Math.min(1f, 1f - remaining / f.edge)) : 1f;
        } else {
            float left = (height - boundary) / Math.max(1f, startHeight - boundary);
            f.alpha = (float) Math.sqrt(Math.max(0f, Math.min(1f, left)));
        }
        f.save = canvas.saveLayer(0, 0, f.width, height, null);
        if (collapsing) {
            float span = Math.max(1f, Math.min(SWAP_DP * density, startHeight - target));
            float t = 1f - Math.max(0f, Math.min(1f, (height - target) / span));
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
