package com.xgimi.dynamicengine;

import android.content.Context;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Locale;

/**
 * Clean, minimal WindowManager overlay for LUMINAengine v2.0:
 *  1. Compact Top Telemetry HUD over video (non-focusable, non-touchable, excluded from VSS analysis)
 *  2. Streamlined 12-item Quick-Tune Sidebar over live video with instant Physical Iris F-stop
 *     profile switching (f/2.0, f/3.0, f/4.0, f/5.5, f/7.0, Dynamic Mode), Auto Mode,
 *     Dark-Toe Pull, and Room Geometry (Screen Size & Viewing Distance).
 */
public final class OverlayController {
    private static final String TAG = "XgimiDynOverlay";

    public interface Callback {
        void onConfigChanged();
        void onHudToggled(boolean enabled);
        void onPanelClosed();
    }

    private interface StepAction {
        void onStep(int dir);
    }

    private final Context appOverlayCtx;
    private final ConfigStore config;
    private final Callback callback;
    private final WindowManager wm;
    private WindowManager activeHudWm;
    private WindowManager activePanelWm;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private View hudRoot;
    private TextView hudText;
    private volatile boolean hudVisible;
    private volatile int hudMeasuredBottomPx = 80;

    private View panelRoot;
    private TextView panelTele;
    private Button pBtnEngine;
    private Button pBtnBypass;
    private Button pBtnIris;
    private Button pBtnMode;
    private Button pBtnShadow;
    private Button pBtnToe;
    private Button pBtnScreenSize;
    private Button pBtnViewDist;
    private Button pBtnFftb;
    private Button pBtnFftbFade;
    private Button pBtnHud;
    private Button pBtnClose;
    private volatile boolean panelVisible;

    private volatile String lastOverlayError = "";
    private volatile ConfigStore.Settings cachedSettings;
    private long lastHudUpdateMs;

