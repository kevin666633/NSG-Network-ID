package com.nsgmod.networkid;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.ContentObserver;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.View;
import android.widget.Toast;

import com.nsgmod.networkid.NetworkIdEngine.ResultSnapshot;
import com.nsgmod.networkid.SampleExporter.ExportSample;

import java.lang.ref.WeakReference;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import io.github.libxposed.api.XposedInterface;

/** Reads NSG data independently of the visibility of the header bar. */
public final class NetworkIdHook {
    private static final String TAG = "NSGNetworkId";
    private static final String KEY_UPDATE_LAST_CHECK = "update_last_check_ms";
    private static final String KEY_UPDATE_LATEST = "update_latest_version";
    private static final String KEY_UPDATE_NOTIFIED = "update_notified_version";
    private static final long REPLAY_SKEW_HARD_MS = 24L * 60L * 60L * 1000L;
    private static final long REPLAY_SKEW_SOFT_MS = 5L * 60L * 1000L;

    public interface Enabled {
        boolean get();
    }

    private final XposedInterface xposed;
    private final ClassLoader loader;
    private final Enabled enabled;
    private final String moduleVersion;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final HandlerThread thread = new HandlerThread("nsg-netid-worker");
    private Handler worker;
    private HostBindings host;
    private final NetworkIdPanel panel;
    private final NetworkHistoryStore historyStore = new NetworkHistoryStore();
    private final FlightGate flightGate = new FlightGate();
    private final AtomicLong sessionSeq = new AtomicLong();
    private volatile Session session;
    private volatile Context appContext;
    private boolean airplaneObserverRegistered;
    private boolean historyLoaded;
    private volatile boolean readFailureLogged;
    private final AtomicInteger hostPrintPending = new AtomicInteger();
    private final AtomicBoolean autoUpdateScheduled = new AtomicBoolean();

    /** Replace the entire session on SIM changes, replay rewinds, source switches, or cache clearing. */
    private final class Session {
        final long genId = sessionSeq.incrementAndGet();
        final WeakReference<Object> source;
        final int module;
        final boolean replayed;
        final long startedWallMs = System.currentTimeMillis();
        final NetworkScanner scanner = new NetworkScanner(host);
        final Runnable refresh = () -> read(this, false);
        final Runnable followUp = () -> read(this, true);
        final Runnable gateTick = () -> read(this, true);
        volatile long cursor;
        volatile String mode;
        volatile long flightMinKey;
        volatile boolean detectedReplay;
        long firstTsSampleWallMs = -1L;
        long firstTsSampleLogMs = -1L;

        Session(Object data, int module, long cursor, String mode, boolean replayed, long initialMinKey) {
            source = new WeakReference<>(data);
            this.module = module;
            this.cursor = cursor;
            this.mode = mode;
            this.replayed = replayed;
            this.flightMinKey = initialMinKey;
            // 1.3.0: wall-clock TTL only applies to live capture; replay is bounded by its cursor.
            this.scanner.setSessionMeta(replayed ? "回放扫描" : "实时扫描",
                    replayed ? 0L : NetworkIdEngine.DEFAULT_CACHE_TTL_MS, System::currentTimeMillis);
            if (initialMinKey > 0) this.scanner.setMinScanKey(initialMinKey);
        }

        boolean active(Object data) {
            return this == session && sessionSeq.get() == genId
                    && data != null && data == source.get()
                    && host.activeSource(data) == data;
        }
    }

    public NetworkIdHook(XposedInterface xposed, ClassLoader loader, Enabled enabled) {
        this(xposed, loader, enabled, null);
    }

    public NetworkIdHook(XposedInterface xposed, ClassLoader loader, Enabled enabled, String moduleVersion) {
        this.xposed = xposed;
        this.loader = loader;
        this.enabled = enabled;
        String trimmed = moduleVersion == null ? null : moduleVersion.trim();
        this.moduleVersion = (trimmed == null || trimmed.isEmpty()) ? null : trimmed;
        this.panel = new NetworkIdPanel(
                this::clearCache,
                this.moduleVersion,
                this::openUpdater,
                historyStore,
                this::openExporter,
                this::setHistoryPersistence,
                this::clearHistory);
    }

