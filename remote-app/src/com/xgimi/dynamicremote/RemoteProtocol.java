package com.xgimi.dynamicremote;

import java.util.Locale;
import java.util.UUID;

/**
 * Pure-Java BLE wire protocol & optical helper definitions for LUMINAengine v2.0.
 * Byte-for-byte compatible with the 104-byte telemetry packet of com.xgimi.dynamicengine.BleProtocol.
 */
public final class RemoteProtocol {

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
    public static final int LUT_CURVE_POINTS = 17;

    public static final int CHUNK_PREFIX_MASK = 0xE0;
    public static final int CHUNK_PREFIX_VAL = 0xC0;
    public static final int CHUNK_DATA_BYTES = 19;
    public static final int TOTAL_CHUNKS = 6;

    // Command opcodes
    public static final int CMD_SET_ENABLED = 0x01;
    public static final int CMD_SET_BYPASS = 0x02;
    public static final int CMD_SET_IRIS_MODE = 0x03;
    public static final int CMD_SET_ENGINE_MODE = 0x04;
    public static final int CMD_SET_MANUAL_FLOOR = 0x05;
    public static final int CMD_SET_LUT_COMP = 0x06;
    public static final int CMD_SET_SHADOW = 0x07;
    public static final int CMD_SET_SUBTITLE_MASK = 0x08;
    public static final int CMD_SET_FFTB_ENABLED = 0x09;
    public static final int CMD_SET_FFTB_SENS = 0x0A;
    public static final int CMD_SET_FFTB_FADE = 0x0B;
    public static final int CMD_SET_HUD_ENABLED = 0x0C;
    public static final int CMD_TOGGLE_PROJ_PANEL = 0x0D;
    public static final int CMD_SET_LASER_CURVE = 0x0E;
    public static final int CMD_SET_RGB_TRIM = 0x0F;
    public static final int CMD_SET_IRIS_CAL = 0x10;
    public static final int CMD_RESET_IRIS_SLOT = 0x11;
    public static final int CMD_REQUEST_SYNC = 0x12;
    public static final int CMD_SET_SIM_TOE = 0x13;
    public static final int CMD_SET_ROOM_GEOM = 0x14;

    public static final int ENGINE_MODE_AUTO_NATIVE = 0;
    public static final int ENGINE_MODE_AUTO_PLUS = 1;

    public static final String[] IRIS_LABELS = {
            "f/2.0", "f/3.0", "f/4.0", "f/5.5", "f/7.0", "Dynamic"
    };
    public static final String[] SHADOW_LABELS = { "Off", "Low", "Med", "High" };
    public static final String[] FFTB_SENS_LABELS = { "Strict", "Balanced", "Video Black", "Aggressive" };
    public static final String[] FFTB_FADE_LABELS = { "Instant", "Fast", "Cinema", "Slow" };
    public static final String[] LASER_CURVE_LABELS = { "Linear", "Diode Soft", "Diode Deep" };
    public static final int[] SUBTITLE_STOPS = { 0, 10, 14, 18, 22, 25 };
    public static final int[] SIM_TOE_STOPS = { 0, 5, 10, 15, 20, 25, 30 };

    private RemoteProtocol() {}

    public static final class ProjectorState {
        public boolean enabled;
        public boolean serviceRunning;
        public boolean bypassActive;
        public boolean isHdr;
        public boolean laserBlanked;
        public boolean fastCutActive;
        public boolean lutCompEnabled = true;
        public boolean fftbEnabled = true;

        public boolean hudEnabled;
        public boolean halDisplayReady;
        public boolean halTvReady;
        public boolean halLutReady;
        public boolean vssOpen;
        public boolean vssIsMonOut;
        public boolean panelVisible;
        public boolean hotkeyConnected;

        public int irisMode = 4;
        public int engineMode = ENGINE_MODE_AUTO_NATIVE;
        public int shadowExpansion = 0;
        public int subtitleMaskPct = 14;
        public int fftbSensitivity = 2;
        public int fftbFadeMode = 2;
        public int laserCurveMode = 1;
        public int trimRedPct;
        public int trimGreenPct;
        public int trimBluePct;
        public int fftbStateCode;

        public int manualFloor = 25;
        public int measuredPeakNits = 170;
        public int nativeContrastRatio = 6000;
        public int ansiContrastRatio = 900;

        public int appliedLaser = 1000;
        public int ceilingLaser = 1000;
        public int effectiveFloorLaser = 29;
        public double targetOpticalRatio = 1.0;
        public double intraSceneScatterNits = 0.0;

        public double linearAplPct;
        public double p90Pct;
        public double p995Pct;
        public int maxRgb;
        public int letterboxTopRows;
        public int letterboxBottomRows;
        public int hdrType;
        public int pictureMode = -1;
        public int hdrDyTone = -1;
        public float loopLatencyMs;

        public double linearGain = 1.0;
        public double effectiveMaxGain = 7.2;
        public double effectiveKnee = 0.90;
        public int hwCurrentR = -1;
        public int hwCurrentG = -1;
        public int hwCurrentB = -1;
        public final int[] lutCurve17 = new int[LUT_CURVE_POINTS];

