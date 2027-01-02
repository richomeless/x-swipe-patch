package app.template.extension.xswipe;

import android.app.Activity;
import android.app.Application;
import android.content.ComponentCallbacks2;
import android.content.Context;
import android.content.res.Configuration;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.TrafficStats;
import android.os.Bundle;
import android.os.Debug;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import android.view.FrameMetrics;
import android.view.KeyEvent;
import android.view.Window;

import java.io.File;
import java.io.FileWriter;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * DIAG ONLY, always-on performance logger. Designed to stay selected for days:
 * everything is aggregated/sampled, nothing is logged per frame or per touch.
 *
 * What it records (all timestamps HH:mm:ss.SSS, volume-down = MARK):
 *  - FRAME5S every 5s: frame count, avg/max total, buckets (<8/8-16/16-32/32-50/50-100/100+ ms),
 *    avg input/anim/layout/draw/sync, dropped-frame count. Slow frames >50ms get a detail
 *    line, capped at 10 per 5s window so a jank storm cannot flood the file.
 *  - STALL: main-thread heartbeat every 100ms; drift >50ms logged, >200ms also samples the
 *    main-thread stack (top 12 frames, capped 1 per 5s) to name the culprit.
 *  - MEM10S every 10s: Java heap used/max, native heap, GC count/time deltas (ART runtime
 *    stats when available), process CPU% over the window, uid network rx/tx deltas.
 *  - LIFE: activity resumed/paused (class name only), trim-memory levels, low-memory.
 *  - NET: active network type on change of the 10s sample (wifi/cellular/none + metered).
 *    Per-request timing is NOT hooked: X's OkHttp stack is obfuscated/shared, and wrapping it
 *    diag-wide risks changing the behaviour being measured. Traffic deltas + stall/frame
 *    correlation cover "waiting on network vs stuck on main thread" for triage.
 *  - Standalone in this diag build: no ScrollDiag/PagerSpeed overlay (those are stale;
 *    Smooth scrolling in dev supersedes them). No other dev file is modified.
 *
 * Output: /storage/emulated/0/1/x-perf-diag.txt if writable. Android 11+ scoped storage
 * normally denies direct writes outside app dirs without All-files access, so if that
 * folder is blocked the fallback is <app external files>/1/x-perf-diag.txt (reachable via
 * file manager / Connector). The chosen path is the first log line and logcat.
 * Rotation at 5MB to .old, so at most ~10MB total. Ring buffer 10000 lines, flushed async
 * every 5s and on pause/MARK; the main thread never does file I/O.
 */
public final class PerfDiag {
    private static final String TAG = "XPerfDiag";
    private static final int RING_MAX = 10_000;
    private static final long FILE_MAX = 5_000_000L;
    private static final long SLOW_FRAME_NS = 50_000_000L;
    private static final int SLOW_DETAIL_CAP = 10;

    private static volatile boolean installed;
    private static Context appContext;
    private static final ArrayDeque<String> ring = new ArrayDeque<>();
    private static final ExecutorService writer = Executors.newSingleThreadExecutor();
    private static HandlerThread frameThread;
    // FrameMetrics listeners are per-window and accumulate: wrap() runs on every
    // onActivityResumed, so without this guard n/buckets/drop multiply per resume
    // (avg/max stay right). Diag-only fix vs the 2026-12-31 diag build.
    private static final java.util.Map<Window, Boolean> frameWindows =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
    private static Handler bg;
    private static File outFile;
    private static boolean outResolved;
    private static long startMono;

    // Frame aggregation window (frame thread only).
    private static long fCount, fTotalNs, fMaxNs, fInputNs, fAnimNs, fLayoutNs, fDrawNs, fSyncNs;
    private static long fDrop;
    private static final long[] buckets = new long[6];
    private static int slowDetails;
    private static long windowStartMono;

    // 10s sample baselines.
    private static long lastCpuMs, lastSampleMono, lastRx, lastTx, lastGcCount, lastGcTime;
    private static String lastNet = "?";
    private static long lastStackMono;

    private PerfDiag() {
    }

