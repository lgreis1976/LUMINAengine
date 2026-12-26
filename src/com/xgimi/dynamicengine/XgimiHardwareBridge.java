package com.xgimi.dynamicengine;

import android.os.IBinder;
import android.os.Parcel;
import android.util.Log;

import java.lang.reflect.Method;
import java.util.Locale;

/**
 * Clean, minimal Binder HAL bridge for XGIMI MT5877 (H0063):
 *  - xgimi.hardware.gmpf.IDisplayManager/default:
 *      * Fine RAM-only laser dimming TX 116/117 (3..1000, bSave=false, bIgnoreWB=false)
 *      * Direct FFTB laser gate TX 27/28 (setScreenOnOff / getScreenOnOff)
 *      * HDR video playback flag TX 26 (isPlayingHDRVideo)
 *  - xgimi.hardware.gmpf.IGmTvManager/default:
 *      * HDR signal type TX 78 (getHdrType)
 *      * PQ Gamma baseline read/restore TX 116/115 (getTvGammaLevel / setTvGammaLevel)
 *      * Picture mode TX 34, HDR Dynamic Tone Mapping status TX 175
 *  - xgimi.hardware.gmpf.IGmFactoryManager/default:
 *      * Hardware RGB laser current readout TX 128 (getCurHwCurrent)
 *  - vendor.mediatek.tv.mtktvfactory.IMtkTvFApiDisplay/default:
 *      * Direct 256-point 12-bit RAM gamma LUT TX 13 (disp_set_gamma_curve)
 */
public final class XgimiHardwareBridge {
    private static final String TAG = "XgimiDynBridge";

    public static final int FINE_MIN_LASER = 3;
    public static final int FINE_MAX_LASER = 1000;

    public static final int HDR_FORMAT_SDR = 0;
    public static final int HDR_FORMAT_HDR10 = 1;
    public static final int HDR_FORMAT_HLG = 2;
    public static final int HDR_FORMAT_DOLBY_VISION = 3;
    public static final int HDR_FORMAT_HDR10_PLUS = 4;

    private static final String DM_SERVICE = "xgimi.hardware.gmpf.IDisplayManager/default";
    private static final String DM_DESC = "xgimi.hardware.gmpf.IDisplayManager";

    private static final String TV_SERVICE = "xgimi.hardware.gmpf.IGmTvManager/default";
    private static final String TV_DESC = "xgimi.hardware.gmpf.IGmTvManager";

    private static final String FAC_SERVICE = "xgimi.hardware.gmpf.IGmFactoryManager/default";
    private static final String FAC_DESC = "xgimi.hardware.gmpf.IGmFactoryManager";

    private static final String TEMP_SERVICE = "xgimi.hardware.gmpf.ITemperatureManager/default";
    private static final String TEMP_DESC = "xgimi.hardware.gmpf.ITemperatureManager";

    private static final String MTK_DISP_SERVICE = "vendor.mediatek.tv.mtktvfactory.IMtkTvFApiDisplay/default";
    private static final String MTK_DISP_DESC = "vendor.mediatek.tv.mtktvfactory.IMtkTvFApiDisplay";

    // IDisplayManager TX codes
    private static final int DM_TX_GET_DLP_LUMENS_MODE = 5;
    private static final int DM_TX_IS_PLAYING_HDR = 26;
    private static final int DM_TX_SET_SCREEN_ON_OFF = 27;
    private static final int DM_TX_GET_SCREEN_ON_OFF = 28;
    private static final int DM_TX_SET_USER_LUMENS = 116;
    private static final int DM_TX_GET_USER_LUMENS = 117;
    private static final int DM_TX_GET_LENS_DISP_MODE = 152;

    // IGmTvManager TX codes
    private static final int TV_TX_GET_PICTURE_MODE = 34;
    private static final int TV_TX_GET_DV_PIC_MODE = 75;
    private static final int TV_TX_GET_HDR_TYPE = 78;
    private static final int TV_TX_SET_TV_GAMMA = 115;
    private static final int TV_TX_GET_TV_GAMMA = 116;
    private static final int TV_TX_IS_HDR_VIVID_PLAYING = 135;
    private static final int TV_TX_GET_HDR_DY_TONE_STATUS = 175;

    // IGmFactoryManager TX codes
    private static final int FAC_TX_GET_CUR_HW_CURRENT = 128;

