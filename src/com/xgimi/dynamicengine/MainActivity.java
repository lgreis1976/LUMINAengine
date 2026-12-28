package com.xgimi.dynamicengine;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Clean, TV-remote (D-pad Left/Right + OK) control panel & live 4 Hz telemetry monitor
 * for LUMINAengine v2.0 (Auto Zero-Clip Colorimeter Solver + Per-Iris F-Stop Memory + BLE Remote).
 */
public final class MainActivity extends Activity {

    private interface StepAction {
        void onStep(int dir);
    }

    private ConfigStore store;
    private ConfigStore.Settings settings;
    private int lastLoadedEpoch = -1;
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private ExecutorService probeExecutor;
    private XgimiHardwareBridge idleProbeBridge;
    private volatile boolean idleHdr;
    private volatile int idleHdrFormat;
    private volatile int idleLaser = -1;
    private volatile int[] idleHwRgb;
    private volatile float idleTempC = -1f;
    private volatile boolean idleDmOk;
    private volatile boolean idleLutOk;
    private volatile boolean probeInFlight;
    private long lastIdleProbeMs;

    private Button btnMaster;
    private Button btnIris;
    private Button btnMode;
    private Button btnFloor;
    private Button btnShadow;
    private Button btnToe;
    private Button btnSubMask;

    private Button btnFftbToggle;
    private Button btnFftbSens;
    private Button btnFftbFade;

    private Button btnPeakNits;
    private Button btnContrast;
    private Button btnAnsiContrast;
    private Button btnScreenSize;
    private Button btnViewDist;
    private Button btnResetIrisSlot;
    private Button btnLaserCurve;
    private Button btnTrimR;
    private Button btnTrimG;
    private Button btnTrimB;
    private Button btnResetTrim;

    private Button btnHudToggle;
    private Button btnOpenOverlay;

    private TextView tvTopBadge;
    private TextView tvTelemetry;

