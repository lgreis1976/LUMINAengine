package com.xgimi.dynamicremote;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanRecord;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import android.os.SystemClock;
import android.util.Log;

import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.List;

/**
 * Low-latency, resilient BLE GATT Central client for LUMINAengine v1.0.
 *
 *  - Software-filters ScanRecord by 128-bit SERVICE_UUID or MANUFACTURER_ID (0x0965 'XGDE').
 *  - Negotiates CONNECTION_PRIORITY_HIGH + MTU 247 (with 600 ms fallback & 19-byte chunk reassembly).
 *  - Validates GATT write status, applies progressive reconnect backoff, and coalesces rapid slider drags.
 */
public final class BleRemoteClient {
    private static final String TAG = "LuminaBleClient";
    private static final String PREFS_NAME = "xgimi_remote_ble";
    private static final String KEY_LAST_MAC = "last_projector_mac";

    public static final int STATE_DISCONNECTED = 0;
    public static final int STATE_SCANNING = 1;
    public static final int STATE_CONNECTING = 2;
    public static final int STATE_READY = 3;

    public interface Listener {
        void onConnectionStateChanged(int state, String statusText, int rssiOrLatencyMs);
        void onProjectorStateUpdated(RemoteProtocol.ProjectorState state, int linkLatencyMs);
    }

    private static final class QueuedCmd {
        final int cmdId;
        final byte[] payload;
        final boolean coalescable;
        int retriesLeft;

        QueuedCmd(int cmdId, byte[] payload, boolean coalescable, int retriesLeft) {
            this.cmdId = cmdId;
            this.payload = payload;
            this.coalescable = coalescable;
            this.retriesLeft = retriesLeft;
        }
    }

    private final Context appCtx;
    private SharedPreferences prefs;
    private final Listener listener;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final RemoteProtocol.ChunkReassembler reassembler = new RemoteProtocol.ChunkReassembler();
    private final ArrayDeque<QueuedCmd> cmdQueue = new ArrayDeque<>();

    private final BluetoothManager btManager;
    private BluetoothAdapter btAdapter;
    private BluetoothLeScanner scanner;
    private volatile BluetoothGatt activeGatt;
    private volatile BluetoothGattCharacteristic teleChar;
    private volatile BluetoothGattCharacteristic cmdChar;

    private int connState = STATE_DISCONNECTED;
    private boolean userActive = false;
    private boolean scanning = false;
    private boolean writeInFlight = false;
    private QueuedCmd inFlightCmd = null;
    private boolean lastWriteMeasuredRtt = false;
    private long lastWriteSentAtMs = 0L;
    private int lastMeasuredRttMs = 15;
    private int reconnectAttempts = 0;
    private String connectedAddress = "";

    private final Runnable scanTimeoutTask = () -> {
        stopScanInternal();
        if (connState == STATE_SCANNING && userActive) {
            String savedMac = (prefs != null) ? prefs.getString(KEY_LAST_MAC, "") : "";
            if (savedMac != null && !savedMac.isEmpty() && btAdapter != null) {
                try {
                    BluetoothDevice dev = btAdapter.getRemoteDevice(savedMac);
                    if (dev != null) {
                        connectToDevice(dev);
                        return;
                    }
                } catch (Throwable ignored) {}
            }
            setConnState(STATE_DISCONNECTED, "Titan Noir não encontrado — Toca para procurar", 0);
        }
    };

