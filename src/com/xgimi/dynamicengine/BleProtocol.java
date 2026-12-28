package com.xgimi.dynamicengine;

import java.util.UUID;

/**
 * Compact, zero-dependency binary BLE protocol shared between LUMINAengine (Projector)
 * and LUMINAremote (Phone) for v2.0.
 *
 *  - Telemetry + State Frame: 104 bytes (sent in 1 GATT notification when MTU >= 107, or
 *    automatically split into 6 x 19-byte sequenced chunks when legacy MTU == 23).
 *  - Command Frame: 10 bytes (always fits inside bare-minimum 20-byte BLE ATT payload).
 */
public final class BleProtocol {

    public static final UUID SERVICE_UUID =
            UUID.fromString("d9650001-4830-3036-3300-7867696d6932");
    public static final UUID CHAR_TELEMETRY_UUID =
            UUID.fromString("d9650002-4830-3036-3300-7867696d6932");
    public static final UUID CHAR_COMMAND_UUID =
            UUID.fromString("d9650003-4830-3036-3300-7867696d6932");
    public static final UUID CCCD_UUID =
            UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    public static final int MANUFACTURER_ID = 0x0965;
    public static final byte[] SCAN_RESPONSE_TAG = { 'X', 'G', 'D', 'E', 1, 0 };

    public static final byte TELE_MAGIC_0 = 0x58; // 'X'
    public static final byte TELE_MAGIC_1 = 0x47; // 'G'
    public static final byte CMD_MAGIC_0 = 0x58;  // 'X'
    public static final byte CMD_MAGIC_1 = 0x43;  // 'C'
    public static final byte PROTOCOL_VERSION = 0x03;

    public static final int TELEMETRY_PACKET_BYTES = 104;
    public static final int COMMAND_PACKET_BYTES = 10;
    public static final int LUT_CURVE_POINTS = 17; // i = 0, 16, 32, ..., 255

    // Chunk header prefix (0xC0..0xDF) cannot collide with TELE_MAGIC_0 (0x58)
    public static final int CHUNK_PREFIX_MASK = 0xE0;
    public static final int CHUNK_PREFIX_VAL = 0xC0;
    public static final int CHUNK_DATA_BYTES = 19; // 1 header byte + up to 19 payload bytes = 20 bytes (MTU 23 safe)
    public static final int TOTAL_CHUNKS = 6;      // 6 * 19 = 114 >= 104 bytes

    // Command opcodes (Phone -> Projector)
    public static final int CMD_SET_ENABLED = 0x01;
    public static final int CMD_SET_BYPASS = 0x02;          // val1: 0/1, val2: 1=toggle
    public static final int CMD_SET_IRIS_MODE = 0x03;       // val1: 0..5
    public static final int CMD_SET_ENGINE_MODE = 0x04;     // val1: 0..4
    public static final int CMD_SET_MANUAL_FLOOR = 0x05;    // val1: 3..300
    public static final int CMD_SET_LUT_COMP = 0x06;        // val1: 0/1
    public static final int CMD_SET_SHADOW = 0x07;          // val1: 0..3
    public static final int CMD_SET_SUBTITLE_MASK = 0x08;   // val1: 0..25
    public static final int CMD_SET_FFTB_ENABLED = 0x09;    // val1: 0/1
    public static final int CMD_SET_FFTB_SENS = 0x0A;       // val1: 0..3
    public static final int CMD_SET_FFTB_FADE = 0x0B;       // val1: 0..3
    public static final int CMD_SET_HUD_ENABLED = 0x0C;     // val1: 0/1
    public static final int CMD_TOGGLE_PROJ_PANEL = 0x0D;
    public static final int CMD_SET_LASER_CURVE = 0x0E;     // val1: 0..2
    public static final int CMD_SET_RGB_TRIM = 0x0F;        // val1=R, val2=G, val3=B (-20..+20)
    public static final int CMD_SET_IRIS_CAL = 0x10;        // val1=nits, val2=nativeCr, val3=ansiCr
    public static final int CMD_RESET_IRIS_SLOT = 0x11;
    public static final int CMD_REQUEST_SYNC = 0x12;
    public static final int CMD_SET_SIM_TOE = 0x13;         // val1: 0..30%
    public static final int CMD_SET_ROOM_GEOM = 0x14;       // val1=screenInches, val2=viewingDistanceCm