    private final Runnable uiRefreshTask = new Runnable() {
        @Override
        public void run() {
            refreshTelemetry();
            uiHandler.postDelayed(this, 250L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        store = new ConfigStore(this);
        settings = store.load();
        lastLoadedEpoch = ConfigStore.getChangeEpoch();
        BleRemoteServer.ensureStarted(this);
        WebRemoteServer.ensureStarted(this);
        requestMissingRuntimePermissions();
        probeExecutor = Executors.newSingleThreadExecutor();
        idleProbeBridge = new XgimiHardwareBridge();
        if (!settings.enabled) {
            probeExecutor.execute(() -> {
                XgimiHardwareBridge b = idleProbeBridge;
                if (b != null) b.connect();
            });
        }

        setContentView(buildRootView());
        syncButtonLabels();
        if (settings.enabled) {
            DynamicEngineService.syncFromConfig(this);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        settings = store.load();
        lastLoadedEpoch = ConfigStore.getChangeEpoch();
        if (settings.enabled) {
            disconnectIdleBridgeAsync();
        }
        syncButtonLabels();
        uiHandler.removeCallbacks(uiRefreshTask);
        uiHandler.post(uiRefreshTask);
    }

    @Override
    protected void onPause() {
        uiHandler.removeCallbacks(uiRefreshTask);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        uiHandler.removeCallbacks(uiRefreshTask);
        final XgimiHardwareBridge b = idleProbeBridge;
        idleProbeBridge = null;
        if (probeExecutor != null) {
            probeExecutor.execute(() -> {
                if (b != null) b.disconnect();
            });
            probeExecutor.shutdown();
            probeExecutor = null;
        } else if (b != null) {
            b.disconnect();
        }
        super.onDestroy();
    }

    private View buildRootView() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#000000"));
        int pad = dp(20);
        root.setPadding(pad, dp(16), pad, dp(16));

        // Header bar
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(0, 0, 0, dp(12));

        LinearLayout titleBox = new LinearLayout(this);
        titleBox.setOrientation(LinearLayout.VERTICAL);
        TextView tvTitle = new TextView(this);
        tvTitle.setText("LUMINAengine v2.0");
        tvTitle.setTextColor(Color.parseColor("#F1F5F9"));
        tvTitle.setTextSize(20f);
        tvTitle.setTypeface(Typeface.DEFAULT_BOLD);
        tvTopBadge = new TextView(this);
        tvTopBadge.setTextColor(Color.parseColor("#94A3B8"));
        tvTopBadge.setTextSize(13f);
        titleBox.addView(tvTitle);
        titleBox.addView(tvTopBadge);
        header.addView(titleBox, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        btnMaster = makeButton(v -> {
            settings = store.update(s -> s.enabled = !s.enabled);
            lastLoadedEpoch = ConfigStore.getChangeEpoch();
            if (settings.enabled) {
                disconnectIdleBridgeAsync();
            }
            DynamicEngineService.syncFromConfig(this);
            syncButtonLabels();
        });
        btnMaster.setMinWidth(dp(190));
        header.addView(btnMaster, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        root.addView(header);

        // Two-column body: Controls (left) + Live Telemetry (right)
        LinearLayout columns = new LinearLayout(this);
        columns.setOrientation(LinearLayout.HORIZONTAL);

        ScrollView leftScroll = new ScrollView(this);
        LinearLayout leftCol = new LinearLayout(this);
        leftCol.setOrientation(LinearLayout.VERTICAL);
        leftCol.setPadding(0, 0, dp(12), 0);

        // Section 1: Iris Profile & Auto Optical Engine
        leftCol.addView(makeSectionTitle("IRIS PROFILE & AUTO OPTICAL ENGINE (SDR & HDR10)"));
        btnIris = makeStepButton(dir -> mutateConfig(s ->
                s.selectIrisSlot(ConfigStore.stepModulo(s.irisMode, ConfigStore.IRIS_COUNT, dir))));
        btnMode = makeStepButton(dir -> mutateConfig(s ->
                s.engineMode = ConfigStore.stepModulo(s.engineMode, ConfigStore.MODE_COUNT, dir)));
        btnFloor = makeStepButton(dir -> mutateConfig(s -> {
            if (ConfigStore.isAutoMode(s.engineMode)) {
                s.engineMode = ConfigStore.MODE_CINEMA;
            } else {
                s.dimmingFloor = ConfigStore.stepInCycle(s.dimmingFloor, ConfigStore.DIMMING_FLOOR_STOPS, dir);
            }
        }));
        btnShadow = makeStepButton(dir -> mutateConfig(s ->
                s.shadowExpansion = ConfigStore.stepModulo(s.shadowExpansion, 4, dir)));
        btnToe = makeStepButton(dir -> mutateConfig(s ->
                s.simContrastToePct = ConfigStore.stepInCycle(
                        s.simContrastToePct, ConfigStore.SIM_TOE_STOPS, dir)));
        btnSubMask = makeStepButton(dir -> mutateConfig(s ->
                s.subtitleMaskPct = ConfigStore.stepInCycle(s.subtitleMaskPct, ConfigStore.SUBTITLE_MASK_STOPS, dir)));
        leftCol.addView(btnIris, btnLp());
        leftCol.addView(btnMode, btnLp());
        leftCol.addView(btnFloor, btnLp());
        leftCol.addView(btnShadow, btnLp());
        leftCol.addView(btnToe, btnLp());
        leftCol.addView(btnSubMask, btnLp());

        // Section 2: FFTB Total Blackout
        leftCol.addView(makeSectionTitle("FFTB TOTAL BLACKOUT"));
        btnFftbToggle = makeButton(v -> mutateConfig(s ->
                s.fftbEnabled = !s.fftbEnabled));
        btnFftbSens = makeStepButton(dir -> mutateConfig(s ->
                s.fftbSensitivity = ConfigStore.stepModulo(s.fftbSensitivity, 4, dir)));
        btnFftbFade = makeStepButton(dir -> mutateConfig(s ->
                s.fftbFadeMode = ConfigStore.stepModulo(s.fftbFadeMode, 4, dir)));
        leftCol.addView(btnFftbToggle, btnLp());
        leftCol.addView(btnFftbSens, btnLp());
        leftCol.addView(btnFftbFade, btnLp());

        // Section 3: Overlay & Remote Shortcuts
        leftCol.addView(makeSectionTitle("OVERLAY & REMOTE SHORTCUTS"));
        btnHudToggle = makeButton(v -> mutateConfig(s ->
                s.hudEnabled = !s.hudEnabled));
        btnOpenOverlay = makeButton(v -> DynamicEngineService.toggleOverlayPanel(this));
        leftCol.addView(btnHudToggle, btnLp());
        leftCol.addView(btnOpenOverlay, btnLp());

        // Section 4: Per-Iris Colorimeter Calibration, Room Geometry & Hardware Trim
        leftCol.addView(makeSectionTitle("COLORIMETER & ROOM GEOMETRY (PER IRIS F-STOP)"));
        btnPeakNits = makeStepButton(dir -> mutateConfig(s -> {
            s.measuredPeakNits = ConfigStore.stepPeakNits(s.measuredPeakNits, dir);
            s.saveActiveIntoCurrentIrisSlot();
        }));
        btnContrast = makeStepButton(dir -> mutateConfig(s -> {
            s.nativeContrastRatio = ConfigStore.stepContrastRatio(s.nativeContrastRatio, dir);
            s.saveActiveIntoCurrentIrisSlot();
        }));
        btnAnsiContrast = makeStepButton(dir -> mutateConfig(s -> {
            s.ansiContrastRatio = ConfigStore.stepAnsiContrast(
                    s.ansiContrastRatio, dir, s.nativeContrastRatio);
            s.saveActiveIntoCurrentIrisSlot();
        }));
        btnScreenSize = makeStepButton(dir -> mutateConfig(s ->
                s.screenInches = ConfigStore.stepScreenInches(s.screenInches, dir)));
        btnViewDist = makeStepButton(dir -> mutateConfig(s ->
                s.viewingDistanceCm = ConfigStore.stepViewingDistanceCm(s.viewingDistanceCm, dir)));
        btnResetIrisSlot = makeButton(v -> mutateConfig(s ->
                s.resetCurrentIrisSlotToDefaults()));
        btnLaserCurve = makeStepButton(dir -> mutateConfig(s ->
                s.laserCurveMode = ConfigStore.stepModulo(s.laserCurveMode, 3, dir)));
        btnTrimR = makeStepButton(dir -> mutateConfig(s ->
                s.lowLaserRedTrimPct = ConfigStore.stepInCycle(s.lowLaserRedTrimPct, ConfigStore.RGB_TRIM_STOPS, dir)));
        btnTrimG = makeStepButton(dir -> mutateConfig(s ->
                s.lowLaserGreenTrimPct = ConfigStore.stepInCycle(s.lowLaserGreenTrimPct, ConfigStore.RGB_TRIM_STOPS, dir)));
        btnTrimB = makeStepButton(dir -> mutateConfig(s ->
                s.lowLaserBlueTrimPct = ConfigStore.stepInCycle(s.lowLaserBlueTrimPct, ConfigStore.RGB_TRIM_STOPS, dir)));
        btnResetTrim = makeButton(v -> mutateConfig(s -> {
            s.lowLaserRedTrimPct = 0;
            s.lowLaserGreenTrimPct = 0;
            s.lowLaserBlueTrimPct = 0;
        }));
        leftCol.addView(btnPeakNits, btnLp());
        leftCol.addView(btnContrast, btnLp());
        leftCol.addView(btnAnsiContrast, btnLp());
        leftCol.addView(btnScreenSize, btnLp());
        leftCol.addView(btnViewDist, btnLp());
        leftCol.addView(btnResetIrisSlot, btnLp());
        leftCol.addView(btnLaserCurve, btnLp());
        leftCol.addView(btnTrimR, btnLp());
        leftCol.addView(btnTrimG, btnLp());
        leftCol.addView(btnTrimB, btnLp());
        leftCol.addView(btnResetTrim, btnLp());

        // Section 5: Remote Guide
        leftCol.addView(makeSectionTitle("REMOTE GUIDE"));
        TextView tvGuide = new TextView(this);
        tvGuide.setTextColor(Color.parseColor("#CBD5E1"));
        tvGuide.setTextSize(12.5f);
        tvGuide.setLineSpacing(dp(3), 1.0f);
        tvGuide.setPadding(dp(4), dp(4), dp(4), dp(12));
        tvGuide.setText(
                "• D-PAD LEFT / RIGHT (◄ / ►) or OK\n"
                + "  Switch Iris F-stop or step any parameter.\n\n"
                + "• 2x STAR or HOLD MENU / SETTINGS / INFO (0.6s)\n"
                + "  Open/close Quick-Tune Overlay over video.\n\n"
                + "• HOLD BACK (0.75s)\n"
                + "  Toggle real-time Top HUD Telemetry ON / OFF.\n\n"
                + "• 2x MUTE (< 0.75s)\n"
                + "  Instant Bypass A/B (audio state preserved).\n\n"
                + "• 100% RAM-ONLY HARDWARE SAFETY\n"
                + "  Zero flash wear; full factory restore when OFF."
        );
        leftCol.addView(tvGuide);

        leftScroll.addView(leftCol);
        columns.addView(leftScroll, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.MATCH_PARENT, 1.05f));

        // Right Telemetry Card
        LinearLayout rightCard = new LinearLayout(this);
        rightCard.setOrientation(LinearLayout.VERTICAL);
        rightCard.setBackgroundResource(R.drawable.panel_bg);
        rightCard.setPadding(dp(16), dp(14), dp(16), dp(14));

        TextView cardTitle = new TextView(this);
        cardTitle.setText("LIVE ENGINE TELEMETRY (v2.0)");
        cardTitle.setTextColor(Color.parseColor("#22D3EE"));
        cardTitle.setTextSize(13f);
        cardTitle.setTypeface(Typeface.DEFAULT_BOLD);
        cardTitle.setPadding(0, 0, 0, dp(8));
        rightCard.addView(cardTitle);

        tvTelemetry = new TextView(this);
        tvTelemetry.setTextColor(Color.parseColor("#E2E8F0"));
        tvTelemetry.setTextSize(13.2f);
        tvTelemetry.setTypeface(Typeface.MONOSPACE);
        tvTelemetry.setLineSpacing(dp(4), 1.0f);
        rightCard.addView(tvTelemetry);

        columns.addView(rightCard, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.MATCH_PARENT, 0.95f));

        root.addView(columns, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        return root;
    }

    private void requestMissingRuntimePermissions() {
        java.util.List<String> req = new java.util.ArrayList<>();
        if (Build.VERSION.SDK_INT >= 31) {
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                req.add(Manifest.permission.BLUETOOTH_CONNECT);
            }
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_ADVERTISE) != PackageManager.PERMISSION_GRANTED) {
                req.add(Manifest.permission.BLUETOOTH_ADVERTISE);
            }
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
            req.add("android.permission.POST_NOTIFICATIONS");
        }
        if (!req.isEmpty()) {
            try {
                requestPermissions(req.toArray(new String[0]), 4100);
            } catch (Throwable ignored) {}
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == 4100) {
            BleRemoteServer.ensureStarted(this);
        }
    }