    private final Runnable mtuFallbackDiscoverTask = () -> {
        BluetoothGatt g = activeGatt;
        if (g != null && connState == STATE_CONNECTING) {
            try {
                g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH);
            } catch (Throwable ignored) {}
            try {
                g.discoverServices();
            } catch (SecurityException ignored) {}
        }
    };

    private final Runnable writeWatchdogTask = () -> {
        if (writeInFlight) {
            writeInFlight = false;
            inFlightCmd = null;
            drainNextCommand();
        }
    };

    private final Runnable autoReconnectTask = () -> {
        if (userActive && connState == STATE_DISCONNECTED) {
            startScanOrReconnect();
        }
    };

    private final ScanCallback scanCallback = new ScanCallback() {
        @Override
        public void onScanResult(int callbackType, ScanResult result) {
            if (result == null || result.getDevice() == null) return;
            if (!matchesProjector(result)) return;
            stopScanInternal();
            connectToDevice(result.getDevice());
        }

        @Override
        public void onBatchScanResults(List<ScanResult> results) {
            if (results == null) return;
            for (ScanResult r : results) {
                if (r != null && r.getDevice() != null && matchesProjector(r)) {
                    stopScanInternal();
                    connectToDevice(r.getDevice());
                    return;
                }
            }
        }

        @Override
        public void onScanFailed(int errorCode) {
            scanning = false;
            setConnState(STATE_DISCONNECTED, "Erro Scan BLE (" + errorCode + ") — Toca p/ tentar", 0);
        }
    };

    private final BluetoothGattCallback gattCallback = new BluetoothGattCallback() {
        @Override
        public void onConnectionStateChange(BluetoothGatt gatt, int status, int newState) {
            if (gatt != activeGatt) {
                try { gatt.close(); } catch (Throwable ignored) {}
                return;
            }
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                mainHandler.post(() -> {
                    if (gatt != activeGatt) return;
                    reconnectAttempts = 0;
                    reassembler.reset();
                    writeInFlight = false;
                    inFlightCmd = null;
                    setConnState(STATE_CONNECTING, "A negociar canal BLE rápido...", 0);
                    mainHandler.removeCallbacks(mtuFallbackDiscoverTask);
                    boolean mtuReq = false;
                    try {
                        mtuReq = gatt.requestMtu(247);
                    } catch (SecurityException ignored) {}
                    if (mtuReq) {
                        mainHandler.postDelayed(mtuFallbackDiscoverTask, 600L);
                    } else {
                        try {
                            gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH);
                        } catch (Throwable ignored) {}
                        try { gatt.discoverServices(); } catch (SecurityException ignored) {}
                    }
                });
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                mainHandler.post(() -> {
                    if (gatt != activeGatt) return;
                    closeGattInternal();
                    setConnState(STATE_DISCONNECTED, "Desligado — A reconectar...", 0);
                    scheduleBackoffReconnect();
                });
            }
        }

        @Override
        public void onMtuChanged(BluetoothGatt gatt, int mtu, int status) {
            mainHandler.post(() -> {
                if (gatt != activeGatt) return;
                mainHandler.removeCallbacks(mtuFallbackDiscoverTask);
                try {
                    gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH);
                } catch (Throwable ignored) {}
                try {
                    gatt.discoverServices();
                } catch (SecurityException ignored) {}
            });
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt gatt, int status) {
            mainHandler.post(() -> {
                if (gatt != activeGatt) return;
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    disconnectAndRetry("Falha GATT Services (" + status + ")");
                    return;
                }
                BluetoothGattService svc = gatt.getService(RemoteProtocol.SERVICE_UUID);
                if (svc == null) {
                    tryRefreshGattCache(gatt);
                    disconnectAndRetry("Serviço LUMINAengine não encontrado");
                    return;
                }
                teleChar = svc.getCharacteristic(RemoteProtocol.CHAR_TELEMETRY_UUID);
                cmdChar = svc.getCharacteristic(RemoteProtocol.CHAR_COMMAND_UUID);
                if (teleChar == null || cmdChar == null) {
                    tryRefreshGattCache(gatt);
                    disconnectAndRetry("Características BLE incompletas");
                    return;
                }
                try {
                    gatt.setCharacteristicNotification(teleChar, true);
                    BluetoothGattDescriptor cccd = teleChar.getDescriptor(RemoteProtocol.CCCD_UUID);
                    if (cccd != null) {
                        cccd.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                        if (gatt.writeDescriptor(cccd)) {
                            return;
                        }
                    }
                    markReadyAndSync(gatt);
                } catch (SecurityException se) {
                    disconnectAndRetry("Permissão Bluetooth em falta");
                }
            });
        }

        @Override
        public void onDescriptorWrite(BluetoothGatt gatt, BluetoothGattDescriptor descriptor, int status) {
            mainHandler.post(() -> {
                if (gatt != activeGatt) return;
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    disconnectAndRetry("Falha ao subscrever notificações BLE (" + status + ")");
                    return;
                }
                markReadyAndSync(gatt);
            });
        }

        @Override
        public void onCharacteristicRead(BluetoothGatt gatt, BluetoothGattCharacteristic characteristic, int status) {
            if (status == BluetoothGatt.GATT_SUCCESS && characteristic != null) {
                byte[] val = characteristic.getValue();
                handleIncomingBytes(val);
            }
            mainHandler.post(() -> {
                if (gatt == activeGatt) {
                    drainNextCommand();
                }
            });
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt gatt, BluetoothGattCharacteristic characteristic) {
            if (characteristic != null) {
                byte[] val = characteristic.getValue();
                handleIncomingBytes(val);
            }
        }

        @Override
        public void onCharacteristicWrite(BluetoothGatt gatt, BluetoothGattCharacteristic characteristic, int status) {
            mainHandler.post(() -> {
                if (gatt != activeGatt) return;
                mainHandler.removeCallbacks(writeWatchdogTask);
                QueuedCmd finished = inFlightCmd;
                inFlightCmd = null;
                writeInFlight = false;

                if (status == BluetoothGatt.GATT_SUCCESS) {
                    if (lastWriteMeasuredRtt && lastWriteSentAtMs > 0L) {
                        int rtt = (int) Math.max(4L, Math.min(250L, SystemClock.elapsedRealtime() - lastWriteSentAtMs));
                        lastMeasuredRttMs = rtt;
                    }
                } else if (finished != null && finished.retriesLeft > 0) {
                    Log.w(TAG, "GATT write status=" + status + ", retry cmd=" + finished.cmdId);
                    finished.retriesLeft--;
                    if (!finished.coalescable || !hasQueuedCommandWithId(finished.cmdId)) {
                        cmdQueue.addFirst(finished);
                    }
                }
                drainNextCommand();
            });
        }
    };

    public BleRemoteClient(Context context, Listener listener) {
        this.appCtx = context.getApplicationContext();
        this.prefs = this.appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        this.listener = listener;
        this.btManager = (BluetoothManager) this.appCtx.getSystemService(Context.BLUETOOTH_SERVICE);
        this.btAdapter = (this.btManager != null) ? this.btManager.getAdapter() : null;
    }

    public boolean isBluetoothEnabled() {
        return btAdapter != null && btAdapter.isEnabled();
    }

    public int getConnectionState() {
        return connState;
    }

    public void setActive(boolean active) {
        userActive = active;
        if (active) {
            if (connState == STATE_DISCONNECTED) {
                reconnectAttempts = 0;
                startScanOrReconnect();
            } else if (connState == STATE_READY) {
                sendCommand(RemoteProtocol.CMD_REQUEST_SYNC, 0, 0, 0, true);
            }
        } else {
            mainHandler.removeCallbacksAndMessages(null);
            stopScanInternal();
            closeGattInternal();
            connState = STATE_DISCONNECTED;
        }
    }

    public void forceRescan() {
        reconnectAttempts = 0;
        mainHandler.removeCallbacks(autoReconnectTask);
        stopScanInternal();
        closeGattInternal();
        startScanInternal();
    }

    public void startScanOrReconnect() {
        if (btAdapter == null || !btAdapter.isEnabled()) {
            setConnState(STATE_DISCONNECTED, "Liga o Bluetooth do telemóvel", 0);
            return;
        }
        startScanInternal();
    }

    public void sendCommand(int cmdId, int val1, int val2, int val3, boolean coalescable) {
        byte[] pkt = RemoteProtocol.encodeCommand(cmdId, val1, val2, val3);
        mainHandler.post(() -> {
            if (connState != STATE_READY || activeGatt == null || cmdChar == null) {
                return;
            }
            if (coalescable) {
                Iterator<QueuedCmd> it = cmdQueue.iterator();
                while (it.hasNext()) {
                    if (it.next().cmdId == cmdId) {
                        it.remove();
                    }
                }
            }
            cmdQueue.addLast(new QueuedCmd(cmdId, pkt, coalescable, 2));
            drainNextCommand();
        });
    }

    private void drainNextCommand() {
        if (writeInFlight || cmdQueue.isEmpty() || connState != STATE_READY) return;
        BluetoothGatt g = activeGatt;
        BluetoothGattCharacteristic ch = cmdChar;
        if (g == null || ch == null) return;

        QueuedCmd next = cmdQueue.pollFirst();
        if (next == null) return;

        try {
            ch.setWriteType(next.coalescable
                    ? BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                    : BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
            ch.setValue(next.payload);
            writeInFlight = true;
            inFlightCmd = next;
            lastWriteMeasuredRtt = !next.coalescable;
            lastWriteSentAtMs = SystemClock.elapsedRealtime();
            if (g.writeCharacteristic(ch)) {
                mainHandler.removeCallbacks(writeWatchdogTask);
                mainHandler.postDelayed(writeWatchdogTask, 320L);
            } else {
                writeInFlight = false;
                inFlightCmd = null;
                if (next.retriesLeft > 0 && (!next.coalescable || !hasQueuedCommandWithId(next.cmdId))) {
                    next.retriesLeft--;
                    cmdQueue.addFirst(next);
                }
                if (!cmdQueue.isEmpty()) {
                    mainHandler.postDelayed(this::drainNextCommand, 30L);
                }
            }
        } catch (SecurityException se) {
            writeInFlight = false;
            inFlightCmd = null;
        }
    }

    private boolean hasQueuedCommandWithId(int cmdId) {
        for (QueuedCmd q : cmdQueue) {
            if (q.cmdId == cmdId) return true;
        }
        return false;
    }

    private void scheduleBackoffReconnect() {
        if (!userActive) return;
        long delayMs = Math.min(10000L, 1200L * (1L << Math.min(reconnectAttempts, 3)));
        reconnectAttempts++;
        mainHandler.removeCallbacks(autoReconnectTask);
        mainHandler.postDelayed(autoReconnectTask, delayMs);
    }

    private static void tryRefreshGattCache(BluetoothGatt gatt) {
        if (gatt == null) return;
        try {
            java.lang.reflect.Method m = gatt.getClass().getMethod("refresh");
            m.invoke(gatt);
        } catch (Throwable ignored) {}
    }

    private void markReadyAndSync(BluetoothGatt gatt) {
        if (!connectedAddress.isEmpty()) {
            prefs.edit().putString(KEY_LAST_MAC, connectedAddress).apply();
        }
        setConnState(STATE_READY, "BLE • Titan Noir", lastMeasuredRttMs);
        try {
            if (teleChar != null) {
                gatt.readCharacteristic(teleChar);
            }
        } catch (SecurityException ignored) {}
        mainHandler.postDelayed(this::drainNextCommand, 60L);
    }

    private void handleIncomingBytes(byte[] raw) {
        if (raw == null || raw.length == 0) return;
        byte[] full = reassembler.accept(raw);
        if (full == null) return;
        final RemoteProtocol.ProjectorState decoded = new RemoteProtocol.ProjectorState();
        if (RemoteProtocol.decodeTelemetry(full, decoded)) {
            mainHandler.post(() -> listener.onProjectorStateUpdated(decoded, lastMeasuredRttMs));
        }
    }

    private void startScanInternal() {
        if (scanning || btAdapter == null || !btAdapter.isEnabled()) return;
        try {
            scanner = btAdapter.getBluetoothLeScanner();
            if (scanner == null) {
                setConnState(STATE_DISCONNECTED, "Scanner BLE indisponível", 0);
                return;
            }
            ScanSettings settings = new ScanSettings.Builder()
                    .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                    .build();
            scanning = true;
            setConnState(STATE_SCANNING, "A procurar XGIMI Titan Noir via BLE...", 0);
            scanner.startScan(null, settings, scanCallback);
            mainHandler.removeCallbacks(scanTimeoutTask);
            mainHandler.postDelayed(scanTimeoutTask, 6500L);
        } catch (SecurityException se) {
            scanning = false;
            setConnState(STATE_DISCONNECTED, "Autoriza a permissão Bluetooth", 0);
        } catch (Throwable t) {
            scanning = false;
            setConnState(STATE_DISCONNECTED, "Erro ao iniciar procura BLE", 0);
        }
    }

    private void stopScanInternal() {
        mainHandler.removeCallbacks(scanTimeoutTask);
        if (!scanning) return;
        scanning = false;
        try {
            if (scanner != null && btAdapter != null && btAdapter.isEnabled()) {
                scanner.stopScan(scanCallback);
            }
        } catch (Throwable ignored) {}
    }

    private void connectToDevice(BluetoothDevice device) {
        closeGattInternal();
        connectedAddress = device.getAddress() != null ? device.getAddress() : "";
        setConnState(STATE_CONNECTING, "A ligar ao Titan Noir...", 0);
        try {
            activeGatt = device.connectGatt(appCtx, false, gattCallback, BluetoothDevice.TRANSPORT_LE);
        } catch (SecurityException se) {
            setConnState(STATE_DISCONNECTED, "Permissão Bluetooth negada", 0);
        } catch (Throwable t) {
            Log.w(TAG, "connectGatt failed: " + t.getMessage());
            setConnState(STATE_DISCONNECTED, "Falha ao ligar via BLE", 0);
        }
    }

    private void disconnectAndRetry(String reason) {
        closeGattInternal();
        setConnState(STATE_DISCONNECTED, reason, 0);
        scheduleBackoffReconnect();
    }

    private void closeGattInternal() {
        mainHandler.removeCallbacks(mtuFallbackDiscoverTask);
        mainHandler.removeCallbacks(writeWatchdogTask);
        cmdQueue.clear();
        writeInFlight = false;
        inFlightCmd = null;
        teleChar = null;
        cmdChar = null;
        BluetoothGatt g = activeGatt;
        activeGatt = null;
        if (g != null) {
            try { g.disconnect(); } catch (Throwable ignored) {}
            try { g.close(); } catch (Throwable ignored) {}
        }
    }

    private void setConnState(int nextState, String text, int metric) {
        connState = nextState;
        mainHandler.post(() -> listener.onConnectionStateChanged(nextState, text, metric));
    }

    private boolean matchesProjector(ScanResult result) {
        ScanRecord rec = result.getScanRecord();
        if (rec != null) {
            List<ParcelUuid> uuids = rec.getServiceUuids();
            if (uuids != null) {
                for (ParcelUuid u : uuids) {
                    if (u != null && RemoteProtocol.SERVICE_UUID.equals(u.getUuid())) {
                        return true;
                    }
                }
            }
            byte[] mfg = rec.getManufacturerSpecificData(RemoteProtocol.MANUFACTURER_ID);
            if (mfg != null && mfg.length >= 4
                    && mfg[0] == 'X' && mfg[1] == 'G' && mfg[2] == 'D' && mfg[3] == 'E') {
                return true;
            }
        }
        String savedMac = (prefs != null) ? prefs.getString(KEY_LAST_MAC, "") : "";
        return savedMac != null && !savedMac.isEmpty()
                && savedMac.equalsIgnoreCase(result.getDevice().getAddress());
    }
}