    public boolean install() {
        try {
            host = HostBindings.resolve(loader);
            thread.start();
            worker = new Handler(thread.getLooper());
            Object detailLock = host.printDetailLock();
            // NSG's native DataSource.printDetail shares an unsynchronized static protocol
            // cache and dissector formatter pointer across all callers. Serialize every call
            // on DataSource.class before enabling background scans.
            xposed.hook(host.printDetail).intercept(chain -> {
                boolean fromHost = Thread.currentThread() != thread;
                if (fromHost) hostPrintPending.incrementAndGet();
                Object result;
                try {
                    synchronized (detailLock) {
                        result = chain.proceed();
                    }
                } finally {
                    if (fromHost) hostPrintPending.decrementAndGet();
                }
                try {
                    Session s = session;
                    if (s != null && fromHost && result instanceof String
                            && chain.getThisObject() == s.source.get()) {
                        long key = (long) chain.getArg(0);
                        int maxLines = (int) chain.getArg(1);
                        if (maxLines <= 0) {
                            worker.post(() -> detail(s, key, (String) result, maxLines));
                        }
                    }
                } catch (Throwable t) {
                    reportFailure(t);
                }
                return result;
            });
            xposed.hook(host.update).intercept(chain -> {
                Object result = chain.proceed();
                try {
                    Object fragment = chain.getThisObject();
                    Object data = chain.getArg(0);
                    long time = (long) chain.getArg(1);
                    Number slot = (Number) chain.getArg(2);
                    int module = slot instanceof Short ? slot.intValue() & 0xffff : slot.intValue();
                    if (Looper.myLooper() == Looper.getMainLooper()) {
                        header(fragment, data, time, module);
                    } else {
                        main.post(() -> header(fragment, data, time, module));
                    }
                } catch (Throwable t) {
                    reportFailure(t);
                }
                return result;
            });
            Log.i(TAG, "Listening to " + host.update);
            return true;
        } catch (Throwable t) {
            if (thread.isAlive()) thread.quitSafely();
            Log.w(TAG, "No compatible NSG header or data API. Skipping identification.", t);
            return false;
        }
    }

    private void header(Object fragment, Object data, long cursor, int module) {
        try {
            if (!enabled.get() || data == null || cursor < 0 || module < 0) {
                stopSession();
                return;
            }

            View root = host.rootView(fragment);
            if (root != null) {
                panel.attach(root, this::showDetails);
                ensureAppContextInit(root.getContext());
            }

            Session s = session;
            if (s == null || s.source.get() != data || module != s.module || cursor < s.cursor) {
                boolean isRewind = s != null && s.source.get() == data && cursor < s.cursor;
                boolean sameSourceReusedKey = s != null && s.source.get() == data && s.module == module && !isRewind;
                long minKey = sameSourceReusedKey ? s.flightMinKey : 0L;
                stopSession();
                s = new Session(data, module, cursor, host.rat(), isRewind, minKey);
                session = s;
            } else {
                s.mode = host.rat();
                s.cursor = cursor;
            }
            worker.removeCallbacks(s.refresh);
            worker.post(s.refresh);
        } catch (Throwable t) {
            reportFailure(t);
        }
    }

    private void ensureAppContextInit(Context context) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        if (app == null) app = context;
        appContext = app;

        if (!historyLoaded) {
            historyLoaded = true;
            try {
                SharedPreferences prefs = app.getSharedPreferences(NetworkIdPanel.PREFS, Context.MODE_PRIVATE);
                boolean persist = prefs.getBoolean(NetworkIdPanel.KEY_HISTORY_PERSIST, true);
                historyStore.setPersistenceEnabled(persist);
                if (persist) {
                    historyStore.importSerialized(prefs.getString(NetworkIdPanel.KEY_HISTORY_DATA, ""),
                            System.currentTimeMillis());
                }
            } catch (Throwable ignored) {
            }
        }

