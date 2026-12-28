package com.xgimi.dynamicengine;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;

import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

public final class DynamicEngineService extends Service {
    private static final String TAG = "XgimiDynService";
    private static final String CHANNEL_ID = "xgimi_dynamic_engine";
    private static final int NOTIF_ID = 3101;

    public static final String ACTION_START = "com.xgimi.dynamicengine.START";
    public static final String ACTION_STOP = "com.xgimi.dynamicengine.STOP";
    public static final String ACTION_TOGGLE_PANEL = "com.xgimi.dynamicengine.TOGGLE_PANEL";
    public static final String ACTION_TOGGLE_HUD = "com.xgimi.dynamicengine.TOGGLE_HUD";
    public static final String ACTION_TOGGLE_BYPASS = "com.xgimi.dynamicengine.TOGGLE_BYPASS";

    private static final long TICK_STEADY_MS = 33L;
    private static final long TICK_FADE_MS = 25L;
    private static final int MAX_TRANSIENT_CAPTURE_FAILS = 3;

    private static final int HW_MIN_LASER = XgimiHardwareBridge.FINE_MIN_LASER;
    private static final int FFTB_ENTRY_FRAMES = 5;
    private static final int MICRO_LSB_DEADBAND = 1;
    private static final int DARK_ZONE_LSB_DEADBAND = 3;
    private static final int MIN_SANE_CEILING_LASER = 300;
    private static final long LASER_PHASE_LEAD_MS = 10L;
    private static final int RECENT_LASER_SLOTS = 16;
    private static final long RECENT_LASER_WINDOW_MS = 4500L;

    private static final ReentrantLock HARDWARE_LOOP_LOCK = new ReentrantLock();
    private static final AtomicBoolean SHUTDOWN_REQUESTED = new AtomicBoolean(false);
    private static volatile DynamicEngineService sInstance;

    public static final class TelemetrySnapshot {
        public boolean serviceRunning;
        public boolean halDisplayReady;
        public boolean halTvReady;
        public boolean halLutReady;
        public boolean vssOpen;
        public String vssBackend = "none";
        public String lastError = "";

        public boolean isHdr;
        public int hdrType;
        public int hdrFormat;
        public int pictureMode;
        public int hdrDyTone;

        public int ceilingLaser = 1000;
        public int appliedLaser = 1000;
        public int effectiveFloorLaser = 25;
        public double targetOpticalRatio = 1.0;
        public double intraSceneScatterNits = 0.0;
        public int[] hwCurrentRgb;
        public float systemTempC = -1f;
        public boolean tempUltraHigh;
        public int lensDispMode = -1;
        public int simContrastToePct = ConfigStore.DEFAULT_SIM_CONTRAST_TOE_PCT;
        public int screenInches = ConfigStore.DEFAULT_SCREEN_INCHES;
        public int viewingDistanceCm = ConfigStore.DEFAULT_VIEW_DIST_CM;

        public boolean lutCompActive;
        public double linearGain = 1.0;
        public double effectiveMaxGain = 7.2;
        public double effectiveKnee = 0.90;
        public int[] lutSamples = new int[5];
        public int[] lutCurve17 = new int[BleProtocol.LUT_CURVE_POINTS];

        public String fftbState = "ARM";
        public boolean laserBlanked;
        public int maxRgb;
        public int letterboxTopRows;
        public int letterboxBottomRows;

        public double linearAplPct;
        public double p90Pct;
        public double p995Pct;
        public boolean fastCutActive;
        public boolean bypassActive;
        public float loopLatencyMs;
        public long timestampMs;
    }

    public static final AtomicReference<TelemetrySnapshot> TELEMETRY =
            new AtomicReference<>(new TelemetrySnapshot());

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicInteger bypassPacked = new AtomicInteger(0);
    private volatile AtomicBoolean activeLoopToken;
    private volatile Thread workerThread;

    private ConfigStore configStore;
    private volatile ConfigStore.Settings activeSettings;
    private OverlayController overlay;

    private final JointLaserGammaEngine jointEngine = new JointLaserGammaEngine();
    private final FftbEngine fftbEngine = new FftbEngine();
    private final FrameMetrics metrics = new FrameMetrics();

    private int baselineCeilingLaser = 1000;
    private int baselineGammaLevel = -1;
    private boolean baselineGammaWasHdr = false;
    private int lastAppliedLaser = -1;
    private int lastWrittenLaserForGuard = -1;
    private final int[] recentLaserLevels = new int[RECENT_LASER_SLOTS];
    private final long[] recentLaserTimesMs = new long[RECENT_LASER_SLOTS];
    private int recentLaserHead = 0;

    private boolean hasAppliedLut = false;
    private final char[] lastAppliedBaseLut = new char[256];
    private final int[] invAppliedLutRgb768 = new int[768];
    private final char[] trimRLut = new char[256];
    private final char[] trimGLut = new char[256];
    private final char[] trimBLut = new char[256];
    private int lastAppliedTrimHash = -1;
    private double lastAppliedGain = 1.0;
    private double lastAppliedKnee = 0.90;
    private boolean lastAppliedLutComp = false;
    private int lastAppliedShadow = -1;
    private int lastAppliedToePct = -1;
    private int lastAppliedEngineMode = -1;
    private int lastAppliedIrisMode = -1;
    private int lastAppliedPeakNits = -1;
    private int lastAppliedNativeCr = -1;
    private int lastAppliedAnsiCr = -1;
    private int lastAppliedLaserCurve = -1;
    private int lastAppliedLensDispMode = -1;

    private int lastResumeLaser = 200;
    private boolean laserGateNeedsOpenRetry = false;

    public boolean isBypassActive() { return (bypassPacked.get() & 1) != 0; }

    public static boolean getLiveBypassState() {
        DynamicEngineService live = sInstance;
        return (live != null) ? live.isBypassActive() : TELEMETRY.get().bypassActive;
    }

    public void setBypassActive(boolean b) {
        while (true) {
            int cur = bypassPacked.get();
            boolean curActive = (cur & 1) != 0;
            if (curActive == b) return;
            int nextEpoch = ((cur >>> 1) + 1) & 0x3FFFFFFF;
            int next = (nextEpoch << 1) | (b ? 1 : 0);
            if (bypassPacked.compareAndSet(cur, next)) return;
        }
    }

    public void toggleBypassAtomic() {
        while (true) {
            int cur = bypassPacked.get();
            boolean nextActive = (cur & 1) == 0;
            int nextEpoch = ((cur >>> 1) + 1) & 0x3FFFFFFF;
            int next = (nextEpoch << 1) | (nextActive ? 1 : 0);
            if (bypassPacked.compareAndSet(cur, next)) return;
        }
    }

    private boolean isWorkerActive() {
        AtomicBoolean tok = activeLoopToken;
        Thread t = workerThread;
        return tok != null && tok.get() && t != null && t.isAlive();
    }