    // ITemperatureManager TX codes
    private static final int TEMP_TX_GET_SYSTEM_TEMP = 6;
    private static final int TEMP_TX_GET_SENSOR_FLOAT = 8;
    private static final int TEMP_TX_IS_ULTRA_HIGH = 12;

    // IMtkTvFApiDisplay TX codes
    private static final int MTK_TX_SET_GAMMA_CURVE = 13;

    private static final int LATENCY_LOG_EVERY = 250;

    private static Method sParcelObtainForBinder;
    private static boolean sParcelObtainChecked;

    // Per-service Binder locks so slow MCU laser calls never stall LUT or TV queries
    private static final Object DM_LOCK = new Object();
    private static final Object TV_LOCK = new Object();
    private static final Object FAC_LOCK = new Object();
    private static final Object TEMP_LOCK = new Object();
    private static final Object LUT_LOCK = new Object();

    // Windowed Binder latency and failure counters guarded strictly by DM_LOCK / LUT_LOCK
    private static long sLaserTxCount;
    private static long sLaserTxFailCount;
    private static double sLaserTxSumMs;
    private static double sLaserTxMaxMs;
    private static long sLutTxCount;
    private static long sLutTxFailCount;
    private static double sLutTxSumMs;
    private static double sLutTxMaxMs;

    private volatile IBinder dmBinder;
    private volatile IBinder tvBinder;
    private volatile IBinder facBinder;
    private volatile IBinder tempBinder;
    private volatile IBinder mtkDispBinder;

    private volatile int cachedLumensMode = 0;
    private volatile int rawDlpLumensMode = -1;
    private volatile int maxLaser = FINE_MAX_LASER;
    private volatile String lastError = "";

    private static Parcel obtainParcel(IBinder target) {
        if (!sParcelObtainChecked) {
            sParcelObtainChecked = true;
            try {
                sParcelObtainForBinder = Parcel.class.getMethod("obtain", IBinder.class);
            } catch (Throwable ignored) {
                sParcelObtainForBinder = null;
            }
        }
        if (sParcelObtainForBinder != null && target != null) {
            try {
                return (Parcel) sParcelObtainForBinder.invoke(null, target);
            } catch (Throwable ignored) {
            }
        }
        return Parcel.obtain();
    }

    private static IBinder lookupService(String name) throws Exception {
        Class<?> smCls = Class.forName("android.os.ServiceManager");
        Method getSvc = smCls.getMethod("getService", String.class);
        Object res = getSvc.invoke(null, name);
        return (res instanceof IBinder) ? (IBinder) res : null;
    }

    private static void recordLaserTxLocked(double ms, boolean ok) {
        sLaserTxCount++;
        sLaserTxSumMs += ms;
        if (ms > sLaserTxMaxMs) sLaserTxMaxMs = ms;
        if (!ok) sLaserTxFailCount++;
        if (sLaserTxCount % LATENCY_LOG_EVERY == 0) {
            Log.i(TAG, String.format(Locale.US,
                    "TX 116 (laser) %d calls (%d fail): avg=%.2f ms, max=%.2f ms",
                    sLaserTxCount, sLaserTxFailCount, sLaserTxSumMs / LATENCY_LOG_EVERY, sLaserTxMaxMs));
            sLaserTxSumMs = 0.0;
            sLaserTxMaxMs = 0.0;
            sLaserTxFailCount = 0L;
        }
    }

    private static void recordLutTxLocked(double ms, boolean ok) {
        sLutTxCount++;
        sLutTxSumMs += ms;
        if (ms > sLutTxMaxMs) sLutTxMaxMs = ms;
        if (!ok) sLutTxFailCount++;
        if (sLutTxCount % LATENCY_LOG_EVERY == 0) {
            Log.i(TAG, String.format(Locale.US,
                    "TX 13 (LUT) %d calls (%d fail): avg=%.2f ms, max=%.2f ms",
                    sLutTxCount, sLutTxFailCount, sLutTxSumMs / LATENCY_LOG_EVERY, sLutTxMaxMs));
            sLutTxSumMs = 0.0;
            sLutTxMaxMs = 0.0;
            sLutTxFailCount = 0L;
        }
    }