    // FFTB compact state codes
    public static final int FFTB_CODE_ARM = 0;
    public static final int FFTB_CODE_FADE_OUT = 1;
    public static final int FFTB_CODE_BLANKED = 2;
    public static final int FFTB_CODE_FADE_IN = 3;
    public static final int FFTB_CODE_BYPASS = 4;
    public static final int FFTB_CODE_OFF = 5;

    private BleProtocol() {}

    public static final class DecodedState {
        public boolean enabled;
        public boolean serviceRunning;
        public boolean bypassActive;
        public boolean isHdr;
        public boolean laserBlanked;
        public boolean fastCutActive;
        public boolean lutCompEnabled;
        public boolean fftbEnabled;

        public boolean hudEnabled;
        public boolean halDisplayReady;
        public boolean halTvReady;
        public boolean halLutReady;
        public boolean vssOpen;
        public boolean vssIsMonOut;
        public boolean panelVisible;
        public boolean hotkeyConnected;

        public int irisMode;
        public int engineMode;
        public int shadowExpansion;
        public int subtitleMaskPct;
        public int fftbSensitivity;
        public int fftbFadeMode;
        public int laserCurveMode;
        public int trimRedPct;
        public int trimGreenPct;
        public int trimBluePct;
        public int fftbStateCode;

        public int manualFloor;
        public int measuredPeakNits;
        public int nativeContrastRatio;
        public int ansiContrastRatio;

        public int appliedLaser;
        public int ceilingLaser;
        public int effectiveFloorLaser;
        public double targetOpticalRatio;
        public double intraSceneScatterNits;

        public double linearAplPct;
        public double p90Pct;
        public double p995Pct;
        public int maxRgb;
        public int letterboxTopRows;
        public int letterboxBottomRows;
        public int hdrType;
        public int pictureMode;
        public int hdrDyTone;
        public float loopLatencyMs;

        public double linearGain;
        public double effectiveMaxGain;
        public double effectiveKnee;
        public int hwCurrentR = -1;
        public int hwCurrentG = -1;
        public int hwCurrentB = -1;
        public final int[] lutCurve17 = new int[LUT_CURVE_POINTS];

        public boolean tempUltraHigh;
        public boolean isDolbyVision;
        public int simContrastToePct = ConfigStore.DEFAULT_SIM_CONTRAST_TOE_PCT;
        public int screenInches = ConfigStore.DEFAULT_SCREEN_INCHES;
        public int viewingDistanceCm = ConfigStore.DEFAULT_VIEW_DIST_CM;
        public float systemTempC = -1f;
        public int hdrFormat;
        public int lensDispMode = -1;

        public String fftbLabel() {
            switch (fftbStateCode) {
                case FFTB_CODE_FADE_OUT: return "FADE-OUT";
                case FFTB_CODE_BLANKED: return "OFF (0.0n)";
                case FFTB_CODE_FADE_IN: return "FADE-IN";
                case FFTB_CODE_BYPASS: return "BYP";
                case FFTB_CODE_OFF: return "DISABLED";
                default: return "ARM";
            }
        }
    }

    public static final class DecodedCommand {
        public int cmdId;
        public int val1;
        public int val2;
        public int val3;
    }

    public static int fftbLabelToCode(String label) {
        if (label == null) return FFTB_CODE_ARM;
        switch (label) {
            case "FADE-OUT": return FFTB_CODE_FADE_OUT;
            case "OFF": return FFTB_CODE_BLANKED;
            case "FADE-IN": return FFTB_CODE_FADE_IN;
            case "BYP": return FFTB_CODE_BYPASS;
            case "DISABLED": return FFTB_CODE_OFF;
            default: return FFTB_CODE_ARM;
        }
    }

