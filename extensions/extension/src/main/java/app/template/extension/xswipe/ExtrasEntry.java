package app.template.extension.xswipe;

import android.app.Activity;
import android.app.Application;
import android.app.Fragment;
import android.app.FragmentManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Paint;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.preference.Preference;
import android.preference.PreferenceFragment;
import android.preference.PreferenceGroup;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Choreographer;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;

/**
 * The "Extras" row of the side drawer. It opens Piko's settings activity directly on this bundle's
 * section, and hides that section from Piko's own root list. Everything is guarded: on any surprise
 * the section simply stays where Piko draws it.
 */
public final class ExtrasEntry {
    private ExtrasEntry() { }

    private static final String TITLE = "Extras";
    private static final String EXTRA = "xs_extras";
    private static final String ACTIVITY = "app.morphe.extension.newx.settings.NewXSettingsActivity";
    private static final String SETTINGS = "app.morphe.extension.crimera.settings.";

    private static boolean installed;
    private static Object click;
    /** Set once the drawer really drew Extras; until then Piko's list keeps the section. */
    private static volatile boolean shown;

    // ---------------------------------------------------------------- drawer row (called from smali)

    public static String title() {
        return TITLE;
    }

    public static int iconId() {
        return id("xs_ic_glow");
    }

    /** True for the drawer's own Settings row. */
    public static boolean isSettingsRow(Object icon) {
        if (icon == null || iconId() == 0) return false;
        // The resource id may live in a superclass of the icon.
        for (Class<?> type = icon.getClass(); type != null; type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (field.getType() != int.class || Modifier.isStatic(field.getModifiers())) continue;
                try {
                    field.setAccessible(true);
                    String name = context().getResources().getResourceEntryName(field.getInt(icon));
                    if ("ic_vector_settings_stroke".equals(name)) {
                        shown = true;
                        install();
                        return true;
                    }
                } catch (Throwable ignored) {
                    // not a resource id
                }
            }
        }
        return false;
    }

    /** A kotlin Function0, built through a proxy so this extension needs no Kotlin stubs. */
    public static Object click() {
        if (click == null) {
            try {
                Class<?> function = Class.forName("kotlin.jvm.functions.Function0");
                click = Proxy.newProxyInstance(function.getClassLoader(), new Class<?>[]{function},
                        new InvocationHandler() {
                            @Override
                            public Object invoke(Object proxy, Method method, Object[] args) {
                                String name = method.getName();
                                if ("invoke".equals(name)) open();
                                else if ("hashCode".equals(name)) return System.identityHashCode(proxy);
                                else if ("equals".equals(name)) return proxy == args[0];
                                else if ("toString".equals(name)) return TITLE;
                                return null;
                            }
                        });
            } catch (Throwable t) {
                log(t);
            }
        }
        return click;
    }

    private static void open() {
        try {
            install();
            Context context = context();
            Intent intent = new Intent();
            intent.setClassName(context, ACTIVITY);
            intent.putExtra(EXTRA, true);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
        } catch (Throwable t) {
            log(t);
        }
    }

    // ---------------------------------------------------------------- settings screen

    static void install() {
        if (installed || Build.VERSION.SDK_INT < 26) return;
        try {
            Context app = context().getApplicationContext();
            ((Application) app).registerActivityLifecycleCallbacks(new Activities());
            installed = true;
        } catch (Throwable t) {
            log(t);
        }
    }

    private static final class Activities implements Application.ActivityLifecycleCallbacks {
        @Override
        public void onActivityCreated(final Activity activity, Bundle state) {
            if (!ACTIVITY.equals(activity.getClass().getName())) return;
            activity.getFragmentManager().registerFragmentLifecycleCallbacks(
                    new FragmentManager.FragmentLifecycleCallbacks() {
                        @Override
                        public void onFragmentStarted(FragmentManager manager, Fragment fragment) {
                            adjust(activity, manager, fragment);
                        }

                        @Override
                        public void onFragmentResumed(FragmentManager manager, Fragment fragment) {
                            footer(activity, fragment);
                            restartButton(activity, fragment);
                        }
                    }, false);
        }

        @Override public void onActivityStarted(Activity a) { }
        @Override public void onActivityResumed(Activity a) { }
        @Override public void onActivityPaused(Activity a) { }
        @Override public void onActivityStopped(Activity a) { }
        @Override public void onActivitySaveInstanceState(Activity a, Bundle b) { }
        @Override public void onActivityDestroyed(Activity a) { }
    }

    private static void adjust(final Activity activity, final FragmentManager manager, final Fragment fragment) {
        try {
            if (!(fragment instanceof PreferenceFragment)) return;
            PreferenceFragment screen = (PreferenceFragment) fragment;
            Bundle args = fragment.getArguments();
            boolean root = args == null || args.getString("group_id") == null;
            if (!root) {
                customize(activity, screen.getPreferenceScreen(), args.getString("group_id"));
            } else if (activity.getIntent().getBooleanExtra(EXTRA, false)) {
                final Fragment ours = extrasFragment(fragment.getClass());
                final int container = fragment.getId();
                activity.getWindow().getDecorView().post(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            manager.beginTransaction().replace(container, ours).commitAllowingStateLoss();
                        } catch (Throwable t) {
                            log(t);
                        }
                    }
                });
            } else if (shown) {
                remove(screen.getPreferenceScreen(), TITLE);
            }
        } catch (Throwable t) {
            log(t);
        }
    }

    private static Fragment extrasFragment(Class<?> fragmentClass) throws Exception {
        Object group = Class.forName(SETTINGS + "SettingsRegistry")
                .getMethod("getGroup", String.class).invoke(null, SwipeSettings.CATEGORY);
        Method forGroup = fragmentClass.getDeclaredMethod("forGroup",
                Class.forName(SETTINGS + "SettingsNode$Group"));
        forGroup.setAccessible(true);
        return (Fragment) forGroup.invoke(null, group);
    }

    private static final String RESTART_TAG = "xs_restart_button";
    private static final String FOOTER_TAG = "xs_footer";
    private static final String GITHUB = "https://github.com/richomeless";
    /** The settings container id of Piko's activity. */
    private static final int CONTAINER_ID = 0x00f00001;

    /** Filled in by the patch with the version of this bundle. */
    public static String version() {
        return "";
    }

    private static void customize(Activity activity, PreferenceGroup screen, String groupId) {
        if (SwipeSettings.CATEGORY.equals(groupId)) {
            appIconRow(screen);
        } else if ((SwipeSettings.CATEGORY + ".timeline").equals(groupId)) {
            if (SwipeSettings.exactTimePresent() && SwipeSettings.showMorePresent()) {
                divider(screen, "xs_divider_timeline", 250);
            }
            subSwitches(activity, screen, SwipeSettings.EXACT_TIME, "Exact post time",
                    new String[][]{
                            {SwipeSettings.PIN_TIME, "Time at the right edge"},
                            {SwipeSettings.SECOND_UNIT, "Minutes and hours"}});
        } else if ((SwipeSettings.CATEGORY + ".video").equals(groupId)) {
            // Ambient reach/blur are sub-options of Ambient mode. The
            // Disable swipe to profile row in this screen stays full-size.
            if (SwipeSettings.ambientPresent() && SwipeSettings.profileSwipePresent()) {
                divider(screen, "xs_divider_video", 350);
            }
            subSwitches(activity, screen, SwipeSettings.AMBIENT, "Ambient mode",
                    new String[][]{
                            {SwipeSettings.AMBIENT_REACH, "Ambient reach"},
                            {SwipeSettings.AMBIENT_BLUR, "Ambient blur"}});
        }
    }

    /** Piko draws icons only on its navigation rows, so the App icon action moves into one. */
    private static void appIconRow(PreferenceGroup screen) {
        for (int i = 0; i < screen.getPreferenceCount(); i++) {
            Preference old = screen.getPreference(i);
            if (!"App icon".contentEquals(String.valueOf(old.getTitle()))) continue;
            Preference row = pikoRow(screen.getContext(), "Navigation");
            if (row == null || row.getClass() == old.getClass()) return;
            row.setKey(old.getKey());
            row.setOrder(old.getOrder());
            row.setTitle(old.getTitle());
            row.setSummary(old.getSummary());
            row.setPersistent(false);
            row.setIcon(id("xs_ic_app_icon"));
            row.setOnPreferenceClickListener(old.getOnPreferenceClickListener());
            screen.removePreference(old);
            screen.addPreference(row);
            return;
        }
    }

    /**
     * Restart X as a button at the top right of our settings screens, opposite the back
     * arrow. Piko hosts these screens in its own activity and gives no toolbar to add an
     * action to, so the button is an overlay on the decor view, vertically centred on the
     * screen title. Shown on every Extras screen (root, Timeline, Video viewer, ...),
     * hidden on Piko's own screens. Best effort: any surprise leaves no button rather
     * than breaking the screen.
     */
    private static void restartButton(final Activity activity, Fragment fragment) {
        try {
            Bundle args = fragment.getArguments();
            String groupId = args == null ? null : args.getString("group_id");
            final boolean ours = groupId != null
                    && (SwipeSettings.CATEGORY.equals(groupId)
                            || groupId.startsWith(SwipeSettings.CATEGORY + "."));
            final ViewGroup decor = (ViewGroup) activity.getWindow().getDecorView();
            final CharSequence title = fragment instanceof PreferenceFragment
                    && ((PreferenceFragment) fragment).getPreferenceScreen() != null
                    ? ((PreferenceFragment) fragment).getPreferenceScreen().getTitle() : null;
            decor.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        View button = decor.findViewWithTag(RESTART_TAG);
                        if (!ours) {
                            if (button != null) button.setVisibility(View.GONE);
                            return;
                        }
                        if (button == null) {
                            button = makeRestartButton(activity);
                            decor.addView(button, new FrameLayout.LayoutParams(
                                    ViewGroup.LayoutParams.WRAP_CONTENT,
                                    ViewGroup.LayoutParams.WRAP_CONTENT,
                                    Gravity.TOP | Gravity.END));
                        }
                        button.setVisibility(View.VISIBLE);
                        placeRestartButton(activity, decor, button, title);
                    } catch (Throwable t) {
                        log(t);
                    }
                }
            });
        } catch (Throwable t) {
            log(t);
        }
    }

    private static TextView makeRestartButton(final Activity activity) {
        float density = activity.getResources().getDisplayMetrics().density;
        RestartButton button = new RestartButton(activity);
        button.setTag(RESTART_TAG);
        button.setText("Restart X");
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        button.setTypeface(button.getTypeface(), android.graphics.Typeface.BOLD);
        button.setPaddingRelative((int) (12 * density), (int) (8 * density),
                (int) (12 * density), (int) (8 * density));
        button.setClickable(true);
        button.setFocusable(true);
        // The colour cycle starts at the app theme accent (the pink of the
        // switches), not the platform accent: sampled from a real switch when
        // one is on screen, else the app's own primary/accent attributes.
        // Re-sampled on every placement, once the list (and its switches)
        // exists; see RestartButton for how the cycle is driven.
        int themed = themeAccent(activity, activity.getWindow().getDecorView());
        if (themed != 0) button.setAccent(themed, null);
        TypedValue ripple = new TypedValue();
        if (activity.getTheme().resolveAttribute(
                android.R.attr.selectableItemBackgroundBorderless, ripple, true)
                && ripple.resourceId != 0) {
            button.setBackgroundResource(ripple.resourceId);
        }
        button.setContentDescription("Restart X. Close X and open it again");
        button.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                restart(activity);
            }
        });
        return button;
    }

    /**
     * Aligns the button's centre with the header title's centre, inset from the end edge.
     * The decor view is padded by the status bar, and layout margins live inside that
     * padding, while window locations include it: without subtracting the padding the
     * button landed a status bar too low, over the first row's switch.
     */
    private static void placeRestartButton(Activity activity, ViewGroup decor,
                                           View button, CharSequence title) {
        float density = activity.getResources().getDisplayMetrics().density;
        int top = (int) (8 * density);
        TextView header = title == null ? null : findTitle(decor, title.toString());
        if (header != null && header.getHeight() > 0) {
            int[] at = new int[2];
            header.getLocationInWindow(at);
            int[] decorAt = new int[2];
            decor.getLocationInWindow(decorAt);
            button.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            top = at[1] - decorAt[1] - decor.getPaddingTop()
                    + (header.getHeight() - button.getMeasuredHeight()) / 2;
        }
        if (button instanceof RestartButton) {
            final RestartButton text = (RestartButton) button;
            // The header title is drawn in the theme's foreground colour, so
            // its lightness says whether the screen behind the button is dark
            // (black/dim) or light, which the cycle needs to stay readable.
            final Boolean darkBackground = header == null ? null
                    : RestartButton.luminance(header.getCurrentTextColor()) > 0.5;
            int themed = themeAccent(activity, decor);
            if (themed != 0) {
                text.setAccent(themed, darkBackground);
            } else if (darkBackground != null) {
                text.setDarkBackground(darkBackground);
            }
            // The preference rows (and their switches) may not be bound yet when
            // this runs, leaving only the grey attr fallback. Re-sample once the
            // list has had a chance to draw its switches.
            decor.postDelayed(new Runnable() {
                @Override
                public void run() {
                    try {
                        int late = switchAccent(decor);
                        if (late != 0) text.setAccent(late, darkBackground);
                    } catch (Throwable ignored) { }
                }
            }, 250);
        }
        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) button.getLayoutParams();
        params.gravity = Gravity.TOP | Gravity.END;
        params.topMargin = Math.max(0, top);
        params.setMarginEnd((int) (8 * density));
        button.setLayoutParams(params);
    }

    /**
     * The Restart X button, its text colour cycling smoothly through the hues.
     * One full turn takes eight seconds (45 degrees a second): clearly moving,
     * never flashing. It starts at the theme accent's hue, so the first colour
     * is the one the button always had, and takes its saturation from that
     * accent, clamped so a grey fallback still cycles in colour and a neon
     * accent does not shout. Brightness is not the accent's: at a fixed HSV
     * value yellow glares on a light screen and blue sinks into a black one,
     * so each hue's value is scaled towards a target luminance for the screen
     * behind it (bright on dark, deep on light), keeping the bold text
     * readable all the way round.
     *
     * Driven by Choreographer frame timestamps and its own clock, never by a
     * ValueAnimator: an animator's duration is scaled by the device animator
     * duration scale, so on a phone set faster than default the cycle would
     * race. The one scale value honoured is zero (animations off), which
     * leaves the button in its starting colour.
     *
     * Nothing here is static. The frame callback is an instance field, posted
     * only while the button is attached and shown, and removed on detach,
     * hide and window hide, so it never outlives the screen or holds the
     * activity. Stopping keeps the current hue; showing again resumes from it.
     */
    private static final class RestartButton extends TextView {
        private static final long PERIOD_NANOS = 8_000_000_000L;

        private float saturation = 0.70f;
        private boolean darkBackground = true;
        private boolean hasAccent;
        /** Current (or paused) hue, degrees. Starts near the switch pink. */
        private float hue = 330f;
        private float startHue = hue;
        private long startNanos;
        private boolean attached;
        private boolean running;

        private final Choreographer.FrameCallback frame =
                new Choreographer.FrameCallback() {
                    @Override
                    public void doFrame(long frameTimeNanos) {
                        if (!running) return;
                        if (!isShown() || getWindowVisibility() != VISIBLE) {
                            stopCycle();
                            return;
                        }
                        if (startNanos == 0) startNanos = frameTimeNanos;
                        long elapsed = frameTimeNanos - startNanos;
                        hue = (startHue + 360f * ((elapsed % PERIOD_NANOS)
                                / (float) PERIOD_NANOS)) % 360f;
                        if (hue < 0) hue += 360f;
                        applyColour();
                        Choreographer.getInstance().postFrameCallback(this);
                    }
                };

        RestartButton(Context context) {
            super(context);
        }

        /**
         * Feeds the sampled theme accent in. The first sample (and a truer one
         * arriving within the first second, the late switch sample replacing a
         * grey fallback) sets the hue; later samples only refresh saturation
         * and background, so re-placing the button never makes the colour jump.
         */
        void setAccent(int accent, Boolean dark) {
            float[] hsv = new float[3];
            Color.colorToHSV(accent, hsv);
            saturation = clamp(hsv[1], 0.55f, 0.85f);
            if (dark != null) darkBackground = dark;
            if (!hasAccent) {
                hue = hsv[0];
                startHue = hue;
            } else if (running && startNanos != 0
                    && System.nanoTime() - startNanos < 1_000_000_000L) {
                long elapsed = System.nanoTime() - startNanos;
                startHue = hsv[0] - 360f * (elapsed / (float) PERIOD_NANOS);
                hue = hsv[0];
            }
            hasAccent = true;
            applyColour();
        }

        void setDarkBackground(boolean dark) {
            darkBackground = dark;
            applyColour();
        }

        private void applyColour() {
            float value = darkBackground ? 0.95f : 0.72f;
            float[] hsv = {hue, saturation, value};
            int colour = Color.HSVToColor(hsv);
            double lum = luminance(colour);
            double target = darkBackground ? 0.30 : 0.12;
            if (lum > 0.001) {
                // Scaling HSV value scales RGB linearly and luminance by
                // roughly its 2.2 power, so one step lands near the target.
                hsv[2] = clamp((float) (value * Math.pow(target / lum, 1.0 / 2.2)),
                        0.35f, 1f);
                colour = Color.HSVToColor(hsv);
                // Blue at full value is still dark on a black screen; easing
                // its saturation towards periwinkle is the only way up.
                while (darkBackground && luminance(colour) < target && hsv[1] > 0.35f) {
                    hsv[1] -= 0.1f;
                    colour = Color.HSVToColor(hsv);
                }
            }
            setTextColor(colour);
        }

        /** Relative luminance, 0 (black) to 1 (white). */
        static double luminance(int colour) {
            return 0.2126 * linear(Color.red(colour))
                    + 0.7152 * linear(Color.green(colour))
                    + 0.0722 * linear(Color.blue(colour));
        }

        private static double linear(int channel) {
            double c = channel / 255.0;
            return c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
        }

        private static float clamp(float value, float low, float high) {
            return Math.max(low, Math.min(high, value));
        }

        private void startCycle() {
            if (running || !attached || getVisibility() != VISIBLE
                    || getWindowVisibility() != VISIBLE) {
                return;
            }
            if (animationsOff()) {
                applyColour();
                return;
            }
            running = true;
            startHue = hue;
            startNanos = 0;
            Choreographer.getInstance().postFrameCallback(frame);
        }

        private void stopCycle() {
            if (!running) return;
            running = false;
            Choreographer.getInstance().removeFrameCallback(frame);
        }

        private boolean animationsOff() {
            try {
                return Settings.Global.getFloat(getContext().getContentResolver(),
                        Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f;
            } catch (Throwable ignored) {
                return false;
            }
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            attached = true;
            startCycle();
        }

        @Override
        protected void onDetachedFromWindow() {
            stopCycle();
            attached = false;
            super.onDetachedFromWindow();
        }

        @Override
        public void setVisibility(int visibility) {
            super.setVisibility(visibility);
            if (visibility == VISIBLE) {
                startCycle();
            } else {
                stopCycle();
            }
        }

        @Override
        protected void onVisibilityChanged(View changedView, int visibility) {
            super.onVisibilityChanged(changedView, visibility);
            if (visibility == VISIBLE) {
                startCycle();
            } else {
                stopCycle();
            }
        }

        @Override
        protected void onWindowVisibilityChanged(int visibility) {
            super.onWindowVisibilityChanged(visibility);
            if (visibility == VISIBLE) {
                startCycle();
            } else {
                stopCycle();
            }
        }
    }

    /**
     * The header title view with exactly this text: the topmost visible match outside
     * the preference list, so a row carrying the same words can never pull the button
     * down onto the list.
     */
    private static TextView findTitle(View view, String title) {
        TextView[] best = new TextView[1];
        int[] bestTop = {Integer.MAX_VALUE};
        findTitle(view, title, best, bestTop);
        return best[0];
    }

    private static void findTitle(View view, String title, TextView[] best, int[] bestTop) {
        if (view.getVisibility() != View.VISIBLE) return;
        if (view instanceof TextView
                && title.contentEquals(String.valueOf(((TextView) view).getText()))) {
            int[] at = new int[2];
            view.getLocationInWindow(at);
            if (at[1] < bestTop[0]) {
                bestTop[0] = at[1];
                best[0] = (TextView) view;
            }
        }
        if (view instanceof ViewGroup && !(view instanceof AbsListView)
                && !view.getClass().getName().contains("RecyclerView")) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = group.getChildAt(i);
                if (RESTART_TAG.equals(child.getTag())) continue;
                findTitle(child, title, best, bestTop);
            }
        }
    }

    /**
     * The app theme's accent colour, as the switches draw it. First choice is the
     * checked tint of a real switch on screen (that pink follows the whole app theme,
     * including Piko's), then the app package's own primary/accent attributes by name,
     * then the platform accent. 0 when nothing resolves.
     */
    /** Checked track tint of a real switch on screen, or 0 when none is bound yet. */
    private static int switchAccent(View root) {
        View switchView = findSwitch(root);
        if (switchView == null) return 0;
        for (String getter : new String[]{"getTrackTintList", "getThumbTintList"}) {
            try {
                Object tint = switchView.getClass().getMethod(getter).invoke(switchView);
                if (tint instanceof android.content.res.ColorStateList) {
                    // Enabled must be in the state set: checked alone matches no
                    // spec in Material's tint lists and falls back to the grey
                    // default/disabled colour (the grey button on device).
                    int color = ((android.content.res.ColorStateList) tint)
                            .getColorForState(new int[]{
                                    android.R.attr.state_enabled,
                                    android.R.attr.state_checked}, 0);
                    if (color != 0) return color;
                }
            } catch (Throwable ignored) { }
        }
        return 0;
    }

    private static int themeAccent(Activity activity, View root) {
        try {
            int fromSwitch = switchAccent(root);
            if (fromSwitch != 0) return fromSwitch;
            // colorControlActivated is what AppCompat switches actually draw
            // with; in X it chains to colorPrimary/colorAccent, and Piko's
            // theme overlay re-points it at the user's accent. Resolve it in
            // the switch row's own context first (that is where the overlay
            // lives), then the activity theme. Plain colorPrimary in the
            // activity theme resolved grey on device.
            View switchView = findSwitch(root);
            android.content.Context[] contexts = switchView != null
                    ? new android.content.Context[]{switchView.getContext(), activity}
                    : new android.content.Context[]{activity};
            String pkg = activity.getPackageName();
            for (android.content.Context context : contexts) {
                for (String name : new String[]{"colorControlActivated", "colorPrimary",
                        "colorAccent", "colorSecondary", "accentColor"}) {
                    int attr = context.getResources().getIdentifier(name, "attr", pkg);
                    if (attr == 0) continue;
                    TypedValue value = new TypedValue();
                    if (context.getTheme().resolveAttribute(attr, value, true)
                            && value.type >= TypedValue.TYPE_FIRST_COLOR_INT
                            && value.type <= TypedValue.TYPE_LAST_COLOR_INT
                            && value.data != 0) {
                        return value.data;
                    }
                }
            }
            TypedValue accent = new TypedValue();
            if (activity.getTheme().resolveAttribute(android.R.attr.colorAccent, accent, true)
                    && accent.type >= TypedValue.TYPE_FIRST_COLOR_INT
                    && accent.type <= TypedValue.TYPE_LAST_COLOR_INT) {
                return accent.data;
            }
        } catch (Throwable t) {
            log(t);
        }
        return 0;
    }

    private static View findSwitch(View view) {
        if (view.getVisibility() == View.VISIBLE
                && view.getClass().getName().contains("Switch")) {
            return view;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findSwitch(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    /**
     * Sub-switches sit under their master switch (Exact post time, Ambient mode): indented,
     * slightly smaller, and greyed out and non-tappable while the master is off (their own
     * states are kept and come back with it). Best effort: any surprise leaves the rows as
     * Piko drew them; the timeline master still gates its features in VideoExactTime.
     */
    private static void subSwitches(final Activity activity, PreferenceGroup screen,
                                    String masterKey, String masterTitle, String[][] subs) {
        try {
            Preference master = findRow(screen, masterKey, masterTitle);
            if (master == null || master.getKey() == null) return;
            final java.util.Set<String> subTitles = new java.util.HashSet<>();
            for (String[] sub : subs) {
                subTitles.add(sub[1]);
                Preference row = findRow(screen, sub[0], sub[1]);
                if (row != null) row.setDependency(master.getKey());
            }
            // One listener per activity, on the decor view, re-finding the list on
            // every layout. The old code captured the list once at fragment-started
            // (when the previous screen's list can still be the one findViewById
            // returns, or none exists yet) and stacked a new listener with its own
            // title set on every visit, so an older screen's listener kept resetting
            // the current screen's rows. Here the title set is simply replaced.
            boolean first = SUB_TITLES.put(activity, subTitles) == null
                    && !INDENT_INSTALLED.containsKey(activity);
            INDENT_INSTALLED.put(activity, Boolean.TRUE);
            final View decor = activity.getWindow().getDecorView();
            if (first) {
                decor.getViewTreeObserver().addOnGlobalLayoutListener(
                        new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
                            @Override public void onGlobalLayout() {
                                indentCurrent(activity);
                            }
                        });
            }
            decor.post(new Runnable() {
                @Override public void run() { indentCurrent(activity); }
            });
        } catch (Throwable t) {
            log(t);
        }
    }

    private static final java.util.Map<Activity, java.util.Set<String>> SUB_TITLES =
            java.util.Collections.synchronizedMap(
                    new java.util.WeakHashMap<Activity, java.util.Set<String>>());
    private static final java.util.Map<Activity, Boolean> INDENT_INSTALLED =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<Activity, Boolean>());

    private static void indentCurrent(Activity activity) {
        try {
            java.util.Set<String> subTitles = SUB_TITLES.get(activity);
            if (subTitles == null || subTitles.isEmpty()) return;
            ViewGroup list = findList(activity);
            if (list != null) indentSubRows(list, subTitles);
        } catch (Throwable t) {
            log(t);
        }
    }

    private static Preference findRow(PreferenceGroup screen, String key, String title) {
        Preference row = screen.findPreference(key);
        if (row != null) return row;
        for (int i = 0; i < screen.getPreferenceCount(); i++) {
            Preference candidate = screen.getPreference(i);
            if (title.contentEquals(String.valueOf(candidate.getTitle()))) return candidate;
        }
        return null;
    }

    private static final java.util.Map<View, Integer> TEXTS_BASE_PADDING =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<View, Integer>());
    private static final java.util.Map<TextView, Float> BASE_TEXT_SIZE =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<TextView, Float>());
    private static final java.util.Set<View> MODIFIED_TEXTS =
            java.util.Collections.synchronizedSet(
                    java.util.Collections.newSetFromMap(new java.util.WeakHashMap<View, Boolean>()));
    private static final java.util.Set<View> MODIFIED_CONTROLS =
            java.util.Collections.synchronizedSet(
                    java.util.Collections.newSetFromMap(new java.util.WeakHashMap<View, Boolean>()));

    /** The preference list: framework ListView or AndroidX RecyclerView, whichever hosts it. */
    private static ViewGroup findList(Activity activity) {
        View list = activity.findViewById(android.R.id.list);
        if (list instanceof ViewGroup) return (ViewGroup) list;
        int recycler = activity.getResources().getIdentifier(
                "recycler_view", "id", activity.getPackageName());
        if (recycler != 0) {
            list = activity.findViewById(recycler);
            if (list instanceof ViewGroup) return (ViewGroup) list;
        }
        return findListIn(activity.getWindow().getDecorView());
    }

    private static ViewGroup findListIn(View view) {
        if (view instanceof AbsListView
                || view.getClass().getName().contains("RecyclerView")) {
            return (ViewGroup) view;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                ViewGroup found = findListIn(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    /**
     * Indents the sub-switch rows 48dp from the start edge and shrinks their titles a
     * little, so they clearly read as belonging to the master above. The shift goes on
     * the title/summary container's start padding, so the text reflows instead of
     * sliding under the switch. Idempotent per row view; writes only on change, and
     * only ever restores views this code itself modified (rows are recycled).
     *
     * Rows are matched by their title TEXT, never by view id: Piko's rows are built
     * in code (PikoPreferenceStyle), so their title view carries no
     * android.R.id.title. The previous version looked the title up by that id,
     * found nothing in every row, and skipped the indent, the shrink and the inset
     * alike -- which is why none of them ever showed on device, however the numbers
     * were tuned. Every other lookup in this file (header title, switch, footer)
     * already matches by text, class or type for the same reason.
     */
    private static void indentSubRows(ViewGroup list, java.util.Set<String> subTitles) {
        try {
            float density = list.getResources().getDisplayMetrics().density;
            int indent = (int) (48 * density);
            for (int i = 0; i < list.getChildCount(); i++) {
                View row = list.getChildAt(i);
                TextView title = findText(row, subTitles);
                boolean sub = title != null;
                if (!sub) {
                    // Only needed to restore a recycled row; firstText may land on a
                    // value text, but the MODIFIED checks below keep that harmless.
                    title = firstText(row);
                    if (title == null) continue;
                }
                View texts = title.getParent() instanceof View
                        ? (View) title.getParent() : title;
                if (sub || MODIFIED_TEXTS.contains(texts)) {
                    Integer known = TEXTS_BASE_PADDING.get(texts);
                    int base = known != null ? known : texts.getPaddingStart();
                    if (known == null) TEXTS_BASE_PADDING.put(texts, base);
                    int start = base + (sub ? indent : 0);
                    if (texts.getPaddingStart() != start) {
                        texts.setPaddingRelative(start, texts.getPaddingTop(),
                                texts.getPaddingEnd(), texts.getPaddingBottom());
                    }
                    if (sub) MODIFIED_TEXTS.add(texts);
                }
                shrinkText(title, sub);
                // The control itself reads as subordinate too: switch widgets (and, on
                // value rows like Ambient reach/blur, the value text and three-dot menu)
                // shrink to 85% and inset 16dp from the end edge, away from the master
                // switch flush at the edge. Restored when a row view is recycled.
                shrinkControl(row, title, sub, density);
            }
        } catch (Throwable t) {
            log(t);
        }
    }

    /** A descendant TextView whose text is exactly one of {@code texts}, or null. */
    private static TextView findText(View view, java.util.Set<String> texts) {
        if (view instanceof TextView
                && !view.getClass().getName().contains("Switch")) {
            CharSequence text = ((TextView) view).getText();
            if (text != null && texts.contains(text.toString())) return (TextView) view;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView found = findText(group.getChildAt(i), texts);
                if (found != null) return found;
            }
        }
        return null;
    }

    /** The first descendant TextView with text (never a switch, which is a TextView). */
    private static TextView firstText(View view) {
        if (view instanceof TextView
                && !view.getClass().getName().contains("Switch")) {
            CharSequence text = ((TextView) view).getText();
            if (text != null && text.length() > 0) return (TextView) view;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView found = firstText(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    /** Sub-row text at 92% of its own size; restored exactly on recycle. */
    private static void shrinkText(TextView text, boolean sub) {
        Float known = BASE_TEXT_SIZE.get(text);
        if (known == null && !sub) return;
        float base = known != null ? known : text.getTextSize();
        if (known == null) BASE_TEXT_SIZE.put(text, base);
        float target = sub ? base * 0.92f : base;
        if (Math.abs(text.getTextSize() - target) > 0.01f) {
            text.setTextSize(TypedValue.COMPLEX_UNIT_PX, target);
        }
    }

    private static void shrinkControl(View row, TextView title, boolean sub, float density) {
        float scale = sub ? 0.85f : 1f;
        int inset = sub ? (int) (16 * density) : 0;
        java.util.List<View> controls = new java.util.ArrayList<>();
        collectControls(row, row, title, density, controls);
        for (View control : controls) {
            if (!sub && !MODIFIED_CONTROLS.contains(control)) {
                if (control instanceof TextView) shrinkText((TextView) control, false);
                continue;
            }
            if (sub) MODIFIED_CONTROLS.add(control);
            boolean rtl = control.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
            if (sub && control.getWidth() > 0) {
                // Pivot on the end edge, so shrinking pulls the control away from
                // that edge instead of centring the gap on both sides.
                control.setPivotX(rtl ? 0 : control.getWidth());
                control.setPivotY(control.getHeight() / 2f);
            }
            if (control.getScaleX() != scale) {
                control.setScaleX(scale);
                control.setScaleY(scale);
            }
            // Inset by translation, not marginEnd: a margin is only honoured by
            // some parent layouts (and was recorded in the same map as row/texts
            // padding, so a recycled control could inherit another view's base),
            // while translation moves the drawn control in every layout.
            float shift = rtl ? inset : -inset;
            if (control.getTranslationX() != shift) control.setTranslationX(shift);
            if (control instanceof TextView) shrinkText((TextView) control, sub);
        }
    }

    /**
     * Switch widgets, three-dot menus, and value texts in a row. Title and summary
     * are excluded by identity and by start alignment with the title, not by view
     * id (Piko's programmatic rows have no android.R.id.title/summary, so the old
     * id check excluded nothing and would have shrunk the title itself).
     */
    private static void collectControls(View row, View view, TextView title,
                                        float density, java.util.List<View> out) {
        if (view == title) return;
        String name = view.getClass().getName();
        if (name.contains("Switch")) {
            out.add(view);
            return;
        }
        if (view instanceof android.widget.ImageView) {
            // Only an end-half image is the three-dot menu, never a start icon.
            // Positions are window-relative: getLeft() alone is parent-relative
            // and reads small for a menu nested in an end container.
            if (row.getWidth() > 0 && view.getWidth() > 0) {
                int[] rowAt = new int[2];
                int[] at = new int[2];
                row.getLocationInWindow(rowAt);
                view.getLocationInWindow(at);
                int centre = at[0] - rowAt[0] + view.getWidth() / 2;
                boolean rtl = row.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
                if (rtl ? centre < row.getWidth() / 2 : centre > row.getWidth() / 2) {
                    out.add(view);
                }
            }
            return;
        }
        if (view instanceof TextView) {
            CharSequence text = ((TextView) view).getText();
            if (text != null && text.length() > 0 && !isSummary(view, title, density)) {
                out.add(view);
            }
            return;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectControls(row, group.getChildAt(i), title, density, out);
            }
        }
    }

    /**
     * The summary sits under the title at the same start edge. A value text beside
     * the title (flat row layouts put title, summary and value in one parent) is
     * neither, so it still shrinks. Before first layout there are no positions;
     * same-parent then counts as summary, the safe direction, and the next layout
     * re-collects with real positions.
     */
    private static boolean isSummary(View view, TextView title, float density) {
        if (view.getWidth() == 0 || title.getWidth() == 0) {
            return view.getParent() != null && view.getParent() == title.getParent();
        }
        int[] at = new int[2];
        int[] titleAt = new int[2];
        view.getLocationInWindow(at);
        title.getLocationInWindow(titleAt);
        boolean rtl = view.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
        int edge = rtl ? at[0] + view.getWidth() : at[0];
        int titleEdge = rtl ? titleAt[0] + title.getWidth() : titleAt[0];
        return Math.abs(edge - titleEdge) < 4 * density
                && at[1] >= titleAt[1] + title.getHeight() / 2;
    }

    /**
     * A thin line between patch groups: under the Exact post time options in Timeline
     * (before Smooth show more) and under the Ambient options in Video viewer (before
     * Disable swipe to profile), so each patch's options read as one group.
     */
    private static void divider(PreferenceGroup screen, String key, int order) {
        try {
            if (screen.findPreference(key) != null) return;
            Preference row = new DividerPreference(screen.getContext());
            row.setKey(key);
            row.setOrder(order);
            row.setPersistent(false);
            row.setSelectable(false);
            screen.addPreference(row);
        } catch (Throwable t) {
            log(t);
        }
    }

    /** One hairline, inset like X's own settings separators, in faint primary-text colour. */
    private static final class DividerPreference extends Preference {
        DividerPreference(Context context) {
            super(context);
        }

        @Override
        public View getView(View convertView, ViewGroup parent) {
            Context context = getContext();
            float density = context.getResources().getDisplayMetrics().density;
            LinearLayout box = convertView instanceof LinearLayout
                    ? (LinearLayout) convertView : new LinearLayout(context);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPaddingRelative((int) (16 * density), (int) (8 * density),
                    (int) (16 * density), (int) (8 * density));
            View line = box.getChildCount() > 0 ? box.getChildAt(0) : new View(context);
            // The theme listDivider resolves to a near-black (or a drawable, leaving the
            // old black fallback) on X's black theme, so the line was invisible. Derive
            // it from the primary text colour at low alpha instead: subtle on any theme.
            int color = 0x33FFFFFF;
            TypedValue value = new TypedValue();
            if (context.getTheme().resolveAttribute(
                    android.R.attr.textColorPrimary, value, true)
                    && value.type >= TypedValue.TYPE_FIRST_COLOR_INT
                    && value.type <= TypedValue.TYPE_LAST_COLOR_INT) {
                color = (value.data & 0x00FFFFFF) | 0x33000000;
            }
            line.setBackgroundColor(color);
            LinearLayout.LayoutParams lineParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    Math.max(1, Math.round(density)));
            if (line.getParent() == null) {
                box.addView(line, lineParams);
            } else {
                line.setLayoutParams(lineParams);
            }
            return box;
        }
    }

    private static Preference pikoRow(Context context, String kind) {
        try {
            java.lang.reflect.Constructor<?> constructor = Class
                    .forName(SETTINGS + "PikoPreferenceStyle$" + kind)
                    .getDeclaredConstructor(Context.class);
            constructor.setAccessible(true);
            return (Preference) constructor.newInstance(context);
        } catch (Throwable t) {
            log(t);
            return null;
        }
    }

    private static void restart(Activity activity) {
        try {
            String name = activity.getPackageName();
            Intent launch = activity.getPackageManager().getLaunchIntentForPackage(name);
            Intent intent = Intent.makeRestartActivityTask(launch.getComponent());
            intent.setPackage(name);
            activity.startActivity(intent);
            Runtime.getRuntime().exit(0);
        } catch (Throwable t) {
            log(t);
        }
    }

    /** Version and author under the Extras screen, styled after Piko's own version line. */
    private static void footer(final Activity activity, Fragment fragment) {
        try {
            View container = activity.findViewById(CONTAINER_ID);
            if (container == null) return;
            ViewGroup root = (ViewGroup) container.getParent();
            Bundle args = fragment.getArguments();
            boolean visible = args != null && SwipeSettings.CATEGORY.equals(args.getString("group_id"));
            View footer = root.findViewWithTag(FOOTER_TAG);
            if (footer == null) {
                if (!visible) return;
                TextView piko = null;
                for (int i = 0; i < root.getChildCount(); i++) {
                    if (root.getChildAt(i) instanceof TextView) piko = (TextView) root.getChildAt(i);
                }
                LinearLayout lines = new LinearLayout(activity);
                lines.setOrientation(LinearLayout.VERTICAL);
                lines.setGravity(Gravity.CENTER_HORIZONTAL);
                lines.setTag(FOOTER_TAG);

                String version = version();
                lines.addView(line(activity, piko,
                        version.isEmpty() ? "X Swipe Patches" : "X Swipe Patches " + version, 12, 4));

                TextView author = line(activity, piko, "richomeless", 4, 24);
                author.setPaintFlags(author.getPaintFlags() | Paint.UNDERLINE_TEXT_FLAG);
                author.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View view) {
                        try {
                            activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(GITHUB)));
                        } catch (Throwable t) {
                            log(t);
                        }
                    }
                });
                lines.addView(author, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                root.addView(lines, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                footer = lines;
            }
            footer.setVisibility(visible ? View.VISIBLE : View.GONE);
        } catch (Throwable t) {
            log(t);
        }
    }

    private static TextView line(Context context, TextView like, String text, int top, int bottom) {
        float density = context.getResources().getDisplayMetrics().density;
        TextView view = new TextView(context);
        view.setText(text);
        view.setGravity(Gravity.CENTER);
        view.setPadding((int) (24 * density), (int) (top * density), (int) (24 * density), (int) (bottom * density));
        if (like != null) {
            view.setTextColor(like.getTextColors());
            view.setTypeface(like.getTypeface());
            view.setTextSize(TypedValue.COMPLEX_UNIT_PX, like.getTextSize());
        }
        return view;
    }

    private static void remove(PreferenceGroup group, String title) {
        for (int i = group.getPreferenceCount() - 1; i >= 0; i--) {
            Preference preference = group.getPreference(i);
            if (title.equals(String.valueOf(preference.getTitle()))) group.removePreference(preference);
            else if (preference instanceof PreferenceGroup) remove((PreferenceGroup) preference, title);
        }
    }

    // ---------------------------------------------------------------- shared

    private static Context context() throws Exception {
        return (Context) Class.forName("app.morphe.extension.shared.Utils").getMethod("getContext").invoke(null);
    }

    private static int id(String drawable) {
        try {
            Context context = context();
            return context.getResources().getIdentifier(drawable, "drawable", context.getPackageName());
        } catch (Throwable t) {
            return 0;
        }
    }

    private static void log(Throwable t) {
        android.util.Log.d("XSwipe", "extras: " + t);
    }
}