    private static void dispatchServiceIntent(Context ctx, Intent i) {
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                ctx.startForegroundService(i);
            } else {
                ctx.startService(i);
            }
        } catch (Throwable t) {
            Log.w(TAG, "dispatchServiceIntent failed: " + t.getMessage());
        }
    }

    public static void syncFromConfig(Context ctx) {
        ConfigStore store = new ConfigStore(ctx);
        ConfigStore.Settings cfg = store.load();
        DynamicEngineService live = sInstance;
        if (cfg.enabled && live != null && live.isWorkerActive()) {
            live.applyLiveSettings(cfg);
            return;
        }
        if (!cfg.enabled && live == null && !store.isHardwareSessionDirty()) {
            return;
        }
        Intent i = new Intent(ctx, DynamicEngineService.class);
        i.setAction(cfg.enabled ? ACTION_START : ACTION_STOP);
        dispatchServiceIntent(ctx, i);
    }

    public static void reloadLiveSettings(Context ctx, ConfigStore.Settings cfg) {
        DynamicEngineService live = sInstance;
        if (live != null && live.isWorkerActive() && cfg.enabled) {
            live.applyLiveSettings(cfg);
        } else if (cfg.enabled) {
            syncFromConfig(ctx);
        }
    }

    public static void toggleBypass(Context ctx) {
        DynamicEngineService live = sInstance;
        if (live != null && live.isWorkerActive()) {
            live.toggleBypassAtomic();
            BleRemoteServer.notifyImmediateStateChange();
            return;
        }
        Intent i = new Intent(ctx, DynamicEngineService.class);
        i.setAction(ACTION_TOGGLE_BYPASS);
        dispatchServiceIntent(ctx, i);
    }

    public static void setBypassFromRemote(Context ctx, boolean active) {
        DynamicEngineService live = sInstance;
        if (live != null) {
            live.setBypassActive(active);
            live.refreshOverlayIfVisible();
            BleRemoteServer.notifyImmediateStateChange();
        }
    }

    public static boolean isOverlayPanelOpen() {
        DynamicEngineService live = sInstance;
        return live != null && live.overlay != null && live.overlay.isPanelVisible();
    }

    public static void refreshOverlayLabelsIfOpen() {
        DynamicEngineService live = sInstance;
        if (live != null) {
            live.refreshOverlayIfVisible();
        }
    }

    private void refreshOverlayIfVisible() {
        if (overlay != null && overlay.isPanelVisible()) {
            overlay.refreshPanelIfVisible();
        }
    }

    public static void toggleHud(Context ctx) {
        ConfigStore store = new ConfigStore(ctx);
        ConfigStore.Settings cfg = store.update(s -> s.hudEnabled = !s.hudEnabled);
        DynamicEngineService live = sInstance;
        if (live != null) {
            live.applyLiveSettings(cfg);
            return;
        }
        if (cfg.enabled) {
            Intent i = new Intent(ctx, DynamicEngineService.class);
            i.setAction(ACTION_TOGGLE_HUD);
            dispatchServiceIntent(ctx, i);
        }
    }

    public static void toggleOverlayPanel(Context ctx) {
        DynamicEngineService live = sInstance;
        if (live != null && live.overlay != null) {
            live.overlay.togglePanel();
            return;
        }
        Intent i = new Intent(ctx, DynamicEngineService.class);
        i.setAction(ACTION_TOGGLE_PANEL);
        dispatchServiceIntent(ctx, i);
    }

    static void markShutdownRequested() {
        SHUTDOWN_REQUESTED.set(true);
    }

    static void clearShutdownRequested() {
        SHUTDOWN_REQUESTED.set(false);
    }

    static void performCoordinatedSafetyRestore(Context appCtx, boolean shuttingDown) {
        if (shuttingDown) {
            SHUTDOWN_REQUESTED.set(true);
        } else if (SHUTDOWN_REQUESTED.get()) {
            return;
        }
        ConfigStore store = new ConfigStore(appCtx);
        ConfigStore.Settings cfg = store.load();
        DynamicEngineService live = sInstance;
        if (shuttingDown && live != null) {
            Thread running = live.workerThread;
            live.stopLoopAsync(true, false, false);
            if (running != null && running != Thread.currentThread()) {
                try {
                    running.join(1500L);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
        }
        if (shuttingDown) {
            WebRemoteServer.stop();
        }
        if (!shuttingDown && cfg.enabled) {
            if (live == null || !live.isWorkerActive()) {
                HARDWARE_LOOP_LOCK.lock();
                try {
                    XgimiHardwareBridge bridge = new XgimiHardwareBridge();
                    try {
                        bridge.connect();
                        if (bridge.getScreenOnOffState() != 1) {
                            if (!bridge.setLaserOutputEnabled(true)) {
                                bridge.connect();
                                bridge.setLaserOutputEnabled(true);
                            }
                        }
                    } finally {
                        bridge.disconnect();
                    }
                } finally {
                    HARDWARE_LOOP_LOCK.unlock();
                }
            }
            if (!SHUTDOWN_REQUESTED.get()) {
                syncFromConfig(appCtx);
            }
            return;
        }
        boolean locked = false;
        try {
            if (shuttingDown) {
                try {
                    locked = HARDWARE_LOOP_LOCK.tryLock(1500L, TimeUnit.MILLISECONDS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
                if (!locked) {
                    Log.w(TAG, "Shutdown safety restore skipped HAL write: worker lock still held");
                    return;
                }
            } else {
                HARDWARE_LOOP_LOCK.lock();
                locked = true;
            }
            XgimiHardwareBridge bridge = new XgimiHardwareBridge();
            try {
                bridge.connect();
                if (bridge.getScreenOnOffState() != 1) {
                    if (!bridge.setLaserOutputEnabled(true)) {
                        bridge.connect();
                        bridge.setLaserOutputEnabled(true);
                    }
                }
                if (store.isHardwareSessionDirty()) {
                    if (bridge.isLutReady()) {
                        bridge.restoreIdentityLutOnly();
                    }
                    if (bridge.isDisplayReady()) {
                        int restoreLaser = Math.max(MIN_SANE_CEILING_LASER,
                                store.getSavedCeilingLaser(bridge.getMaxLaser()));
                        bridge.setLaserLevel(Math.min(bridge.getMaxLaser(), restoreLaser));
                    }
                    store.markHardwareSessionClean();
                }
            } finally {
                bridge.disconnect();
            }
        } finally {
            if (locked) {
                HARDWARE_LOOP_LOCK.unlock();
            }
        }
    }

    public static void onAccessibilityUnbound() {
        DynamicEngineService live = sInstance;
        if (live != null && live.overlay != null) {
            live.overlay.onAccessibilityUnbound();
        }
    }

    private void applyLiveSettings(ConfigStore.Settings next) {
        ConfigStore.Settings copy = next.copy();
        activeSettings = copy;
        if (overlay != null) {
            overlay.setCachedSettings(copy);
            overlay.setHudVisible(copy.enabled && copy.hudEnabled);
            if (overlay.isPanelVisible()) {
                overlay.refreshPanelIfVisible();
            }
        }
        BleRemoteServer.notifyImmediateStateChange();
    }

    @Override
    public void onCreate() {
        super.onCreate();
        sInstance = this;
        configStore = new ConfigStore(this);
        activeSettings = configStore.load();
        ensureNotificationChannel();
        BleRemoteServer.ensureStarted(this);
        WebRemoteServer.ensureStarted(this);
        overlay = new OverlayController(this, configStore, new OverlayController.Callback() {
            @Override
            public void onConfigChanged() {
                ConfigStore.Settings next = configStore.load();
                activeSettings = next;
                overlay.setCachedSettings(next);
                if (next.enabled) {
                    startForeground(NOTIF_ID, buildNotification("LUMINAengine v2.0 Active — Calibrated Laser + 12-bit LUT + FFTB + BLE"));
                    startLoop();
                    overlay.setHudVisible(next.hudEnabled);
                } else {
                    overlay.setHudVisible(false);
                    boolean keepForPanel = overlay.isPanelVisible();
                    stopLoopAsync(false, true, !keepForPanel);
                    if (keepForPanel) {
                        stopForeground(STOP_FOREGROUND_REMOVE);
                    }
                }
                BleRemoteServer.notifyImmediateStateChange();
            }

            @Override
            public void onHudToggled(boolean enabled) {
                ConfigStore.Settings next = configStore.load();
                activeSettings = next;
                overlay.setCachedSettings(next);
                overlay.setHudVisible(next.enabled && enabled);
                BleRemoteServer.notifyImmediateStateChange();
            }

            @Override
            public void onPanelClosed() {
                BleRemoteServer.notifyImmediateStateChange();
                ConfigStore.Settings cur = activeSettings;
                if ((cur == null || !cur.enabled) && !isWorkerActive()) {
                    stopForeground(STOP_FOREGROUND_REMOVE);
                    stopSelf();
                }
            }
        });
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = (intent != null) ? intent.getAction() : null;
        ConfigStore.Settings loaded = configStore.load();
        activeSettings = loaded;
        if (overlay != null) {
            overlay.setCachedSettings(loaded);
        }

        startForeground(NOTIF_ID, buildNotification("LUMINAengine v2.0 Active — Calibrated Laser + 12-bit LUT + FFTB + BLE"));

        if (ACTION_TOGGLE_PANEL.equals(action)) {
            if (loaded.enabled) {
                overlay.togglePanel();
                startLoop();
                overlay.setHudVisible(loaded.hudEnabled);
                return START_STICKY;
            }
            if (overlay.canDrawOverlays()) {
                overlay.togglePanel();
                stopForeground(STOP_FOREGROUND_REMOVE);
                if (!overlay.isPanelVisible()) {
                    stopSelf();
                }
            } else {
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelf();
            }
            return START_NOT_STICKY;
        }

        if (ACTION_TOGGLE_HUD.equals(action)) {
            if (!loaded.enabled) {
                overlay.setHudVisible(false);
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelf();
                return START_NOT_STICKY;
            }
            startLoop();
            overlay.setHudVisible(loaded.hudEnabled);
            return START_STICKY;
        }

        if (ACTION_TOGGLE_BYPASS.equals(action)) {
            if (!loaded.enabled) {
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelf();
                return START_NOT_STICKY;
            }
            startLoop();
            overlay.setHudVisible(loaded.hudEnabled);
            toggleBypassAtomic();
            BleRemoteServer.notifyImmediateStateChange();
            return START_STICKY;
        }

        if (ACTION_STOP.equals(action) || !loaded.enabled) {
            stopLoopAsync(true, true, true);
            return START_NOT_STICKY;
        }

        startLoop();
        overlay.setHudVisible(loaded.hudEnabled);
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        if (sInstance == this) {
            sInstance = null;
        }
        if (overlay != null) {
            overlay.hidePanel();
            overlay.setHudVisible(false);
        }
        Thread workerToJoin = workerThread;
        stopLoopAsync(true, false, false);
        if (workerToJoin != null && workerToJoin != Thread.currentThread()) {
            try {
                workerToJoin.join(800L);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private synchronized void startLoop() {
        if (isWorkerActive()) return;
        AtomicBoolean prevTok = activeLoopToken;
        if (prevTok != null) prevTok.set(false);
        Thread prevT = workerThread;
        if (prevT != null) prevT.interrupt();

        final AtomicBoolean token = new AtomicBoolean(true);
        activeLoopToken = token;
        Thread next = new Thread(() -> runControlLoop(token), "DynEngineLoop");
        workerThread = next;
        next.start();
    }

    private synchronized void stopLoopAsync(
            boolean hidePanelToo,
            boolean ensureRestoreIfIdle,
            final boolean stopServiceWhenRestored
    ) {
        AtomicBoolean cur = activeLoopToken;
        activeLoopToken = null;
        if (cur != null) cur.set(false);
        Thread t = workerThread;
        workerThread = null;

        if (overlay != null) {
            overlay.setHudVisible(false);
            if (hidePanelToo) overlay.hidePanel();
        }

        if (t != null && t.isAlive()) {
            t.interrupt();
            if (stopServiceWhenRestored) {
                final Thread waitTarget = t;
                new Thread(() -> {
                    try { waitTarget.join(2500L); } catch (InterruptedException ignored) {}
                    finishStopOnMainIfStillDisabled();
                }, "DynStopWaiter").start();
            }
        } else if (ensureRestoreIfIdle) {
            new Thread(() -> {
                HARDWARE_LOOP_LOCK.lock();
                try {
                    if (activeLoopToken == null) {
                        XgimiHardwareBridge hw = new XgimiHardwareBridge();
                        try {
                            hw.connect();
                            int fallbackLaser = configStore.isHardwareSessionDirty()
                                    ? Math.max(MIN_SANE_CEILING_LASER,
                                            configStore.getSavedCeilingLaser(hw.getMaxLaser()))
                                    : resolveCleanCeilingLaser(hw, hw.refreshDisplayBounds());
                            fallbackLaser = Math.min(hw.getMaxLaser(), fallbackLaser);
                            if (hw.isDisplayReady()) {
                                ensureLaserGateOpen(hw);
                                hw.setLaserLevel(fallbackLaser);
                            }
                            if (hw.isLutReady()) {
                                hw.restoreIdentityLutOnly();
                            }
                            configStore.markHardwareSessionClean();
                        } catch (Throwable err) {
                            Log.w(TAG, "Standalone restore err: " + err.getMessage());
                        } finally {
                            hw.disconnect();
                        }
                    }
                } finally {
                    HARDWARE_LOOP_LOCK.unlock();
                }
                if (stopServiceWhenRestored) {
                    finishStopOnMainIfStillDisabled();
                }
            }, "DynStandaloneRestore").start();
        } else if (stopServiceWhenRestored) {
            finishStopOnMainIfStillDisabled();
        }

        TelemetrySnapshot snap = new TelemetrySnapshot();
        snap.serviceRunning = false;
        snap.bypassActive = isBypassActive();
        snap.timestampMs = SystemClock.elapsedRealtime();
        TELEMETRY.set(snap);
        if (overlay != null && overlay.isPanelVisible()) {
            overlay.updateTelemetry(snap);
        }
        BleRemoteServer.notifyImmediateStateChange();
    }

    private void finishStopOnMainIfStillDisabled() {
        mainHandler.post(() -> {
            ConfigStore.Settings cur = activeSettings;
            if ((cur == null || !cur.enabled) && !isWorkerActive()) {
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelf();
            }
        });
    }

    private void recordRecentLaserWrite(int laser) {
        long now = SystemClock.elapsedRealtime();
        lastWrittenLaserForGuard = laser;
        recentLaserLevels[recentLaserHead] = laser;
        recentLaserTimesMs[recentLaserHead] = now;
        recentLaserHead = (recentLaserHead + 1) % RECENT_LASER_SLOTS;
    }

    private boolean matchesRecentOwnLaserWrite(int polledLaser, int tolerance) {
        if (polledLaser <= 0) return false;
        if (lastAppliedLaser > 0 && Math.abs(polledLaser - lastAppliedLaser) <= tolerance) {
            return true;
        }
        if (lastWrittenLaserForGuard > 0 && Math.abs(polledLaser - lastWrittenLaserForGuard) <= tolerance) {
            return true;
        }
        long now = SystemClock.elapsedRealtime();
        for (int i = 0; i < RECENT_LASER_SLOTS; i++) {
            int lv = recentLaserLevels[i];
            long ts = recentLaserTimesMs[i];
            if (lv > 0 && (now - ts) <= RECENT_LASER_WINDOW_MS && Math.abs(polledLaser - lv) <= tolerance) {
                return true;
            }
        }
        return false;
    }

    private void resetLutTrackingState() {
        hasAppliedLut = false;
        lastAppliedTrimHash = -1;
        lastAppliedGain = 1.0;
        lastAppliedKnee = 0.90;
        lastAppliedLutComp = false;
        lastAppliedShadow = -1;
        lastAppliedToePct = -1;
        lastAppliedEngineMode = -1;
        lastAppliedIrisMode = -1;
        lastAppliedPeakNits = -1;
        lastAppliedNativeCr = -1;
        lastAppliedAnsiCr = -1;
        lastAppliedLaserCurve = -1;
        lastAppliedLensDispMode = -1;
        DynamicLutSolver.buildInverseLutRgb768(null, null, null, invAppliedLutRgb768);
    }

    private void runControlLoop(final AtomicBoolean runToken) {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY);
        } catch (Throwable ignored) {}

        HARDWARE_LOOP_LOCK.lock();
        try {
            if (!runToken.get()) return;

            XgimiHardwareBridge hw = new XgimiHardwareBridge();
            VssLumaCapture cap = null;
            hw.connect();

            try {
                int trackedLumensMode = -1;
                int trackedSysLvl = -1;
                int lastPolledUserLumens = -1;
                Arrays.fill(recentLaserLevels, 0);
                Arrays.fill(recentLaserTimesMs, 0L);
                recentLaserHead = 0;
                lastWrittenLaserForGuard = -1;

                int lensDispMode = -1;

                if (hw.isDisplayReady()) {
                    if (hw.getScreenOnOffState() == 0) {
                        ensureLaserGateOpen(hw);
                    }
                    int[] initInfo = hw.refreshDisplayBounds();
                    trackedLumensMode = hw.getRawDlpLumensMode();
                    trackedSysLvl = (initInfo != null) ? initInfo[2] : -1;
                    lastPolledUserLumens = (initInfo != null) ? initInfo[0] : -1;
                    baselineCeilingLaser = resolveStartupCeilingLaser(hw, initInfo, trackedLumensMode, trackedSysLvl);
                    lensDispMode = hw.getLensDispMode();
                    configStore.markHardwareSessionActive(
                            baselineCeilingLaser, trackedLumensMode, trackedSysLvl);
                }

                boolean prevHdr = hw.isTvReady() && hw.isPlayingHdr();
                if (hw.isTvReady()) {
                    baselineGammaLevel = hw.getTvGammaLevel();
                    baselineGammaWasHdr = prevHdr;
                } else {
                    baselineGammaLevel = -1;
                }

                lastAppliedLaser = -1;
                resetLutTrackingState();
                laserGateNeedsOpenRetry = false;
                int lastHandledBypassPacked = bypassPacked.get();
                lastResumeLaser = Math.min(baselineCeilingLaser, Math.max(HW_MIN_LASER, baselineCeilingLaser / 3));
                jointEngine.reset();
                fftbEngine.reset();

                int hdrType = hw.isTvReady() ? hw.getHdrType() : 0;
                int picMode = hw.isTvReady() ? hw.getPictureMode() : -1;
                int prevPicMode = picMode;
                int hdrFormat = hw.detectHdrFormat(hdrType, picMode, prevHdr);
                int hdrDyTone = hw.isTvReady() ? hw.getHdrDyToneStatus() : -1;
                int[] cachedHwRgb = hw.getCurHwCurrentRgb();
                float cachedTempC = hw.getMaxSensorTemperatureC();
                boolean cachedTempHigh = hw.isTempUltraHigh();

                long lastStatusPollMs = 0L;
                long lastSlowPollMs = SystemClock.elapsedRealtime();
                long lastVssRetryMs = 0L;
                int consecutiveCaptureFailures = 0;
                int postWakeCutWindowTicks = 0;
                int postWakeLaserSyncTicks = 0;

                while (runToken.get()) {
                    long tickStartNs = System.nanoTime();
                    long nowMs = SystemClock.elapsedRealtime();
                    ConfigStore.Settings cfg = activeSettings;
                    if (cfg == null || !cfg.enabled) break;

                    if (nowMs - lastStatusPollMs >= 500L) {
                        lastStatusPollMs = nowMs;
                        if (!hw.isDisplayReady() || !hw.isLutReady()) {
                            hw.connect();
                        }
                        boolean nowHdr = hw.isTvReady() && hw.isPlayingHdr();
                        if (nowHdr != prevHdr) {
                            if (fftbEngine.isLaserBlanked() || laserGateNeedsOpenRetry) {
                                ensureLaserGateOpen(hw);
                            }
                            fftbEngine.reset();
                            jointEngine.reset();
                            postWakeCutWindowTicks = 0;
                            postWakeLaserSyncTicks = 0;
                            if (cap != null) {
                                cap.resetTemporalState();
                            }
                            hw.restoreIdentityLutOnly();
                            int safeRestoreCeiling = Math.max(MIN_SANE_CEILING_LASER, baselineCeilingLaser);
                            if (hw.isDisplayReady()) {
                                hw.setLaserLevel(Math.min(hw.getMaxLaser(), safeRestoreCeiling));
                            }
                            try {
                                Thread.sleep(150L);
                            } catch (InterruptedException ie) {
                                Thread.currentThread().interrupt();
                                break;
                            }
                            if (hw.isDisplayReady()) {
                                int[] hdrInfo = hw.refreshDisplayBounds();
                                trackedLumensMode = hw.getRawDlpLumensMode();
                                trackedSysLvl = (hdrInfo != null) ? hdrInfo[2] : -1;
                                lastPolledUserLumens = (hdrInfo != null) ? hdrInfo[0] : -1;
                                int resolved = resolveCleanCeilingLaser(hw, hdrInfo);
                                baselineCeilingLaser = Math.max(resolved,
                                        Math.min(hw.getMaxLaser(), safeRestoreCeiling));
                                configStore.markHardwareSessionActive(
                                        baselineCeilingLaser, trackedLumensMode, trackedSysLvl);
                            }
                            if (hw.isTvReady()) {
                                baselineGammaLevel = hw.getTvGammaLevel();
                                baselineGammaWasHdr = nowHdr;
                                picMode = hw.getPictureMode();
                                prevPicMode = picMode;
                            }
                            lastAppliedLaser = -1;
                            resetLutTrackingState();
                            prevHdr = nowHdr;
                        } else if (hw.isDisplayReady()) {
                            int[] pollInfo = hw.refreshDisplayBounds();
                            int nowMode = hw.getRawDlpLumensMode();
                            if (pollInfo != null && pollInfo[0] >= 100) {
                                boolean modeOrSliderChanged = (nowMode >= 0 && nowMode != trackedLumensMode)
                                        || (pollInfo[2] != trackedSysLvl);
                                boolean polledValueShifted = (lastPolledUserLumens >= 100)
                                        && (Math.abs(pollInfo[0] - lastPolledUserLumens) >= 15);
                                boolean isOwnEcho = matchesRecentOwnLaserWrite(pollInfo[0], 45)
                                        || pollInfo[0] < MIN_SANE_CEILING_LASER;
                                boolean externalLaserOverride = (lastAppliedLaser > 0)
                                        && !fftbEngine.isLaserBlanked()
                                        && polledValueShifted
                                        && !isOwnEcho
                                        && (Math.abs(pollInfo[0] - lastAppliedLaser) >= 55);
                                lastPolledUserLumens = pollInfo[0];
                                if (modeOrSliderChanged) {
                                    if (nowMode >= 0) trackedLumensMode = nowMode;
                                    trackedSysLvl = pollInfo[2];
                                    if (!isOwnEcho) {
                                        int candidate = resolveCleanCeilingLaser(hw, pollInfo);
                                        if (candidate >= MIN_SANE_CEILING_LASER) {
                                            baselineCeilingLaser = candidate;
                                        }
                                    } else if (pollInfo[1] >= 100) {
                                        baselineCeilingLaser = Math.max(baselineCeilingLaser,
                                                Math.min(XgimiHardwareBridge.FINE_MAX_LASER, pollInfo[1]));
                                    }
                                    lastAppliedLaser = -1;
                                    configStore.markHardwareSessionActive(
                                            baselineCeilingLaser, trackedLumensMode, trackedSysLvl);
                                } else if (externalLaserOverride) {
                                    int readCeiling = resolveCleanCeilingLaser(hw, pollInfo);
                                    if (readCeiling > baselineCeilingLaser) {
                                        baselineCeilingLaser = readCeiling;
                                        configStore.markHardwareSessionActive(
                                                baselineCeilingLaser, trackedLumensMode, trackedSysLvl);
                                    }
                                    lastAppliedLaser = -1;
                                }
                            }
                        }
                        if (hw.isTvReady()) {
                            hdrType = hw.getHdrType();
                            int nowPicMode = hw.getPictureMode();
                            int nowGammaLvl = hw.getTvGammaLevel();
                            hdrDyTone = hw.getHdrDyToneStatus();
                            if ((prevPicMode >= 0 && nowPicMode >= 0 && nowPicMode != prevPicMode)
                                    || (baselineGammaLevel >= 0 && nowGammaLvl >= 0 && nowGammaLvl != baselineGammaLevel)) {
                                baselineGammaLevel = nowGammaLvl;
                                baselineGammaWasHdr = prevHdr;
                                resetLutTrackingState();
                            }
                            picMode = nowPicMode;
                            prevPicMode = nowPicMode;
                        }
                        hdrFormat = hw.detectHdrFormat(hdrType, picMode, prevHdr);
                        if (nowMs - lastSlowPollMs >= 2000L) {
                            lastSlowPollMs = nowMs;
                            lensDispMode = hw.isDisplayReady() ? hw.getLensDispMode() : -1;
                            cachedHwRgb = hw.getCurHwCurrentRgb();
                            cachedTempC = hw.getMaxSensorTemperatureC();
                            cachedTempHigh = hw.isTempUltraHigh();
                        }
                    }

                    if ((cap == null || !cap.isOpen()) && (nowMs - lastVssRetryMs >= 2000L)) {
                        lastVssRetryMs = nowMs;
                        cap = openVssWithFallback(cap);
                        if (!runToken.get()) break;
                    }

                    int observedBypass = bypassPacked.get();
                    boolean bypass = (observedBypass & 1) != 0;
                    boolean bypassTransition = (observedBypass != lastHandledBypassPacked);
                    lastHandledBypassPacked = observedBypass;

                    if (laserGateNeedsOpenRetry && !fftbEngine.isLaserBlanked()) {
                        ensureLaserGateOpen(hw);
                    }

                    boolean captured = false;
                    boolean fftbAllowed = !bypass && cfg.fftbEnabled
                            && (overlay == null || !overlay.isPanelVisible());
                    if (cap != null && cap.isOpen()) {
                        int sens = cfg.fftbSensitivity;
                        int hudSkipPx = (overlay != null) ? overlay.getHudExcludePx() : 0;
                        captured = cap.capture(
                                metrics,
                                true,
                                cfg.subtitleMaskPct,
                                fftbAllowed,
                                FftbEngine.blackThresholdFor(sens),
                                FftbEngine.pixelLimitFor(sens),
                                FftbEngine.wakeThresholdFor(sens),
                                hudSkipPx,
                                prevHdr,
                                cap.isPreLutPoint() ? null : invAppliedLutRgb768
                        );
                        if (captured) {
                            consecutiveCaptureFailures = 0;
                        } else {
                            consecutiveCaptureFailures++;
                            if (consecutiveCaptureFailures >= MAX_TRANSIENT_CAPTURE_FAILS) {
                                cap.closeQuietly();
                            }
                        }
                    } else {
                        metrics.reset();
                        consecutiveCaptureFailures = MAX_TRANSIENT_CAPTURE_FAILS;
                    }

                    char[] idLutRef = DynamicLutSolver.sharedIdentityLut();
                    int safeLensMode = Math.max(0, lensDispMode);

                    if (fftbAllowed) {
                        int failAction = fftbEngine.checkStaleFailsafe(nowMs);
                        if (failAction != FftbEngine.ACTION_KEEP
                                || (!captured && consecutiveCaptureFailures >= MAX_TRANSIENT_CAPTURE_FAILS
                                        && fftbEngine.isOwningLaser())) {
                            boolean wasBlanked = (failAction == FftbEngine.ACTION_OPEN_LASER)
                                    || fftbEngine.isLaserBlanked();
                            fftbEngine.reset();
                            postWakeCutWindowTicks = 0;
                            postWakeLaserSyncTicks = 0;
                            commitLutAndLaserOrdered(hw, idLutRef, baselineCeilingLaser, cfg, true, 1.0, 1.0, safeLensMode);
                            if (wasBlanked || laserGateNeedsOpenRetry) {
                                ensureLaserGateOpen(hw);
                            }
                            jointEngine.reset();
                        }
                    } else if (fftbEngine.isOwningLaser()) {
                        if (fftbEngine.isLaserBlanked() || laserGateNeedsOpenRetry) {
                            ensureLaserGateOpen(hw);
                        }
                        fftbEngine.reset();
                        postWakeCutWindowTicks = 0;
                        postWakeLaserSyncTicks = 0;
                    }

                    JointLaserGammaEngine.StepResult jointRes = null;
                    if (!bypass) {
                        if (captured) {
                            if (!fftbEngine.isLaserBlanked()) {
                                jointRes = jointEngine.step(metrics, nowMs, prevHdr, baselineCeilingLaser, cfg, safeLensMode);
                                if (jointRes.targetLaser > HW_MIN_LASER) {
                                    lastResumeLaser = jointRes.targetLaser;
                                }
                            }
                        } else if (consecutiveCaptureFailures >= MAX_TRANSIENT_CAPTURE_FAILS) {
                            jointRes = jointEngine.step(null, nowMs, prevHdr, baselineCeilingLaser, cfg, safeLensMode);
                        }
                    }

                    if (jointRes != null && jointRes.staticUiHold && !fftbEngine.isOwningLaser()) {
                        fftbAllowed = false;
                    }

                    boolean fftbTookOwnership = false;
                    boolean openedLaserGateThisTick = false;
                    boolean wroteLaserThisTick = false;
                    int outLaser = (lastAppliedLaser > 0) ? lastAppliedLaser : baselineCeilingLaser;
                    char[] outLut = hasAppliedLut ? lastAppliedBaseLut : idLutRef;
                    double outGain = (jointRes != null) ? jointRes.lutResult.linearGain : 1.0;
                    double outKnee = (jointRes != null) ? jointRes.lutResult.effectiveKnee : 0.90;
                    double outRatio = (jointRes != null) ? jointRes.appliedOpticalRatio : 1.0;

                    if (fftbAllowed && captured) {
                        int curLaserForFade = (lastAppliedLaser > 0) ? lastAppliedLaser : baselineCeilingLaser;
                        int resumeTarget = (jointRes != null) ? jointRes.targetLaser : lastResumeLaser;
                        FftbEngine.Step fStep = fftbEngine.evaluateWithFade(
                                metrics,
                                nowMs,
                                cfg.fftbSensitivity,
                                FFTB_ENTRY_FRAMES,
                                cfg.fftbFadeMode,
                                curLaserForFade,
                                HW_MIN_LASER,
                                resumeTarget
                        );

                        if (fStep.action == FftbEngine.ACTION_CLOSE_LASER) {
                            fftbTookOwnership = true;
                            postWakeCutWindowTicks = 0;
                            postWakeLaserSyncTicks = 0;
                            wroteLaserThisTick = commitLaserIfChanged(hw, fStep.fadeBacklight);
                            commitIdentityLutIfChanged(hw);
                            hw.setLaserOutputEnabled(false);
                            outLaser = fStep.fadeBacklight;
                            outLut = idLutRef;
                            outGain = 1.0;
                            outRatio = 0.0;
                        } else if (fStep.action == FftbEngine.ACTION_OPEN_LASER) {
                            fftbTookOwnership = true;
                            openedLaserGateThisTick = true;
                            if (fStep.handoffToEngine && !bypass) {
                                jointEngine.reset();
                                jointRes = jointEngine.step(metrics, nowMs, prevHdr, baselineCeilingLaser, cfg, safeLensMode);
                                if (jointRes.targetLaser > HW_MIN_LASER) {
                                    lastResumeLaser = jointRes.targetLaser;
                                }
                            }
                            int wakeLaser = (fStep.handoffToEngine && jointRes != null)
                                    ? jointRes.targetLaser : fStep.fadeBacklight;
                            char[] wakeLut = (fStep.handoffToEngine && jointRes != null)
                                    ? jointRes.lutResult.lut : idLutRef;
                            double wakeGain = (fStep.handoffToEngine && jointRes != null)
                                    ? jointRes.lutResult.linearGain : 1.0;
                            double wakeKnee = (fStep.handoffToEngine && jointRes != null)
                                    ? jointRes.lutResult.effectiveKnee : 0.90;
                            commitLutIfChanged(hw, wakeLut, wakeLaser, cfg, wakeGain, wakeKnee, safeLensMode);
                            commitLaserIfChanged(hw, wakeLaser);
                            ensureLaserGateOpen(hw);
                            if (wakeLaser > HW_MIN_LASER) {
                                wroteLaserThisTick = syncLaserLevelDirect(hw, wakeLaser);
                            }
                            postWakeCutWindowTicks = 4;
                            postWakeLaserSyncTicks = 2;
                            outLaser = wakeLaser;
                            outLut = wakeLut;
                            outGain = wakeGain;
                            outKnee = wakeKnee;
                            outRatio = DynamicLutSolver.laserToOptical(wakeLaser, baselineCeilingLaser, cfg.laserCurveMode, safeLensMode);
                        } else if (fStep.action == FftbEngine.ACTION_FADE_STEP) {
                            fftbTookOwnership = true;
                            if (fStep.handoffToEngine) {
                                if ((fStep.hardCutHandoff || (jointRes != null && jointRes.targetOpticalRatio >= 0.85))
                                        && !bypass && captured) {
                                    jointEngine.reset();
                                    jointRes = jointEngine.step(metrics, nowMs, prevHdr, baselineCeilingLaser, cfg, safeLensMode);
                                    if (jointRes.targetLaser > HW_MIN_LASER) {
                                        lastResumeLaser = jointRes.targetLaser;
                                    }
                                }
                                postWakeCutWindowTicks = 4;
                            }
                            int stepLaser = (fStep.handoffToEngine && jointRes != null)
                                    ? jointRes.targetLaser : fStep.fadeBacklight;
                            char[] baseLut = (jointRes != null) ? jointRes.lutResult.lut : idLutRef;
                            double baseGain = (jointRes != null) ? jointRes.lutResult.linearGain : 1.0;
                            double baseKnee = (jointRes != null) ? jointRes.lutResult.effectiveKnee : outKnee;
                            double safeScale = Math.max(0.0, Math.min(1.0, fStep.fadeCompScale));
                            char[] fadeLut = DynamicLutSolver.blendWithIdentity(baseLut, safeScale);
                            double stepGain = 1.0 + (baseGain - 1.0) * safeScale;
                            wroteLaserThisTick = commitLutAndLaserOrdered(
                                    hw, fadeLut, stepLaser, cfg, fStep.handoffToEngine, stepGain, baseKnee, safeLensMode);
                            outLaser = stepLaser;
                            outLut = fadeLut;
                            outGain = stepGain;
                            outKnee = baseKnee;
                            outRatio = DynamicLutSolver.laserToOptical(stepLaser, baselineCeilingLaser, cfg.laserCurveMode, safeLensMode);
                        } else if (fftbEngine.isLaserBlanked()) {
                            fftbTookOwnership = true;
                            outLaser = HW_MIN_LASER;
                            outGain = 1.0;
                            outRatio = 0.0;
                        }
                    }

                    if (bypass) {
                        if (bypassTransition) {
                            ensureLaserGateOpen(hw);
                        }
                        postWakeCutWindowTicks = 0;
                        postWakeLaserSyncTicks = 0;
                        outLaser = baselineCeilingLaser;
                        outLut = idLutRef;
                        outGain = 1.0;
                        outRatio = 1.0;
                        commitIdentityLutIfChanged(hw);
                        commitLaserIfChanged(hw, baselineCeilingLaser);
                    } else {
                        if (bypassTransition) {
                            ensureLaserGateOpen(hw);
                            jointEngine.reset();
                            postWakeCutWindowTicks = 0;
                            postWakeLaserSyncTicks = 0;
                            resetLutTrackingState();
                        }
                        if (!fftbTookOwnership && jointRes != null) {
                            if (postWakeCutWindowTicks > 0) {
                                postWakeCutWindowTicks--;
                                boolean brightWakeCut = FftbEngine.isHardBrightCut(metrics)
                                        && (metrics.shotCutDetected
                                            || metrics.linearAplPct >= 18.0
                                            || Math.max(metrics.p95LumaPct, metrics.p95ChromaPct) >= 65.0
                                            || Math.max(metrics.p995LumaPct, metrics.p995ChromaPct) >= 82.0);
                                if (captured && brightWakeCut
                                        && jointRes.targetOpticalRatio >= 0.85
                                        && jointRes.appliedOpticalRatio < 0.85) {
                                    jointEngine.reset();
                                    jointRes = jointEngine.step(
                                            metrics, nowMs, prevHdr, baselineCeilingLaser, cfg, safeLensMode);
                                    if (jointRes.targetLaser > HW_MIN_LASER) {
                                        lastResumeLaser = jointRes.targetLaser;
                                    }
                                }
                            }
                            int expectedTrimHash = DynamicLutSolver.computeRgbTrimHash(
                                    cfg.lowLaserRedTrimPct, cfg.lowLaserGreenTrimPct,
                                    cfg.lowLaserBlueTrimPct, jointRes.targetLaser);
                            boolean lutCfgMatches = hasAppliedLut
                                    && lastAppliedLutComp == cfg.lutCompensationEnabled
                                    && lastAppliedShadow == cfg.shadowExpansion
                                    && lastAppliedToePct == cfg.simContrastToePct
                                    && lastAppliedEngineMode == cfg.engineMode
                                    && lastAppliedIrisMode == cfg.irisMode
                                    && lastAppliedPeakNits == cfg.measuredPeakNits
                                    && lastAppliedNativeCr == cfg.nativeContrastRatio
                                    && lastAppliedAnsiCr == cfg.ansiContrastRatio
                                    && lastAppliedLaserCurve == cfg.laserCurveMode
                                    && lastAppliedLensDispMode == safeLensMode
                                    && lastAppliedTrimHash == expectedTrimHash;
                            boolean lutSaturated = jointRes.lutResult.linearGain >= (jointRes.effectiveMaxGain - 0.15);
                            int activeDeadband = lutSaturated
                                    ? MICRO_LSB_DEADBAND
                                    : ((lastAppliedLaser > 0 && lastAppliedLaser < 220)
                                            ? DARK_ZONE_LSB_DEADBAND : MICRO_LSB_DEADBAND);
                            boolean holdLaserDeadband = !jointRes.fastCutActive
                                    && lutCfgMatches
                                    && lastAppliedLaser > 0
                                    && Math.abs(jointRes.targetLaser - lastAppliedLaser) <= activeDeadband
                                    && jointRes.targetLaser > jointRes.effectiveFloorLaser
                                    && jointRes.targetLaser < baselineCeilingLaser;
                            boolean holdKneeDeadband = Math.abs(jointRes.lutResult.effectiveKnee - lastAppliedKnee) <= 0.015;
                            if (holdLaserDeadband && holdKneeDeadband) {
                                outLaser = lastAppliedLaser;
                                outLut = lastAppliedBaseLut;
                                outRatio = DynamicLutSolver.laserToOptical(
                                        lastAppliedLaser, baselineCeilingLaser, cfg.laserCurveMode, safeLensMode);
                                outGain = lastAppliedGain;
                                outKnee = lastAppliedKnee;
                            } else {
                                int commitLaser = holdLaserDeadband ? lastAppliedLaser : jointRes.targetLaser;
                                char[] lutToCommit = jointRes.lutResult.lut;
                                double gainToCommit = jointRes.lutResult.linearGain;
                                wroteLaserThisTick = commitLutAndLaserOrdered(
                                        hw,
                                        lutToCommit,
                                        commitLaser,
                                        cfg,
                                        jointRes.fastCutActive,
                                        gainToCommit,
                                        jointRes.lutResult.effectiveKnee,
                                        safeLensMode
                                );
                                outLaser = commitLaser;
                                outLut = lutToCommit;
                                outGain = gainToCommit;
                                outKnee = jointRes.lutResult.effectiveKnee;
                                outRatio = DynamicLutSolver.laserToOptical(
                                        commitLaser, baselineCeilingLaser, cfg.laserCurveMode, safeLensMode);
                            }
                        }
                        if (!openedLaserGateThisTick && !fftbEngine.isLaserBlanked() && postWakeLaserSyncTicks > 0) {
                            postWakeLaserSyncTicks--;
                            if (!wroteLaserThisTick && outLaser > HW_MIN_LASER) {
                                syncLaserLevelDirect(hw, outLaser);
                            }
                        }
                    }

                    long totalTickNs = System.nanoTime() - tickStartNs;

                    TelemetrySnapshot snap = new TelemetrySnapshot();
                    snap.serviceRunning = true;
                    snap.halDisplayReady = hw.isDisplayReady();
                    snap.halTvReady = hw.isTvReady();
                    snap.halLutReady = hw.isLutReady();
                    snap.vssOpen = (cap != null && cap.isOpen());
                    snap.vssBackend = (cap != null) ? cap.getBackendLabel() : "none";
                    StringBuilder alertErr = new StringBuilder();
                    if (cachedTempHigh) {
                        alertErr.append("ALERTA TEMP ALTA; ");
                    }
                    if (cap != null && (!snap.vssOpen || consecutiveCaptureFailures > 0)) {
                        alertErr.append(cap.getLastError());
                    } else if (overlay != null && !overlay.getLastOverlayError().isEmpty()) {
                        alertErr.append(overlay.getLastOverlayError());
                    } else if (!hw.getLastError().isEmpty()) {
                        alertErr.append(hw.getLastError());
                    }
                    snap.lastError = alertErr.toString().trim();
                    snap.isHdr = prevHdr;
                    snap.hdrType = hdrType;
                    snap.hdrFormat = hdrFormat;
                    snap.pictureMode = picMode;
                    snap.hdrDyTone = hdrDyTone;
                    snap.ceilingLaser = baselineCeilingLaser;
                    snap.appliedLaser = outLaser;
                    snap.effectiveFloorLaser = (jointRes != null)
                            ? jointRes.effectiveFloorLaser
                            : JointLaserGammaEngine.effectiveFloorLaserFor(baselineCeilingLaser, cfg, safeLensMode);
                    snap.targetOpticalRatio = outRatio;
                    snap.intraSceneScatterNits = (jointRes != null) ? jointRes.intraSceneScatterNits : 0.0;
                    snap.hwCurrentRgb = cachedHwRgb;
                    snap.systemTempC = cachedTempC;
                    snap.tempUltraHigh = cachedTempHigh;
                    snap.lensDispMode = lensDispMode;
                    snap.simContrastToePct = cfg.simContrastToePct;
                    snap.screenInches = cfg.screenInches;
                    snap.viewingDistanceCm = cfg.viewingDistanceCm;
                    snap.lutCompActive = !bypass && cfg.lutCompensationEnabled && !fftbEngine.isLaserBlanked();
                    snap.linearGain = outGain;
                    snap.effectiveMaxGain = (jointRes != null)
                            ? jointRes.effectiveMaxGain
                            : JointLaserGammaEngine.effectiveMaxGainFor(cfg);
                    snap.effectiveKnee = outKnee;
                    if (outLut != null && outLut.length == 256) {
                        snap.lutSamples[0] = outLut[0];
                        snap.lutSamples[1] = outLut[16];
                        snap.lutSamples[2] = outLut[64];
                        snap.lutSamples[3] = outLut[128];
                        snap.lutSamples[4] = outLut[255];
                        for (int k = 0; k < BleProtocol.LUT_CURVE_POINTS; k++) {
                            int idx = (k == BleProtocol.LUT_CURVE_POINTS - 1) ? 255 : (k * 16);
                            snap.lutCurve17[k] = outLut[idx];
                        }
                    }
                    snap.fftbState = bypass ? "BYP" : (cfg.fftbEnabled ? fftbEngine.stateLabel() : "DISABLED");
                    snap.laserBlanked = !bypass && fftbEngine.isLaserBlanked();
                    snap.maxRgb = captured ? metrics.maxRgb : 0;
                    snap.letterboxTopRows = captured ? metrics.letterboxTopRows : 0;
                    snap.letterboxBottomRows = captured ? metrics.letterboxBottomRows : 0;
                    snap.linearAplPct = captured ? metrics.linearAplPct : 0.0;
                    snap.p90Pct = captured ? metrics.p90LumaPct : 0.0;
                    snap.p995Pct = captured ? metrics.p995LumaPct : 0.0;
                    snap.fastCutActive = !bypass && jointRes != null && jointRes.fastCutActive;
                    snap.bypassActive = bypass;
                    snap.loopLatencyMs = totalTickNs / 1_000_000f;
                    snap.timestampMs = nowMs;
                    TELEMETRY.set(snap);
                    if (overlay != null) {
                        overlay.updateTelemetry(snap);
                    }

                    int fState = fftbEngine.getState();
                    long targetTickMs = (fState == FftbEngine.STATE_FADING_OUT || fState == FftbEngine.STATE_FADING_IN)
                            ? TICK_FADE_MS
                            : TICK_STEADY_MS;
                    long totalElapsedMs = totalTickNs / 1_000_000L;
                    long sleepMs = Math.max(4L, targetTickMs - totalElapsedMs);
                    try {
                        Thread.sleep(sleepMs);
                    } catch (InterruptedException ignored) {
                        break;
                    }
                }
            } finally {
                restoreHardwareBaseline(hw);
                if (cap != null) {
                    cap.closeQuietly();
                }
                hw.disconnect();
            }
        } finally {
            HARDWARE_LOOP_LOCK.unlock();
        }
    }

    private int resolveStartupCeilingLaser(
            XgimiHardwareBridge hw,
            int[] info,
            int curMode,
            int curSysLvl
    ) {
        int cleanRead = resolveCleanCeilingLaser(hw, info);
        if (configStore.isHardwareSessionDirty()
                && curMode == configStore.getSavedLumensMode()
                && (curSysLvl == configStore.getSavedSysLevel() || curSysLvl < 0)) {
            int saved = Math.max(MIN_SANE_CEILING_LASER, configStore.getSavedCeilingLaser(cleanRead));
            return Math.min(hw.getMaxLaser(), Math.max(cleanRead, saved));
        }
        return cleanRead;
    }

    private int resolveCleanCeilingLaser(XgimiHardwareBridge hw, int[] info) {
        int maxL = hw.getMaxLaser();
        if (info != null) {
            if (info[1] >= 100) {
                maxL = Math.min(XgimiHardwareBridge.FINE_MAX_LASER, info[1]);
            }
            if (info[0] >= 100) {
                if (info[0] < MIN_SANE_CEILING_LASER
                        || (matchesRecentOwnLaserWrite(info[0], 45) && info[0] < maxL - 30)) {
                    return maxL;
                }
                return Math.min(maxL, info[0]);
            }
        }
        return maxL;
    }

    private boolean commitLutAndLaserOrdered(
            XgimiHardwareBridge hw,
            char[] lut,
            int targetLaser,
            ConfigStore.Settings cfg,
            boolean fastCut,
            double gain,
            double knee
    ) {
        return commitLutAndLaserOrdered(hw, lut, targetLaser, cfg, fastCut, gain, knee, 0);
    }

    private boolean commitLutAndLaserOrdered(
            XgimiHardwareBridge hw,
            char[] lut,
            int targetLaser,
            ConfigStore.Settings cfg,
            boolean fastCut,
            double gain,
            double knee,
            int lensDispMode
    ) {
        if (lastAppliedLaser > 0 && targetLaser < lastAppliedLaser) {
            boolean wroteLaser = commitLaserIfChanged(hw, targetLaser);
            if (wroteLaser && !fastCut && LASER_PHASE_LEAD_MS > 0L) {
                try { Thread.sleep(LASER_PHASE_LEAD_MS); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
            }
            commitLutIfChanged(hw, lut, targetLaser, cfg, gain, knee, lensDispMode);
            return wroteLaser;
        } else {
            commitLutIfChanged(hw, lut, targetLaser, cfg, gain, knee, lensDispMode);
            return commitLaserIfChanged(hw, targetLaser);
        }
    }

    private boolean commitLaserIfChanged(XgimiHardwareBridge hw, int targetLaser) {
        if (targetLaser < HW_MIN_LASER) return false;
        if (targetLaser != lastAppliedLaser) {
            return syncLaserLevelDirect(hw, targetLaser);
        }
        return false;
    }

    private boolean syncLaserLevelDirect(XgimiHardwareBridge hw, int targetLaser) {
        if (targetLaser < HW_MIN_LASER) return false;
        if (hw.setLaserLevel(targetLaser)) {
            lastAppliedLaser = targetLaser;
            recordRecentLaserWrite(targetLaser);
            return true;
        }
        return false;
    }

    private void commitIdentityLutIfChanged(XgimiHardwareBridge hw) {
        char[] idLut = DynamicLutSolver.sharedIdentityLut();
        if (!hasAppliedLut || !Arrays.equals(lastAppliedBaseLut, idLut) || lastAppliedTrimHash != 0) {
            if (hw.setGammaLut256(idLut)) {
                System.arraycopy(idLut, 0, lastAppliedBaseLut, 0, 256);
                DynamicLutSolver.buildInverseLutRgb768(idLut, idLut, idLut, invAppliedLutRgb768);
                hasAppliedLut = true;
                lastAppliedTrimHash = 0;
                lastAppliedGain = 1.0;
                lastAppliedKnee = 1.0;
            }
        }
    }

    private boolean commitLutIfChanged(
            XgimiHardwareBridge hw,
            char[] lut,
            int targetLaser,
            ConfigStore.Settings tCfg,
            double gain,
            double knee,
            int lensDispMode
    ) {
        if (lut == null || lut.length != 256) return false;
        if (tCfg == null) tCfg = activeSettings;
        int rTrim = (tCfg != null) ? tCfg.lowLaserRedTrimPct : 0;
        int gTrim = (tCfg != null) ? tCfg.lowLaserGreenTrimPct : 0;
        int bTrim = (tCfg != null) ? tCfg.lowLaserBlueTrimPct : 0;
        int trimHash = DynamicLutSolver.computeRgbTrimHash(rTrim, gTrim, bTrim, targetLaser);

        if (!hasAppliedLut || !Arrays.equals(lastAppliedBaseLut, lut) || trimHash != lastAppliedTrimHash) {
            boolean asymmetric = DynamicLutSolver.applyRgbTrim(
                    lut,
                    rTrim,
                    gTrim,
                    bTrim,
                    targetLaser,
                    trimRLut,
                    trimGLut,
                    trimBLut
            );
            boolean ok = asymmetric
                    ? hw.setGammaLut256Rgb(trimRLut, trimGLut, trimBLut)
                    : hw.setGammaLut256(lut);
            if (ok) {
                System.arraycopy(lut, 0, lastAppliedBaseLut, 0, 256);
                if (asymmetric) {
                    DynamicLutSolver.buildInverseLutRgb768(trimRLut, trimGLut, trimBLut, invAppliedLutRgb768);
                } else {
                    DynamicLutSolver.buildInverseLutRgb768(lut, lut, lut, invAppliedLutRgb768);
                }
                hasAppliedLut = true;
                lastAppliedTrimHash = trimHash;
                lastAppliedGain = gain;
                lastAppliedKnee = knee;
                lastAppliedLensDispMode = lensDispMode;
                if (tCfg != null) {
                    lastAppliedLutComp = tCfg.lutCompensationEnabled;
                    lastAppliedShadow = tCfg.shadowExpansion;
                    lastAppliedToePct = tCfg.simContrastToePct;
                    lastAppliedEngineMode = tCfg.engineMode;
                    lastAppliedIrisMode = tCfg.irisMode;
                    lastAppliedPeakNits = tCfg.measuredPeakNits;
                    lastAppliedNativeCr = tCfg.nativeContrastRatio;
                    lastAppliedAnsiCr = tCfg.ansiContrastRatio;
                    lastAppliedLaserCurve = tCfg.laserCurveMode;
                }
                return true;
            }
        }
        return false;
    }

    private boolean ensureLaserGateOpen(XgimiHardwareBridge hw) {
        if (hw.setLaserOutputEnabled(true)) {
            laserGateNeedsOpenRetry = false;
            return true;
        }
        Log.w(TAG, "setLaserOutputEnabled(true) failed; reconnecting HAL and retrying");
        hw.connect();
        if (hw.setLaserOutputEnabled(true)) {
            laserGateNeedsOpenRetry = false;
            return true;
        }
        laserGateNeedsOpenRetry = true;
        return false;
    }

    private void restoreHardwareBaseline(XgimiHardwareBridge hw) {
        try {
            if (!hw.isDisplayReady() || !hw.isLutReady()) {
                hw.connect();
            }
            ensureLaserGateOpen(hw);
            if (hw.isDisplayReady()) {
                int restoreLaser = Math.max(MIN_SANE_CEILING_LASER, baselineCeilingLaser);
                hw.setLaserLevel(Math.min(hw.getMaxLaser(), restoreLaser));
            }
            if (hw.isLutReady() || hw.isTvReady()) {
                hw.restoreIdentityLutAndGamma(baselineGammaLevel, baselineGammaWasHdr);
            }
            configStore.markHardwareSessionClean();
        } catch (Throwable t) {
            Log.w(TAG, "restoreHardwareBaseline err: " + t.getMessage());
        }
        lastAppliedLaser = -1;
        resetLutTrackingState();
    }

    private VssLumaCapture openVssWithFallback(VssLumaCapture previous) {
        if (previous != null) {
            previous.closeQuietly();
        }
        int[] points = {
                ConfigStore.CAPTURE_POINT_MON_OUT,
                ConfigStore.CAPTURE_POINT_MAIN_MIB,
                ConfigStore.CAPTURE_POINT_MAIN
        };
        VssLumaCapture lastAttempt = null;
        for (int pt : points) {
            if (Thread.currentThread().isInterrupted()) break;
            VssLumaCapture cap = new VssLumaCapture(this, pt);
            try {
                cap.open();
                return cap;
            } catch (Throwable t) {
                Log.w(TAG, "VSS open point " + pt + " failed: " + t.getMessage());
                lastAttempt = cap;
                if (Thread.currentThread().isInterrupted()) break;
            }
        }
        return lastAttempt;
    }

    private void ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "LUMINAengine", NotificationManager.IMPORTANCE_LOW);
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.createNotificationChannel(ch);
        }
    }

    private Notification buildNotification(String text) {
        Intent openIntent = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(
                this, 0, openIntent, PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = new Notification.Builder(this, CHANNEL_ID);
        return b.setContentTitle("LUMINAengine v2.0")
                .setContentText(text)
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }
}