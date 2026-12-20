package app.template.extension.xswipe;

/**
 * Decides, at every audio-focus call of X's video lease manager, whether "Duck other audio" is active:
 *
 *   DUCK   - "Duck other audio": other apps are lowered while an X video plays.
 *   NORMAL - X behaves like stock X (real focus calls).
 *
 * "Keep audio playing" was removed (it made X laggy and error-prone), so there is a single audio switch
 * left in Piko settings (Swipe Patches > Audio) and nothing to keep mutually exclusive any more.
 *
 * DUCK is only active when its patch is part of the build: the patch calls markDuckPatched() from
 * Application.onCreate. Without Piko's settings (no switch), the patch alone decides, so Duck is on.
 */
public final class AudioMode {
    private AudioMode() { }

    public static final int NORMAL = 0;
    public static final int DUCK = 1;

    private static volatile boolean duckPatched;

    /** Called from Application.onCreate by the "Duck other audio" patch. */
    public static void markDuckPatched() { duckPatched = true; }

    /** The behaviour that is active right now. Never throws. */
    public static int current() {
        try {
            if (duckPatched && SwipeSettings.value(SwipeSettings.AUDIO_DUCK, true)) return DUCK;
            return NORMAL;
        } catch (Throwable t) {
            return NORMAL;
        }
    }
}