    public synchronized boolean connect() {
        StringBuilder err = new StringBuilder();
        try {
            dmBinder = lookupService(DM_SERVICE);
            if (dmBinder == null || !dmBinder.isBinderAlive()) err.append("DM offline; ");
        } catch (Throwable t) {
            dmBinder = null;
            err.append("DM=").append(t.getMessage()).append("; ");
        }
        try {
            tvBinder = lookupService(TV_SERVICE);
            if (tvBinder == null || !tvBinder.isBinderAlive()) err.append("TV offline; ");
        } catch (Throwable t) {
            tvBinder = null;
            err.append("TV=").append(t.getMessage()).append("; ");
        }
        try {
            facBinder = lookupService(FAC_SERVICE);
        } catch (Throwable ignored) {
            facBinder = null;
        }
        try {
            tempBinder = lookupService(TEMP_SERVICE);
        } catch (Throwable ignored) {
            tempBinder = null;
        }
        try {
            mtkDispBinder = lookupService(MTK_DISP_SERVICE);
            if (mtkDispBinder == null || !mtkDispBinder.isBinderAlive()) err.append("MTK_LUT offline; ");
        } catch (Throwable t) {
            mtkDispBinder = null;
            err.append("MTK_LUT=").append(t.getMessage()).append("; ");
        }

        if (isDisplayReady()) {
            refreshDisplayBounds();
        }
        lastError = err.toString().trim();
        return isDisplayReady() && isTvReady() && isLutReady();
    }

    /** Refreshes active DLP lumens mode and maximum hardware laser ceiling at runtime. */
    public int[] refreshDisplayBounds() {
        int mode = getDlpLumensMode();
        rawDlpLumensMode = mode;
        if (mode >= 0 && mode != 6) {
            cachedLumensMode = mode;
        }
        int[] info = readUserLumens1000();
        if (info != null && info[1] >= 100) {
            maxLaser = Math.min(FINE_MAX_LASER, info[1]);
        }
        return info;
    }

    public synchronized void disconnect() {
        dmBinder = null;
        tvBinder = null;
        facBinder = null;
        tempBinder = null;
        mtkDispBinder = null;
    }

    public boolean isDisplayReady() { return dmBinder != null && dmBinder.isBinderAlive(); }
    public boolean isTvReady() { return tvBinder != null && tvBinder.isBinderAlive(); }
    public boolean isLutReady() { return mtkDispBinder != null && mtkDispBinder.isBinderAlive(); }
    public int getMaxLaser() { return maxLaser; }
    public int getRawDlpLumensMode() { return rawDlpLumensMode; }
    public int getCachedLumensMode() { return cachedLumensMode; }
    public String getLastError() { return lastError; }

    // --- Laser control (RAM-only TX 116/117 + TX 27/28) ---

    public int getDlpLumensMode() {
        synchronized (DM_LOCK) {
            IBinder b = dmBinder;
            if (b == null) return -1;
            Parcel d = obtainParcel(b), r = Parcel.obtain();
            try {
                d.writeInterfaceToken(DM_DESC);
                if (!b.transact(DM_TX_GET_DLP_LUMENS_MODE, d, r, 0)) return -1;
                r.readException();
                return r.readByte() & 0xFF;
            } catch (Throwable t) {
                return -1;
            } finally { r.recycle(); d.recycle(); }
        }
    }

    /** Returns int[]{allLevelBy1000, maxAllLvlBy1000, sysSettingLevel} or null. */
    public int[] readUserLumens1000() {
        synchronized (DM_LOCK) {
            IBinder b = dmBinder;
            if (b == null) return null;
            Parcel d = obtainParcel(b), r = Parcel.obtain();
            try {
                d.writeInterfaceToken(DM_DESC);
                d.writeInt(cachedLumensMode);
                d.writeBoolean(false);
                d.writeBoolean(false);
                if (!b.transact(DM_TX_GET_USER_LUMENS, d, r, 0)) return null;
                r.readException();
                boolean ok = r.readBoolean();
                if (!ok || r.readInt() == 0) return null;
                int start = r.dataPosition(), size = r.readInt();
                int dataSize = r.dataSize();
                if (size < 4 || start < 0 || size > dataSize - start) return null;
                int end = start + size;
                int sysLvl = -1, all1000 = -1;
                if (r.readInt() != 0) {
                    int uStart = r.dataPosition(), uSize = r.readInt();
                    if (uSize >= 8 && uStart >= 0 && uSize <= end - uStart) {
                        sysLvl = r.readInt();
                        all1000 = r.readInt();
                        r.setDataPosition(uStart + uSize);
                    } else {
                        r.setDataPosition(end);
                    }
                }
                if (r.dataPosition() <= end - 4 && r.readInt() != 0) {
                    int mStart = r.dataPosition(), mSize = r.readInt();
                    if (mSize >= 0 && mStart >= 0 && mSize <= end - mStart) {
                        r.setDataPosition(mStart + mSize);
                    } else {
                        r.setDataPosition(end);
                    }
                }
                int maxAll = (r.dataPosition() <= end - 4) ? r.readInt() : FINE_MAX_LASER;
                r.setDataPosition(end);
                return new int[] { all1000, maxAll, sysLvl };
            } catch (Throwable t) {
                Log.w(TAG, "readUserLumens err: " + t.getMessage());
                return null;
            } finally { r.recycle(); d.recycle(); }
        }
    }

