package app.template.extension.xswipe;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.provider.MediaStore;
import android.util.Log;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Diagnostic: writes Spaces chat events with their arrival time to Downloads. */
public final class SpaceLog {
    private static final String TAG = "XSpaceLog";
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static final LinkedHashSet<String> SEEN = new LinkedHashSet<>();
    private static Uri file;
    private static int lines;

    public static void message(Object message) {
        final long now = System.currentTimeMillis();
        Log.i(TAG, "hit " + message.getClass().getSimpleName());
        IO.execute(() -> write(now, message));
    }

    private static void write(long now, Object message) {
        try {
            if (lines >= 20000) return;
            String text = String.valueOf(message)
                    .replaceAll("(?i)(token|cookie|secret|signature)([\"']?\\s*[=:]\\s*)[^,}\\s]+", "$1$2***")
                    .replace('\n', ' ');
            if (!SEEN.add(text)) return;
            if (SEEN.size() > 500) SEEN.remove(SEEN.iterator().next());

            Context context = (Context) Class.forName("android.app.ActivityThread")
                    .getMethod("currentApplication").invoke(null);
            if (context == null) {
                Log.e(TAG, "no context");
                return;
            }
            ContentResolver resolver = context.getContentResolver();
            if (file == null) {
                ContentValues values = new ContentValues();
                values.put(MediaStore.MediaColumns.DISPLAY_NAME, "x-space-log-" + now + ".txt");
                values.put(MediaStore.MediaColumns.MIME_TYPE, "text/plain");
                file = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                if (file == null) {
                    Log.e(TAG, "insert failed");
                    return;
                }
                Log.i(TAG, "file created");
            }
            try (OutputStream out = resolver.openOutputStream(file, "wa")) {
                out.write((now + " | " + text + "\n").getBytes(StandardCharsets.UTF_8));
            }
            lines++;
        } catch (Throwable t) {
            Log.e(TAG, "write", t);
        }
    }
}