        if (airplaneObserverRegistered) return;
        airplaneObserverRegistered = true;
        scheduleAutoUpdateCheck(app);
        try {
            app.getContentResolver().registerContentObserver(
                    Settings.Global.getUriFor(Settings.Global.AIRPLANE_MODE_ON),
                    false,
                    new ContentObserver(worker) {
                        @Override
                        public void onChange(boolean selfChange) {
                            pollAirplaneMode();
                        }
                    });
        } catch (Throwable ignored) {
            // Optional observer unavailable in headless unit/flow tests.
        }
        worker.post(this::pollAirplaneMode);
    }

    private void pollAirplaneMode() {
        Context app = appContext;
        if (app == null) return;
        try {
            int val = Settings.Global.getInt(app.getContentResolver(), Settings.Global.AIRPLANE_MODE_ON, 0);
            handleAirplaneChange(val != 0);
        } catch (Throwable ignored) {
        }
    }

    private void handleAirplaneChange(boolean on) {
        long now = SystemClock.uptimeMillis();
        boolean wasAwaiting = flightGate.isAwaitingCamp();
        boolean cleared = flightGate.onAirplaneMode(on, now);
        Session s = session;
        if (cleared) {
            if (s != null) {
                long minKey = Math.max(0L, s.cursor);
                s.flightMinKey = minKey;
                s.scanner.resetForFlight(minKey);
                if (s.active(s.source.get())) {
                    FlightGate.Decision d = flightGate.evaluate(
                            s.scanner.rat(),
                            NetworkIdEngine.nrCellKey(s.scanner.cell()),
                            s.replayed || s.detectedReplay,
                            now,
                            false);
                    publish(s, d);
                }
            }
        } else if (!on && !wasAwaiting && flightGate.isAwaitingCamp()) {
            if (s != null && s.active(s.source.get())) {
                FlightGate.Decision d = flightGate.evaluate(
                        s.scanner.rat(),
                        NetworkIdEngine.nrCellKey(s.scanner.cell()),
                        s.replayed || s.detectedReplay,
                        now,
                        false);
                publish(s, d);
            }
        }
    }

    private void stopSession() {
        session = null;
        sessionSeq.incrementAndGet();
        if (worker != null) worker.removeCallbacksAndMessages(null);
        panel.reset();
    }

    /**
     * Multi-sample clock-skew tolerant replay detection (pure-Java testable helper).
     * Avoids permanently trapping live logging in replay mode on moderate clock skew.
     */
    static boolean inferReplayFromTimestamps(long nowWallMs, long logTsMs,
                                             long firstWallMs, long firstLogTsMs) {
        long diff = Math.abs(nowWallMs - logTsMs);
        if (diff > REPLAY_SKEW_HARD_MS) {
            return true;
        }
        if (diff > REPLAY_SKEW_SOFT_MS && firstWallMs >= 0 && firstLogTsMs >= 0) {
            long wallDelta = nowWallMs - firstWallMs;
            if (wallDelta >= 2_000L) {
                long logDelta = logTsMs - firstLogTsMs;
                return Math.abs(logDelta - wallDelta) > 5_000L;
            }
        }
        return false;
    }

    private void read(Session s, boolean retry) {
        try {
            pollAirplaneMode();
            Object data = s.source.get();
            if (!s.active(data)) return;
            if (s.flightMinKey > 0) s.scanner.setMinScanKey(s.flightMinKey);

            CellReader reader = new CellReader(host, data, s.module, s.cursor);
            long now = SystemClock.uptimeMillis();
            boolean changed = s.scanner.update(reader, s.mode, now);

            if (!s.replayed && !s.detectedReplay) {
                Long ts = reader.timestampMs(s.cursor);
                if (ts != null) {
                    long wall = System.currentTimeMillis();
                    if (s.firstTsSampleWallMs < 0) {
                        s.firstTsSampleWallMs = wall;
                        s.firstTsSampleLogMs = ts;
                    }
                    if (inferReplayFromTimestamps(wall, ts, s.firstTsSampleWallMs, s.firstTsSampleLogMs)) {
                        s.detectedReplay = true;
                        s.scanner.setSessionMeta("回放扫描", 0L, System::currentTimeMillis);
                    }
                }
            }
            boolean isReplay = s.replayed || s.detectedReplay;
            boolean hasPostFlightSignal = s.flightMinKey <= 0 || s.cursor > s.flightMinKey;
            boolean wasCollecting = flightGate.isCollecting();
            FlightGate.Decision d = flightGate.evaluate(
                    s.scanner.rat(),
                    NetworkIdEngine.nrCellKey(s.scanner.cell()),
                    isReplay,
                    now,
                    hasPostFlightSignal);

            if (changed) {
                publish(s, d);
                worker.removeCallbacks(s.followUp);
                worker.postDelayed(s.followUp, 350);
                worker.postDelayed(s.followUp, 1000);
                worker.postDelayed(s.followUp, 2500);
                worker.postDelayed(s.followUp, 5000);
                worker.postDelayed(s.followUp, 8000);
                worker.postDelayed(s.followUp, 10_000);
            }

            boolean justFinished = wasCollecting && d.state == FlightGate.State.READY;
            if (retry && !changed && !s.scanner.incomplete()
                    && d.state != FlightGate.State.COLLECTING && !justFinished) {
                return;
            }

            boolean completed = true;
            if (changed || retry || d.state == FlightGate.State.COLLECTING || justFinished || s.scanner.due(now)) {
                boolean wantDeep = changed || retry || d.state == FlightGate.State.COLLECTING || justFinished;
                completed = s.scanner.scan(reader, now, wantDeep,
                        () -> s.active(data), () -> hostPrintPending.get() > 0);
            }
            if (!s.active(data)) return;
            publish(s, d);
            if (d.state == FlightGate.State.COLLECTING && s.active(data)) {
                worker.removeCallbacks(s.gateTick);
                worker.postDelayed(s.gateTick, Math.max(200L, d.nextTickDelayMs));
            }
            if (!completed && s.active(data)) {
                worker.removeCallbacks(s.refresh);
                worker.postDelayed(s.refresh, 200);
            }
        } catch (Throwable t) {
            reportFailure(t);
        }
    }

    private void detail(Session s, long key, String body, int maxLines) {
        try {
            Object data = s.source.get();
            if (!s.active(data)) return;
            CellReader reader = new CellReader(host, data, s.module, s.cursor);
            if (s.scanner.acceptDetail(reader, key, body, maxLines)) {
                boolean isReplay = s.replayed || s.detectedReplay;
                boolean hasPostFlightSignal = s.flightMinKey <= 0 || s.cursor > s.flightMinKey;
                FlightGate.Decision d = flightGate.evaluate(
                        s.scanner.rat(),
                        NetworkIdEngine.nrCellKey(s.scanner.cell()),
                        isReplay,
                        SystemClock.uptimeMillis(),
                        hasPostFlightSignal);
                publish(s, d);
            }
        } catch (Throwable t) {
            reportFailure(t);
        }
    }

    private void publish(Session s, FlightGate.Decision d) {
        if (session != s || sessionSeq.get() != s.genId) return;
        ResultSnapshot result = s.scanner.result();
        NetworkIdEngine.CellContext cell = s.scanner.cell();
        String rat = s.scanner.rat();
        boolean isReplay = s.replayed || s.detectedReplay;
        boolean sufficientNr = result != null && result.hasSufficientNrSignaling(rat);
        boolean truncatedNr = result != null && result.hasTruncatedNrSignaling;
        boolean hideNr = d != null && d.hideNrVendor(sufficientNr);
        String placeholder = d != null ? d.placeholder(sufficientNr, truncatedNr) : null;
        String detailNote = d != null ? d.detailNote(result != null && result.nrVendor != null, sufficientNr, truncatedNr) : null;
        String suffix = d != null ? d.vendorSuffix() : null;

        if (!hideNr && result != null && historyStore.record(result, cell, rat, isReplay, System.currentTimeMillis())) {
            persistHistory();
        }

        main.post(() -> {
            try {
                if (session != s || sessionSeq.get() != s.genId) return;
                if (!enabled.get() || !s.active(s.source.get())) {
                    stopSession();
                    return;
                }
                panel.update(result, cell, rat, isReplay, s.startedWallMs,
                        hideNr, placeholder, detailNote, suffix);
            } catch (Throwable t) {
                reportFailure(t);
            }
        });
    }

    void showDetails(Context context) {
        try {
            Session s = session;
            if (s != null && !s.active(s.source.get())) stopSession();
            panel.show(context);
        } catch (Throwable t) {
            reportFailure(t);
        }
    }

    private void clearCache() {
        Session s = session;
        Object data = s == null ? null : s.source.get();
        boolean rescan = s != null && s.active(data);
        int mod = s != null ? s.module : 0;
        long cur = s != null ? s.cursor : 0L;
        String md = s != null ? s.mode : "";
        boolean rep = s != null && (s.replayed || s.detectedReplay);
        stopSession();
        worker.post(() -> flightGate.reset());
        if (rescan) {
            Session fresh = new Session(data, mod, cur, md, rep, 0L);
            session = fresh;
            worker.post(fresh.refresh);
        }
    }

    private void setHistoryPersistence(boolean persist) {
        historyStore.setPersistenceEnabled(persist);
        Context app = appContext;
        if (app == null) return;
        try {
            SharedPreferences.Editor ed = app.getSharedPreferences(NetworkIdPanel.PREFS, Context.MODE_PRIVATE).edit();
            ed.putBoolean(NetworkIdPanel.KEY_HISTORY_PERSIST, persist);
            if (!persist) ed.remove(NetworkIdPanel.KEY_HISTORY_DATA);
            else ed.putString(NetworkIdPanel.KEY_HISTORY_DATA, historyStore.exportSerialized());
            ed.apply();
        } catch (Throwable ignored) {
        }
    }

    private void clearHistory() {
        historyStore.clear();
        Context app = appContext;
        if (app == null) return;
        try {
            app.getSharedPreferences(NetworkIdPanel.PREFS, Context.MODE_PRIVATE)
                    .edit().remove(NetworkIdPanel.KEY_HISTORY_DATA).apply();
        } catch (Throwable ignored) {
        }
    }

    private void persistHistory() {
        if (!historyStore.isPersistenceEnabled()) return;
        Context app = appContext;
        if (app == null) return;
        try {
            app.getSharedPreferences(NetworkIdPanel.PREFS, Context.MODE_PRIVATE)
                    .edit().putString(NetworkIdPanel.KEY_HISTORY_DATA, historyStore.exportSerialized()).apply();
        } catch (Throwable ignored) {
        }
    }

    private void scheduleAutoUpdateCheck(Context app) {
        if (moduleVersion == null || moduleVersion.isEmpty()) return;
        SharedPreferences prefs;
        String cached;
        long lastCheck;
        try {
            prefs = app.getSharedPreferences(NetworkIdPanel.PREFS, Context.MODE_PRIVATE);
            cached = prefs.getString(KEY_UPDATE_LATEST, null);
            if (UpdateChecker.isNewer(cached, moduleVersion)) {
                panel.setAvailableUpdate(cached);
            } else if (cached != null) {
                prefs.edit().remove(KEY_UPDATE_LATEST).apply();
            }
            lastCheck = prefs.getLong(KEY_UPDATE_LAST_CHECK, 0L);
        } catch (Throwable ignored) {
            return;
        }
        if (!UpdateChecker.shouldAutoCheck(lastCheck, System.currentTimeMillis())
                || !autoUpdateScheduled.compareAndSet(false, true)) {
            return;
        }
        main.postDelayed(() -> {
            Thread t = new Thread(() -> {
                try {
                    prefs.edit().putLong(KEY_UPDATE_LAST_CHECK, System.currentTimeMillis()).apply();
                    UpdateChecker.ReleaseInfo info = UpdateChecker.fetchLatest(moduleVersion);
                    if (info != null && UpdateChecker.isNewer(info.version, moduleVersion)) {
                        boolean toast = !info.version.equals(prefs.getString(KEY_UPDATE_NOTIFIED, null));
                        SharedPreferences.Editor ed = prefs.edit().putString(KEY_UPDATE_LATEST, info.version);
                        if (toast) ed.putString(KEY_UPDATE_NOTIFIED, info.version);
                        ed.apply();
                        main.post(() -> {
                            panel.setAvailableUpdate(info.version);
                            if (toast && enabled.get()) {
                                Toast.makeText(app,
                                        "NSG 网络识别发现新版本 v" + info.version + "，请在「网络识别」中更新",
                                        Toast.LENGTH_LONG).show();
                            }
                        });
                    } else if (info != null) {
                        prefs.edit().remove(KEY_UPDATE_LATEST).apply();
                        main.post(() -> panel.setAvailableUpdate(null));
                    }
                } catch (Throwable ignored) {
                }
            }, "nsg-netid-update");
            t.setDaemon(true);
            t.setPriority(Thread.MIN_PRIORITY);
            t.start();
        }, 3_000L);
    }

    private void openUpdater(Context context) {
        if (context == null) return;
        try {
            context.getSharedPreferences(NetworkIdPanel.PREFS, Context.MODE_PRIVATE)
                    .edit().putLong(KEY_UPDATE_LAST_CHECK, System.currentTimeMillis()).apply();
        } catch (Throwable ignored) {
        }
        Intent intent = new Intent();
        intent.setComponent(new ComponentName(UpdateChecker.MODULE_PACKAGE, UpdateChecker.UPDATE_ACTIVITY));
        if (!(context instanceof Activity)) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        try {
            context.startActivity(intent);
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(context, "无法打开更新页面，请确认「NSG 网络识别」模块已安装", Toast.LENGTH_LONG).show();
        }
    }

    private void openExporter(Context context, ExportSample sample) {
        if (context == null || sample == null) return;
        Intent intent = new Intent();
        intent.setComponent(new ComponentName(UpdateChecker.MODULE_PACKAGE, UpdateChecker.EXPORT_ACTIVITY));
        intent.putExtra("sanitized_json", sample.toJson());
        intent.putExtra("sanitized_summary", sample.formatReadableSummary());
        intent.putExtra("suggested_name", "nsg-network-sample-" + (sample.rat.isEmpty() ? "unknown" : sample.rat));
        if (!(context instanceof Activity)) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        try {
            context.startActivity(intent);
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(context, "无法打开导出界面，请确认「NSG 网络识别」模块已安装（可使用「复制脱敏摘要」）", Toast.LENGTH_LONG).show();
        }
    }

    private void reportFailure(Throwable t) {
        if (!readFailureLogged) {
            readFailureLogged = true;
            Log.w(TAG, "Unable to refresh identification", t);
        }
    }
}
