package com.xgimi.dynamicengine;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattServer;
import android.bluetooth.BluetoothGattServerCallback;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.AdvertiseCallback;
import android.bluetooth.le.AdvertiseData;
import android.bluetooth.le.AdvertiseSettings;
import android.bluetooth.le.BluetoothLeAdvertiser;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.ParcelUuid;
import android.os.SystemClock;
import android.util.Log;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Zero-Internet, 100% offline BLE GATT Server for LUMINAengine v2.0.
 *
 *  - Consumes minimal CPU when no phone is connected (hardware BLE controller advertises 18-byte UUID).
 *  - Streams live 104-byte optical telemetry + 17-pt 12-bit LUT curve at ~7 Hz while a phone is subscribed,
 *    plus instant push whenever any parameter or A/B Bypass changes.
 *  - Remains reachable even when Engine is Master OFF so the phone can turn the Engine ON remotely.
 */
public final class BleRemoteServer {
    private static final String TAG = "XgimiDynBle";
    private static final long PUSH_ACTIVE_INTERVAL_MS = 140L; // ~7.1 Hz live telemetry
    private static final long PUSH_IDLE_INTERVAL_MS = 500L;   // 2 Hz when Engine is OFF
    private static final long NOTIFY_INFLIGHT_TIMEOUT_MS = 260L;

    private static final class ClientSession {
        final BluetoothDevice device;
        final ArrayDeque<byte[]> pendingChunks = new ArrayDeque<>();
        volatile int mtu = 23;
        volatile boolean notificationsEnabled = false;
        volatile boolean notifyInFlight = false;
        volatile long notifySentAtMs = 0L;
        long notifyBatchGen = 0L;
        long inFlightBatchGen = 0L;
        int chunkSeq = 0;

        ClientSession(BluetoothDevice device) {
            this.device = device;
        }
    }

    private static volatile BleRemoteServer sInstance;

    public static synchronized void ensureStarted(Context context) {
        if (context == null) return;
        if (sInstance == null) {
            sInstance = new BleRemoteServer(context.getApplicationContext());
        }
        sInstance.startIfNeeded();
    }

    public static void notifyImmediateStateChange() {
        BleRemoteServer srv = sInstance;
        if (srv != null) {
            srv.requestImmediatePush();
        }
    }

    public static int getConnectedPhoneCount() {
        BleRemoteServer srv = sInstance;
        return (srv != null) ? srv.sessions.size() : 0;
    }

    private final Context appCtx;
    private final ConfigStore configStore;
    private final Map<String, ClientSession> sessions = new ConcurrentHashMap<>();

    private HandlerThread bleThread;
    private Handler bleHandler;
    private BluetoothManager btManager;
    private BluetoothAdapter btAdapter;
    private BluetoothGattServer gattServer;
    private BluetoothLeAdvertiser advertiser;
    private BluetoothGattCharacteristic telemetryChar;
    private volatile boolean advertising;
    private boolean btReceiverRegistered;

    // Lightweight idle hardware probe used ONLY while a phone is connected and Engine is OFF
    private final Object idleProbeLock = new Object();
    private XgimiHardwareBridge idleBridge;
    private long lastIdleProbeMs;
    private boolean idleDmOk;
    private boolean idleTvOk;
    private boolean idleLutOk;
    private boolean idleHdr;
    private int idleHdrType;
    private int idleHdrFormat;
    private int idlePicMode = -1;
    private int idleDtm = -1;
    private int idleLaser = 1000;
    private int[] idleHwRgb;
    private float idleTempC = -1f;
    private boolean idleTempHigh;
    private int idleLensMode = -1;

    private final Runnable periodicPushTask = new Runnable() {
        @Override
        public void run() {
            pushTelemetryToSubscribers();
            if (!hasActiveSubscribers()) {
                disconnectIdleBridge();
                return;
            }
            boolean active = DynamicEngineService.TELEMETRY.get().serviceRunning;
            long nextMs = active ? PUSH_ACTIVE_INTERVAL_MS : PUSH_IDLE_INTERVAL_MS;
            Handler h = bleHandler;
            if (h != null) {
                h.removeCallbacks(this);
                h.postDelayed(this, nextMs);
            }
        }
    };

