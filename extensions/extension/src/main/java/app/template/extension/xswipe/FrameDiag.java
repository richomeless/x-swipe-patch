package app.template.extension.xswipe;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Log;
import android.view.FrameMetrics;
import android.view.Window;

import java.io.File;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Opt-in frame-drop diagnostic collector.
 *
 * Uses Window.OnFrameMetricsAvailableListener on a background HandlerThread and
 * never wraps Window.Callback, so it adds no touch-dispatch overhead.
 *
 * Output:
 *  - logcat tag: XFrameDiag
 *  - file: Download/x-frame-diag.txt (fallback: app external files dir)
 */
public final class FrameDiag {
    private static final String TAG = "XFrameDiag";
    private static final long JANK_NS = 16_700_000L;   // ~60 Hz frame budget
    private static final long FREEZE_NS = 33_300_000L; // > 2 missed 60 Hz frames
    private static final long SUMMARY_INTERVAL_MS = 10_000L;
    private static final long FILE_MAX_BYTES = 2_000_000L;

    public static volatile boolean enabled;

    // Lightweight per-window counters updated by SmoothScroll / VideoExactTime when enabled.
    private static final AtomicLong smoothLastNs = new AtomicLong();
    private static final AtomicLong smoothMaxNs = new AtomicLong();
    private static final AtomicInteger smoothLists = new AtomicInteger();
    private static final AtomicInteger smoothCalls = new AtomicInteger();

    private static final AtomicLong exactTimeMaxNs = new AtomicLong();
    private static final AtomicInteger exactTimeCalls = new AtomicInteger();

    private static volatile boolean installed;
    private static Context appContext;
    private static HandlerThread frameThread;
    private static Handler frameHandler;
    private static ExecutorService writer;
    private static File outFile;
    private static boolean outResolved;
    private static long lastHeapUsed;

    private static final Map<Window, Boolean> attachedWindows =
            Collections.synchronizedMap(new WeakHashMap<>());

    // Summary counters (accessed on frameThread only).
    private static long lastSummaryMs;
    private static int sumTotal;
    private static int sumJank;
    private static int sumFreeze;
    private static int sumGc;
    private static long sumWorstNs;
    private static int topInput, topAnim, topLayout, topDraw, topSync, topCmd, topSwap, topDelay;

    private static final ThreadLocal<SimpleDateFormat> TIME_FMT =
            ThreadLocal.withInitial(() -> new SimpleDateFormat("HH:mm:ss.SSS", Locale.US));

    private FrameDiag() {
    }

    public static void recordSmoothCancel(long durationNs, int listCount) {
        smoothLastNs.set(durationNs);
        smoothLists.set(listCount);
        smoothCalls.incrementAndGet();
        updateMax(smoothMaxNs, durationNs);
    }

    public static void recordExactTime(long durationNs) {
        exactTimeCalls.incrementAndGet();
        updateMax(exactTimeMaxNs, durationNs);
    }

    private static void updateMax(AtomicLong target, long candidate) {
        while (true) {
            long cur = target.get();
            if (candidate <= cur) return;
            if (target.compareAndSet(cur, candidate)) return;
        }
    }