    public int getLaserLevel() {
        int[] info = readUserLumens1000();
        return (info != null) ? info[0] : -1;
    }

    /** Writes 3..maxLaser in RAM only (bSave=false, preserves WB & thermal guard). */
    public boolean setLaserLevel(int level) {
        synchronized (DM_LOCK) {
            IBinder b = dmBinder;
            if (b == null) return false;
            int clamped = Math.max(FINE_MIN_LASER, Math.min(maxLaser, level));
            Parcel d = obtainParcel(b), r = Parcel.obtain();
            long t0 = 0L;
            try {
                d.writeInterfaceToken(DM_DESC);
                d.writeInt(cachedLumensMode);
                d.writeInt(1);
                int cfgStart = d.dataPosition();
                d.writeInt(0);
                d.writeInt(1);
                int ulStart = d.dataPosition();
                d.writeInt(0);
                d.writeInt(-1);      // s16SysSettingLevel
                d.writeInt(clamped); // s16AllLevelBy1000
                d.writeInt(1);
                int rgbStart = d.dataPosition();
                d.writeInt(0);
                for (int i = 0; i < 8; i++) d.writeInt(-1);
                int rgbEnd = d.dataPosition();
                d.setDataPosition(rgbStart);
                d.writeInt(rgbEnd - rgbStart);
                d.setDataPosition(rgbEnd);
                int ulEnd = d.dataPosition();
                d.setDataPosition(ulStart);
                d.writeInt(ulEnd - ulStart);
                d.setDataPosition(ulEnd);
                d.writeBoolean(false); // bIgnoreWhiteBalance = false
                d.writeBoolean(false); // bIgnoreLowPowerCfg = false
                d.writeBoolean(false); // bSave = false (RAM only)
                d.writeInt(0);         // adjTimeMs = 0
                d.writeInt(-1);        // reserved
                int cfgEnd = d.dataPosition();
                d.setDataPosition(cfgStart);
                d.writeInt(cfgEnd - cfgStart);
                d.setDataPosition(cfgEnd);
                t0 = System.nanoTime();
                boolean transacted = b.transact(DM_TX_SET_USER_LUMENS, d, r, 0);
                double ms = (System.nanoTime() - t0) / 1_000_000.0;
                boolean ok = false;
                if (transacted) {
                    r.readException();
                    ok = r.readBoolean();
                }
                recordLaserTxLocked(ms, ok);
                return ok;
            } catch (Throwable t) {
                if (t0 > 0L) {
                    recordLaserTxLocked((System.nanoTime() - t0) / 1_000_000.0, false);
                }
                Log.w(TAG, "setLaserLevel err: " + t.getMessage());
                return false;
            } finally { r.recycle(); d.recycle(); }
        }
    }

    public int getScreenOnOffState() {
        Boolean v = dmReadBool(DM_TX_GET_SCREEN_ON_OFF);
        return v != null ? (v ? 1 : 0) : -1;
    }

    public boolean setLaserOutputEnabled(boolean on) {
        synchronized (DM_LOCK) {
            IBinder b = dmBinder;
            if (b == null) return false;
            Parcel d = obtainParcel(b), r = Parcel.obtain();
            try {
                d.writeInterfaceToken(DM_DESC);
                d.writeBoolean(on);
                if (!b.transact(DM_TX_SET_SCREEN_ON_OFF, d, r, 0)) return false;
                r.readException();
                return true;
            } catch (Throwable t) {
                Log.w(TAG, "setScreenOnOff err: " + t.getMessage());
                return false;
            } finally { r.recycle(); d.recycle(); }
        }
    }