    public static byte[] encodeTelemetry(
            ConfigStore.Settings cfg,
            DynamicEngineService.TelemetrySnapshot snap,
            boolean liveBypass,
            boolean panelVisible,
            boolean hotkeyConnected
    ) {
        byte[] out = new byte[TELEMETRY_PACKET_BYTES];
        out[0] = TELE_MAGIC_0;
        out[1] = TELE_MAGIC_1;
        out[2] = PROTOCOL_VERSION;

        int f1 = 0;
        if (cfg.enabled) f1 |= (1 << 0);
        if (snap.serviceRunning) f1 |= (1 << 1);
        if (liveBypass) f1 |= (1 << 2);
        if (snap.isHdr) f1 |= (1 << 3);
        if (snap.laserBlanked) f1 |= (1 << 4);
        if (snap.fastCutActive) f1 |= (1 << 5);
        if (cfg.lutCompensationEnabled) f1 |= (1 << 6);
        if (cfg.fftbEnabled) f1 |= (1 << 7);
        out[3] = (byte) f1;

        boolean isMonOut = snap.vssBackend != null && snap.vssBackend.contains("MON_OUT");
        int f2 = 0;
        if (cfg.hudEnabled) f2 |= (1 << 0);
        if (snap.halDisplayReady) f2 |= (1 << 1);
        if (snap.halTvReady) f2 |= (1 << 2);
        if (snap.halLutReady) f2 |= (1 << 3);
        if (snap.vssOpen) f2 |= (1 << 4);
        if (isMonOut) f2 |= (1 << 5);
        if (panelVisible) f2 |= (1 << 6);
        if (hotkeyConnected) f2 |= (1 << 7);
        out[4] = (byte) f2;

        out[5] = (byte) cfg.irisMode;
        out[6] = (byte) cfg.engineMode;
        out[7] = (byte) cfg.shadowExpansion;
        out[8] = (byte) cfg.subtitleMaskPct;
        out[9] = (byte) cfg.fftbSensitivity;
        out[10] = (byte) cfg.fftbFadeMode;
        out[11] = (byte) cfg.laserCurveMode;
        out[12] = (byte) cfg.lowLaserRedTrimPct;
        out[13] = (byte) cfg.lowLaserGreenTrimPct;
        out[14] = (byte) cfg.lowLaserBlueTrimPct;

        int fftbCode;
        if (liveBypass) {
            fftbCode = FFTB_CODE_BYPASS;
        } else if (!cfg.fftbEnabled) {
            fftbCode = FFTB_CODE_OFF;
        } else {
            fftbCode = fftbLabelToCode(snap.fftbState);
        }
        out[15] = (byte) fftbCode;

        putU16(out, 16, cfg.dimmingFloor);
        putU16(out, 18, cfg.measuredPeakNits);
        putU16(out, 20, cfg.nativeContrastRatio);
        putU16(out, 22, cfg.ansiContrastRatio);

        putU16(out, 24, clampInt(snap.appliedLaser, 0, 1000));
        putU16(out, 26, clampInt(snap.ceilingLaser, 100, 1000));
        putU16(out, 28, clampInt(snap.effectiveFloorLaser, 3, 1000));
        putU16(out, 30, clampInt((int) Math.round(snap.targetOpticalRatio * 10000.0), 0, 10000));
        putU16(out, 32, clampInt((int) Math.round(snap.intraSceneScatterNits * 10000.0), 0, 65535));

        putU16(out, 34, clampInt((int) Math.round(snap.linearAplPct * 100.0), 0, 10000));
        putU16(out, 36, clampInt((int) Math.round(snap.p90Pct * 10.0), 0, 1000));
        putU16(out, 38, clampInt((int) Math.round(snap.p995Pct * 10.0), 0, 1000));
        out[40] = (byte) clampInt(snap.maxRgb, 0, 255);
        int topLb = clampInt(snap.letterboxTopRows, 0, 15);
        int botLb = clampInt(snap.letterboxBottomRows, 0, 15);
        out[41] = (byte) ((topLb << 4) | botLb);

        out[42] = (byte) clampInt(snap.hdrType, -128, 127);
        out[43] = (byte) clampInt(snap.pictureMode, -128, 127);
        out[44] = (byte) clampInt(snap.hdrDyTone, -128, 127);
        out[45] = (byte) clampInt(Math.round(snap.loopLatencyMs * 10f), 0, 255);

        putU16(out, 46, clampInt((int) Math.round(snap.linearGain * 100.0), 100, 1000));
        putU16(out, 48, clampInt((int) Math.round(snap.effectiveMaxGain * 100.0), 100, 1000));
        putU16(out, 50, clampInt((int) Math.round(snap.effectiveKnee * 1000.0), 0, 1000));

        int cr = (snap.hwCurrentRgb != null && snap.hwCurrentRgb.length >= 3) ? snap.hwCurrentRgb[0] : -1;
        int cg = (snap.hwCurrentRgb != null && snap.hwCurrentRgb.length >= 3) ? snap.hwCurrentRgb[1] : -1;
        int cb = (snap.hwCurrentRgb != null && snap.hwCurrentRgb.length >= 3) ? snap.hwCurrentRgb[2] : -1;
        putS16(out, 52, cr);
        putS16(out, 54, cg);
        putS16(out, 56, cb);

        boolean hasCurve17 = snap.lutCurve17 != null && snap.lutCurve17.length == LUT_CURVE_POINTS;
        for (int k = 0; k < LUT_CURVE_POINTS; k++) {
            int idx = (k == LUT_CURVE_POINTS - 1) ? 255 : (k * 16);
            int val = hasCurve17
                    ? snap.lutCurve17[k]
                    : (int) Math.round((4095.0 * idx) / 255.0);
            putU16(out, 58 + k * 2, clampInt(val, 0, 4095));
        }

        int f3 = 0;
        if (snap.tempUltraHigh) f3 |= (1 << 2);
        if (snap.hdrFormat == XgimiHardwareBridge.HDR_FORMAT_DOLBY_VISION) f3 |= (1 << 3);
        out[92] = (byte) f3;
        out[93] = (byte) clampInt(cfg.simContrastToePct, 0, 30);
        putU16(out, 94, clampInt(cfg.screenInches, 40, 250));
        putU16(out, 96, clampInt(cfg.viewingDistanceCm, 100, 1000));
        int tempTenths = (snap.systemTempC >= 0f)
                ? clampInt(Math.round(snap.systemTempC * 10f), 0, 1500)
                : -1;
        putS16(out, 98, tempTenths);
        out[100] = (byte) clampInt(snap.hdrFormat, 0, 10);
        out[101] = (byte) clampInt(snap.lensDispMode, -1, 127);
        out[102] = -1;
        out[103] = -1;
        return out;
    }