    public OverlayController(Context context, ConfigStore config, Callback callback) {
        Context appCtx = context.getApplicationContext();
        Context resolvedCtx = appCtx;
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                DisplayManager dm = (DisplayManager) appCtx.getSystemService(Context.DISPLAY_SERVICE);
                Display defDisp = (dm != null) ? dm.getDisplay(Display.DEFAULT_DISPLAY) : null;
                if (defDisp != null) {
                    Context dispCtx = appCtx.createDisplayContext(defDisp);
                    resolvedCtx = dispCtx.createWindowContext(
                            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null);
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "createWindowContext fallback: " + t.getMessage());
            resolvedCtx = appCtx;
        }
        this.appOverlayCtx = resolvedCtx;
        this.config = config;
        this.cachedSettings = config.load();
        this.callback = callback;
        this.wm = (WindowManager) this.appOverlayCtx.getSystemService(Context.WINDOW_SERVICE);
    }

    public void setCachedSettings(ConfigStore.Settings next) {
        if (next != null) {
            this.cachedSettings = next.copy();
        }
    }

    /** Drops views bound to an unbound AccessibilityService context to avoid leaks and ghost HUDs. */
    public void onAccessibilityUnbound() {
        mainHandler.post(() -> {
            boolean recreateHud = false;
            if (hudRoot != null && hudRoot.getContext() != appOverlayCtx) {
                recreateHud = hudVisible;
                hideHudInternal();
            }
            if (panelRoot != null && panelRoot.getContext() != appOverlayCtx) {
                hidePanelInternal();
            }
            ConfigStore.Settings cfg = cachedSettings;
            if (recreateHud && cfg != null && cfg.enabled && cfg.hudEnabled && canDrawOverlays()) {
                showHudInternal();
            }
        });
    }

    public static boolean hasSystemOverlayPermission(Context ctx) {
        try {
            return Settings.canDrawOverlays(ctx);
        } catch (Throwable t) {
            return false;
        }
    }

    public boolean canDrawOverlays() {
        return hasSystemOverlayPermission(appOverlayCtx) || RemoteHotkeyService.isConnected();
    }

    public boolean isHudVisible() { return hudVisible; }
    public boolean isPanelVisible() { return panelVisible; }
    public String getLastOverlayError() { return lastOverlayError; }

    /**
     * Top scan rows (in 1080p VSS frame coordinates) to exclude in VSSCapture so our own HUD bar
     * never triggers bright-peak or FFTB veto, even on 4K UI surfaces or enlarged TV font scaling.
     */
    public int getHudExcludePx() {
        return hudVisible ? Math.max(48, Math.min(150, hudMeasuredBottomPx)) : 0;
    }

    private Context resolveOverlayUiContext() {
        RemoteHotkeyService a11y = RemoteHotkeyService.getInstance();
        return (a11y != null) ? a11y : appOverlayCtx;
    }

    private WindowManager addOverlayView(View view, WindowManager.LayoutParams lp) throws Exception {
        RemoteHotkeyService a11y = RemoteHotkeyService.getInstance();
        if (a11y != null && view.getContext() == a11y) {
            try {
                WindowManager a11yWm = (WindowManager) a11y.getSystemService(Context.WINDOW_SERVICE);
                if (a11yWm != null) {
                    lp.type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY;
                    a11yWm.addView(view, lp);
                    return a11yWm;
                }
            } catch (Throwable t) {
                lastOverlayError = "A11yOverlay:" + t.getClass().getSimpleName() + ":" + t.getMessage();
                Log.w(TAG, "TYPE_ACCESSIBILITY_OVERLAY failed, trying TYPE_APPLICATION_OVERLAY: " + lastOverlayError);
            }
        }
        if (wm == null) throw new IllegalStateException("WindowManager unavailable");
        lp.type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
        wm.addView(view, lp);
        return wm;
    }

    private void runOnUiImmediateOrPost(Runnable action) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action.run();
        } else {
            mainHandler.post(action);
        }
    }

    public void setHudVisible(final boolean show) {
        runOnUiImmediateOrPost(() -> {
            if (show) showHudInternal();
            else hideHudInternal();
        });
    }

    public void showPanel() {
        runOnUiImmediateOrPost(this::showPanelInternal);
    }

    public void hidePanel() {
        runOnUiImmediateOrPost(this::hidePanelInternal);
    }

    public void togglePanel() {
        runOnUiImmediateOrPost(() -> {
            if (panelVisible) hidePanelInternal();
            else showPanelInternal();
        });
    }

    public void refreshPanelIfVisible() {
        runOnUiImmediateOrPost(this::refreshPanelLabels);
    }

    public void updateTelemetry(final DynamicEngineService.TelemetrySnapshot snap) {
        if (snap == null) return;
        if (!hudVisible && !panelVisible) return;
        long now = android.os.SystemClock.uptimeMillis();
        if (snap.serviceRunning && (now - lastHudUpdateMs < 220L)) return;
        lastHudUpdateMs = now;

        mainHandler.post(() -> {
            ConfigStore.Settings hCfg = cachedSettings;
            if (hCfg == null) {
                hCfg = config.load();
                cachedSettings = hCfg;
            }
            if (hudVisible && hudText != null) {
                if (snap.serviceRunning) {
                    double r = Math.max(0.003, Math.min(1.0, snap.targetOpticalRatio));
                    double wEff = hCfg.measuredPeakNits * (snap.ceilingLaser / 1000.0);
                    double estNits = snap.laserBlanked ? 0.0 : (wEff * r);
                    String cStr = snap.laserBlanked ? "inf:1"
                            : String.format(Locale.US, "%.0f:1", hCfg.nativeContrastRatio / r);
                    String tempStr = snap.systemTempC >= 0f
                            ? String.format(Locale.US, " | %.0f°C", snap.systemTempC) : "";
                    hudText.setText(String.format(Locale.US,
                            "%s | %s | APL %.1f%% | %.1fn | %s | Laser %d/%d | LUT %.2fx | Toe %d%%%s | FFTB %s%s",
                            XgimiHardwareBridge.hdrFormatLabel(snap.hdrFormat),
                            ConfigStore.irisLabel(hCfg.irisMode),
                            snap.linearAplPct, estNits, cStr,
                            snap.appliedLaser, snap.ceilingLaser,
                            snap.linearGain, hCfg.simContrastToePct, tempStr, snap.fftbState,
                            snap.bypassActive ? " [BYPASS]" : (snap.fastCutActive ? " [CUT]" : "")));
                } else {
                    hudText.setText("LUMINAengine v2.1.1: STOPPED (ENGINE OFF)");
                }
            }
            if (panelVisible && pBtnBypass != null) {
                boolean liveBypass = DynamicEngineService.getLiveBypassState();
                pBtnBypass.setText("Bypass A/B: " + (liveBypass ? "ON (Original)" : "OFF (Active)"));
                pBtnBypass.setTextColor(Color.parseColor(liveBypass ? "#FBBF24" : "#E2E8F0"));
            }
            if (panelVisible && panelTele != null) {
                if (snap.serviceRunning) {
                    String tempStr = snap.systemTempC >= 0f
                            ? String.format(Locale.US, "  %.0f°C", snap.systemTempC) : "";
                    panelTele.setText(String.format(Locale.US,
                            "%s  %s  APL=%.1f%%  P99.5=%.0f%%  Floor=%d%s\nLaser=%d/%d  LUT=%.2fx/%.1fx  Toe=%d%%  FFTB=%s",
                            XgimiHardwareBridge.hdrFormatLabel(snap.hdrFormat),
                            ConfigStore.irisLabel(hCfg.irisMode),
                            snap.linearAplPct, snap.p995Pct, snap.effectiveFloorLaser, tempStr,
                            snap.appliedLaser, snap.ceilingLaser,
                            snap.linearGain, snap.effectiveMaxGain,
                            hCfg.simContrastToePct,
                            snap.fftbState));
                } else {
                    panelTele.setText("Engine OFF — press [Engine: ON/OFF] to activate");
                }
            }
        });
    }

    private void showHudInternal() {
        if (hudVisible || !canDrawOverlays()) return;
        try {
            Context uiCtx = resolveOverlayUiContext();
            LinearLayout box = new LinearLayout(uiCtx);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(Color.parseColor("#D0070A10"));
            bg.setCornerRadius(dp(uiCtx, 10));
            bg.setStroke(dp(uiCtx, 1), Color.parseColor("#22D3EE"));
            box.setBackground(bg);
            box.setPadding(dp(uiCtx, 14), dp(uiCtx, 5), dp(uiCtx, 14), dp(uiCtx, 5));

            hudText = new TextView(uiCtx);
            hudText.setTextColor(Color.parseColor("#E2E8F0"));
            hudText.setTextSize(12f);
            hudText.setTypeface(Typeface.MONOSPACE);
            hudText.setSingleLine(true);
            hudText.setText("LUMINAengine v2.1.1 — Initializing...");
            box.addView(hudText);

            final int topMarginPx = dp(uiCtx, 10);
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            lp.y = topMarginPx;

            final int screenH = Math.max(1080, uiCtx.getResources().getDisplayMetrics().heightPixels);
            hudMeasuredBottomPx = Math.round((topMarginPx + dp(uiCtx, 38)) * (1080f / screenH));
            box.addOnLayoutChangeListener((v, left, top, right, bottom, oL, oT, oR, oB) -> {
                int h = bottom - top;
                if (h > 0) {
                    int rawBottom = topMarginPx + h + dp(uiCtx, 6);
                    int curScreenH = Math.max(1080, v.getResources().getDisplayMetrics().heightPixels);
                    hudMeasuredBottomPx = Math.round(rawBottom * (1080f / curScreenH));
                }
            });

            activeHudWm = addOverlayView(box, lp);
            hudRoot = box;
            hudVisible = true;
            lastOverlayError = "";
        } catch (Throwable t) {
            lastOverlayError = t.getClass().getSimpleName() + ": " + t.getMessage();
            Log.w(TAG, "showHud failed: " + lastOverlayError);
            hudVisible = false;
            hudRoot = null;
            activeHudWm = null;
        }
    }

    private void hideHudInternal() {
        if (hudRoot != null) {
            WindowManager targetWm = (activeHudWm != null) ? activeHudWm : wm;
            try {
                if (targetWm != null) targetWm.removeView(hudRoot);
            } catch (Throwable ignored) {}
        }
        hudRoot = null;
        hudText = null;
        activeHudWm = null;
        hudVisible = false;
    }

    private void showPanelInternal() {
        if (panelVisible) {
            refreshPanelLabels();
            return;
        }
        if (!canDrawOverlays()) {
            lastOverlayError = "Overlay permission & Accessibility not granted";
            return;
        }
        try {
            Context uiCtx = resolveOverlayUiContext();
            LinearLayout card = new LinearLayout(uiCtx) {
                private boolean backDownInPanel = false;

                @Override
                public boolean dispatchKeyEvent(KeyEvent event) {
                    if (event.getKeyCode() == KeyEvent.KEYCODE_BACK) {
                        int action = event.getAction();
                        if (action == KeyEvent.ACTION_DOWN) {
                            if (event.getRepeatCount() == 0) {
                                backDownInPanel = true;
                            }
                            return true;
                        }
                        if (action == KeyEvent.ACTION_UP) {
                            if (backDownInPanel && !event.isCanceled()) {
                                backDownInPanel = false;
                                hidePanelInternal();
                            }
                            return true;
                        }
                    }
                    return super.dispatchKeyEvent(event);
                }
            };
            card.setOrientation(LinearLayout.VERTICAL);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(Color.parseColor("#F0070A10"));
            bg.setCornerRadius(dp(uiCtx, 12));
            bg.setStroke(dp(uiCtx, 2), Color.parseColor("#22D3EE"));
            card.setBackground(bg);
            int pad = dp(uiCtx, 14);
            card.setPadding(pad, pad, pad, pad);

            TextView title = new TextView(uiCtx);
            title.setText("LUMINAengine v2.1.1 QUICK TUNE");
            title.setTextColor(Color.parseColor("#22D3EE"));
            title.setTextSize(14f);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            card.addView(title);

            panelTele = new TextView(uiCtx);
            panelTele.setTextColor(Color.parseColor("#CBD5E1"));
            panelTele.setTextSize(11.5f);
            panelTele.setTypeface(Typeface.MONOSPACE);
            panelTele.setPadding(0, dp(uiCtx, 4), 0, dp(uiCtx, 8));
            card.addView(panelTele);

            ScrollView scroll = new ScrollView(uiCtx);
            LinearLayout list = new LinearLayout(uiCtx);
            list.setOrientation(LinearLayout.VERTICAL);

            pBtnEngine = makeTogglePanelBtn(uiCtx, v -> {
                config.update(cfg -> cfg.enabled = !cfg.enabled);
                callback.onConfigChanged();
                refreshPanelLabels();
            });
            pBtnBypass = makeTogglePanelBtn(uiCtx, v -> {
                DynamicEngineService.toggleBypass(uiCtx);
                refreshPanelLabels();
            });
            pBtnIris = makeStepPanelBtn(uiCtx, dir -> {
                config.update(cfg -> cfg.selectIrisSlot(ConfigStore.stepModulo(cfg.irisMode, ConfigStore.IRIS_COUNT, dir)));
                callback.onConfigChanged();
                refreshPanelLabels();
            });
            pBtnMode = makeStepPanelBtn(uiCtx, dir -> {
                config.update(cfg -> cfg.engineMode = ConfigStore.stepModulo(cfg.engineMode, ConfigStore.MODE_COUNT, dir));
                callback.onConfigChanged();
                refreshPanelLabels();
            });
            pBtnShadow = makeStepPanelBtn(uiCtx, dir -> {
                config.update(cfg -> cfg.shadowExpansion = ConfigStore.stepModulo(cfg.shadowExpansion, 4, dir));
                callback.onConfigChanged();
                refreshPanelLabels();
            });
            pBtnToe = makeStepPanelBtn(uiCtx, dir -> {
                config.update(cfg -> cfg.simContrastToePct = ConfigStore.stepInCycle(
                        cfg.simContrastToePct, ConfigStore.SIM_TOE_STOPS, dir));
                callback.onConfigChanged();
                refreshPanelLabels();
            });
            pBtnScreenSize = makeStepPanelBtn(uiCtx, dir -> {
                config.update(cfg -> cfg.screenInches = ConfigStore.stepScreenInches(cfg.screenInches, dir));
                callback.onConfigChanged();
                refreshPanelLabels();
            });
            pBtnViewDist = makeStepPanelBtn(uiCtx, dir -> {
                config.update(cfg -> cfg.viewingDistanceCm = ConfigStore.stepViewingDistanceCm(cfg.viewingDistanceCm, dir));
                callback.onConfigChanged();
                refreshPanelLabels();
            });
            pBtnFftb = makeTogglePanelBtn(uiCtx, v -> {
                config.update(cfg -> cfg.fftbEnabled = !cfg.fftbEnabled);
                callback.onConfigChanged();
                refreshPanelLabels();
            });
            pBtnFftbFade = makeStepPanelBtn(uiCtx, dir -> {
                config.update(cfg -> cfg.fftbFadeMode = ConfigStore.stepModulo(cfg.fftbFadeMode, 4, dir));
                callback.onConfigChanged();
                refreshPanelLabels();
            });
            pBtnHud = makeTogglePanelBtn(uiCtx, v -> {
                ConfigStore.Settings updated = config.update(cfg -> cfg.hudEnabled = !cfg.hudEnabled);
                callback.onHudToggled(updated.hudEnabled);
                refreshPanelLabels();
            });
            pBtnClose = makeTogglePanelBtn(uiCtx, v -> hidePanelInternal());

            Button[] btns = {
                    pBtnEngine, pBtnBypass, pBtnIris, pBtnMode,
                    pBtnShadow, pBtnToe, pBtnScreenSize, pBtnViewDist,
                    pBtnFftb, pBtnFftbFade, pBtnHud, pBtnClose
            };
            for (Button b : btns) {
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, dp(uiCtx, 38));
                blp.bottomMargin = dp(uiCtx, 5);
                list.addView(b, blp);
            }
            scroll.addView(list);
            card.addView(scroll, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT));

            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    dp(uiCtx, 330),
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
            lp.x = dp(uiCtx, 20);

            activePanelWm = addOverlayView(card, lp);
            panelRoot = card;
            panelVisible = true;
            lastOverlayError = "";
            refreshPanelLabels();
            pBtnEngine.requestFocus();
        } catch (Throwable t) {
            lastOverlayError = t.getClass().getSimpleName() + ": " + t.getMessage();
            Log.w(TAG, "showPanel failed: " + lastOverlayError);
            panelVisible = false;
            panelRoot = null;
            activePanelWm = null;
        }
    }

    private void hidePanelInternal() {
        boolean wasVisible = panelVisible;
        if (panelRoot != null) {
            WindowManager targetWm = (activePanelWm != null) ? activePanelWm : wm;
            try {
                if (targetWm != null) targetWm.removeView(panelRoot);
            } catch (Throwable ignored) {}
        }
        panelRoot = null;
        activePanelWm = null;
        panelVisible = false;
        if (wasVisible && callback != null) {
            callback.onPanelClosed();
        }
    }

    private void refreshPanelLabels() {
        ConfigStore.Settings cfg = config.load();
        cachedSettings = cfg;
        if (!panelVisible) return;
        boolean liveBypass = DynamicEngineService.getLiveBypassState();
        double fovArea = JointLaserGammaEngine.computeScreenAreaDeg2(
                cfg.screenInches, cfg.viewingDistanceCm / 100.0);

        pBtnEngine.setText("Engine: " + (cfg.enabled ? "ON" : "OFF"));
        pBtnEngine.setTextColor(Color.parseColor(cfg.enabled ? "#2DD4BF" : "#FF2E63"));
        pBtnBypass.setText("Bypass A/B: " + (liveBypass ? "ON (Original)" : "OFF (Active)"));
        pBtnBypass.setTextColor(Color.parseColor(liveBypass ? "#FBBF24" : "#E2E8F0"));
        pBtnIris.setText(String.format(Locale.US, "◄ Iris: %s (%dn | %d:1) ►",
                ConfigStore.irisLabel(cfg.irisMode), cfg.measuredPeakNits, cfg.nativeContrastRatio));
        pBtnMode.setText("◄ Mode: " + ConfigStore.engineModeLabel(cfg.engineMode) + " ►");
        pBtnShadow.setText("◄ Shadow Detail: " + ConfigStore.shadowLabel(cfg.shadowExpansion) + " ►");
        pBtnToe.setText(String.format(Locale.US, "◄ Dark-Toe Pull: %d%% (L<0.85) ►", cfg.simContrastToePct));
        pBtnScreenSize.setText(String.format(Locale.US, "◄ Screen Size: %d\" (%.0f deg²) ►", cfg.screenInches, fovArea));
        pBtnViewDist.setText(String.format(Locale.US, "◄ Viewing Dist: %.2f m ►", cfg.viewingDistanceCm / 100.0));
        pBtnFftb.setText("FFTB Blackout: " + (cfg.fftbEnabled ? "ON" : "OFF"));
        pBtnFftbFade.setText("◄ FFTB Fade: " + ConfigStore.fftbFadeLabel(cfg.fftbFadeMode) + " ►");
        pBtnHud.setText("Top HUD Overlay: " + (cfg.hudEnabled ? "ON" : "OFF"));
        pBtnClose.setText("Close Overlay [Back]");
    }

    private Button makeTogglePanelBtn(Context ctx, View.OnClickListener onClick) {
        Button b = new Button(ctx);
        b.setAllCaps(false);
        b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        b.setPadding(dp(ctx, 12), dp(ctx, 4), dp(ctx, 12), dp(ctx, 4));
        b.setTextSize(13f);
        b.setTextColor(Color.parseColor("#F1F5F9"));
        b.setBackgroundResource(R.drawable.focus_btn_bg);
        b.setFocusable(true);
        b.setFocusableInTouchMode(false);
        b.setOnClickListener(onClick);
        return b;
    }

    private Button makeStepPanelBtn(Context ctx, final StepAction action) {
        Button b = makeTogglePanelBtn(ctx, v -> action.onStep(+1));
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

    private static int dp(Context ctx, int v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }
}