    /** Reloads and mutates persisted settings atomically so BLE/Web/Overlay changes are never clobbered. */
    private void mutateConfig(ConfigStore.SettingsMutator mutator) {
        settings = store.update(mutator);
        lastLoadedEpoch = ConfigStore.getChangeEpoch();
        if (settings.enabled) {
            DynamicEngineService.reloadLiveSettings(this, settings);
        } else {
            BleRemoteServer.notifyImmediateStateChange();
        }
        syncButtonLabels();
    }

    private void reloadIfStale() {
        int curEpoch = ConfigStore.getChangeEpoch();
        if (curEpoch != lastLoadedEpoch) {
            settings = store.load();
            lastLoadedEpoch = curEpoch;
            if (settings.enabled) {
                disconnectIdleBridgeAsync();
            }
            syncButtonLabels();
        }
    }

    private void disconnectIdleBridgeAsync() {
        ExecutorService exec = probeExecutor;
        final XgimiHardwareBridge b = idleProbeBridge;
        if (b != null && exec != null && !exec.isShutdown()) {
            exec.execute(b::disconnect);
        }
    }

    private void syncButtonLabels() {
        String irisStr = ConfigStore.irisLabel(settings.irisMode);
        double fovArea = JointLaserGammaEngine.computeScreenAreaDeg2(
                settings.screenInches, settings.viewingDistanceCm / 100.0);

        btnMaster.setText(settings.enabled ? "ENGINE: ON" : "ENGINE: OFF");
        btnMaster.setTextColor(Color.parseColor(settings.enabled ? "#2DD4BF" : "#FF2E63"));

        btnIris.setText(String.format(Locale.US, "◄ Physical Iris: %s (%dn | %d:1) ►",
                irisStr, settings.measuredPeakNits, settings.nativeContrastRatio));
        btnMode.setText("◄ Mode: " + ConfigStore.engineModeLabel(settings.engineMode) + " ►");

        if (ConfigStore.isAutoMode(settings.engineMode)) {
            int refCeil = DynamicEngineService.TELEMETRY.get().ceilingLaser;
            if (refCeil < 100 || refCeil > 1000) refCeil = 1000;
            int refLens = Math.max(0, DynamicEngineService.TELEMETRY.get().lensDispMode);
            int autoFl = JointLaserGammaEngine.computeAutoFloorLaser(refCeil, settings, refLens);
            double autoG = JointLaserGammaEngine.computeAutoMaxGain(settings);
            btnFloor.setText(String.format(Locale.US, "Auto Bounds: Floor %d/%d | Max %.1fx",
                    autoFl, refCeil, autoG));
        } else {
            btnFloor.setText(String.format(Locale.US, "◄ Manual Floor: %d / 1000 ►", settings.dimmingFloor));
        }

        btnShadow.setText("◄ Shadow Detail: " + ConfigStore.shadowLabel(settings.shadowExpansion) + " ►");
        btnToe.setText(String.format(Locale.US, "◄ Dark-Toe Pull: %d%% (L<0.85) ►", settings.simContrastToePct));
        btnSubMask.setText(String.format(Locale.US, "◄ Subtitle Mask: %d%% ►", settings.subtitleMaskPct));

        btnFftbToggle.setText("FFTB Blackout: " + (settings.fftbEnabled ? "ON" : "OFF"));
        btnFftbSens.setText("◄ FFTB Sensitivity: " + ConfigStore.fftbSensLabel(settings.fftbSensitivity) + " ►");
        btnFftbFade.setText("◄ FFTB Fade: " + ConfigStore.fftbFadeLabel(settings.fftbFadeMode) + " ►");

        btnHudToggle.setText("Top HUD Overlay: " + (settings.hudEnabled ? "ON" : "OFF"));
        btnOpenOverlay.setText("Open Quick-Tune Overlay");

        btnPeakNits.setText(String.format(Locale.US, "◄ [%s] Measured Peak: %d nits ►", irisStr, settings.measuredPeakNits));
        btnContrast.setText(String.format(Locale.US, "◄ [%s] Native On/Off: %d:1 ►", irisStr, settings.nativeContrastRatio));
        btnAnsiContrast.setText(String.format(Locale.US, "◄ [%s] ANSI Contrast: %d:1 ►", irisStr, settings.ansiContrastRatio));
        btnScreenSize.setText(String.format(Locale.US, "◄ Screen Size (16:9): %d\" (%.0f deg²) ►", settings.screenInches, fovArea));
        btnViewDist.setText(String.format(Locale.US, "◄ Viewing Distance: %.2f m ►", settings.viewingDistanceCm / 100.0));
        btnResetIrisSlot.setText(String.format(Locale.US, "Reset [%s] Calibration to Default", irisStr));

        btnLaserCurve.setText("◄ Laser Curve: " + ConfigStore.laserCurveLabel(settings.laserCurveMode) + " ►");
        btnTrimR.setText(String.format(Locale.US, "◄ Low-Laser Red Trim: %+d%% ►", settings.lowLaserRedTrimPct));
        btnTrimG.setText(String.format(Locale.US, "◄ Low-Laser Green Trim: %+d%% ►", settings.lowLaserGreenTrimPct));
        btnTrimB.setText(String.format(Locale.US, "◄ Low-Laser Blue Trim: %+d%% ►", settings.lowLaserBlueTrimPct));
        btnResetTrim.setText("Reset RGB Trim (0%)");
    }

