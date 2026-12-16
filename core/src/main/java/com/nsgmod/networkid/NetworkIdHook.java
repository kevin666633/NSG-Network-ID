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

import java.lang.ref.WeakReference;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import io.github.libxposed.api.XposedInterface;

/** Reads NSG data independently of the visibility of the header bar. */
public final class NetworkIdHook {
    private static final String TAG = "NSGNetworkId";
    private static final String KEY_UPDATE_LAST_CHECK = "update_last_check_ms";
    private static final String KEY_UPDATE_LATEST = "update_latest_version";
    private static final String KEY_UPDATE_NOTIFIED = "update_notified_version";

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
    private final FlightGate flightGate = new FlightGate();
    private volatile Session session;
    private volatile Context appContext;
    private boolean airplaneObserverRegistered;
    private long flightMinKey;
    private volatile boolean readFailureLogged;
    private final AtomicInteger hostPrintPending = new AtomicInteger();
    private final AtomicBoolean autoUpdateScheduled = new AtomicBoolean();

    /** Replace the entire session on SIM changes, replay rewinds or cache clearing. */
    private final class Session {
        final WeakReference<Object> source;
        final int module;
        final boolean replayed;
        final NetworkScanner scanner = new NetworkScanner(host);
        final Runnable refresh = () -> read(this, false);
        final Runnable followUp = () -> read(this, true);
        final Runnable gateTick = () -> read(this, true);
        volatile long cursor;
        volatile String mode;
        volatile boolean detectedReplay;

        Session(Object data, int module, long cursor, String mode, boolean replayed) {
            source = new WeakReference<>(data);
            this.module = module;
            this.cursor = cursor;
            this.mode = mode;
            this.replayed = replayed;
        }

        boolean active(Object data) {
            return this == session && data != null && data == source.get()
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
        this.panel = new NetworkIdPanel(this::clearCache, this.moduleVersion, this::openUpdater);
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
                            worker.post(() -> detail(s, key, (String) result));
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
                ensureAirplaneObserver(root.getContext());
            }

