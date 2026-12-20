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

    // ------------------------------------------------------------ instant exclusion in the settings UI

    private static volatile java.lang.ref.WeakReference<android.app.Activity> resumed;

    /** Called from Application.onCreate by the "Patch settings" patch: remembers the visible activity. */
    public static void install(android.app.Application app) {
        try {
            app.registerActivityLifecycleCallbacks(new android.app.Application.ActivityLifecycleCallbacks() {
                @Override public void onActivityResumed(android.app.Activity a) {
                    resumed = new java.lang.ref.WeakReference<>(a);
                }
                @Override public void onActivityCreated(android.app.Activity a, android.os.Bundle b) { }
                @Override public void onActivityStarted(android.app.Activity a) { }
                @Override public void onActivityPaused(android.app.Activity a) { }
                @Override public void onActivityStopped(android.app.Activity a) { }
                @Override public void onActivitySaveInstanceState(android.app.Activity a, android.os.Bundle b) { }
                @Override public void onActivityDestroyed(android.app.Activity a) { }
            });
        } catch (Throwable ignored) { }
    }

    /**
     * Called at the start of Piko's Setting.save(value) (injected by the "Patch settings" patch), i.e.
     * every time a switch is flipped in the settings screen. When one audio switch is turned on, the
     * other one is turned off right away, and its switch on the screen is updated.
     */
    public static void onSettingSave(Object setting, Object newValue) {
        try {
            if (!(newValue instanceof Boolean) || !((Boolean) newValue)) return;
            Object key = setting.getClass().getField("key").get(setting);
            String other;
            if (SwipeSettings.AUDIO.equals(key)) other = SwipeSettings.AUDIO_DUCK;
            else if (SwipeSettings.AUDIO_DUCK.equals(key)) other = SwipeSettings.AUDIO;
            else return;

            if (!SwipeSettings.value(other, false)) return;   // already off
            if (SwipeSettings.set(other, false)) refreshSwitch(other);
        } catch (Throwable ignored) { }
    }

    /** Un-ticks the switch of the given setting on the settings screen that is open now. */
    private static void refreshSwitch(final String key) {
        new android.os.Handler(android.os.Looper.getMainLooper()).post(new Runnable() {
            @Override public void run() {
                try {
                    java.lang.ref.WeakReference<android.app.Activity> ref = resumed;
                    android.app.Activity activity = ref == null ? null : ref.get();
                    if (activity == null) return;
                    untick(activity.getFragmentManager(), key);
                    if (activity instanceof android.preference.PreferenceActivity) {
                        untick(((android.preference.PreferenceActivity) activity).findPreference(key));
                    }
                } catch (Throwable ignored) { }
            }
        });
    }

    private static void untick(android.app.FragmentManager manager, String key) {
        if (manager == null) return;
        for (android.app.Fragment fragment : manager.getFragments()) {
            if (fragment == null) continue;
            if (fragment instanceof android.preference.PreferenceFragment) {
                untick(((android.preference.PreferenceFragment) fragment).findPreference(key));
            }
            untick(fragment.getChildFragmentManager(), key);
        }
    }

    private static void untick(android.preference.Preference preference) {
        if (preference instanceof android.preference.TwoStatePreference) {
            ((android.preference.TwoStatePreference) preference).setChecked(false);
        }
    }

    // ------------------------------------------------------------ the active mode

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