    private void scheduleIdleProbe() {
        if (settings.enabled) return;
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - lastIdleProbeMs < 1000L) return;
        ExecutorService exec = probeExecutor;
        final XgimiHardwareBridge b = idleProbeBridge;
        if (exec == null || exec.isShutdown() || b == null || probeInFlight) return;
        lastIdleProbeMs = now;
        probeInFlight = true;
        exec.execute(() -> {
            try {
                if (!b.isDisplayReady() || !b.isTvReady() || !b.isLutReady()) {
                    b.connect();
                }
                idleDmOk = b.isDisplayReady();
                idleLutOk = b.isLutReady();
                if (b.isTvReady()) {
                    int polledHdrType = b.getHdrType();
                    if (polledHdrType >= 0) {
                        idleHdr = (polledHdrType > 0) || (idleDmOk && b.isPlayingHdrVideoFlag());
                    }
                    idleHdrFormat = b.detectHdrFormat(polledHdrType, b.getPictureMode());
                } else {
                    idleHdr = false;
                    idleHdrFormat = XgimiHardwareBridge.HDR_FORMAT_SDR;
                }
                idleLaser = idleDmOk ? b.getLaserLevel() : -1;
                idleHwRgb = b.getCurHwCurrentRgb();
                idleTempC = b.getMaxSensorTemperatureC();
            } finally {
                probeInFlight = false;
            }
        });
    }

    private void refreshTelemetry() {
        reloadIfStale();
        DynamicEngineService.TelemetrySnapshot s = DynamicEngineService.TELEMETRY.get();
        String irisStr = ConfigStore.irisLabel(settings.irisMode);
        String webUrl = WebRemoteServer.getAccessUrl();
        if (!s.serviceRunning) {
            scheduleIdleProbe();
            int curLaser = idleLaser;
            int[] hw = idleHwRgb;
            boolean dmOk = idleDmOk;
            boolean lutOk = idleLutOk;
            boolean ovOk = OverlayController.hasSystemOverlayPermission(this) || RemoteHotkeyService.isConnected();
            boolean hkOk = RemoteHotkeyService.isConnected();
            String sigLabel = XgimiHardwareBridge.hdrFormatLabel(idleHdrFormat);
            String tempStr = idleTempC >= 0f ? String.format(Locale.US, "%.1f°C", idleTempC) : "--";

            int bleCount = BleRemoteServer.getConnectedPhoneCount();
            tvTopBadge.setText(String.format(Locale.US,
                    "IDLE | %s | %s | HAL DM:%s LUT:%s | OV:%s HK:%s BLE:%s | Web: %s",
                    irisStr, sigLabel, dmOk ? "OK" : "--", lutOk ? "OK" : "--",
                    ovOk ? "OK" : "NO", hkOk ? "OK" : "OFF",
                    bleCount > 0 ? ("ON(" + bleCount + ")") : "RDY", webUrl));
            tvTelemetry.setText(String.format(Locale.US,
                    "Status:       STOPPED (Master OFF)\n"
                    + "iPhone / Web: %s\n"
                    + "Iris Profile: %s (%dn | %d:1 | %d ANSI)\n"
                    + "Signal:       %s (desliga DBLE no projetor)\n"
                    + "Laser / Temp: %d / 1000 | %s\n"
                    + "HW Current:   %s\n\n"
                    + "Press [ENGINE: OFF] to start.",
                    webUrl,
                    irisStr, settings.measuredPeakNits, settings.nativeContrastRatio, settings.ansiContrastRatio,
                    sigLabel,
                    curLaser, tempStr,
                    hw != null ? String.format(Locale.US, "R=%d G=%d B=%d", hw[0], hw[1], hw[2]) : "--"));
            return;
        }

        boolean ovOk = OverlayController.hasSystemOverlayPermission(this) || RemoteHotkeyService.isConnected();
        boolean hkOk = RemoteHotkeyService.isConnected();
        int bleCount = BleRemoteServer.getConnectedPhoneCount();
        String sigLabel = XgimiHardwareBridge.hdrFormatLabel(s.hdrFormat);
        tvTopBadge.setText(String.format(Locale.US,
                "ACTIVE | %s | %s | HAL DM:%s LUT:%s | %s | OV:%s HK:%s BLE:%s | Web: %s",
                irisStr,
                sigLabel,
                s.halDisplayReady ? "OK" : "ERR",
                s.halLutReady ? "OK" : "ERR",
                s.vssOpen ? s.vssBackend : "VSS WAIT",
                ovOk ? "OK" : "NO", hkOk ? "OK" : "OFF",
                bleCount > 0 ? ("ON(" + bleCount + ")") : "RDY", webUrl));

        String hwStr = (s.hwCurrentRgb != null && s.hwCurrentRgb.length >= 3)
                ? String.format(Locale.US, "R=%d G=%d B=%d", s.hwCurrentRgb[0], s.hwCurrentRgb[1], s.hwCurrentRgb[2])
                : "--";
        String tempStr = s.systemTempC >= 0f ? String.format(Locale.US, "%.1f°C", s.systemTempC) : "--";
        String errLine = (s.lastError != null && !s.lastError.isEmpty())
                ? ("\nNote:         " + s.lastError) : "";

        double curRatio = Math.max(0.003, Math.min(1.0, s.targetOpticalRatio));
        double wEff = settings.measuredPeakNits * (s.ceilingLaser / 1000.0);
        double estPeakNits = s.laserBlanked ? 0.0 : (wEff * curRatio);
        double seqBlackNits = s.laserBlanked ? 0.0
                : ((wEff / (double) Math.max(1, settings.nativeContrastRatio)) * curRatio);
        double realIntraBlackNits = s.laserBlanked ? 0.0 : (seqBlackNits + s.intraSceneScatterNits);
        String seqContrastStr = s.laserBlanked ? "∞:1 (FFTB)"
                : String.format(Locale.US, "%.0f:1", settings.nativeContrastRatio / curRatio);
        String intraContrastStr = (s.laserBlanked || realIntraBlackNits <= 1e-7) ? "∞:1"
                : String.format(Locale.US, "%.0f:1", wEff / realIntraBlackNits);

        tvTelemetry.setText(String.format(Locale.US,
                "iPhone / Web: %s\n"
                + "Iris / Mode:  %s | %s\n"
                + "Signal:       %s (hdr=%d, pm=%d, dtm=%d)\n"
                + "Scene APL:    %.2f%%  P90=%.1f%%  P99.5=%.1f%%%s\n"
                + "Laser:        %d / %d (Floor %d | L=%.3f)\n"
                + "Optical Out:  %.1f nits | Seq Black: %.4f n\n"
                + "Seq Contrast: %s (Native %d:1)\n"
                + "In-Scene CR:  %s (w/ %d:1 ANSI)\n"
                + "HW / Temp:    %s | %s%s\n"
                + "256-pt LUT:   Gain=%.2fx / %.1fx  Knee=%.0f%% Toe=%d%%\n"
                + "LUT Samples:  [0]=%d [16]=%d [64]=%d [128]=%d [255]=%d\n"
                + "FFTB / Time:  %s (blanked=%s) | %.1f ms%s",
                webUrl,
                irisStr,
                ConfigStore.engineModeLabel(settings.engineMode),
                sigLabel, s.hdrType, s.pictureMode, s.hdrDyTone,
                s.linearAplPct, s.p90Pct, s.p995Pct, s.fastCutActive ? " [CUT]" : "",
                s.appliedLaser, s.ceilingLaser, s.effectiveFloorLaser, s.targetOpticalRatio,
                estPeakNits, seqBlackNits,
                seqContrastStr, settings.nativeContrastRatio,
                intraContrastStr, settings.ansiContrastRatio,
                hwStr, tempStr, s.tempUltraHigh ? " [HIGH]" : "",
                s.linearGain, s.effectiveMaxGain, s.effectiveKnee * 100.0,
                settings.simContrastToePct,
                s.lutSamples[0], s.lutSamples[1], s.lutSamples[2], s.lutSamples[3], s.lutSamples[4],
                s.fftbState, s.laserBlanked ? "YES" : "NO", s.loopLatencyMs,
                errLine));
    }

    private TextView makeSectionTitle(String label) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(Color.parseColor("#22D3EE"));
        tv.setTextSize(12f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(dp(2), dp(10), 0, dp(4));
        return tv;
    }

    private Button makeButton(View.OnClickListener onClick) {
        Button b = new Button(this);
        b.setAllCaps(false);
        b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        b.setPadding(dp(14), dp(8), dp(14), dp(8));
        b.setTextSize(14f);
        b.setTextColor(Color.parseColor("#F1F5F9"));
        b.setBackgroundResource(R.drawable.focus_btn_bg);
        b.setFocusable(true);
        b.setFocusableInTouchMode(false);
        b.setOnClickListener(onClick);
        return b;
    }

    private Button makeStepButton(final StepAction action) {
        Button b = makeButton(v -> action.onStep(+1));
        b.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                    action.onStep(-1);
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    action.onStep(+1);
                    return true;
                }
            }
            return false;
        });
        return b;
    }

    private LinearLayout.LayoutParams btnLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(6);
        return lp;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}