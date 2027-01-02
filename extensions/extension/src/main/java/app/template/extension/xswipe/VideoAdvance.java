package app.template.extension.xswipe;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * "Disable video advance": the video pager stays on the current video, but
 * swipe-down-to-dismiss keeps working.
 *
 * This does NOT touch the pager's userScrollEnabled. Turning that off (the
 * usual way to freeze a pager) also stops the pager dispatching nested
 * scroll, and X's dismiss gesture lives in that dispatch: the dismiss
 * connection (com.x.video.tab.t4 in 12.54.3/12.54.4, w3 in 12.53) only
 * starts a pull from the pager's overscroll leftover in onPostScroll, so a
 * held pager starves it and dismiss breaks intermittently.
 *
 * Instead the patch hooks that same connection's onPreScroll/onPreFling and
 * this class answers for it while the Extras switch is on:
 *
 *   drag up   (next video)     -> consumed here, pager never sees it
 *   drag down (previous video) -> consumed here, and fed into X's own
 *                                 dismiss offset exactly as onPostScroll
 *                                 feeds overscroll (same gate call, same
 *                                 offset state), so the pull starts at once
 *                                 instead of waiting for overscroll
 *   drag up while pulled down  -> walks the offset back to zero like X's
 *                                 onPreScroll, remainder consumed too
 *   fling, no pull engaged     -> vertical velocity consumed, so the
 *                                 pager's snap cannot advance on velocity
 *                                 alone after a drag it never received
 *   fling, pull engaged        -> left to X: its onPreFling decides
 *                                 dismiss vs. spring back as stock
 *
 * The pager itself stays scrollable, so nested-scroll dispatch, the
 * velocity tracker and the release decision all run as stock. Everything
 * X-side is reached by shape (the connection class is repackaged every
 * release) and every failure falls back to stock behaviour: PASS from
 * preScroll runs X's own onPreScroll, null from preFling runs X's own
 * onPreFling. Worst case the pager advances like stock; dismiss is never
 * made worse than stock by a reflection miss.
 */
public final class VideoAdvance {
    private VideoAdvance() { }

    /** Returned by preScroll to run X's own onPreScroll untouched. */
    private static final long PASS = Long.MIN_VALUE;

    /** NestedScrollSource for a finger drag; 2 is the side-effect (animation) source. */
    private static final int SOURCE_DRAG = 1;

    private static long readAt;
    private static boolean advanceOff = true;

    private static boolean enabled() {
        long now = System.currentTimeMillis();
        if (now - readAt >= 1000L) {
            readAt = now;
            // Default on when the settings were not registered (no Patch
            // settings patch in the build): selecting this patch means the
            // pager does not advance.
            advanceOff = SwipeSettings.value(SwipeSettings.VIDEO_ADVANCE_OFF, true);
        }
        return advanceOff;
    }

    /**
     * X's dismiss connection onPreScroll(source, available), answered by us.
     * Called from smali at the very start of that method. Returns the
     * consumed Offset (x in the high 32 bits, y in the low), or PASS to let
     * X's own body run.
     */
    public static long preScroll(Object connection, int source, long available) {
        try {
            if (source != SOURCE_DRAG || !enabled()) return PASS;
            float dy = Float.intBitsToFloat((int) available);
            if (dy == 0f) return PASS;

            Conn conn = resolve(connection);
            if (conn == null) return PASS;
            Object state = conn.state.get(connection);
            long offset = (Long) conn.getOffset.invoke(state);
            float ox = Float.intBitsToFloat((int) (offset >> 32));
            float oy = Float.intBitsToFloat((int) offset);

            if (dy > 0f) {
                // Drag down: previous video, or a dismiss pull. The gate is
                // X's own (engaged already, or pull allowed): it sets the
                // engaged flag, resets the velocity tracker and fires
                // onPullStarted, exactly as overscroll would. If the pull
                // is not allowed here, swallow the drag so the pager still
                // does not advance.
                if ((Boolean) conn.gate.invoke(connection)) {
                    conn.setOffset.invoke(state, pack(ox, oy + dy));
                }
                return pack(0f, dy);
            }

            // Drag up: next video, or walking a pull back to rest.
            if (oy > 0f) {
                if (!(Boolean) conn.gate.invoke(connection)) return PASS;
                float newOy = oy + Math.max(dy, -oy);
                conn.setOffset.invoke(state, pack(ox, newOy));
                if (newOy <= 0f) {
                    conn.engaged.setBoolean(connection, false);
                    invokeAbandoned(conn, connection);
                }
            }
            // Consume the whole drag, including any remainder past zero, so
            // the pager cannot peek at the next video mid-gesture.
            return pack(0f, dy);
        } catch (Throwable t) {
            return PASS;
        }
    }

