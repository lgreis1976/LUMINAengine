package com.xgimi.dynamicengine;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

/**
 * Conflict-free global remote-control hotkey listener over any video app (HDMI, Kodi, Plex, Netflix):
 *  - Double-tap STAR / BOOKMARK (< 750 ms) or Hold MENU / SETTINGS / INFO (600 ms): Toggle Quick-Tune Overlay
 *  - Hold BACK (750 ms): Toggle Top Telemetry HUD ON/OFF (ignored while Quick-Tune Overlay is open)
 *  - Double-tap MUTE (< 750 ms): Toggle A/B Bypass while letting both Mute events pass
 *    through so Mute + Unmute cancel out and preserve the projector's audio state.
 */
public final class RemoteHotkeyService extends AccessibilityService {
    private static final String TAG = "XgimiDynHotkey";
    private static final long DOUBLE_TAP_WINDOW_MS = 750L;
    private static final long HOLD_MENU_MS = 600L;
    private static final long HOLD_BACK_MS = 750L;

    private static volatile RemoteHotkeyService sInstance;
    private static volatile boolean sConnected;

    public static RemoteHotkeyService getInstance() { return sInstance; }
    public static boolean isConnected() { return sConnected; }

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private long lastMuteDownMs;
    private long lastStarDownMs;
    private volatile boolean holdTriggered;
    private int holdKeyCode = -1;
    private int consumedDownKeyCode = -1;

    private final Runnable holdMenuRunnable = () -> {
        holdTriggered = true;
        DynamicEngineService.toggleOverlayPanel(this);
    };

    private final Runnable holdBackRunnable = () -> {
        holdTriggered = true;
        DynamicEngineService.toggleHud(this);
    };

    private static boolean isMuteKey(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_VOLUME_MUTE || keyCode == KeyEvent.KEYCODE_MUTE;
    }

    private static boolean isStarKey(int keyCode, int scanCode) {
        return keyCode == KeyEvent.KEYCODE_STAR
                || keyCode == KeyEvent.KEYCODE_BOOKMARK
                || keyCode == KeyEvent.KEYCODE_BUTTON_1
                || (keyCode == 313 && scanCode == 185);
    }

    private static boolean isMenuLikeKey(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_MENU
                || keyCode == KeyEvent.KEYCODE_SETTINGS
                || keyCode == KeyEvent.KEYCODE_INFO;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        sInstance = this;
        sConnected = true;
        Log.i(TAG, "RemoteHotkeyService connected");
        BleRemoteServer.ensureStarted(this);
        WebRemoteServer.ensureStarted(this);
        ConfigStore.Settings cfg = new ConfigStore(this).load();
        if (cfg.enabled) {
            DynamicEngineService.syncFromConfig(this);
        }
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        if (event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            CharSequence pkg = event.getPackageName();
            // If the OS or foreground app already opened a window/menu on ACTION_DOWN,
            // cancel any pending hold timer so we never double-trigger on top of native dialogs.
            if (pkg != null && !"com.xgimi.dynamicengine".contentEquals(pkg)
                    && holdKeyCode != -1 && !holdTriggered) {
                mainHandler.removeCallbacks(holdMenuRunnable);
                mainHandler.removeCallbacks(holdBackRunnable);
                holdKeyCode = -1;
            }
        }
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public boolean onUnbind(Intent intent) {
        mainHandler.removeCallbacks(holdMenuRunnable);
        mainHandler.removeCallbacks(holdBackRunnable);
        holdTriggered = false;
        holdKeyCode = -1;
        consumedDownKeyCode = -1;
        sConnected = false;
        sInstance = null;
        DynamicEngineService.onAccessibilityUnbound();
        return super.onUnbind(intent);
    }

    @Override
    protected boolean onKeyEvent(KeyEvent event) {
        if (event == null) return false;
        int code = event.getKeyCode();
        int action = event.getAction();
        long now = SystemClock.uptimeMillis();

        if (action == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0
                && holdKeyCode != -1 && holdKeyCode != code) {
            cancelPendingHolds();
        }

        if (action == KeyEvent.ACTION_UP && consumedDownKeyCode == code) {
            consumedDownKeyCode = -1;
            return true;
        }

        if (isStarKey(code, event.getScanCode())) {
            if (action == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                if (now - lastStarDownMs <= DOUBLE_TAP_WINDOW_MS) {
                    lastStarDownMs = 0L;
                    consumedDownKeyCode = code;
                    DynamicEngineService.toggleOverlayPanel(this);
                    return true;
                }
                lastStarDownMs = now;
            }
            return false;
        }

        if (isMuteKey(code)) {
            if (action == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                if (now - lastMuteDownMs <= DOUBLE_TAP_WINDOW_MS) {
                    lastMuteDownMs = 0L;
                    DynamicEngineService.toggleBypass(this);
                    // Return false so the 2nd Mute tap also reaches the OS and cancels out the 1st tap!
                    return false;
                }
                lastMuteDownMs = now;
            }
            return false;
        }

        if (isMenuLikeKey(code)) {
            return handleHoldShortcut(code, action, event.getRepeatCount(), holdMenuRunnable, HOLD_MENU_MS);
        }

        if (code == KeyEvent.KEYCODE_BACK) {
            if (DynamicEngineService.isOverlayPanelOpen()) {
                cancelPendingHolds();
                return false;
            }
            return handleHoldShortcut(code, action, event.getRepeatCount(), holdBackRunnable, HOLD_BACK_MS);
        }

        return false;
    }

    private void cancelPendingHolds() {
        mainHandler.removeCallbacks(holdMenuRunnable);
        mainHandler.removeCallbacks(holdBackRunnable);
        holdTriggered = false;
        holdKeyCode = -1;
    }

    private boolean handleHoldShortcut(int code, int action, int repeatCount, Runnable task, long holdMs) {
        if (action == KeyEvent.ACTION_DOWN) {
            if (repeatCount == 0) {
                cancelPendingHolds();
                holdKeyCode = code;
                mainHandler.postDelayed(task, holdMs);
            }
            return holdTriggered && holdKeyCode == code;
        } else if (action == KeyEvent.ACTION_UP) {
            mainHandler.removeCallbacks(task);
            boolean matched = holdTriggered && holdKeyCode == code;
            if (holdKeyCode == code) {
                cancelPendingHolds();
            }
            return matched;
        }
        return false;
    }
}