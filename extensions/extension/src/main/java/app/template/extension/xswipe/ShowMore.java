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
            paint.setShader(new LinearGradient(0, edgeTop, 0, f.height, solid, 0, Shader.TileMode.CLAMP));
            f.canvas.drawRect(0, edgeTop, f.width, f.height, paint);
        }
        f.canvas.restoreToCount(f.save);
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
        if (height <= boundary) return NONE;

        Object drawScope = get(get(scope, "a"), "b");
        Method canvasGetter = drawScope.getClass().getMethod("E");
        Canvas canvas = (Canvas) get(canvasGetter.invoke(drawScope), "a");

        Frame f = new Frame();
        f.canvas = canvas;
        f.width = canvas.getWidth();
        f.height = height;
        f.top = boundary;
        float density = Resources.getSystem().getDisplayMetrics().density;
        f.edge = Math.min(EDGE_DP * density, height - boundary);
        if (expanded) {
            float t = Math.min(1f, (SystemClock.uptimeMillis() - start) / FADE_IN_MS);
            f.alpha = t * t * (3f - 2f * t);
        } else {
            float left = (height - boundary) / Math.max(1f, startHeight - boundary);
            f.alpha = (float) Math.sqrt(Math.max(0f, Math.min(1f, left)));
        }
        f.save = canvas.saveLayer(0, 0, f.width, height, null);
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
