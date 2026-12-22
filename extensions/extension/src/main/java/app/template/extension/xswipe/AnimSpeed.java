package app.template.extension.xswipe;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Application;
import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.util.Log;
import android.widget.EditText;
import android.widget.Toast;

import app.morphe.extension.crimera.settings.SettingsActionHandler;

/**
 * Gives X its own animator duration scale instead of the system one.
 * Every Settings.Global.getFloat call in the app is redirected here.
 */
public final class AnimSpeed implements SettingsActionHandler {
    private static final String TAG = "XAnimSpeed";
    private static final String PREFS = "xswipe_anim_speed";
    private static final String KEY = "scale";
    private static final float SYSTEM = -1f;
    private static final float DEFAULT = 1f;

    /** The chosen scale, or SYSTEM. Read at any time, including before Application.onCreate. */
    private static float scale() {
        try {
            SharedPreferences prefs = prefs();
            return prefs == null ? DEFAULT : prefs.getFloat(KEY, DEFAULT);
        } catch (Throwable t) {
            return DEFAULT;
        }
    }

    private static SharedPreferences prefs() throws Exception {
        Context c = (Context) Class.forName("android.app.ActivityThread")
                .getMethod("currentApplication").invoke(null);
        return c == null ? null : c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static float getFloat(ContentResolver resolver, String name, float fallback) {
        if (Settings.Global.ANIMATOR_DURATION_SCALE.equals(name)) {
            float s = scale();
            if (s >= 0f) return s;
        }
        return Settings.Global.getFloat(resolver, name, fallback);
    }

    public static float getFloat(ContentResolver resolver, String name)
            throws Settings.SettingNotFoundException {
        if (Settings.Global.ANIMATOR_DURATION_SCALE.equals(name)) {
            float s = scale();
            if (s >= 0f) return s;
        }
        return Settings.Global.getFloat(resolver, name);
    }

    /** ValueAnimator gets the system scale pushed into the process, so override it again on resume. */
    public static void install(Application app) {
        applyToAnimators();
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityResumed(Activity a) {
                applyToAnimators();
                a.getWindow().getDecorView().post(AnimSpeed::applyToAnimators);
            }
            @Override public void onActivityCreated(Activity a, Bundle b) { }
            @Override public void onActivityStarted(Activity a) { }
            @Override public void onActivityPaused(Activity a) { }
            @Override public void onActivityStopped(Activity a) { }
            @Override public void onActivitySaveInstanceState(Activity a, Bundle b) { }
            @Override public void onActivityDestroyed(Activity a) { }
        });
    }

    private static void applyToAnimators() {
        float s = scale();
        if (s < 0f) return;
        try {
            ValueAnimator.class.getMethod("setDurationScale", float.class).invoke(null, s);
        } catch (Throwable t) {
            Log.e(TAG, "setDurationScale", t);
        }
    }

    /** The settings row: type any value, or go back to following the system. */
    @Override public void run(Activity activity) {
        if (activity == null) return;
        EditText input = new EditText(activity);
        input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        float current = scale();
        if (current >= 0f) input.setText(String.valueOf(current));
        input.setHint("0 = off, 0.5 = faster, 1 = normal");
        new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Animation speed (0 - 10)")
                .setView(input)
                .setPositiveButton("Save", (d, w) -> {
                    try {
                        float value = Float.parseFloat(input.getText().toString().trim().replace(',', '.'));
                        if (value >= 0f && value <= 10f) {
                            save(activity, value);
                            return;
                        }
                    } catch (NumberFormatException ignored) { }
                    Toast.makeText(activity, "Enter a number from 0 to 10", Toast.LENGTH_SHORT).show();
                })
                .setNeutralButton("Follow system", (d, w) -> save(activity, SYSTEM))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private static void save(Context c, float value) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putFloat(KEY, value).commit();
        Toast.makeText(c, "Saved. Force stop X and reopen it", Toast.LENGTH_LONG).show();
    }
}
