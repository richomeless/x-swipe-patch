package app.template.extension.xswipe;

/**
 * Gate for X's swipe-left-to-open-profile gesture in the video player.
 *
 * The patch rewrites the gesture modifier's enabled flag through gate(): while the
 * "Disable swipe to profile" switch in Extras is on (the default), the flag is forced
 * off and X installs no touch detector for the gesture; turning the switch off hands
 * X's own value back untouched. No restart needed: the switch is re-read at most once
 * a second, like the timeline switches, and the modifier is rebuilt on recomposition.
 */
public final class ProfileSwipe {
    private ProfileSwipe() { }

    private static long readAt;
    private static boolean swipeOff = true;

    /** X's enabled flag, forced off while our switch is on. Called from smali. */
    public static boolean gate(boolean enabled) {
        if (!enabled) return false;
        long now = System.currentTimeMillis();
        if (now - readAt >= 1000L) {
            readAt = now;
            // Default on when the settings were not registered (no Patch settings
            // patch in the build): selecting this patch means the swipe is off.
            swipeOff = SwipeSettings.value(SwipeSettings.PROFILE_SWIPE_OFF, true);
        }
        return !swipeOff;
    }
}