    public static void install(Application app) {
        if (installed) return;
        installed = true;
        appContext = app.getApplicationContext();
        startMono = SystemClock.uptimeMillis();
        windowStartMono = startMono;
        lastSampleMono = startMono;
        lastCpuMs = Process.getElapsedCpuTime();
        lastRx = TrafficStats.getUidRxBytes(Process.myUid());
        lastTx = TrafficStats.getUidTxBytes(Process.myUid());
        lastGcCount = runtimeStat("art.gc.gc-count");
        lastGcTime = runtimeStat("art.gc.gc-time");
        log("PerfDiag installed pid=" + Process.myPid() + " uid=" + Process.myUid() + " sdk=" + android.os.Build.VERSION.SDK_INT
                + " press VOLUME DOWN to MARK a slow moment");
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityResumed(Activity a) {
                log("LIFE resumed " + a.getClass().getSimpleName());
                wrap(a);
            }
            @Override public void onActivityCreated(Activity a, Bundle b) { }
            @Override public void onActivityStarted(Activity a) { }
            @Override public void onActivityPaused(Activity a) {
                log("LIFE paused " + a.getClass().getSimpleName());
                flush();
            }
            @Override public void onActivityStopped(Activity a) { }
            @Override public void onActivitySaveInstanceState(Activity a, Bundle b) { }
            @Override public void onActivityDestroyed(Activity a) { }
        });
        app.registerComponentCallbacks(new ComponentCallbacks2() {
            @Override public void onTrimMemory(int level) { log("LIFE trimMemory level=" + level); }
            @Override public void onLowMemory() { log("LIFE lowMemory"); }
            @Override public void onConfigurationChanged(Configuration c) { }
        });
        HandlerThread t = new HandlerThread("XPerfDiagBg");
        t.start();
        bg = new Handler(t.getLooper());
        bg.postDelayed(PerfDiag::frameSummary, 5_000);
        bg.postDelayed(PerfDiag::sample10s, 10_000);
        startHeartbeat();
    }

    // ---- main-thread stall watchdog ----

    private static void startHeartbeat() {
        Handler main = new Handler(Looper.getMainLooper());
        final long[] expected = {SystemClock.uptimeMillis() + 100};
        Runnable beat = new Runnable() {
            @Override public void run() {
                long now = SystemClock.uptimeMillis();
                long drift = now - expected[0];
                if (drift > 50) {
                    log("STALL driftMs=" + drift + " uptimeS=" + (now - startMono) / 1000);
                    if (drift > 200 && now - lastStackMono > 5_000) {
                        lastStackMono = now;
                        StringBuilder sb = new StringBuilder("STALLSTACK");
                        StackTraceElement[] st = Looper.getMainLooper().getThread().getStackTrace();
                        for (int i = 0; i < Math.min(st.length, 12); i++) {
                            sb.append("\n  at ").append(st[i]);
                        }
                        log(sb.toString());
                    }
                }
                expected[0] = now + 100;
                main.postDelayed(this, 100);
            }
        };
        main.postDelayed(beat, 100);
    }

    // ---- frames ----

    private static void wrap(Activity activity) {
        try {
            Window window = activity.getWindow();
            Window.Callback original = window.getCallback();
            if (original != null && !(Proxy.isProxyClass(original.getClass())
                    && Proxy.getInvocationHandler(original) instanceof CallbackHandler)) {
                window.setCallback((Window.Callback) Proxy.newProxyInstance(
                        Window.Callback.class.getClassLoader(),
                        new Class<?>[]{Window.Callback.class},
                        new CallbackHandler(original)));
            }
            if (frameThread == null) {
                frameThread = new HandlerThread("XPerfDiagFrames");
                frameThread.start();
            }
            if (frameWindows.put(window, Boolean.TRUE) != null) return;
            window.addOnFrameMetricsAvailableListener((w, metrics, dropCount) -> {
                long total = metrics.getMetric(FrameMetrics.TOTAL_DURATION);
                fCount++;
                fTotalNs += total;
                fMaxNs = Math.max(fMaxNs, total);
                fInputNs += metrics.getMetric(FrameMetrics.INPUT_HANDLING_DURATION);
                fAnimNs += metrics.getMetric(FrameMetrics.ANIMATION_DURATION);
                fLayoutNs += metrics.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION);
                fDrawNs += metrics.getMetric(FrameMetrics.DRAW_DURATION);
                fSyncNs += metrics.getMetric(FrameMetrics.SYNC_DURATION);
                fDrop += dropCount;
                long ms = total / 1_000_000;
                buckets[ms < 8 ? 0 : ms < 16 ? 1 : ms < 32 ? 2 : ms < 50 ? 3 : ms < 100 ? 4 : 5]++;
                if (total > SLOW_FRAME_NS && slowDetails < SLOW_DETAIL_CAP) {
                    slowDetails++;
                    log("SLOWFRAME totalMs=" + ms
                            + " inputMs=" + metrics.getMetric(FrameMetrics.INPUT_HANDLING_DURATION) / 1_000_000
                            + " animMs=" + metrics.getMetric(FrameMetrics.ANIMATION_DURATION) / 1_000_000
                            + " layoutMs=" + metrics.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION) / 1_000_000
                            + " drawMs=" + metrics.getMetric(FrameMetrics.DRAW_DURATION) / 1_000_000
                            + " syncMs=" + metrics.getMetric(FrameMetrics.SYNC_DURATION) / 1_000_000
                            + " drop=" + dropCount);
                }
            }, new Handler(frameThread.getLooper()));
        } catch (Throwable t) {
            log("wrap failed: " + t);
        }
    }

    private static void frameSummary() {
        try {
            long now = SystemClock.uptimeMillis();
            if (fCount > 0) {
                log("FRAME5S n=" + fCount
                        + " avgMs=" + f1(fTotalNs / (double) fCount / 1e6)
                        + " maxMs=" + fMaxNs / 1_000_000
                        + " buckets=" + buckets[0] + "/" + buckets[1] + "/" + buckets[2]
                        + "/" + buckets[3] + "/" + buckets[4] + "/" + buckets[5]
                        + " avgInputMs=" + f1(fInputNs / (double) fCount / 1e6)
                        + " avgAnimMs=" + f1(fAnimNs / (double) fCount / 1e6)
                        + " avgLayoutMs=" + f1(fLayoutNs / (double) fCount / 1e6)
                        + " avgDrawMs=" + f1(fDrawNs / (double) fCount / 1e6)
                        + " avgSyncMs=" + f1(fSyncNs / (double) fCount / 1e6)
                        + " drop=" + fDrop);
            }
            fCount = fTotalNs = fMaxNs = fInputNs = fAnimNs = fLayoutNs = fDrawNs = fSyncNs = fDrop = 0;
            java.util.Arrays.fill(buckets, 0);
            slowDetails = 0;
            windowStartMono = now;
            flush();
        } catch (Throwable ignored) {
        }
        bg.postDelayed(PerfDiag::frameSummary, 5_000);
    }

    // ---- 10s memory / GC / CPU / network sample ----

    private static long runtimeStat(String key) {
        try {
            String v = Debug.getRuntimeStat(key);
            return v == null ? -1 : Long.parseLong(v);
        } catch (Throwable t) {
            return -1;
        }
    }

    private static void sample10s() {
        try {
            long now = SystemClock.uptimeMillis();
            long wallMs = Math.max(1, now - lastSampleMono);
            Runtime rt = Runtime.getRuntime();
            long heapUsed = (rt.totalMemory() - rt.freeMemory()) / 1_048_576;
            long heapMax = rt.maxMemory() / 1_048_576;
            long nativeMb = Debug.getNativeHeapAllocatedSize() / 1_048_576;
            long gcCount = runtimeStat("art.gc.gc-count");
            long gcTime = runtimeStat("art.gc.gc-time");
            long cpuMs = Process.getElapsedCpuTime();
            long cpuPct = (cpuMs - lastCpuMs) * 100 / wallMs;
            long rx = TrafficStats.getUidRxBytes(Process.myUid());
            long tx = TrafficStats.getUidTxBytes(Process.myUid());
            String net = netType();
            log("MEM10S heapMB=" + heapUsed + "/" + heapMax
                    + " nativeMB=" + nativeMb
                    + " gcDelta=" + (gcCount < 0 || lastGcCount < 0 ? "?" : gcCount - lastGcCount)
                    + " gcTimeDeltaMs=" + (gcTime < 0 || lastGcTime < 0 ? "?" : gcTime - lastGcTime)
                    + " cpuPct=" + cpuPct
                    + " rxKB=" + (rx < 0 || lastRx < 0 ? "?" : (rx - lastRx) / 1024)
                    + " txKB=" + (tx < 0 || lastTx < 0 ? "?" : (tx - lastTx) / 1024)
                    + " net=" + net);
            if (!net.equals(lastNet)) {
                log("NET changed " + lastNet + " -> " + net);
                lastNet = net;
            }
            lastSampleMono = now;
            lastCpuMs = cpuMs;
            lastRx = rx;
            lastTx = tx;
            lastGcCount = gcCount;
            lastGcTime = gcTime;
        } catch (Throwable ignored) {
        }
        bg.postDelayed(PerfDiag::sample10s, 10_000);
    }

    private static String netType() {
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    appContext.getSystemService(Context.CONNECTIVITY_SERVICE);
            Network n = cm.getActiveNetwork();
            if (n == null) return "none";
            NetworkCapabilities c = cm.getNetworkCapabilities(n);
            if (c == null) return "unknown";
            String type = c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ? "wifi"
                    : c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ? "cellular"
                    : c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ? "ethernet" : "other";
            return type + (c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                    ? "" : "/metered");
        } catch (Throwable t) {
            return "unknown";
        }
    }

    private static String f1(double v) {
        return String.format(Locale.US, "%.1f", v);
    }

    // ---- logging / export ----

    private static void log(String line) {
        String stamped = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(new Date())
                + " " + line;
        Log.i(TAG, stamped);
        synchronized (ring) {
            ring.addLast(stamped);
            while (ring.size() > RING_MAX) ring.pollFirst();
        }
    }

    private static void flush() {
        final String[] lines;
        synchronized (ring) {
            lines = ring.toArray(new String[0]);
            ring.clear();
        }
        if (lines.length == 0) return;
        writer.execute(() -> {
            try {
                File file = resolveOut();
                if (file == null) return;
                if (file.length() > FILE_MAX) {
                    File old = new File(file.getParent(), file.getName() + ".old");
                    //noinspection ResultOfMethodCallIgnored
                    old.delete();
                    //noinspection ResultOfMethodCallIgnored
                    file.renameTo(old);
                }
                try (FileWriter w = new FileWriter(file, true)) {
                    for (String l : lines) w.write(l + "\n");
                }
            } catch (Throwable t) {
                Log.w(TAG, "flush failed: " + t);
            }
        });
    }

    /** /storage/emulated/0/1/ first, app external files fallback (<external>/1/). */
    static File diagDir(Context ctx) {
        File root = new File("/storage/emulated/0/1");
        try {
            if ((root.isDirectory() || root.mkdirs()) && root.canWrite()) {
                File probe = new File(root, ".probe");
                try (FileWriter w = new FileWriter(probe)) {
                    w.write("");
                }
                //noinspection ResultOfMethodCallIgnored
                probe.delete();
                return root;
            }
        } catch (Throwable ignored) {
            // Scoped storage: expected on Android 17 without All-files access.
        }
        File ext = ctx != null ? ctx.getExternalFilesDir(null) : null;
        if (ext == null) return null;
        File dir = new File(ext, "1");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return dir;
    }

    private static File resolveOut() {
        if (outResolved) return outFile;
        outResolved = true;
        File dir = diagDir(appContext);
        outFile = dir != null ? new File(dir, "x-perf-diag.txt") : null;
        if (outFile != null) Log.i(TAG, "export path: " + outFile.getAbsolutePath());
        return outFile;
    }

    private static final class CallbackHandler implements InvocationHandler {
        private final Window.Callback original;

        CallbackHandler(Window.Callback original) {
            this.original = original;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            Object result;
            try {
                result = method.invoke(original, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
            try {
                if ("dispatchKeyEvent".equals(method.getName()) && args != null && args.length == 1) {
                    KeyEvent k = (KeyEvent) args[0];
                    if (k.getKeyCode() == KeyEvent.KEYCODE_VOLUME_DOWN
                            && k.getAction() == KeyEvent.ACTION_DOWN) {
                        log("MARK uptimeS=" + (SystemClock.uptimeMillis() - startMono) / 1000);
                        flush();
                    }
                }
            } catch (Throwable ignored) {
            }
            return result;
        }
    }
}
