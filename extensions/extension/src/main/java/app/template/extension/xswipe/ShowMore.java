package app.template.extension.xswipe;

import android.animation.ValueAnimator;

/** Values for the "Smooth show more" patch. */
public final class ShowMore {
    private static final float SLOWER = 1.5f;

    private ShowMore() { }

    /** X's own spring stiffness in, ours out. Read at each animation, so the switch acts at once. */
    public static float stiffness(float original) {
        return adjust(original, systemScale(), SwipeSettings.enabled(SwipeSettings.SHOW_MORE));
    }

    /** X only animates when its own flag is on; the switch turns it on too. */
    public static boolean animate(boolean original) {
        return original || SwipeSettings.enabled(SwipeSettings.SHOW_MORE);
    }

    /** Height in px over which the new text fades in (X uses 160). */
    public static float fade() {
        return SwipeSettings.enabled(SwipeSettings.SHOW_MORE) ? 320f : 160f;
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
