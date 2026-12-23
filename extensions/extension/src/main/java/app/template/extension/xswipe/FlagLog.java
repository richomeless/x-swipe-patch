package app.template.extension.xswipe;

import android.util.Log;

import java.util.ArrayDeque;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Temporary diagnostic: logs each boolean feature switch X reads, once per key and value. */
public final class FlagLog {
    private static final Set<String> SEEN = ConcurrentHashMap.newKeySet();
    private static final ThreadLocal<ArrayDeque<String>> KEYS = new ThreadLocal<ArrayDeque<String>>() {
        @Override protected ArrayDeque<String> initialValue() {
            return new ArrayDeque<>();
        }
    };

    private FlagLog() {
    }

    public static void key(String key) {
        KEYS.get().push(String.valueOf(key));
    }

    public static void value(boolean value) {
        String key = KEYS.get().poll();
        if (key == null) return;
        String line = key + "=" + value;
        if (SEEN.add(line)) Log.i("XFlags", line);
    }
}