    private final BroadcastReceiver btStateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || !BluetoothAdapter.ACTION_STATE_CHANGED.equals(intent.getAction())) {
                return;
            }
            int st = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR);
            Handler h = bleHandler;
            if (h == null) return;
            if (st == BluetoothAdapter.STATE_ON) {
                h.post(() -> setupGattAndAdvertise());
            } else if (st == BluetoothAdapter.STATE_OFF || st == BluetoothAdapter.STATE_TURNING_OFF) {
                h.post(() -> teardownGattLocked());
            }
        }
    };

    private final AdvertiseCallback advertiseCallback = new AdvertiseCallback() {
        @Override
        public void onStartSuccess(AdvertiseSettings settingsInEffect) {
            advertising = true;
            Log.i(TAG, "BLE GATT advertising active (LUMINAengine v2.0)");
        }

        @Override
        public void onStartFailure(int errorCode) {
            advertising = false;
            if (errorCode == ADVERTISE_FAILED_ALREADY_STARTED) {
                advertising = true;
            } else {
                Log.w(TAG, "BLE advertising start failed with code " + errorCode);
            }
        }
    };

    private final BluetoothGattServerCallback gattCallback = new BluetoothGattServerCallback() {
        @Override
        public void onConnectionStateChange(BluetoothDevice device, int status, int newState) {
            if (device == null) return;
            final String addr = device.getAddress();
            Handler h = bleHandler;
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                // BLE controllers implicitly stop advertising upon accepting a peripheral link
                advertising = false;
                if (h != null) {
                    h.post(() -> {
                        sessions.put(addr, new ClientSession(device));
                        Log.i(TAG, "BLE phone connected: " + addr);
                    });
                } else {
                    sessions.put(addr, new ClientSession(device));
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                Log.i(TAG, "BLE phone disconnected: " + addr);
                if (h != null) {
                    h.post(() -> {
                        sessions.remove(addr);
                        if (!hasActiveSubscribers()) {
                            disconnectIdleBridge();
                        }
                        restartAdvertisingAfterDisconnectLocked();
                    });
                } else {
                    sessions.remove(addr);
                }
            }
        }

        @Override
        public void onMtuChanged(BluetoothDevice device, int mtu) {
            if (device == null) return;
            final int clampedMtu = Math.max(23, mtu);
            Handler h = bleHandler;
            if (h != null) {
                h.post(() -> {
                    ClientSession cs = sessions.computeIfAbsent(device.getAddress(), k -> new ClientSession(device));
                    cs.mtu = clampedMtu;
                    Log.i(TAG, "BLE MTU negotiated: " + cs.mtu + " for " + device.getAddress());
                });
            }
        }

        @Override
        public void onCharacteristicReadRequest(
                BluetoothDevice device,
                int requestId,
                int offset,
                BluetoothGattCharacteristic characteristic
        ) {
            BluetoothGattServer srv = gattServer;
            if (srv == null || device == null) return;
            try {
                if (characteristic != null && BleProtocol.CHAR_TELEMETRY_UUID.equals(characteristic.getUuid())) {
                    byte[] payload = buildSnapshotPacket();
                    byte[] slice;
                    if (offset <= 0) {
                        slice = payload;
                    } else if (offset >= payload.length) {
                        slice = new byte[0];
                    } else {
                        slice = Arrays.copyOfRange(payload, offset, payload.length);
                    }
                    srv.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, slice);
                } else {
                    srv.sendResponse(device, requestId, BluetoothGatt.GATT_READ_NOT_PERMITTED, offset, null);
                }
            } catch (SecurityException se) {
                Log.w(TAG, "onCharacteristicReadRequest perm: " + se.getMessage());
            }
        }

        @Override
        public void onDescriptorReadRequest(
                BluetoothDevice device,
                int requestId,
                int offset,
                BluetoothGattDescriptor descriptor
        ) {
            BluetoothGattServer srv = gattServer;
            if (srv == null || device == null) return;
            try {
                ClientSession cs = sessions.get(device.getAddress());
                byte[] val = (cs != null && cs.notificationsEnabled)
                        ? BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                        : BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE;
                srv.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, val);
            } catch (SecurityException ignored) {}
        }

        @Override
        public void onDescriptorWriteRequest(
                BluetoothDevice device,
                int requestId,
                BluetoothGattDescriptor descriptor,
                boolean preparedWrite,
                boolean responseNeeded,
                int offset,
                byte[] value
        ) {
            BluetoothGattServer srv = gattServer;
            if (srv == null || device == null) return;
            boolean isCccd = descriptor != null && BleProtocol.CCCD_UUID.equals(descriptor.getUuid());
            final boolean enable = isCccd && value != null && value.length >= 2
                    && (value[0] != 0 || value[1] != 0);
            if (responseNeeded) {
                try {
                    srv.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null);
                } catch (SecurityException ignored) {}
            }
            if (isCccd) {
                Handler h = bleHandler;
                if (h != null) {
                    h.post(() -> {
                        ClientSession cs = sessions.computeIfAbsent(device.getAddress(), k -> new ClientSession(device));
                        synchronized (gattNotifyLock) {
                            cs.notificationsEnabled = enable;
                            cs.notifyInFlight = false;
                            cs.notifyBatchGen++;
                            cs.pendingChunks.clear();
                        }
                        if (enable) {
                            schedulePushLoopNow();
                        }
                    });
                }
            }
        }

        @Override
        public void onCharacteristicWriteRequest(
                BluetoothDevice device,
                int requestId,
                BluetoothGattCharacteristic characteristic,
                boolean preparedWrite,
                boolean responseNeeded,
                int offset,
                byte[] value
        ) {
            BluetoothGattServer srv = gattServer;
            int status = BluetoothGatt.GATT_WRITE_NOT_PERMITTED;
            if (characteristic != null && BleProtocol.CHAR_COMMAND_UUID.equals(characteristic.getUuid())
                    && offset == 0 && !preparedWrite) {
                BleProtocol.DecodedCommand cmd = new BleProtocol.DecodedCommand();
                if (BleProtocol.decodeCommand(value, cmd)) {
                    status = BluetoothGatt.GATT_SUCCESS;
                    Handler h = bleHandler;
                    if (h != null) {
                        h.post(() -> applyRemoteCommand(cmd));
                    }
                } else {
                    status = BluetoothGatt.GATT_INVALID_ATTRIBUTE_LENGTH;
                }
            }
            if (responseNeeded && srv != null && device != null) {
                try {
                    srv.sendResponse(device, requestId, status, 0, null);
                } catch (SecurityException ignored) {}
            }
        }

        @Override
        public void onNotificationSent(BluetoothDevice device, int status) {
            if (device == null) return;
            ClientSession cs = sessions.get(device.getAddress());
            if (cs != null) {
                Handler h = bleHandler;
                if (h != null) {
                    h.post(() -> {
                        synchronized (gattNotifyLock) {
                            cs.notifyInFlight = false;
                            if (cs.inFlightBatchGen == cs.notifyBatchGen) {
                                sendNextQueuedChunkLocked(cs);
                            }
                        }
                    });
                } else {
                    synchronized (gattNotifyLock) {
                        cs.notifyInFlight = false;
                    }
                }
            }
        }
    };

    private BleRemoteServer(Context appCtx) {
        this.appCtx = appCtx;
        this.configStore = new ConfigStore(appCtx);
    }

    private synchronized void startIfNeeded() {
        if (bleThread == null || !bleThread.isAlive()) {
            bleThread = new HandlerThread("XgimiBleServer");
            bleThread.start();
            bleHandler = new Handler(bleThread.getLooper());
        }
        if (!btReceiverRegistered) {
            try {
                appCtx.registerReceiver(btStateReceiver,
                        new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED));
                btReceiverRegistered = true;
            } catch (Throwable ignored) {}
        }
        bleHandler.post(this::setupGattAndAdvertise);
    }

    private void requestImmediatePush() {
        Handler h = bleHandler;
        if (h != null && hasActiveSubscribers()) {
            h.post(this::pushTelemetryToSubscribers);
        }
    }

    private void schedulePushLoopNow() {
        Handler h = bleHandler;
        if (h != null) {
            h.removeCallbacks(periodicPushTask);
            h.post(periodicPushTask);
        }
    }

    private boolean hasActiveSubscribers() {
        for (ClientSession cs : sessions.values()) {
            if (cs.notificationsEnabled) return true;
        }
        return false;
    }

    private void setupGattAndAdvertise() {
        try {
            if (btManager == null) {
                btManager = (BluetoothManager) appCtx.getSystemService(Context.BLUETOOTH_SERVICE);
            }
            if (btManager == null) return;
            btAdapter = btManager.getAdapter();
            if (btAdapter == null || !btAdapter.isEnabled()) return;

            if (gattServer == null) {
                BluetoothGattServer srv = btManager.openGattServer(appCtx, gattCallback);
                if (srv == null) return;

                BluetoothGattService svc = new BluetoothGattService(
                        BleProtocol.SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY);

                BluetoothGattCharacteristic tele = new BluetoothGattCharacteristic(
                        BleProtocol.CHAR_TELEMETRY_UUID,
                        BluetoothGattCharacteristic.PROPERTY_READ
                                | BluetoothGattCharacteristic.PROPERTY_NOTIFY,
                        BluetoothGattCharacteristic.PERMISSION_READ);
                BluetoothGattDescriptor cccd = new BluetoothGattDescriptor(
                        BleProtocol.CCCD_UUID,
                        BluetoothGattDescriptor.PERMISSION_READ
                                | BluetoothGattDescriptor.PERMISSION_WRITE);
                tele.addDescriptor(cccd);

                BluetoothGattCharacteristic cmd = new BluetoothGattCharacteristic(
                        BleProtocol.CHAR_COMMAND_UUID,
                        BluetoothGattCharacteristic.PROPERTY_WRITE
                                | BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
                        BluetoothGattCharacteristic.PERMISSION_WRITE);

                svc.addCharacteristic(tele);
                svc.addCharacteristic(cmd);
                srv.addService(svc);

                gattServer = srv;
                telemetryChar = tele;
            }
            ensureAdvertisingLocked();
        } catch (SecurityException se) {
            Log.w(TAG, "BLE permission not yet granted (run Install.bat): " + se.getMessage());
        } catch (Throwable t) {
            Log.w(TAG, "setupGattAndAdvertise error: " + t.getMessage());
        }
    }

    private void restartAdvertisingAfterDisconnectLocked() {
        advertising = false;
        try {
            if (advertiser != null && btAdapter != null && btAdapter.isEnabled()) {
                advertiser.stopAdvertising(advertiseCallback);
            }
        } catch (Throwable ignored) {}
        ensureAdvertisingLocked();
    }

    private void ensureAdvertisingLocked() {
        if (advertising || btAdapter == null || !btAdapter.isEnabled()) return;
        try {
            advertiser = btAdapter.getBluetoothLeAdvertiser();
            if (advertiser == null) return;

            AdvertiseSettings settings = new AdvertiseSettings.Builder()
                    .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                    .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
                    .setConnectable(true)
                    .setTimeout(0)
                    .build();

            // Primary adv packet strictly 18 bytes (128-bit UUID only) — never hits 31-byte overflow!
            AdvertiseData advData = new AdvertiseData.Builder()
                    .setIncludeDeviceName(false)
                    .setIncludeTxPowerLevel(false)
                    .addServiceUuid(new ParcelUuid(BleProtocol.SERVICE_UUID))
                    .build();

            AdvertiseData scanResponse = new AdvertiseData.Builder()
                    .setIncludeDeviceName(false)
                    .addManufacturerData(BleProtocol.MANUFACTURER_ID, BleProtocol.SCAN_RESPONSE_TAG)
                    .build();

            advertiser.startAdvertising(settings, advData, scanResponse, advertiseCallback);
        } catch (SecurityException se) {
            Log.w(TAG, "startAdvertising permission missing: " + se.getMessage());
        } catch (Throwable t) {
            Log.w(TAG, "startAdvertising error: " + t.getMessage());
        }
    }

    private void teardownGattLocked() {
        advertising = false;
        sessions.clear();
        disconnectIdleBridge();
        try {
            if (advertiser != null && btAdapter != null && btAdapter.isEnabled()) {
                advertiser.stopAdvertising(advertiseCallback);
            }
        } catch (Throwable ignored) {}
        advertiser = null;
        try {
            if (gattServer != null) {
                gattServer.close();
            }
        } catch (Throwable ignored) {}
        gattServer = null;
        telemetryChar = null;
    }

    private void disconnectIdleBridge() {
        synchronized (idleProbeLock) {
            if (idleBridge != null) {
                idleBridge.disconnect();
                idleBridge = null;
            }
        }
    }

    static void disconnectIdleBridgeIfNoSubscribers() {
        BleRemoteServer srv = sInstance;
        if (srv != null && !srv.hasActiveSubscribers()) {
            srv.disconnectIdleBridge();
        }
    }

    static void dispatchRemoteCommand(Context appCtx, ConfigStore configStore, BleProtocol.DecodedCommand cmd) {
        if (cmd == null) return;
        if (cmd.cmdId == BleProtocol.CMD_SET_BYPASS) {
            if (cmd.val2 == 1) {
                DynamicEngineService.toggleBypass(appCtx);
            } else {
                DynamicEngineService.setBypassFromRemote(appCtx, cmd.val1 != 0);
            }
            notifyImmediateStateChange();
            return;
        }
        if (cmd.cmdId == BleProtocol.CMD_TOGGLE_PROJ_PANEL) {
            DynamicEngineService.toggleOverlayPanel(appCtx);
            notifyImmediateStateChange();
            return;
        }

        final boolean[] masterToggled = { false };
        ConfigStore.Settings cfg = configStore.update(c -> {
            switch (cmd.cmdId) {
                case BleProtocol.CMD_SET_ENABLED: {
                    boolean next = cmd.val1 != 0;
                    masterToggled[0] = (c.enabled != next);
                    c.enabled = next;
                    break;
                }
                case BleProtocol.CMD_SET_IRIS_MODE:
                    c.selectIrisSlot(cmd.val1);
                    break;
                case BleProtocol.CMD_SET_ENGINE_MODE:
                    c.engineMode = Math.max(0, Math.min(ConfigStore.MODE_COUNT - 1, cmd.val1));
                    break;
                case BleProtocol.CMD_SET_MANUAL_FLOOR:
                    c.dimmingFloor = Math.max(3, Math.min(300, cmd.val1));
                    break;
                case BleProtocol.CMD_SET_LUT_COMP:
                    c.lutCompensationEnabled = true;
                    break;
                case BleProtocol.CMD_SET_SHADOW:
                    c.shadowExpansion = Math.max(0, Math.min(3, cmd.val1));
                    break;
                case BleProtocol.CMD_SET_SUBTITLE_MASK:
                    c.subtitleMaskPct = Math.max(0, Math.min(25, cmd.val1));
                    break;
                case BleProtocol.CMD_SET_FFTB_ENABLED:
                    c.fftbEnabled = (cmd.val1 != 0);
                    break;
                case BleProtocol.CMD_SET_FFTB_SENS:
                    c.fftbSensitivity = Math.max(0, Math.min(3, cmd.val1));
                    break;
                case BleProtocol.CMD_SET_FFTB_FADE:
                    c.fftbFadeMode = Math.max(0, Math.min(3, cmd.val1));
                    break;
                case BleProtocol.CMD_SET_HUD_ENABLED:
                    c.hudEnabled = (cmd.val1 != 0);
                    break;
                case BleProtocol.CMD_SET_LASER_CURVE:
                    c.laserCurveMode = Math.max(0, Math.min(2, cmd.val1));
                    break;
                case BleProtocol.CMD_SET_RGB_TRIM:
                    c.lowLaserRedTrimPct = Math.max(-20, Math.min(20, cmd.val1));
                    c.lowLaserGreenTrimPct = Math.max(-20, Math.min(20, cmd.val2));
                    c.lowLaserBlueTrimPct = Math.max(-20, Math.min(20, cmd.val3));
                    break;
                case BleProtocol.CMD_SET_IRIS_CAL:
                    c.measuredPeakNits = Math.max(50, Math.min(600, cmd.val1));
                    c.nativeContrastRatio = Math.max(1000, Math.min(20000, cmd.val2));
                    c.ansiContrastRatio = Math.max(150,
                            Math.min(1500, Math.min(c.nativeContrastRatio - 100, cmd.val3)));
                    c.saveActiveIntoCurrentIrisSlot();
                    break;
                case BleProtocol.CMD_RESET_IRIS_SLOT:
                    c.resetCurrentIrisSlotToDefaults();
                    break;
                case BleProtocol.CMD_SET_SIM_TOE:
                    c.simContrastToePct = Math.max(0, Math.min(30, cmd.val1));
                    break;
                case BleProtocol.CMD_SET_ROOM_GEOM:
                    c.screenInches = Math.max(40, Math.min(250, cmd.val1));
                    c.viewingDistanceCm = Math.max(100, Math.min(1000, cmd.val2));
                    break;
                default:
                    break;
            }
        });

        if (masterToggled[0] || !cfg.enabled) {
            DynamicEngineService.syncFromConfig(appCtx);
        } else {
            DynamicEngineService.reloadLiveSettings(appCtx, cfg);
        }
        DynamicEngineService.refreshOverlayLabelsIfOpen();
    }

    private void applyRemoteCommand(BleProtocol.DecodedCommand cmd) {
        if (cmd.cmdId == BleProtocol.CMD_REQUEST_SYNC) {
            pushTelemetryToSubscribers();
            return;
        }
        dispatchRemoteCommand(appCtx, configStore, cmd);
        schedulePushLoopNow();
    }

    private byte[] buildSnapshotPacket() {
        ConfigStore.Settings cfg = configStore.load();
        DynamicEngineService.TelemetrySnapshot snap = resolveLiveOrIdleSnapshot(cfg);
        return BleProtocol.encodeTelemetry(
                cfg,
                snap,
                DynamicEngineService.getLiveBypassState(),
                DynamicEngineService.isOverlayPanelOpen(),
                RemoteHotkeyService.isConnected()
        );
    }

    static DynamicEngineService.TelemetrySnapshot resolveLiveOrIdleSnapshot(ConfigStore.Settings cfg) {
        DynamicEngineService.TelemetrySnapshot snap = DynamicEngineService.TELEMETRY.get();
        if (snap.serviceRunning) {
            BleRemoteServer srv = sInstance;
            if (srv != null) srv.disconnectIdleBridge();
            return snap;
        }
        BleRemoteServer srv = sInstance;
        return (srv != null) ? srv.buildIdleTelemetrySnapshot(cfg) : snap;
    }

    private DynamicEngineService.TelemetrySnapshot buildIdleTelemetrySnapshot(ConfigStore.Settings cfg) {
        synchronized (idleProbeLock) {
            long now = SystemClock.elapsedRealtime();
            if (now - lastIdleProbeMs >= 450L) {
                lastIdleProbeMs = now;
                if (idleBridge == null) {
                    idleBridge = new XgimiHardwareBridge();
                }
                if (!idleBridge.isDisplayReady() || !idleBridge.isTvReady() || !idleBridge.isLutReady()) {
                    idleBridge.connect();
                }
                idleDmOk = idleBridge.isDisplayReady();
                idleTvOk = idleBridge.isTvReady();
                idleLutOk = idleBridge.isLutReady();
                if (idleTvOk) {
                    int polledHdrType = idleBridge.getHdrType();
                    if (polledHdrType >= 0) {
                        idleHdrType = polledHdrType;
                        idleHdr = (polledHdrType > 0) || idleBridge.isPlayingHdr();
                    }
                    idlePicMode = idleBridge.getPictureMode();
                    idleDtm = idleBridge.getHdrDyToneStatus();
                    idleHdrFormat = idleBridge.detectHdrFormat(idleHdrType, idlePicMode);
                } else {
                    idleHdrType = 0;
                    idleHdr = false;
                    idleHdrFormat = XgimiHardwareBridge.HDR_FORMAT_SDR;
                    idlePicMode = -1;
                    idleDtm = -1;
                }
                int lv = idleDmOk ? idleBridge.getLaserLevel() : -1;
                if (lv >= 3) idleLaser = lv;
                idleLensMode = idleDmOk ? idleBridge.getLensDispMode() : -1;
                idleHwRgb = idleBridge.getCurHwCurrentRgb();
                idleTempC = idleBridge.getMaxSensorTemperatureC();
                idleTempHigh = idleBridge.isTempUltraHigh();
            }

            DynamicEngineService.TelemetrySnapshot s = new DynamicEngineService.TelemetrySnapshot();
            s.serviceRunning = false;
            s.halDisplayReady = idleDmOk;
            s.halTvReady = idleTvOk;
            s.halLutReady = idleLutOk;
            s.vssOpen = false;
            s.vssBackend = "none";
            s.isHdr = idleHdr;
            s.hdrType = idleHdrType;
            s.hdrFormat = idleHdrFormat;
            s.pictureMode = idlePicMode;
            s.hdrDyTone = idleDtm;
            int ceil = Math.max(100, Math.min(1000, idleLaser));
            s.ceilingLaser = ceil;
            s.appliedLaser = ceil;
            s.effectiveFloorLaser = JointLaserGammaEngine.effectiveFloorLaserFor(
                    ceil, cfg, Math.max(0, idleLensMode));
            s.targetOpticalRatio = 1.0;
            s.hwCurrentRgb = idleHwRgb;
            s.systemTempC = idleTempC;
            s.tempUltraHigh = idleTempHigh;
            s.lensDispMode = idleLensMode;
            s.simContrastToePct = cfg.simContrastToePct;
            s.screenInches = cfg.screenInches;
            s.viewingDistanceCm = cfg.viewingDistanceCm;
            s.linearGain = 1.0;
            s.effectiveMaxGain = JointLaserGammaEngine.effectiveMaxGainFor(cfg);
            s.effectiveKnee = 0.90;
            s.fftbState = cfg.fftbEnabled ? "ARM" : "DISABLED";
            for (int k = 0; k < BleProtocol.LUT_CURVE_POINTS; k++) {
                int idx = (k == BleProtocol.LUT_CURVE_POINTS - 1) ? 255 : (k * 16);
                s.lutCurve17[k] = (int) Math.round((4095.0 * idx) / 255.0);
            }
            return s;
        }
    }

    private final Object gattNotifyLock = new Object();

    private void pushTelemetryToSubscribers() {
        BluetoothGattServer srv = gattServer;
        BluetoothGattCharacteristic ch = telemetryChar;
        if (srv == null || ch == null || sessions.isEmpty()) return;

        byte[] fullPacket = null;
        long now = SystemClock.elapsedRealtime();

        for (ClientSession cs : sessions.values()) {
            if (!cs.notificationsEnabled) continue;
            synchronized (gattNotifyLock) {
                if (cs.notifyInFlight && (now - cs.notifySentAtMs) < NOTIFY_INFLIGHT_TIMEOUT_MS) {
                    continue;
                }
                if (fullPacket == null) {
                    fullPacket = buildSnapshotPacket();
                }
                try {
                    cs.notifyBatchGen++;
                    cs.notifyInFlight = false;
                    cs.pendingChunks.clear();
                    if (cs.mtu >= BleProtocol.TELEMETRY_PACKET_BYTES + 3) {
                        cs.inFlightBatchGen = cs.notifyBatchGen;
                        cs.notifyInFlight = true;
                        cs.notifySentAtMs = now;
                        ch.setValue(fullPacket);
                        if (!srv.notifyCharacteristicChanged(cs.device, ch, false)) {
                            cs.notifyInFlight = false;
                        }
                    } else {
                        // Legacy 23-byte MTU fallback: serialize 6 sequenced <=20-byte chunks via onNotificationSent
                        byte[][] chunks = BleProtocol.splitIntoMtu23Chunks(fullPacket, cs.chunkSeq++);
                        for (byte[] part : chunks) {
                            cs.pendingChunks.addLast(part);
                        }
                        sendNextQueuedChunkLocked(cs);
                    }
                } catch (SecurityException se) {
                    cs.notifyInFlight = false;
                } catch (Throwable t) {
                    cs.notifyInFlight = false;
                }
            }
        }
    }

    private void sendNextQueuedChunkLocked(ClientSession cs) {
        if (cs.notifyInFlight || cs.pendingChunks.isEmpty()) return;
        BluetoothGattServer srv = gattServer;
        BluetoothGattCharacteristic ch = telemetryChar;
        if (srv == null || ch == null) {
            cs.pendingChunks.clear();
            return;
        }
        byte[] next = cs.pendingChunks.pollFirst();
        if (next == null) return;
        try {
            cs.inFlightBatchGen = cs.notifyBatchGen;
            cs.notifyInFlight = true;
            cs.notifySentAtMs = SystemClock.elapsedRealtime();
            ch.setValue(next);
            if (!srv.notifyCharacteristicChanged(cs.device, ch, false)) {
                cs.notifyInFlight = false;
                cs.pendingChunks.clear();
            }
        } catch (Throwable t) {
            cs.notifyInFlight = false;
            cs.pendingChunks.clear();
        }
    }
}