    public static boolean decodeTelemetry(byte[] buf, DecodedState out) {
        if (buf == null || out == null || buf.length < TELEMETRY_PACKET_BYTES) return false;
        if (buf[0] != TELE_MAGIC_0 || buf[1] != TELE_MAGIC_1 || buf[2] != PROTOCOL_VERSION) {
            return false;
        }
        int f1 = buf[3] & 0xFF;
        out.enabled = (f1 & (1 << 0)) != 0;
        out.serviceRunning = (f1 & (1 << 1)) != 0;
        out.bypassActive = (f1 & (1 << 2)) != 0;
        out.isHdr = (f1 & (1 << 3)) != 0;
        out.laserBlanked = (f1 & (1 << 4)) != 0;
        out.fastCutActive = (f1 & (1 << 5)) != 0;
        out.lutCompEnabled = (f1 & (1 << 6)) != 0;
        out.fftbEnabled = (f1 & (1 << 7)) != 0;

        int f2 = buf[4] & 0xFF;
        out.hudEnabled = (f2 & (1 << 0)) != 0;
        out.halDisplayReady = (f2 & (1 << 1)) != 0;
        out.halTvReady = (f2 & (1 << 2)) != 0;
        out.halLutReady = (f2 & (1 << 3)) != 0;
        out.vssOpen = (f2 & (1 << 4)) != 0;
        out.vssIsMonOut = (f2 & (1 << 5)) != 0;
        out.panelVisible = (f2 & (1 << 6)) != 0;
        out.hotkeyConnected = (f2 & (1 << 7)) != 0;

        out.irisMode = clampInt(buf[5] & 0xFF, 0, ConfigStore.IRIS_COUNT - 1);
        out.engineMode = clampInt(buf[6] & 0xFF, 0, ConfigStore.MODE_COUNT - 1);
        out.shadowExpansion = clampInt(buf[7] & 0xFF, 0, 3);
        out.subtitleMaskPct = clampInt(buf[8] & 0xFF, 0, 25);
        out.fftbSensitivity = clampInt(buf[9] & 0xFF, 0, 3);
        out.fftbFadeMode = clampInt(buf[10] & 0xFF, 0, 3);
        out.laserCurveMode = clampInt(buf[11] & 0xFF, 0, 2);
        out.trimRedPct = clampInt(buf[12], -20, 20);
        out.trimGreenPct = clampInt(buf[13], -20, 20);
        out.trimBluePct = clampInt(buf[14], -20, 20);
        out.fftbStateCode = clampInt(buf[15] & 0xFF, 0, 5);

        out.manualFloor = readU16(buf, 16);
        out.measuredPeakNits = readU16(buf, 18);
        out.nativeContrastRatio = readU16(buf, 20);
        out.ansiContrastRatio = readU16(buf, 22);

        out.appliedLaser = readU16(buf, 24);
        out.ceilingLaser = readU16(buf, 26);
        out.effectiveFloorLaser = readU16(buf, 28);
        out.targetOpticalRatio = readU16(buf, 30) / 10000.0;
        out.intraSceneScatterNits = readU16(buf, 32) / 10000.0;

        out.linearAplPct = readU16(buf, 34) / 100.0;
        out.p90Pct = readU16(buf, 36) / 10.0;
        out.p995Pct = readU16(buf, 38) / 10.0;
        out.maxRgb = buf[40] & 0xFF;
        out.letterboxTopRows = (buf[41] >>> 4) & 0x0F;
        out.letterboxBottomRows = buf[41] & 0x0F;

        out.hdrType = buf[42];
        out.pictureMode = buf[43];
        out.hdrDyTone = buf[44];
        out.loopLatencyMs = (buf[45] & 0xFF) / 10f;

        out.linearGain = readU16(buf, 46) / 100.0;
        out.effectiveMaxGain = readU16(buf, 48) / 100.0;
        out.effectiveKnee = readU16(buf, 50) / 1000.0;

        out.hwCurrentR = readS16(buf, 52);
        out.hwCurrentG = readS16(buf, 54);
        out.hwCurrentB = readS16(buf, 56);

        for (int k = 0; k < LUT_CURVE_POINTS; k++) {
            out.lutCurve17[k] = clampInt(readU16(buf, 58 + k * 2), 0, 4095);
        }

        int f3 = buf[92] & 0xFF;
        out.tempUltraHigh = (f3 & (1 << 2)) != 0;
        out.isDolbyVision = (f3 & (1 << 3)) != 0;
        out.simContrastToePct = clampInt(buf[93] & 0xFF, 0, 30);
        out.screenInches = clampInt(readU16(buf, 94), 40, 250);
        out.viewingDistanceCm = clampInt(readU16(buf, 96), 100, 1000);
        int tempTenths = readS16(buf, 98);
        out.systemTempC = (tempTenths >= 0) ? (tempTenths / 10f) : -1f;
        out.hdrFormat = clampInt(buf[100] & 0xFF, 0, 10);
        out.lensDispMode = buf[101];
        return true;
    }

