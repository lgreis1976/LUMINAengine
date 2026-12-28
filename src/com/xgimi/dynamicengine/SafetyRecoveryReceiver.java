package com.xgimi.dynamicengine;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Ensures the laser output gate (setScreenOnOff(true)) is never left OFF across reboots,
 * app updates, or shutdowns, and restarts the foreground service if enabled.
 */
public final class SafetyRecoveryReceiver extends BroadcastReceiver {
    private static final String TAG = "XgimiDynSafety";

    private static final String ACTION_QUICKBOOT_POWERON = "android.intent.action.QUICKBOOT_POWERON";
    private static final String ACTION_QUICKBOOT_POWEROFF = "android.intent.action.QUICKBOOT_POWEROFF";
    private static final AtomicBoolean RECOVERY_IN_FLIGHT = new AtomicBoolean(false);
    private static final AtomicBoolean SHUTDOWN_IN_FLIGHT = new AtomicBoolean(false);

    private static boolean isShutdownAction(String action) {
        return Intent.ACTION_SHUTDOWN.equals(action)
                || ACTION_QUICKBOOT_POWEROFF.equals(action);
    }

    private static boolean isExpectedAction(String action) {
        return Intent.ACTION_BOOT_COMPLETED.equals(action)
                || ACTION_QUICKBOOT_POWERON.equals(action)
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)
                || isShutdownAction(action);
    }

    private boolean isTrustedBroadcastSender() {
        // On Android 14+ (API 34, e.g. XGIMI Titan Noir), BroadcastReceiver#getSentFromUid()
        // exposes the sender UID. Allow root (0), system_server (1000), shell (2000), or -1 (unknown),
        // rejecting any third-party app (UID >= 10000) spoofing QUICKBOOT_POWERON/POWEROFF.
        if (Build.VERSION.SDK_INT < 34) {
            return true;
        }
        try {
            java.lang.reflect.Method m = BroadcastReceiver.class.getMethod("getSentFromUid");
            Object res = m.invoke(this);
            if (res instanceof Integer) {
                int sentUid = (Integer) res;
                return sentUid <= 2000;
            }
        } catch (Throwable t) {
            Log.w(TAG, "getSentFromUid check failed (rejecting): " + t.getMessage());
            return false;
        }
        return false;
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        final String action = (intent != null) ? intent.getAction() : "";
        if (!isExpectedAction(action)) {
            Log.w(TAG, "Ignoring unexpected broadcast action: " + action);
            return;
        }
        if (!isTrustedBroadcastSender()) {
            Log.w(TAG, "Ignoring untrusted third-party broadcast for action: " + action);
            return;
        }
        Log.i(TAG, "SafetyRecoveryReceiver: " + action);

        final Context appCtx = context.getApplicationContext();
        final boolean isShutdown = isShutdownAction(action);
        final PendingResult pending = goAsync();
        if (isShutdown) {
            DynamicEngineService.markShutdownRequested();
            if (!SHUTDOWN_IN_FLIGHT.compareAndSet(false, true)) {
                Log.i(TAG, "Shutdown restore already in flight; skipping duplicate " + action);
                pending.finish();
                return;
            }
            new Thread(() -> {
                try {
                    DynamicEngineService.performCoordinatedSafetyRestore(appCtx, true);
                } catch (Throwable t) {
                    Log.w(TAG, "SafetyRecoveryReceiver shutdown err: " + t.getMessage());
                } finally {
                    SHUTDOWN_IN_FLIGHT.set(false);
                    pending.finish();
                }
            }, "DynSafetyShutdown").start();
            return;
        }

        if (!SHUTDOWN_IN_FLIGHT.get()) {
            DynamicEngineService.clearShutdownRequested();
            BleRemoteServer.ensureStarted(appCtx);
            WebRemoteServer.ensureStarted(appCtx);
        }
        if (!RECOVERY_IN_FLIGHT.compareAndSet(false, true)) {
            Log.i(TAG, "SafetyRecovery already in flight; skipping duplicate " + action);
            pending.finish();
            return;
        }
        new Thread(() -> {
            try {
                DynamicEngineService.performCoordinatedSafetyRestore(appCtx, false);
            } catch (Throwable t) {
                Log.w(TAG, "SafetyRecoveryReceiver error: " + t.getMessage());
            } finally {
                RECOVERY_IN_FLIGHT.set(false);
                pending.finish();
            }
        }, "DynSafetyRecovery").start();
    }
}