package app.template.extension.xswipe;

import android.app.Activity;
import android.app.Application;
import android.app.Fragment;
import android.app.FragmentManager;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.preference.Preference;
import android.preference.PreferenceFragment;
import android.preference.PreferenceGroup;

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
                decorate(screen.getPreferenceScreen());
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

    /** The App icon row is an action, which Piko registers without an icon. */
    private static void decorate(PreferenceGroup group) {
        for (int i = 0; i < group.getPreferenceCount(); i++) {
            Preference preference = group.getPreference(i);
            if ("App icon".contentEquals(String.valueOf(preference.getTitle()))) {
                preference.setIcon(id("xs_ic_app_icon"));
            }
            if (preference instanceof PreferenceGroup) decorate((PreferenceGroup) preference);
        }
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