    /** Splits a 104-byte telemetry packet into 6 <=20-byte chunks for legacy MTU=23 BLE devices. */
    public static byte[][] splitIntoMtu23Chunks(byte[] fullPacket, int seq) {
        byte[][] chunks = new byte[TOTAL_CHUNKS][];
        int headerBase = CHUNK_PREFIX_VAL | ((seq & 0x03) << 3);
        for (int c = 0; c < TOTAL_CHUNKS; c++) {
            int off = c * CHUNK_DATA_BYTES;
            int len = Math.max(0, Math.min(CHUNK_DATA_BYTES, fullPacket.length - off));
            byte[] part = new byte[1 + len];
            part[0] = (byte) (headerBase | (c & 0x07));
            if (len > 0) {
                System.arraycopy(fullPacket, off, part, 1, len);
            }
            chunks[c] = part;
        }
        return chunks;
    }

    /** Reassembles 6 sequenced chunks when a device operates below 107-byte BLE ATT MTU. */
    public static final class ChunkReassembler {
        private final byte[] buffer = new byte[TELEMETRY_PACKET_BYTES];
        private int activeSeq = -1;
        private int receivedMask = 0;

        public synchronized void reset() {
            activeSeq = -1;
            receivedMask = 0;
        }

        public synchronized byte[] accept(byte[] raw) {
            if (raw == null || raw.length == 0) return null;
            if (raw.length >= TELEMETRY_PACKET_BYTES
                    && raw[0] == TELE_MAGIC_0 && raw[1] == TELE_MAGIC_1) {
                return raw;
            }
            int h = raw[0] & 0xFF;
            if ((h & CHUNK_PREFIX_MASK) != CHUNK_PREFIX_VAL) return null;
            int seq = (h >>> 3) & 0x03;
            int idx = h & 0x07;
            if (idx >= TOTAL_CHUNKS) return null;
            if (seq != activeSeq) {
                activeSeq = seq;
                receivedMask = 0;
            }
            int dstOff = idx * CHUNK_DATA_BYTES;
            int copyLen = Math.min(raw.length - 1, TELEMETRY_PACKET_BYTES - dstOff);
            if (copyLen > 0) {
                System.arraycopy(raw, 1, buffer, dstOff, copyLen);
            }
            receivedMask |= (1 << idx);
            if (receivedMask == ((1 << TOTAL_CHUNKS) - 1)) {
                activeSeq = -1;
                receivedMask = 0;
                byte[] complete = new byte[TELEMETRY_PACKET_BYTES];
                System.arraycopy(buffer, 0, complete, 0, TELEMETRY_PACKET_BYTES);
                return complete;
            }
            return null;
        }
    }