    // --- Signal / PQ state & restore ---

    /** Reads IDisplayManager TX 26 (isPlayingHDRVideo) directly without re-querying TX 78. */
    public boolean isPlayingHdrVideoFlag() {
        Boolean vid = dmReadBool(DM_TX_IS_PLAYING_HDR);
        return vid != null && vid;
    }

    public boolean isPlayingHdr() {
        int hdrType = getHdrType();
        if (hdrType > 0) return true;
        return isPlayingHdrVideoFlag();
    }

    public int getHdrType() {
        synchronized (TV_LOCK) {
            IBinder b = tvBinder;
            if (b == null) return -1;
            Parcel d = obtainParcel(b), r = Parcel.obtain();
            try {
                d.writeInterfaceToken(TV_DESC);
                if (!b.transact(TV_TX_GET_HDR_TYPE, d, r, 0)) return -1;
                r.readException();
                return r.readInt();
            } catch (Throwable t) {
                return -1;
            } finally { r.recycle(); d.recycle(); }
        }
    }

    public int getPictureMode() { return tvWinReadInt(TV_TX_GET_PICTURE_MODE, 0); }
    public int getTvGammaLevel() { return tvWinReadInt(TV_TX_GET_TV_GAMMA, 0); }
    public int getHdrDyToneStatus() { return tvWinReadInt(TV_TX_GET_HDR_DY_TONE_STATUS, 0); }

    public int getLensDispMode() {
        Integer v = dmReadInt(DM_TX_GET_LENS_DISP_MODE);
        return v != null ? v : -1;
    }

    public int getDolbyVisionPicMode() {
        return tvReadIntNoArgs(TV_TX_GET_DV_PIC_MODE);
    }

    public boolean isHdrVividPlaying() {
        synchronized (TV_LOCK) {
            IBinder b = tvBinder;
            if (b == null) return false;
            Parcel d = obtainParcel(b), r = Parcel.obtain();
            try {
                d.writeInterfaceToken(TV_DESC);
                if (!b.transact(TV_TX_IS_HDR_VIVID_PLAYING, d, r, 0)) return false;
                r.readException();
                return r.readBoolean();
            } catch (Throwable t) {
                return false;
            } finally { r.recycle(); d.recycle(); }
        }
    }

    public int detectHdrFormat(int hdrType, int picMode) {
        boolean videoHdr = isDisplayReady() && isPlayingHdrVideoFlag();
        return detectHdrFormat(hdrType, picMode, videoHdr);
    }

    public int detectHdrFormat(int hdrType, int picMode, boolean isHdrVideo) {
        boolean vivid = isTvReady() && isHdrVividPlaying();
        return classifyHdrFormat(hdrType, picMode, isHdrVideo, vivid);
    }

    /** Classifies signal format into SDR / HDR10 / HLG / Dolby Vision / HDR10+. */
    public static int classifyHdrFormat(int hdrType, int picMode, boolean isHdrVideo, boolean hdrVivid) {
        if (picMode >= 21 && picMode <= 23) return HDR_FORMAT_DOLBY_VISION;
        if (hdrType == 3) return HDR_FORMAT_DOLBY_VISION;
        if (hdrVivid || hdrType == 4) return HDR_FORMAT_HDR10_PLUS;
        if (hdrType == 2) return HDR_FORMAT_HLG;
        if (hdrType == 1 || hdrType > 0 || isHdrVideo) return HDR_FORMAT_HDR10;
        return HDR_FORMAT_SDR;
    }

    public static String hdrFormatLabel(int hdrFormat) {
        switch (hdrFormat) {
            case HDR_FORMAT_HDR10: return "HDR10";
            case HDR_FORMAT_HLG: return "HLG";
            case HDR_FORMAT_DOLBY_VISION: return "DOLBY VISION";
            case HDR_FORMAT_HDR10_PLUS: return "HDR10+";
            default: return "SDR";
        }
    }

