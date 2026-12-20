package app.template.extension.xswipe;

/**
 * Decides, at every audio-focus call, which audio behaviour is active:
 *
 *   KEEP   - "Keep audio playing": X never takes focus, other apps are left alone.
 *   DUCK   - "Duck other audio": other apps are lowered while an X video plays.
 *   NORMAL - X behaves like stock X (real focus calls).
 *
 * KEEP and DUCK contradict each other (one leaves other apps at full volume and mixes, the other
 * lowers them), so they can never be active together. The two switches in Piko settings
 * (Swipe Patches > Audio) are mutually exclusive: when both read "on", the one that was switched on
 * most recently wins and the other one is switched off (if Piko lets us write the setting; if not,
 * the winner is still honoured at runtime).
 *
 * A mode is only active when its patch is part of the build: the patches call markKeepPatched() /
 * markDuckPatched() from Application.onCreate. Without Piko's settings (no switches), the patch that
 * is present decides, and Duck wins when both patches are present.
 */
public final class AudioMode {
    private AudioMode() { }

    public static final int NORMAL = 0;
    public static final int KEEP = 1;
    public static final int DUCK = 2;

    private static volatile boolean keepPatched;
    private static volatile boolean duckPatched;

    // Raw switch values seen at the previous evaluation (null before the first one).
    private static Boolean prevKeep;
    private static Boolean prevDuck;

    /** Called from Application.onCreate by the "Keep audio playing" patch. */
    public static void markKeepPatched() { keepPatched = true; }

    /** Called from Application.onCreate by the "Duck other audio" patch. */
    public static void markDuckPatched() { duckPatched = true; }

    /** Default of the Keep switch: on only when Keep is the only audio patch in the build. */
    static boolean keepDefault() { return keepPatched && !duckPatched; }

    /** Default of the Duck switch: on unless Keep is the only audio patch in the build. */
    static boolean duckDefault() { return !keepDefault(); }

    /** The behaviour that is active right now. Never throws. */
    public static synchronized int current() {
        try {
            boolean keepDef = keepDefault();
            boolean rawKeep = SwipeSettings.value(SwipeSettings.AUDIO, keepDef);
            boolean rawDuck = SwipeSettings.value(SwipeSettings.AUDIO_DUCK, !keepDef);

            boolean keep = rawKeep;
            boolean duck = rawDuck;

            if (rawKeep && rawDuck) {
                boolean keepWins;
                if (prevKeep != null && !prevKeep) {
                    keepWins = true;                 // Keep was just switched on
                } else if (prevDuck != null && !prevDuck) {
                    keepWins = false;                // Duck was just switched on
                } else {
                    keepWins = !keepDef;             // no transition seen: the non-default one was chosen by the user
                }
                keep = keepWins;
                duck = !keepWins;
                // Make the screen agree with what runs. If Piko does not let us write, the winner
                // above is still what runs; the other switch just keeps showing "on".
                boolean wrote = keepWins
                        ? SwipeSettings.set(SwipeSettings.AUDIO_DUCK, false)
                        : SwipeSettings.set(SwipeSettings.AUDIO, false);
                if (wrote) {
                    prevKeep = keep;
                    prevDuck = duck;
                } else {
                    prevKeep = true;
                    prevDuck = true;
                }
            } else {
                prevKeep = keep;
                prevDuck = duck;
            }

            if (keep && keepPatched) return KEEP;
            if (duck && duckPatched) return DUCK;
            return NORMAL;
        } catch (Throwable t) {
            return NORMAL;
        }
    }
}