    public static byte[] encodeCommand(int cmdId, int val1, int val2, int val3) {
        byte[] out = new byte[COMMAND_PACKET_BYTES];
        out[0] = CMD_MAGIC_0;
        out[1] = CMD_MAGIC_1;
        out[2] = (byte) (cmdId & 0xFF);
        out[3] = PROTOCOL_VERSION;
        putS16(out, 4, val1);
        putS16(out, 6, val2);
        putS16(out, 8, val3);
        return out;
    }

    public static boolean decodeCommand(byte[] buf, DecodedCommand out) {
        if (buf == null || out == null || buf.length < COMMAND_PACKET_BYTES) return false;
        if (buf[0] != CMD_MAGIC_0 || buf[1] != CMD_MAGIC_1 || buf[3] != PROTOCOL_VERSION) return false;
        out.cmdId = buf[2] & 0xFF;
        out.val1 = readS16(buf, 4);
        out.val2 = readS16(buf, 6);
        out.val3 = readS16(buf, 8);
        return true;
    }

    private static void putU16(byte[] b, int off, int v) {
        b[off] = (byte) ((v >>> 8) & 0xFF);
        b[off + 1] = (byte) (v & 0xFF);
    }

    private static void putS16(byte[] b, int off, int v) {
        b[off] = (byte) ((v >> 8) & 0xFF);
        b[off + 1] = (byte) (v & 0xFF);
    }

    private static int readU16(byte[] b, int off) {
        return ((b[off] & 0xFF) << 8) | (b[off + 1] & 0xFF);
    }

    private static int readS16(byte[] b, int off) {
        return (short) (((b[off] & 0xFF) << 8) | (b[off + 1] & 0xFF));
    }

    private static int clampInt(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