    /** Returns system/optical temperature in °C (or -1f if unavailable). */
    public float getSystemTemperatureC() {
        synchronized (TEMP_LOCK) {
            IBinder b = tempBinder;
            if (b == null) return -1f;
            Parcel d = obtainParcel(b), r = Parcel.obtain();
            try {
                d.writeInterfaceToken(TEMP_DESC);
                if (!b.transact(TEMP_TX_GET_SYSTEM_TEMP, d, r, 0)) return -1f;
                r.readException();
                int sysT = r.readByte() & 0xFF;
                return (sysT > 0 && sysT < 130) ? (float) sysT : -1f;
            } catch (Throwable t) {
                return -1f;
            } finally { r.recycle(); d.recycle(); }
        }
    }

    /** Returns highest active optical/laser sensor temperature across sensors 0..5 in °C (or system fallback). */
    public float getMaxSensorTemperatureC() {
        float best = getSystemTemperatureC();
        synchronized (TEMP_LOCK) {
            IBinder b = tempBinder;
            if (b == null) return best;
            for (int i = 0; i <= 5; i++) {
                Parcel d = obtainParcel(b), r = Parcel.obtain();
                try {
                    d.writeInterfaceToken(TEMP_DESC);
                    d.writeByte((byte) i);
                    if (b.transact(TEMP_TX_GET_SENSOR_FLOAT, d, r, 0)) {
                        r.readException();
                        float v = r.readFloat();
                        if (!Float.isNaN(v) && v >= 5f && v <= 125f && v > best) {
                            best = v;
                        }
                    }
                } catch (Throwable ignored) {
                } finally { r.recycle(); d.recycle(); }
            }
        }
        return best;
    }

    public boolean isTempUltraHigh() {
        synchronized (TEMP_LOCK) {
            IBinder b = tempBinder;
            if (b == null) return false;
            Parcel d = obtainParcel(b), r = Parcel.obtain();
            try {
                d.writeInterfaceToken(TEMP_DESC);
                if (!b.transact(TEMP_TX_IS_ULTRA_HIGH, d, r, 0)) return false;
                r.readException();
                return r.readBoolean();
            } catch (Throwable t) {
                return false;
            } finally { r.recycle(); d.recycle(); }
        }
    }

    public boolean setTvGammaLevel(int level) {
        synchronized (TV_LOCK) {
            IBinder b = tvBinder;
            if (b == null) return false;
            Parcel d = obtainParcel(b), r = Parcel.obtain();
            try {
                d.writeInterfaceToken(TV_DESC);
                d.writeInt(0);
                d.writeInt(level);
                if (!b.transact(TV_TX_SET_TV_GAMMA, d, r, 0)) return false;
                r.readException();
                return r.readBoolean();
            } catch (Throwable t) {
                return false;
            } finally { r.recycle(); d.recycle(); }
        }
    }

    /** Hardware RGB current telemetry [R, G, B] or null. */
    public int[] getCurHwCurrentRgb() {
        synchronized (FAC_LOCK) {
            IBinder b = facBinder;
            if (b == null) return null;
            Parcel d = obtainParcel(b), r = Parcel.obtain();
            try {
                d.writeInterfaceToken(FAC_DESC);
                if (!b.transact(FAC_TX_GET_CUR_HW_CURRENT, d, r, 0)) return null;
                r.readException();
                boolean ok = r.readBoolean();
                int present = r.readInt();
                if (!ok || present == 0) return null;
                int start = r.dataPosition(), sz = r.readInt();
                int dataSize = r.dataSize();
                if (sz < 12 || start < 0 || sz > dataSize - start) return null;
                int cr = r.readInt(), cg = r.readInt(), cb = r.readInt();
                r.setDataPosition(start + sz);
                return new int[] { cr, cg, cb };
            } catch (Throwable t) {
                return null;
            } finally { r.recycle(); d.recycle(); }
        }
    }

    // --- 256-point 12-bit Hardware LUT (RAM-only TX 13) ---

    /**
     * Writes symmetric 256-point 12-bit (0..4095) gamma LUT directly into MT5877 RAM.
     * Zero flash/DB writes, active in both SDR and HDR10.
     */
    public boolean setGammaLut256(char[] rgbLut) {
        return setGammaLut256Rgb(rgbLut, rgbLut, rgbLut);
    }

