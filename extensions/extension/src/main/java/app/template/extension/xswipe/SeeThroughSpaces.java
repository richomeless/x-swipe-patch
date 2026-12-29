package app.template.extension.xswipe;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;

/**
 * Makes the Spaces room see-through: the room's root modifier gains the same
 * Haze blur the glass chrome uses, fed by the haze state captured from that
 * chrome, so whatever is composed behind the room shows through blurred
 * instead of the room painting over it.
 *
 * <p>Compiled against Android only, so every X / Haze / Compose type is
 * reached reflectively and modifiers travel as {@link Object}. Every failure
 * returns the original modifier untouched: worst case the room looks stock.
 */
public final class SeeThroughSpaces {
    private SeeThroughSpaces() {
    }

    /** Blur radius in dp, matching the glass chrome's 32dp. */
    private static final float BLUR_RADIUS_DP = 32f;
    private static final float NOISE_FACTOR = 0f;
    /**
     * Translucent black as a packed Compose Color (sRGB ARGB in the high
     * 32 bits, verified against a const-wide/high16 0xff00 opaque black in
     * the dex): alpha 0x66 over the blurred backdrop. Must not be
     * Color.Unspecified (16), which the style setter rejects.
     */
    private static final long BACKGROUND_COLOR = 0x6600000000000000L;

    /** Haze state (dev.chrisbanes.haze.i1) last seen by the glass chrome. */
    private static volatile WeakReference<Object> hazeState;

    /** Reflective handles, resolved once against the app class loader. */
    private static volatile Handles handles;

    private static final class Handles {
        final Constructor<?> sources; // haze.i0(i1, h1)
        final Object sourceKind;      // haze.g1.a, the h1 the glass chrome uses
        final Object style;           // haze.blur.s wrapping com.x.compose.core.u0
        final Method blur;            // haze.blur.l0.c(Modifier, i0, blur.o, q0, int)

        Handles(Constructor<?> sources, Object sourceKind, Object style, Method blur) {
            this.sources = sources;
            this.sourceKind = sourceKind;
            this.style = style;
            this.blur = blur;
        }
    }

    /**
     * Called at the entry of the glass chrome modifier
     * (com.x.ui.common.glass.s.m), whose second parameter is the haze state
     * the timeline behind the chrome is recorded into.
     */
    public static void capture(Object state) {
        if (state == null) return;
        WeakReference<Object> ref = hazeState;
        if (ref == null || ref.get() != state) {
            hazeState = new WeakReference<>(state);
        }
    }

    /**
     * Called with the Spaces room's root modifier. Returns it with a Haze
     * blur element appended, or unchanged when no haze state has been
     * captured yet (glass chrome never composed) or anything goes wrong.
     */
    public static Object apply(Object modifier) {
        try {
            if (modifier == null) return null;
            WeakReference<Object> ref = hazeState;
            Object state = ref != null ? ref.get() : null;
            if (state == null) return modifier;

            Handles h = handles(state.getClass().getClassLoader());
            Object sources = h.sources.newInstance(state, h.sourceKind);
            // Mask 4 defaults the q0 (input scale) parameter to null; the
            // callee checks exactly that bit (mask & 4) before nulling it.
            Object result = h.blur.invoke(null, modifier, sources, h.style, null, 4);
            return result != null ? result : modifier;
        } catch (Throwable ignored) {
            return modifier;
        }
    }

    private static Handles handles(ClassLoader loader) throws Exception {
        Handles h = handles;
        if (h != null) return h;
        synchronized (SeeThroughSpaces.class) {
            h = handles;
            if (h != null) return h;

            Class<?> stateClass = Class.forName("dev.chrisbanes.haze.i1", false, loader);
            Class<?> kindClass = Class.forName("dev.chrisbanes.haze.h1", false, loader);
            Class<?> sourcesClass = Class.forName("dev.chrisbanes.haze.i0", false, loader);
            Constructor<?> sources = sourcesClass.getConstructor(stateClass, kindClass);

            Class<?> kindImpl = Class.forName("dev.chrisbanes.haze.g1", false, loader);
            Field kindField = kindImpl.getField("a");
            Object sourceKind = kindField.get(null);

            // Style lambda com.x.compose.core.u0(enabled, noise, radiusDp,
            // backgroundColor, tints, extra): noise feeds the style's
            // noiseFactor setter, radiusDp its blurRadius setter (both
            // verified in dev.chrisbanes.haze.blur.p).
            Class<?> function1 = Class.forName("kotlin.jvm.functions.Function1", false, loader);
            Class<?> styleLambda = Class.forName("com.x.compose.core.u0", false, loader);
            Object lambda = styleLambda
                    .getConstructor(boolean.class, float.class, float.class, long.class,
                            java.util.List.class, function1)
                    .newInstance(true, NOISE_FACTOR, BLUR_RADIUS_DP, BACKGROUND_COLOR,
                            Collections.emptyList(), null);
            Class<?> styleClass = Class.forName("dev.chrisbanes.haze.blur.s", false, loader);
            Object style = styleClass.getConstructor(function1).newInstance(lambda);

            Class<?> modifierClass = Class.forName("androidx.compose.ui.Modifier", false, loader);
            Class<?> styleInterface = Class.forName("dev.chrisbanes.haze.blur.o", false, loader);
            Class<?> scaleClass = Class.forName("dev.chrisbanes.haze.q0", false, loader);
            Class<?> blurClass = Class.forName("dev.chrisbanes.haze.blur.l0", false, loader);
            Method blur = blurClass.getMethod("c",
                    modifierClass, sourcesClass, styleInterface, scaleClass, int.class);

            h = new Handles(sources, sourceKind, style, blur);
            handles = h;
            return h;
        }
    }
}
