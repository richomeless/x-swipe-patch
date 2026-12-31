package app.template.extension.xswipe;

import android.app.Activity;
import android.app.Application;
import android.os.Bundle;
import android.view.MotionEvent;
import android.view.Window;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.CancellationException;

/**
 * Smooth scrolling, settle half: a whole timeline drag is sometimes eaten when the
 * finger goes down while the list is still settling from the previous fling. The down
 * is consumed to stop the animation and the LazyColumn never starts the new drag.
 * Normally the scrollable's own gesture detector cancels the fling on down; when a
 * parent (collapsing bar / floating nav) consumes the down first, it does not.
 *
 * So on every ACTION_DOWN, before the window dispatches it, cancel the current
 * MutatorMutex job of every large visible list that isScrollInProgress. That is
 * stopScroll semantics: the position freezes where it is, no jump, and the drag that
 * follows starts from a stopped list. Cancelling also cuts a programmatic
 * scrollToItem animation if the finger lands mid-animation, which is what touching
 * the list does natively anyway.
 *
 * Lists are registered from the LazyListState constructor (hooked in the patch) and
 * read reflectively. Field letters are identical in X 12.53.0-prod.01 and
 * 12.54.3-prod.01 (only the class name moved: lazy/o0 -> lazy/q0): e = scroll
 * position holder (b/c = first index / offset int states), f = layoutInfo state
 * (n = visible items, q = total items), j = scrollable state (a() =
 * isScrollInProgress, c = MutatorMutex -> a = AtomicReference -> Mutator -> b = Job).
 *
 * This class also owns the home-pager registry for PagerSpeed's gate, so the patch
 * does not depend on "Modern side menu" being selected: the patch hooks the home
 * tabs composable itself and registers the PagerState here.
 */
public final class SmoothScroll {
    private static volatile boolean installed;

    private static final Set<Object> lists =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static final Map<Object, Boolean> homePagers = new WeakHashMap<>();

    private SmoothScroll() {
    }

    public static void install(Application app) {
        if (installed) return;
        installed = true;
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityResumed(Activity a) { wrap(a); }
            @Override public void onActivityCreated(Activity a, Bundle b) { }
            @Override public void onActivityStarted(Activity a) { }
            @Override public void onActivityPaused(Activity a) { }
            @Override public void onActivityStopped(Activity a) { }
            @Override public void onActivitySaveInstanceState(Activity a, Bundle b) { }
            @Override public void onActivityDestroyed(Activity a) { }
        });
    }

    /** Every LazyListState ever constructed; weak keys, dead lists drop out on their own. */
    public static void registerList(Object state) {
        try {
            lists.add(state);
        } catch (Throwable ignored) {
        }
    }

    /** Called while the home timeline tabs are composed, with their PagerState. */
    public static void registerHomePager(Object state) {
        boolean first;
        synchronized (homePagers) {
            first = !homePagers.containsKey(state);
            homePagers.put(state, Boolean.TRUE);
        }
        if (first) {
            // The home SnapFlingBehavior is usually created before this registration,
            // so PagerSpeed applies its faster spec retroactively.
            try { PagerSpeed.onHomePager(state); } catch (Throwable ignored) { }
        }
    }

    /** Whether this PagerState is the home timeline pager (PagerSpeed gate). */
    public static boolean isHomePager(Object state) {
        if (state == null) return false;
        synchronized (homePagers) {
            return homePagers.containsKey(state);
        }
    }

    /** Pre-dispatch ACTION_DOWN: freeze any large visible list still settling. */
    public static void cancelSettleOnDown() {
        try {
            synchronized (lists) {
                for (Object state : lists) {
                    try {
                        int[] r = readList(state);
                        // Large and on screen only: small lists and off-screen states
                        // (other tabs, dialogs) keep their animations.
                        if (r == null || r[0] < 20 || r[1] == 0) continue;
                        Object scrollable = field(state, "j");
                        if (!boolMethod(scrollable, "a")) continue;
                        Object mutex = field(scrollable, "c");
                        Object atomic = field(mutex, "a");
                        Object mutator = atomic.getClass().getMethod("get").invoke(atomic);
                        if (mutator == null) continue;
                        Object job = field(mutator, "b");
                        for (Method m : job.getClass().getMethods()) {
                            if (m.getName().equals("cancel") && m.getParameterCount() == 1) {
                                m.invoke(job, new CancellationException("smooth scrolling"));
                                break;
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** Returns {totalItems, visibleCount} or null. */
    private static int[] readList(Object state) {
        try {
            Object infoState = field(state, "f");
            Object info = infoState.getClass().getMethod("getValue").invoke(infoState);
            int total = info.getClass().getField("q").getInt(info);
            List<?> visible = (List<?>) field(info, "n");
            return new int[]{total, visible == null ? 0 : visible.size()};
        } catch (Throwable t) {
            return null;
        }
    }

    private static Object field(Object o, String name) throws Exception {
        Field fld = o.getClass().getField(name);
        return fld.get(o);
    }

    private static boolean boolMethod(Object o, String name) {
        try {
            return Boolean.TRUE.equals(o.getClass().getMethod(name).invoke(o));
        } catch (Throwable t) {
            return false;
        }
    }

    private static void wrap(Activity activity) {
        try {
            final Window window = activity.getWindow();
            final Window.Callback original = window.getCallback();
            if (original == null) return;
            if (Proxy.isProxyClass(original.getClass())
                    && Proxy.getInvocationHandler(original) instanceof Handler) return;
            window.setCallback((Window.Callback) Proxy.newProxyInstance(
                    Window.Callback.class.getClassLoader(),
                    new Class<?>[]{Window.Callback.class},
                    new Handler(original)));
        } catch (Throwable ignored) {
        }
    }

    private static final class Handler implements InvocationHandler {
        private final Window.Callback original;

        Handler(Window.Callback original) {
            this.original = original;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            if ("dispatchTouchEvent".equals(method.getName()) && args != null && args.length == 1) {
                try {
                    if (((MotionEvent) args[0]).getActionMasked() == MotionEvent.ACTION_DOWN) {
                        cancelSettleOnDown();
                    }
                } catch (Throwable ignored) {
                }
            }
            try {
                return method.invoke(original, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        }
    }
}
