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

    /**
     * Blur radius in dp. The header uses 32dp on a thin strip; the room is
     * full-screen, so 16dp (the minimized Spaces dock's radius) keeps the
     * frosted look at a quarter of the blur cost.
     */
    private static final float BLUR_RADIUS_DP = 16f;
    private static final float NOISE_FACTOR = 0f;
    /**
     * Header glass colours (com.x.compose.core.t0 / v0 in the dex): the
     * style background is the opaque theme background, and the tint over
     * the blur is that same colour at 75% alpha (t0.n: z.c(0.75f, theme.b);
     * the dock/header variants use 0.75-0.9). Packed Compose Color, sRGB
     * ARGB in the high 32 bits. Dark theme assumed, matching the header
     * look the user asked for; in light theme this stays dark.
     */
    private static final long BACKGROUND_COLOR = 0xFF00000000000000L;
    private static final long TINT_COLOR = 0xBF00000000000000L;

    /** Haze state (dev.chrisbanes.haze.i1) last seen by the glass chrome. */
    private static volatile WeakReference<Object> hazeState;

    /** Reflective handles, resolved once against the app class loader. */
    private static volatile Handles handles;

    /**
     * Cached sources + result. apply() runs on every room recomposition;
     * building a fresh haze.i0 each time makes the blur modifier element
     * unequal to the previous one, so Compose tears down and recreates the
     * blur node (and its render effect) constantly -- the main lag source.
     * Reusing one i0 per haze state keeps the element equal.
     */
    private static volatile Object cachedState;
    private static volatile Object cachedSources;
    private static volatile Object cachedInput;
    private static volatile Object cachedResult;

    private static final class Handles {
        final Constructor<?> sources; // haze.i0(i1, h1)
        final Object sourceKind;      // haze.g1.a, the h1 the glass chrome uses
        final Object style;           // haze.blur.s wrapping com.x.compose.core.u0
        final Method blur;            // haze.blur.l0.c(Modifier, i0, blur.o, q0, int)
        final Object inputScale;      // haze.o0.e, the auto/downscaled input
                                      // scale the header passes (t0.d)

        Handles(Constructor<?> sources, Object sourceKind, Object style, Method blur,
                Object inputScale) {
            this.sources = sources;
            this.sourceKind = sourceKind;
            this.style = style;
            this.blur = blur;
            this.inputScale = inputScale;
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
            android.util.Log.d("STS", "capture " + System.identityHashCode(state));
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

            if (modifier == cachedInput && state == cachedState
                    && cachedResult != null) {
                return cachedResult;
            }
            Handles h = handles(state.getClass().getClassLoader());
            android.util.Log.d("STS", "build " + System.identityHashCode(state) + " changed=" + (state != cachedState));
            Object sources = cachedSources;
            if (sources == null || state != cachedState) {
                sources = h.sources.newInstance(state, h.sourceKind);
                cachedSources = sources;
                cachedState = state;
            }
            // Same call shape X itself uses (v0.d): auto input scale
            // (downsamples the backdrop before blurring) and mask 8.
            // Passing null scale meant full-resolution full-screen blur.
            Object result = h.blur.invoke(null, modifier, sources, h.style,
                    h.inputScale, 8);
            if (result == null) return modifier;
            cachedInput = modifier;
            cachedResult = result;
            return result;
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
            Class<?> tintClass = Class.forName("dev.chrisbanes.haze.blur.m0", false, loader);
            Object tint = tintClass.getConstructor(long.class).newInstance(TINT_COLOR);
            Object lambda = styleLambda
                    .getConstructor(boolean.class, float.class, float.class, long.class,
                            java.util.List.class, function1)
                    .newInstance(true, NOISE_FACTOR, BLUR_RADIUS_DP, BACKGROUND_COLOR,
                            Collections.singletonList(tint), null);
            Class<?> styleClass = Class.forName("dev.chrisbanes.haze.blur.s", false, loader);
            Object style = styleClass.getConstructor(function1).newInstance(lambda);

            Class<?> modifierClass = Class.forName("androidx.compose.ui.Modifier", false, loader);
            Class<?> styleInterface = Class.forName("dev.chrisbanes.haze.blur.o", false, loader);
            Class<?> scaleClass = Class.forName("dev.chrisbanes.haze.q0", false, loader);
            Class<?> blurClass = Class.forName("dev.chrisbanes.haze.blur.l0", false, loader);
            Method blur = blurClass.getMethod("c",
                    modifierClass, sourcesClass, styleInterface, scaleClass, int.class);

            Object inputScale = Class.forName("dev.chrisbanes.haze.p0", false, loader).getConstructor(float.class).newInstance(0.25f);

            h = new Handles(sources, sourceKind, style, blur, inputScale);
            handles = h;
            return h;
        }
    }
}