        public boolean tempUltraHigh;
        public boolean isDolbyVision;
        public int simContrastToePct = 20;
        public int screenInches = 119;
        public int viewingDistanceCm = 420;
        public float systemTempC = -1f;
        public int hdrFormat;
        public int lensDispMode = -1;

        public ProjectorState() {
            for (int k = 0; k < LUT_CURVE_POINTS; k++) {
                int idx = (k == LUT_CURVE_POINTS - 1) ? 255 : (k * 16);
                lutCurve17[k] = (int) Math.round((4095.0 * idx) / 255.0);
            }
        }

        public String hdrFormatLabel() {
            switch (hdrFormat) {
                case 1: return "HDR10";
                case 2: return "HLG";
                case 3: return "DOLBY VISION";
                case 4: return "HDR10+";
                default: return isHdr ? "HDR10" : "SDR";
            }
        }

        public double screenAreaDeg2() {
            double safeIn = Math.max(40.0, Math.min(250.0, screenInches));
            double safeDist = Math.max(1.0, Math.min(10.0, viewingDistanceCm / 100.0));
            double diagM = safeIn * 0.0254;
            double wM = diagM * (16.0 / Math.sqrt(337.0));
            double hM = diagM * (9.0 / Math.sqrt(337.0));
            double hFovDeg = Math.toDegrees(2.0 * Math.atan((wM * 0.5) / safeDist));
            double vFovDeg = Math.toDegrees(2.0 * Math.atan((hM * 0.5) / safeDist));
            return Math.max(50.0, Math.min(3500.0, hFovDeg * vFovDeg));
        }

        public String irisLabel() {
            return IRIS_LABELS[clamp(irisMode, 0, IRIS_LABELS.length - 1)];
        }

        public String fftbLabel() {
            switch (fftbStateCode) {
                case 1: return "FADE-OUT";
                case 2: return "OFF (0.0n)";
                case 3: return "FADE-IN";
                case 4: return "BYPASS";
                case 5: return "DISABLED";
                default: return "ARM";
            }
        }

        public String aspectCropLabel() {
            if (letterboxBottomRows >= 8) return String.format(Locale.US, "2.39:1 (%d rows)", letterboxBottomRows);
            if (letterboxBottomRows >= 5) return String.format(Locale.US, "2.00:1 (%d rows)", letterboxBottomRows);
            if (letterboxBottomRows >= 2) return String.format(Locale.US, "1.85:1 (%d rows)", letterboxBottomRows);
            return "16:9 Full";
        }
    }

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

    public static boolean decodeTelemetry(byte[] buf, ProjectorState out) {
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

        out.irisMode = clamp(buf[5] & 0xFF, 0, 5);
        out.engineMode = clamp(buf[6] & 0xFF, 0, 4);
        out.shadowExpansion = clamp(buf[7] & 0xFF, 0, 3);
        out.subtitleMaskPct = clamp(buf[8] & 0xFF, 0, 25);
        out.fftbSensitivity = clamp(buf[9] & 0xFF, 0, 3);
        out.fftbFadeMode = clamp(buf[10] & 0xFF, 0, 3);
        out.laserCurveMode = clamp(buf[11] & 0xFF, 0, 2);
        out.trimRedPct = clamp(buf[12], -20, 20);
        out.trimGreenPct = clamp(buf[13], -20, 20);
        out.trimBluePct = clamp(buf[14], -20, 20);
        out.fftbStateCode = clamp(buf[15] & 0xFF, 0, 5);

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
            out.lutCurve17[k] = clamp(readU16(buf, 58 + k * 2), 0, 4095);
        }

        int f3 = buf[92] & 0xFF;
        out.tempUltraHigh = (f3 & (1 << 2)) != 0;
        out.isDolbyVision = (f3 & (1 << 3)) != 0;
        out.simContrastToePct = clamp(buf[93] & 0xFF, 0, 30);
        out.screenInches = clamp(readU16(buf, 94), 40, 250);
        out.viewingDistanceCm = clamp(readU16(buf, 96), 100, 1000);
        int tempTenths = readS16(buf, 98);
        out.systemTempC = (tempTenths >= 0) ? (tempTenths / 10f) : -1f;
        out.hdrFormat = clamp(buf[100] & 0xFF, 0, 10);
        out.lensDispMode = buf[101];
        return true;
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

    public static double lowLaserTrimBlend(int targetLaser) {
        if (targetLaser <= 0 || targetLaser >= 250) return 0.0;
        if (targetLaser <= 60) return 1.0;
        if (targetLaser <= 135) {
            return 1.0 - 0.25 * smoothstep(60.0, 135.0, targetLaser);
        }
        return 0.75 * (1.0 - smoothstep(135.0, 250.0, targetLaser));
    }

    private static double smoothstep(double edge0, double edge1, double x) {
        double t = (x - edge0) / (edge1 - edge0);
        if (t <= 0.0) return 0.0;
        if (t >= 1.0) return 1.0;
        return t * t * (3.0 - 2.0 * t);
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

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}