    /**
     * X's dismiss connection onPreFling(velocity), answered by us. Returns
     * the consumed Velocity boxed as X's value class (named by the patch,
     * which read it out of X's own method), or null to let X's own body
     * run: while a pull is engaged that body is the dismiss decision and
     * must not be bypassed.
     */
    public static Object preFling(Object connection, long velocity, String velocityClass) {
        try {
            if (!enabled()) return null;
            float vy = Float.intBitsToFloat((int) velocity);
            if (vy == 0f) return null;
            Conn conn = resolve(connection);
            if (conn == null || conn.engaged.getBoolean(connection)) return null;
            Constructor<?> ctor = Class.forName(velocityClass).getDeclaredConstructor(long.class);
            ctor.setAccessible(true);
            return ctor.newInstance(pack(0f, vy));
        } catch (Throwable t) {
            return null;
        }
    }

    private static long pack(float x, float y) {
        return ((long) Float.floatToRawIntBits(x) << 32)
                | (Float.floatToRawIntBits(y) & 0xffffffffL);
    }

    private static void invokeAbandoned(Conn conn, Object connection) {
        try {
            if (conn.abandoned == null) return;
            Object callback = conn.abandoned.get(connection);
            if (callback != null) {
                callback.getClass().getMethod("invoke").invoke(callback);
            }
        } catch (Throwable ignored) {
            // The offset is already back at zero; a missed onPullAbandoned
            // must not turn into a thrown gesture.
        }
    }

    // ------------------------------------------------- shape-based lookup
    // The connection class and everything it holds are repackaged every
    // release (t4/s4/a5 in 12.54.3/12.54.4, w3/v3/e2 in 12.53), so members
    // are matched by shape, each shape unique in all three versions:
    //   engaged   the connection's only boolean field
    //   state     the only field whose type has a ()J offset getter and a
    //             (J)V offset setter (the dismiss offset state)
    //   gate      the connection's only ()Z method (pull-allowed check)
    //   abandoned the callback field whose FunctionReference name is
    //             "onPullAbandoned" (three same-typed callbacks sit side
    //             by side; the metadata name tells them apart)

    private static final class Conn {
        Field engaged;
        Field state;
        Method getOffset;
        Method setOffset;
        Method gate;
        Field abandoned;
    }

    private static Class<?> resolvedClass;
    private static Conn resolved;
    private static boolean resolveFailed;

    private static Conn resolve(Object connection) {
        Class<?> cls = connection.getClass();
        if (cls == resolvedClass) return resolveFailed ? null : resolved;
        resolvedClass = cls;
        resolved = null;
        resolveFailed = true;
        try {
            Conn conn = new Conn();
            for (Field f : cls.getDeclaredFields()) {
                if (f.getType() == boolean.class) {
                    if (conn.engaged != null) return null;
                    conn.engaged = f;
                }
                Method get = null;
                Method set = null;
                for (Method m : f.getType().getDeclaredMethods()) {
                    if (m.getReturnType() == long.class && m.getParameterTypes().length == 0) get = m;
                    if (m.getReturnType() == void.class && m.getParameterTypes().length == 1
                            && m.getParameterTypes()[0] == long.class) set = m;
                }
                if (get != null && set != null) {
                    if (conn.state != null) return null;
                    conn.state = f;
                    conn.getOffset = get;
                    conn.setOffset = set;
                }
                if (conn.abandoned == null && isNamedCallback(f, connection, "onPullAbandoned")) {
                    conn.abandoned = f;
                }
            }
            for (Method m : cls.getDeclaredMethods()) {
                if (m.getReturnType() == boolean.class && m.getParameterTypes().length == 0) {
                    if (conn.gate != null) return null;
                    conn.gate = m;
                }
            }
            if (conn.engaged == null || conn.state == null || conn.gate == null) return null;
            conn.engaged.setAccessible(true);
            conn.state.setAccessible(true);
            conn.getOffset.setAccessible(true);
            conn.setOffset.setAccessible(true);
            conn.gate.setAccessible(true);
            if (conn.abandoned != null) conn.abandoned.setAccessible(true);
            resolved = conn;
            resolveFailed = false;
            return conn;
        } catch (Throwable t) {
            return null;
        }
    }

    /** True when the field holds a Kotlin function reference with this metadata name. */
    private static boolean isNamedCallback(Field field, Object owner, String name) {
        try {
            field.setAccessible(true);
            Object value = field.get(owner);
            if (value == null) return false;
            for (Class<?> c = value.getClass(); c != null; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (f.getType() == String.class) {
                        f.setAccessible(true);
                        if (name.equals(f.get(value))) return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }
}