    public static void install(Application app) {
        if (installed) return;
        installed = true;
        enabled = true;
        appContext = app.getApplicationContext();

        frameThread = new HandlerThread("FrameDropDiag");
        frameThread.start();
        frameHandler = new Handler(frameThread.getLooper());
        writer = Executors.newSingleThreadExecutor();
        lastSummaryMs = SystemClock.uptimeMillis();
        lastHeapUsed = heapUsedBytes();

        writeLine("START pkg=" + appContext.getPackageName()
                + " sdk=" + android.os.Build.VERSION.SDK_INT
                + " thresholdJankMs=" + ms(JANK_NS)
                + " thresholdFreezeMs=" + ms(FREEZE_NS));

        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityResumed(Activity a) { attach(a); }
            @Override public void onActivityCreated(Activity a, Bundle b) { }
            @Override public void onActivityStarted(Activity a) { }
            @Override public void onActivityPaused(Activity a) { }
            @Override public void onActivityStopped(Activity a) { }
            @Override public void onActivitySaveInstanceState(Activity a, Bundle b) { }
            @Override public void onActivityDestroyed(Activity a) { }
        });
    }

    private static void attach(Activity activity) {
        try {
            final Window window = activity.getWindow();
            if (window == null) return;
            if (Boolean.TRUE.equals(attachedWindows.get(window))) return;
            attachedWindows.put(window, Boolean.TRUE);
            final String activityName = activity.getClass().getSimpleName();
            window.addOnFrameMetricsAvailableListener((w, metrics, dropCountSinceLast) -> {
                try {
                    onFrame(activityName, metrics, dropCountSinceLast);
                } catch (Throwable ignored) {
                }
            }, frameHandler);
        } catch (Throwable t) {
            Log.w(TAG, "Failed to attach FrameMetrics listener", t);
        }
    }

    private static void onFrame(String activityName, FrameMetrics m, int dropped) {
        long total = m.getMetric(FrameMetrics.TOTAL_DURATION);
        if (total < 0) return;

        sumTotal++;
        long nowMs = SystemClock.uptimeMillis();

        if (total >= JANK_NS) {
            boolean freeze = total >= FREEZE_NS;
            if (freeze) {
                sumFreeze++;
            } else {
                sumJank++;
            }
            if (total > sumWorstNs) sumWorstNs = total;

            long delay = Math.max(0L, m.getMetric(FrameMetrics.UNKNOWN_DELAY_DURATION));
            long input = Math.max(0L, m.getMetric(FrameMetrics.INPUT_HANDLING_DURATION));
            long anim = Math.max(0L, m.getMetric(FrameMetrics.ANIMATION_DURATION));
            long layout = Math.max(0L, m.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION));
            long draw = Math.max(0L, m.getMetric(FrameMetrics.DRAW_DURATION));
            long sync = Math.max(0L, m.getMetric(FrameMetrics.SYNC_DURATION));
            long cmd = Math.max(0L, m.getMetric(FrameMetrics.COMMAND_ISSUE_DURATION));
            long swap = Math.max(0L, m.getMetric(FrameMetrics.SWAP_BUFFERS_DURATION));

            String top = findTopPhase(delay, input, anim, layout, draw, sync, cmd, swap);
            countTop(top);

            long heapUsed = heapUsedBytes();
            boolean gcLikely = heapUsed + (2L * 1024L * 1024L) < lastHeapUsed;
            if (gcLikely) sumGc++;
            lastHeapUsed = heapUsed;

            int sCalls = smoothCalls.getAndSet(0);
            long sMax = smoothMaxNs.getAndSet(0);
            int sLists = smoothLists.get();
            int tCalls = exactTimeCalls.getAndSet(0);
            long tMax = exactTimeMaxNs.getAndSet(0);

            StringBuilder sb = new StringBuilder(180);
            sb.append(freeze ? "FREEZE" : "JANK")
                    .append(" act=").append(activityName)
                    .append(" total=").append(ms(total))
                    .append("ms drop=").append(dropped)
                    .append(" TOP=").append(top)
                    .append(" [dly=").append(ms(delay))
                    .append(" inp=").append(ms(input))
                    .append(" anim=").append(ms(anim))
                    .append(" lay=").append(ms(layout))
                    .append(" drw=").append(ms(draw))
                    .append(" syn=").append(ms(sync))
                    .append(" cmd=").append(ms(cmd))
                    .append(" swp=").append(ms(swap)).append(']')
                    .append(" heap=").append(heapUsed / (1024L * 1024L)).append("MB");
            if (gcLikely) sb.append(" GC!");
            if (sCalls > 0) {
                sb.append(" smooth=").append(sCalls)
                        .append('/').append(us(sMax)).append("us")
                        .append("(lists=").append(sLists).append(')');
            }
            if (tCalls > 0) {
                sb.append(" time=").append(tCalls)
                        .append('/').append(us(tMax)).append("us");
            }
            writeLine(sb.toString());
        } else {
            lastHeapUsed = heapUsedBytes();
        }

        if (nowMs - lastSummaryMs >= SUMMARY_INTERVAL_MS) {
            if (sumJank > 0 || sumFreeze > 0) {
                writeLine("SUMMARY frames=" + sumTotal
                        + " jank=" + sumJank
                        + " freeze=" + sumFreeze
                        + " worst=" + ms(sumWorstNs) + "ms"
                        + " gc=" + sumGc
                        + " top[inp=" + topInput
                        + " anim=" + topAnim
                        + " lay=" + topLayout
                        + " drw=" + topDraw
                        + " syn=" + topSync
                        + " cmd=" + topCmd
                        + " swp=" + topSwap
                        + " dly=" + topDelay + "]");
            }
            lastSummaryMs = nowMs;
            sumTotal = 0;
            sumJank = 0;
            sumFreeze = 0;
            sumGc = 0;
            sumWorstNs = 0;
            topInput = topAnim = topLayout = topDraw = topSync = topCmd = topSwap = topDelay = 0;
        }
    }

    private static String findTopPhase(
            long delay, long input, long anim, long layout,
            long draw, long sync, long cmd, long swap
    ) {
        String name = "layout";
        long best = layout;
        if (draw > best) { best = draw; name = "draw"; }
        if (cmd > best) { best = cmd; name = "cmd"; }
        if (sync > best) { best = sync; name = "sync"; }
        if (swap > best) { best = swap; name = "swap"; }
        if (anim > best) { best = anim; name = "anim"; }
        if (input > best) { best = input; name = "input"; }
        if (delay > best) { name = "delay"; }
        return name;
    }

    private static void countTop(String top) {
        switch (top) {
            case "input": topInput++; break;
            case "anim": topAnim++; break;
            case "layout": topLayout++; break;
            case "draw": topDraw++; break;
            case "sync": topSync++; break;
            case "cmd": topCmd++; break;
            case "swap": topSwap++; break;
            default: topDelay++; break;
        }
    }

    private static long heapUsedBytes() {
        Runtime r = Runtime.getRuntime();
        return r.totalMemory() - r.freeMemory();
    }

    private static String ms(long ns) {
        return String.format(Locale.US, "%.1f", ns / 1_000_000.0);
    }

    private static long us(long ns) {
        return ns / 1_000L;
    }

    private static void writeLine(String body) {
        String line = TIME_FMT.get().format(new Date()) + " " + body;
        Log.i(TAG, line);
        ExecutorService exec = writer;
        if (exec == null) return;
        exec.execute(() -> appendToFile(line));
    }

    private static File resolveFile() {
        if (outResolved) return outFile;
        outResolved = true;
        try {
            File dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
            if (dl != null && (dl.exists() || dl.mkdirs())) {
                File f = new File(dl, "x-frame-diag.txt");
                try (FileWriter fw = new FileWriter(f, true)) {
                    fw.write("");
                }
                outFile = f;
                Log.i(TAG, "LOG_PATH=" + f.getAbsolutePath());
                return outFile;
            }
        } catch (Throwable ignored) {
        }
        try {
            if (appContext != null) {
                File ext = appContext.getExternalFilesDir(null);
                if (ext != null) {
                    File f = new File(ext, "x-frame-diag.txt");
                    outFile = f;
                    Log.i(TAG, "LOG_PATH=" + f.getAbsolutePath());
                    return outFile;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void appendToFile(String line) {
        try {
            File f = resolveFile();
            if (f == null) return;
            boolean append = !f.exists() || f.length() < FILE_MAX_BYTES;
            try (FileWriter fw = new FileWriter(f, append)) {
                fw.write(line);
                fw.write('\n');
            }
        } catch (Throwable ignored) {
        }
    }
}