            Session s = session;
            if (s == null || s.source.get() != data || module != s.module || cursor < s.cursor) {
                boolean isRewind = s != null && s.source.get() == data && cursor < s.cursor;
                boolean sourceChanged = s != null && s.source.get() != data;
                stopSession();
                if (sourceChanged) {
                    worker.post(() -> flightMinKey = 0L);
                }
                s = new Session(data, module, cursor, host.rat(), isRewind);
                session = s;
            } else {
                s.mode = host.rat();
                s.cursor = cursor;
            }
            // At high refresh rates keep only the latest pending header tick.
            worker.removeCallbacks(s.refresh);
            worker.post(s.refresh);
        } catch (Throwable t) {
            reportFailure(t);
        }
    }

    private void ensureAirplaneObserver(Context context) {
        if (context == null || airplaneObserverRegistered) return;
        Context app = context.getApplicationContext();
        if (app == null) app = context;
        appContext = app;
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
            long minKey = (s != null && s.cursor > 0) ? s.cursor : 0L;
            flightMinKey = minKey;
            if (s != null) {
                s.scanner.resetForFlight(minKey);
                if (s.active(s.source.get())) {
                    FlightGate.Decision d = flightGate.evaluate(
                            s.scanner.rat(),
                            NetworkIdEngine.nrCellKey(s.scanner.cell()),
                            s.replayed || s.detectedReplay,
                            now);
                    publish(s, d);
                }
            }
        } else if (!on && !wasAwaiting && flightGate.isAwaitingCamp()) {
            if (s != null && s.active(s.source.get())) {
                FlightGate.Decision d = flightGate.evaluate(
                        s.scanner.rat(),
                        NetworkIdEngine.nrCellKey(s.scanner.cell()),
                        s.replayed || s.detectedReplay,
                        now);
                publish(s, d);
            }
        }
    }

    private void stopSession() {
        session = null;
        worker.removeCallbacksAndMessages(null);
        panel.reset();
    }

    private void read(Session s, boolean retry) {
        try {
            pollAirplaneMode();
            Object data = s.source.get();
            if (!s.active(data)) return;
            if (flightMinKey > 0) s.scanner.setMinScanKey(flightMinKey);

            CellReader reader = new CellReader(host, data, s.module, s.cursor);
            long now = SystemClock.uptimeMillis();
            boolean changed = s.scanner.update(reader, s.mode, now);

            if (!s.replayed && !s.detectedReplay) {
                Long ts = reader.timestampMs(s.cursor);
                if (ts != null && Math.abs(System.currentTimeMillis() - ts) > 60_000L) {
                    s.detectedReplay = true;
                }
            }
            boolean isReplay = s.replayed || s.detectedReplay;
            boolean wasCollecting = flightGate.isCollecting();
            FlightGate.Decision d = flightGate.evaluate(
                    s.scanner.rat(),
                    NetworkIdEngine.nrCellKey(s.scanner.cell()),
                    isReplay,
                    now);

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

    private void detail(Session s, long key, String body) {
        try {
            Object data = s.source.get();
            if (!s.active(data)) return;
            CellReader reader = new CellReader(host, data, s.module, s.cursor);
            if (s.scanner.acceptDetail(reader, key, body)) {
                FlightGate.Decision d = flightGate.evaluate(
                        s.scanner.rat(),
                        NetworkIdEngine.nrCellKey(s.scanner.cell()),
                        s.replayed || s.detectedReplay,
                        SystemClock.uptimeMillis());
                publish(s, d);
            }
        } catch (Throwable t) {
            reportFailure(t);
        }
    }

    private void publish(Session s, FlightGate.Decision d) {
        if (session != s) return;
        ResultSnapshot result = s.scanner.result();
        String rat = s.scanner.rat();
        boolean sufficientNr = result != null && result.hasSufficientNrSignaling(rat);
        boolean truncatedNr = result != null && result.hasTruncatedNrSignaling;
        boolean hideNr = d != null && d.hideNrVendor(sufficientNr);
        String placeholder = d != null ? d.placeholder(sufficientNr, truncatedNr) : null;
        String detailNote = d != null ? d.detailNote(result != null && result.nrVendor != null, sufficientNr, truncatedNr) : null;
        String suffix = d != null ? d.vendorSuffix() : null;
        main.post(() -> {
            try {
                if (session != s) return;
                if (!enabled.get() || !s.active(s.source.get())) {
                    stopSession();
                    return;
                }
                panel.update(result, rat, hideNr, placeholder, detailNote, suffix);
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
        stopSession();
        worker.post(() -> {
            flightGate.reset();
            flightMinKey = 0L;
        });
        if (rescan) {
            Session fresh = new Session(data, s.module, s.cursor, s.mode, s.replayed || s.detectedReplay);
            session = fresh;
            worker.post(fresh.refresh);
        }
    }

    private void scheduleAutoUpdateCheck(Context app) {
        if (moduleVersion == null || moduleVersion.isEmpty()) return;
        SharedPreferences prefs;
        try {
            prefs = app.getSharedPreferences(NetworkIdPanel.PREFS, Context.MODE_PRIVATE);
        } catch (Throwable ignored) {
            return;
        }
        String cached = prefs.getString(KEY_UPDATE_LATEST, null);
        if (UpdateChecker.isNewer(cached, moduleVersion)) {
            panel.setAvailableUpdate(cached);
        } else if (cached != null) {
            prefs.edit().remove(KEY_UPDATE_LATEST).apply();
        }
        long lastCheck = prefs.getLong(KEY_UPDATE_LAST_CHECK, 0L);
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

    private void reportFailure(Throwable t) {
        if (!readFailureLogged) {
            readFailureLogged = true;
            Log.w(TAG, "Unable to refresh identification", t);
        }
    }
}