    public boolean setGammaLut256Rgb(char[] rLut, char[] gLut, char[] bLut) {
        if (rLut == null || gLut == null || bLut == null
                || rLut.length != 256 || gLut.length != 256 || bLut.length != 256) return false;
        synchronized (LUT_LOCK) {
            IBinder b = mtkDispBinder;
            if (b == null) return false;
            Parcel d = obtainParcel(b), r = Parcel.obtain();
            long t0 = 0L;
            try {
                d.writeInterfaceToken(MTK_DISP_DESC);
                d.writeCharArray(rLut);
                d.writeCharArray(gLut);
                d.writeCharArray(bLut);
                t0 = System.nanoTime();
                boolean transacted = b.transact(MTK_TX_SET_GAMMA_CURVE, d, r, 0);
                double ms = (System.nanoTime() - t0) / 1_000_000.0;
                if (transacted) {
                    r.readException();
                }
                recordLutTxLocked(ms, transacted);
                return transacted;
            } catch (Throwable t) {
                if (t0 > 0L) {
                    recordLutTxLocked((System.nanoTime() - t0) / 1_000_000.0, false);
                }
                Log.w(TAG, "setGammaLut256Rgb err: " + t.getMessage());
                return false;
            } finally { r.recycle(); d.recycle(); }
        }
    }

    /** Pure 100% RAM-only identity LUT restore (never writes TV NVRAM settings). */
    public boolean restoreIdentityLutOnly() {
        return setGammaLut256(DynamicLutSolver.buildIdentityLut());
    }

    /**
     * Restores RAM identity LUT and, only if the active signal format still matches
     * the mode where origGammaLevel was sampled, re-triggers the current mode's own
     * gamma preset so MT5877 PQ reloads factory white-balance/gamma without ever
     * cross-contaminating SDR and HDR10 NVRAM presets.
     */
    public boolean restoreIdentityLutAndGamma(int origGammaLevel, boolean origWasHdr) {
        boolean ok = setGammaLut256(DynamicLutSolver.buildIdentityLut());
        if (origGammaLevel >= 0 && isTvReady() && (isPlayingHdr() == origWasHdr)) {
            int curGamma = getTvGammaLevel();
            if (curGamma == origGammaLevel) {
                ok &= setTvGammaLevel(curGamma);
            }
        }
        return ok;
    }

    // --- Generic helpers ---

    private Boolean dmReadBool(int tx) {
        synchronized (DM_LOCK) {
            IBinder b = dmBinder;
            if (b == null) return null;
            Parcel d = obtainParcel(b), r = Parcel.obtain();
            try {
                d.writeInterfaceToken(DM_DESC);
                if (!b.transact(tx, d, r, 0)) return null;
                r.readException();
                return r.readBoolean();
            } catch (Throwable t) {
                return null;
            } finally { r.recycle(); d.recycle(); }
        }
    }

    private Integer dmReadInt(int tx) {
        synchronized (DM_LOCK) {
            IBinder b = dmBinder;
            if (b == null) return null;
            Parcel d = obtainParcel(b), r = Parcel.obtain();
            try {
                d.writeInterfaceToken(DM_DESC);
                if (!b.transact(tx, d, r, 0)) return null;
                r.readException();
                return r.readInt();
            } catch (Throwable t) {
                return null;
            } finally { r.recycle(); d.recycle(); }
        }
    }

    private int tvReadIntNoArgs(int tx) {
        synchronized (TV_LOCK) {
            IBinder b = tvBinder;
            if (b == null) return -1;
            Parcel d = obtainParcel(b), r = Parcel.obtain();
            try {
                d.writeInterfaceToken(TV_DESC);
                if (!b.transact(tx, d, r, 0)) return -1;
                r.readException();
                return r.readInt();
            } catch (Throwable t) {
                return -1;
            } finally { r.recycle(); d.recycle(); }
        }
    }

    private int tvWinReadInt(int tx, int win) {
        synchronized (TV_LOCK) {
            IBinder b = tvBinder;
            if (b == null) return -1;
            Parcel d = obtainParcel(b), r = Parcel.obtain();
            try {
                d.writeInterfaceToken(TV_DESC);
                d.writeInt(win);
                if (!b.transact(tx, d, r, 0)) return -1;
                r.readException();
                return r.readInt();
            } catch (Throwable t) {
                return -1;
            } finally { r.recycle(); d.recycle(); }
        }
    }
}