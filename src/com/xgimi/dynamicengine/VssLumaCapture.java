package com.xgimi.dynamicengine;

import android.content.Context;
import android.os.Build;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * High-efficiency, zero-allocation per-frame pre-LUT video analyzer on MediaTek VSSCapture.
 * Samples a 128x72 grid for optical APL, percentiles, chroma demand, letterbox bars, and
 * lightweight luma-histogram shot-cut detection, plus interleaved 2x2 full-frame FFTB scanning.
 */
public final class VssLumaCapture implements AutoCloseable {
    private static final String TAG = "XgimiDynVss";

    private static final int FRAME_W = 1920;
    private static final int FRAME_H = 1080;
    private static final int FRAME_BYTES = FRAME_W * FRAME_H * 4;
    private static final int[] SENTINEL_OFFSETS = {
            3,
            (FRAME_W / 2) * 4 + 3,
            ((FRAME_H / 2) * FRAME_W) * 4 + 3,
            FRAME_BYTES - 1
    };
    private static final byte[] SENTINEL_BYTES = { 0x5A, (byte) 0xA5, 0x3C, (byte) 0xC3 };

    private static final int GRID_COLS = 128;
    private static final int GRID_ROWS = 72;
    private static final int GRID_SIZE = GRID_COLS * GRID_ROWS;
    private static final int BLOCK_SIZE = 8;
    private static final int BLOCK_COLS = GRID_COLS / BLOCK_SIZE;
    private static final int BLOCK_ROWS = GRID_ROWS / BLOCK_SIZE;
    private static final int BLOCK_COUNT = BLOCK_COLS * BLOCK_ROWS;
    private static final int BLOCK_BRIGHT_THRESHOLD = 96;

    private static final int MAX_SOFT_WAKE_NOISE_PIXELS = 12;

    private static final double[] LUT_LINEAR_SDR_PCT = new double[256];
    private static final double[] LUT_LINEAR_HDR_PCT = new double[256];
    private static final int[] LUT_LUMA_Q16 = new int[256];

    static {
        for (int i = 0; i < 256; i++) {
            double norm = i / 255.0;
            LUT_LINEAR_SDR_PCT[i] = Math.pow(norm, DynamicLutSolver.SDR_PANEL_GAMMA) * 100.0;
            LUT_LINEAR_HDR_PCT[i] = JointLaserGammaEngine.hdrPctToDisplayLinear(norm * 100.0) * 100.0;
            LUT_LUMA_Q16[i] = Math.min(15, (int) (Math.sqrt(norm) * 16.0));
        }
    }

    private static final String[] CANDIDATE_JARS = {
            "/vendor/framework/com.mediatek.VSSCapture.jar",
            "/system_ext/framework/com.mediatek.VSSCapture.jar",
            "/system/framework/com.mediatek.VSSCapture.jar"
    };

    private static final String[] NATIVE_LIB_NAMES = {
            "libvsscapture.so",
            "vendor.mediatek.tv.mtkvsscapture-V1-ndk.so",
            "libmtkdmabuffer.so",
            "libcutils.so",
            "libbase.so",
            "libdmabufheap.so",
            "libc++.so",
            "android.hardware.common-V2-ndk.so"
    };

    private static final String STAGE_DIR_PREFIX = "vss-native-r3-";

    private static ClassLoader sVssClassLoader;
    private static String sLoadedJarPath;

    private final Context appContext;
    private final int capturePoint;
    private int resolvedVssPoint;
    private Object vssInstance;
    private Method mSetTrigger;
    private Method mGetFrameBuffer;
    private Method mDisconnectEx;
    private boolean opened;

    private byte[] frameBuf;
    private final int[] rowMaxLuma = new int[GRID_ROWS];
    private final int[] rowSideMaxLuma = new int[GRID_ROWS];
    private final int[] rowLitCols = new int[GRID_ROWS];
    private final int[] curGrid = new int[GRID_SIZE];
    private final int[] prevGrid = new int[GRID_SIZE];
    private final int[] curGridMax = new int[GRID_SIZE];
    private final int[] hist256 = new int[256];
    private final int[] histChroma256 = new int[256];
    private final int[] blockTotalCells = new int[BLOCK_COUNT];
    private final int[] blockBrightSum = new int[BLOCK_COUNT];
    private final float[] curLuma16 = new float[16];
    private final float[] prevLuma16 = new float[16];

    private int fftbScanParity = 0;
    private boolean hasPrevGrid;
    private int stableLetterboxRows;
    private int letterboxCandidateRows;
    private int letterboxCandidateCount;
    private boolean bottomBandUnmasked;
    private int bottomBandToggleCount;

    private String lastError = "";

    VssLumaCapture() {
        this.appContext = null;
        this.capturePoint = ConfigStore.CAPTURE_POINT_MON_OUT;
        this.resolvedVssPoint = ConfigStore.CAPTURE_POINT_MON_OUT;
    }

    public VssLumaCapture(Context context, int capturePoint) {
        this.appContext = context.getApplicationContext();
        this.capturePoint = capturePoint;
        this.resolvedVssPoint = capturePoint;
    }

    public String getLastError() { return lastError; }
    public boolean isOpen() { return opened && vssInstance != null; }
    public boolean isPreLutPoint() {
        return capturePoint == ConfigStore.CAPTURE_POINT_MON_OUT
                || capturePoint == ConfigStore.CAPTURE_POINT_MAIN_MIB;
    }

    public String getBackendLabel() {
        if (capturePoint == ConfigStore.CAPTURE_POINT_MON_OUT) {
            return "VSS(MON_OUT)";
        }
        if (capturePoint == ConfigStore.CAPTURE_POINT_MAIN_MIB) {
            return "VSS(MAIN_MIB)";
        }
        return "VSS(MAIN)";
    }

    public synchronized void resetTemporalState() {
        hasPrevGrid = false;
        stableLetterboxRows = 0;
        letterboxCandidateRows = 0;
        letterboxCandidateCount = 0;
        bottomBandUnmasked = false;
        bottomBandToggleCount = 0;
    }

    public synchronized void open() throws IOException {
        if (opened) return;
        lastError = "";
        Class<?> vssClass = null;
        try {
            File nativeDir = stageNativeLibs(appContext);
            ClassLoader cl = getOrCreateClassLoader(appContext, nativeDir);
            vssClass = Class.forName("com.mediatek.VSSCapture.VSSCapture", true, cl);
            resolvedVssPoint = resolveVssCapturePointConstant(vssClass, capturePoint);
            Object inst = vssClass.getConstructor().newInstance();
            Method initMethod = vssClass.getMethod("initMtvSS");
            Method discMethod = vssClass.getMethod("disConnectEx", int.class);
            vssInstance = inst;
            mDisconnectEx = discMethod;

            int initRet = ((Number) initMethod.invoke(inst)).intValue();
            if (initRet != 0) {
                Log.w(TAG, "initMtvSS returned " + initRet + "; cleaning own capture slot " + resolvedVssPoint);
                try { discMethod.invoke(inst, resolvedVssPoint); } catch (Throwable ignored) {}
                clearOwnVssHalSlot(cl, resolvedVssPoint);
                try {
                    Thread.sleep(300);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new IOException("VSSCapture open interrupted", ie);
                }
                initRet = ((Number) initMethod.invoke(inst)).intValue();
                if (initRet != 0) {
                    throw new IOException("initMtvSS returned " + initRet);
                }
            }

            invokeIntChecked(inst, "connectEx", new Class<?>[]{int.class}, new Object[]{resolvedVssPoint});
            try {
                vssClass.getMethod("regVssFrameCbHandler").invoke(inst);
            } catch (Throwable t) {
                Log.w(TAG, "regVssFrameCbHandler skipped: " + t.getMessage());
            }
            invokeIntChecked(inst, "setDumpFormat", new Class<?>[]{int.class}, new Object[]{0});
            invokeIntChecked(inst, "setCrop",
                    new Class<?>[]{int.class, int.class, int.class, int.class},
                    new Object[]{0, 0, 3840, 2160});
            invokeIntChecked(inst, "setMonOutOutputWindow",
                    new Class<?>[]{int.class, int.class},
                    new Object[]{FRAME_W, FRAME_H});

            mSetTrigger = vssClass.getMethod("setTrigger");
            mGetFrameBuffer = vssClass.getMethod("getframeBuffer", byte[].class);
            opened = true;
            hasPrevGrid = false;
            stableLetterboxRows = 0;
            letterboxCandidateRows = 0;
            letterboxCandidateCount = 0;
            bottomBandUnmasked = false;
            Log.i(TAG, "Opened " + getBackendLabel() + " via " + sLoadedJarPath);
        } catch (Throwable t) {
            Throwable root = unwrapRootCause(t);
            if (root instanceof UnsatisfiedLinkError) {
                String dlopenDiag = probeSwallowedDlopenError(vssClass);
                clearCachedClassLoader();
                lastError = (dlopenDiag != null) ? dlopenDiag : describeThrowable(t);
            } else {
                lastError = describeThrowable(t);
            }
            closeQuietly();
            throw new IOException("VSSCapture open failed: " + lastError, t);
        }
    }

    public synchronized boolean capture(
            FrameMetrics out,
            boolean letterboxDetect,
            int subtitleMaskPct,
            boolean runFftbScan,
            int blackThreshold,
            int pixelLimit,
            int wakeThreshold,
            int excludeTopPx,
            boolean isHdr
    ) {
        return capture(out, letterboxDetect, subtitleMaskPct, runFftbScan,
                blackThreshold, pixelLimit, wakeThreshold, excludeTopPx, isHdr, null);
    }

    public synchronized boolean capture(
            FrameMetrics out,
            boolean letterboxDetect,
            int subtitleMaskPct,
            boolean runFftbScan,
            int blackThreshold,
            int pixelLimit,
            int wakeThreshold,
            int excludeTopPx,
            boolean isHdr,
            int[] postLutInverse
    ) {
        if (!opened || vssInstance == null) {
            out.reset();
            return false;
        }
        if (frameBuf == null) {
            frameBuf = new byte[FRAME_BYTES];
        }

        long t0 = SystemClock.elapsedRealtimeNanos();
        for (int s = 0; s < SENTINEL_OFFSETS.length; s++) {
            frameBuf[SENTINEL_OFFSETS[s]] = SENTINEL_BYTES[s];
        }
        try {
            int trigRet = ((Number) mSetTrigger.invoke(vssInstance)).intValue();
            if (trigRet != 0) {
                lastError = "setTrigger returned " + trigRet;
                out.reset();
                return false;
            }
            int readRet = ((Number) mGetFrameBuffer.invoke(vssInstance, (Object) frameBuf)).intValue();
            if (readRet != 0) {
                lastError = "getframeBuffer returned " + readRet;
                out.reset();
                return false;
            }
            boolean allSentinelsIntact = true;
            for (int s = 0; s < SENTINEL_OFFSETS.length; s++) {
                if (frameBuf[SENTINEL_OFFSETS[s]] != SENTINEL_BYTES[s]) {
                    allSentinelsIntact = false;
                    break;
                }
            }
            if (allSentinelsIntact) {
                lastError = "Buffer unchanged (4-point sentinel intact)";
                out.reset();
                return false;
            }
        } catch (Throwable t) {
            lastError = describeThrowable(t);
            out.reset();
            return false;
        }

        long t1 = SystemClock.elapsedRealtimeNanos();
        int[] invLut = (!isPreLutPoint() && postLutInverse != null && postLutInverse.length >= 256)
                ? postLutInverse : null;
        boolean analyzed = analyzeFrame(frameBuf, out, letterboxDetect, subtitleMaskPct,
                runFftbScan, blackThreshold, pixelLimit, wakeThreshold, excludeTopPx, isHdr, invLut);
        long t2 = SystemClock.elapsedRealtimeNanos();

        if (!analyzed) {
            lastError = "Empty analysis region (sampleCount == 0)";
            return false;
        }
        out.valid = true;
        out.pixelExact = true;
        out.preLutCapture = isPreLutPoint();
        out.backendName = getBackendLabel();
        out.timestampMs = SystemClock.elapsedRealtime();
        out.captureMs = (t1 - t0) / 1_000_000f;
        out.analyzeMs = (t2 - t1) / 1_000_000f;
        return true;
    }

    synchronized void analyzeFrameForTest(
            byte[] buf,
            FrameMetrics out,
            boolean letterboxDetect,
            int subtitleMaskPct,
            boolean runFftbScan,
            int blackThreshold,
            int pixelLimit,
            int wakeThreshold,
            int excludeTopPx,
            boolean isHdr
    ) {
        if (buf == null || buf.length < FRAME_BYTES) {
            throw new IllegalArgumentException("Expected 1920x1080 RGBA buffer");
        }
        analyzeFrame(buf, out, letterboxDetect, subtitleMaskPct, runFftbScan,
                blackThreshold, pixelLimit, wakeThreshold, excludeTopPx, isHdr, null);
        out.valid = true;
        out.pixelExact = true;
        out.preLutCapture = true;
        out.backendName = "TEST";
    }

    synchronized void analyzePostLutFrameForTest(
            byte[] buf,
            FrameMetrics out,
            int[] invLut,
            boolean isHdr
    ) {
        if (buf == null || buf.length < FRAME_BYTES) {
            throw new IllegalArgumentException("Expected 1920x1080 RGBA buffer");
        }
        analyzeFrame(buf, out, true, 14, true, 16, 2000, 26, 0, isHdr, invLut);
        out.valid = true;
        out.pixelExact = true;
        out.preLutCapture = false;
        out.backendName = "TEST_MAIN";
    }

    private boolean analyzeFrame(
            byte[] buf,
            FrameMetrics out,
            boolean letterboxDetect,
            int subtitleMaskPct,
            boolean runFftbScan,
            int blackThreshold,
            int pixelLimit,
            int wakeThreshold,
            int excludeTopPx,
            boolean isHdr,
            int[] invLut
    ) {
        int topSkipPx = Math.max(0, Math.min(150, excludeTopPx));
        int topSkipGridRows = (topSkipPx + 14) / 15;
        final int invGOff = (invLut != null && invLut.length >= 768) ? 256 : 0;
        final int invBOff = (invLut != null && invLut.length >= 768) ? 512 : 0;
        int gridMaxRgb = 0;

        for (int row = 0; row < GRID_ROWS; row++) {
            int y = row * 15 + 7;
            int rowBase = y * FRAME_W;
            int rMax = 0;
            int rSideMax = 0;
            int rLit = 0;
            int gridRowBase = row * GRID_COLS;
            boolean inExcludedHud = row < topSkipGridRows;
            for (int col = 0; col < GRID_COLS; col++) {
                int x = col * 15 + 7;
                int off = (rowBase + x) << 2;
                int r = buf[off] & 0xFF;
                int g = buf[off + 1] & 0xFF;
                int b = buf[off + 2] & 0xFF;
                if (invLut != null) {
                    r = invLut[r];
                    g = invLut[invGOff + g];
                    b = invLut[invBOff + b];
                }
                int luma = isHdr
                        ? ((67 * r + 174 * g + 15 * b) >> 8)
                        : ((54 * r + 183 * g + 19 * b) >> 8);
                int pxMax = r > g ? (r > b ? r : b) : (g > b ? g : b);
                int gIdx = gridRowBase + col;
                curGrid[gIdx] = luma;
                curGridMax[gIdx] = pxMax;
                if ((col < 16 || col >= GRID_COLS - 16) && luma > rSideMax) {
                    rSideMax = luma;
                }
                if (!inExcludedHud) {
                    if (luma > rMax) rMax = luma;
                    if (luma > 18) rLit++;
                    if (pxMax > gridMaxRgb) gridMaxRgb = pxMax;
                }
            }
            rowMaxLuma[row] = rMax;
            rowSideMaxLuma[row] = rSideMax;
            rowLitCols[row] = rLit;
        }

        int topCrop = topSkipGridRows;
        int bottomCrop = 0;
        if (letterboxDetect) {
            int maxBarRows = 13;
            int detected = 0;
            boolean latchedTopBarIntact = (stableLetterboxRows > 0);
            if (latchedTopBarIntact) {
                for (int r = 0; r < stableLetterboxRows; r++) {
                    int checkMax = (r < topSkipGridRows) ? rowSideMaxLuma[r] : rowMaxLuma[r];
                    if (checkMax > 18) {
                        latchedTopBarIntact = false;
                        break;
                    }
                }
            }
            for (int i = 0; i < maxBarRows; i++) {
                boolean topBlack = (i < topSkipGridRows)
                        ? (rowSideMaxLuma[i] <= 18)
                        : (rowMaxLuma[i] <= 18);
                int botRow = GRID_ROWS - 1 - i;
                boolean botStrictBlack = rowMaxLuma[botRow] <= 18;
                boolean botSubtitleInLatchedBar = (i < stableLetterboxRows)
                        && latchedTopBarIntact
                        && (rowSideMaxLuma[botRow] <= 18)
                        && (rowLitCols[botRow] <= 88);
                boolean botBlack = botStrictBlack || botSubtitleInLatchedBar;
                if (topBlack && botBlack) {
                    detected = i + 1;
                } else {
                    break;
                }
            }
            boolean releasing = detected < stableLetterboxRows;
            if (releasing || gridMaxRgb > 28) {
                if (detected == letterboxCandidateRows) {
                    if (letterboxCandidateCount < 8) letterboxCandidateCount++;
                    int requiredFrames = releasing ? 3 : 5;
                    if (letterboxCandidateCount >= requiredFrames) {
                        stableLetterboxRows = detected;
                    }
                } else {
                    letterboxCandidateRows = detected;
                    letterboxCandidateCount = 1;
                }
            }
            topCrop = Math.max(topSkipGridRows, stableLetterboxRows);
            bottomCrop = stableLetterboxRows;
        } else {
            stableLetterboxRows = 0;
        }

        int subRows = (GRID_ROWS * subtitleMaskPct) / 100;
        int eblStartRow = topCrop;
        int eblEndRow = Math.max(eblStartRow + 4, GRID_ROWS - Math.max(bottomCrop, subRows));
        if (bottomCrop == 0 && subRows > 0 && eblEndRow < GRID_ROWS) {
            int bandRows = GRID_ROWS - eblEndRow;
            int bandTotal = bandRows * GRID_COLS;
            int bandLit = 0;
            for (int row = eblEndRow; row < GRID_ROWS; row++) {
                int base = row * GRID_COLS;
                for (int col = 0; col < GRID_COLS; col++) {
                    if (curGrid[base + col] > 48) bandLit++;
                }
            }
            if (bandTotal > 0) {
                int bandPct = (bandLit * 100) / bandTotal;
                if (bandPct >= 45) {
                    bottomBandUnmasked = true;
                    bottomBandToggleCount = 0;
                } else {
                    boolean wantUnmask = bottomBandUnmasked ? (bandPct > 14) : (bandPct > 22);
                    if (wantUnmask != bottomBandUnmasked) {
                        if (++bottomBandToggleCount >= 3) {
                            bottomBandUnmasked = wantUnmask;
                            bottomBandToggleCount = 0;
                        }
                    } else {
                        bottomBandToggleCount = 0;
                    }
                }
                if (bottomBandUnmasked) {
                    eblEndRow = GRID_ROWS;
                }
            }
        } else {
            bottomBandUnmasked = false;
            bottomBandToggleCount = 0;
        }

        Arrays.fill(hist256, 0);
        Arrays.fill(histChroma256, 0);
        Arrays.fill(blockTotalCells, 0);
        Arrays.fill(blockBrightSum, 0);
        Arrays.fill(curLuma16, 0f);
        long diffSum = 0;
        int darkCount = 0;
        int sampleCount = 0;

        for (int row = eblStartRow; row < eblEndRow; row++) {
            int base = row * GRID_COLS;
            int blkRowBase = (row >> 3) * BLOCK_COLS;
            for (int col = 0; col < GRID_COLS; col++) {
                int idx = base + col;
                int y = curGrid[idx];
                int pxMax = curGridMax[idx];
                hist256[y]++;
                histChroma256[pxMax]++;
                int blkIdx = blkRowBase + (col >> 3);
                blockTotalCells[blkIdx]++;
                if (pxMax >= BLOCK_BRIGHT_THRESHOLD) {
                    blockBrightSum[blkIdx] += pxMax;
                }
                curLuma16[LUT_LUMA_Q16[y]] += 1f;
                if (y <= 32) darkCount++;
                if (hasPrevGrid) {
                    int d = y - prevGrid[idx];
                    diffSum += (d < 0 ? -d : d);
                }
                sampleCount++;
            }
        }

        boolean hadPrev = hasPrevGrid;
        if (sampleCount > 0) {
            float invN = 1f / sampleCount;
            for (int i = 0; i < 16; i++) {
                curLuma16[i] *= invN;
            }
            out.darkFraction = (double) darkCount / sampleCount;
            out.duplicateFrame = hadPrev && (diffSum == 0L);
            out.sceneDiffPct = hadPrev ? (diffSum * 100.0) / (sampleCount * 255.0) : 0.0;

            if (hadPrev && !out.duplicateFrame) {
                double l1 = 0.0;
                for (int i = 0; i < 16; i++) {
                    float d = curLuma16[i] - prevLuma16[i];
                    l1 += (d < 0f ? -d : d);
                }
                double histDist = Math.min(1.0, 0.5 * l1);
                out.lumaHistDist = histDist;
                out.shotCutDetected = (out.sceneDiffPct >= 5.5 && histDist >= 0.16)
                        || out.sceneDiffPct >= 14.0
                        || histDist >= 0.34;
            } else {
                out.lumaHistDist = 0.0;
                out.shotCutDetected = false;
            }
            System.arraycopy(curLuma16, 0, prevLuma16, 0, 16);

            int t10 = Math.max(1, (int) (sampleCount * 0.10));
            int t90 = Math.max(1, (int) (sampleCount * 0.90));
            int t95 = Math.max(1, (int) (sampleCount * 0.95));
            int t99 = Math.max(1, (int) (sampleCount * 0.99));
            int t995 = Math.max(1, (int) (sampleCount * 0.995));
            int accum = 0;
            double linSum = 0.0;
            int p10 = -1, p90 = -1, p95 = -1, p99 = -1, p995 = -1;
            for (int i = 0; i < 256; i++) {
                int c = hist256[i];
                if (c == 0) continue;
                double linPct = isHdr ? LUT_LINEAR_HDR_PCT[i] : LUT_LINEAR_SDR_PCT[i];
                linSum += c * linPct;
                accum += c;
                if (p10 < 0 && accum >= t10) p10 = i;
                if (p90 < 0 && accum >= t90) p90 = i;
                if (p95 < 0 && accum >= t95) p95 = i;
                if (p99 < 0 && accum >= t99) p99 = i;
                if (p995 < 0 && accum >= t995) p995 = i;
            }
            if (p10 < 0) p10 = 0;
            if (p90 < 0) p90 = p10;
            if (p95 < 0) p95 = p90;
            if (p99 < 0) p99 = p95;
            if (p995 < 0) p995 = p99;

            out.linearAplPct = linSum / sampleCount;
            out.p10LumaPct = (p10 * 100.0) / 255.0;
            out.p90LumaPct = (p90 * 100.0) / 255.0;
            out.p95LumaPct = (p95 * 100.0) / 255.0;
            out.p99LumaPct = (p99 * 100.0) / 255.0;
            out.p995LumaPct = (p995 * 100.0) / 255.0;

            int cAccum = 0;
            int cp95 = -1, cp995 = -1;
            for (int i = 0; i < 256; i++) {
                int cc = histChroma256[i];
                if (cc == 0) continue;
                cAccum += cc;
                if (cp95 < 0 && cAccum >= t95) cp95 = i;
                if (cp995 < 0 && cAccum >= t995) {
                    cp995 = i;
                    break;
                }
            }
            if (cp95 < 0) cp95 = p95;
            if (cp995 < 0) cp995 = Math.max(cp95, p995);
            out.p95ChromaPct = (cp95 * 100.0) / 255.0;
            out.p995ChromaPct = (cp995 * 100.0) / 255.0;

            double hiPeakPct = Math.max(out.p99LumaPct, Math.max(out.p995LumaPct, out.p995ChromaPct));
            double dynSpan = Math.max(0.0, Math.min(1.0, (hiPeakPct - out.p10LumaPct) / 100.0));
            out.bimodalScore = dynSpan * out.darkFraction;

            // 16x9 spatial block concentration (Ricco dispersed stars vs Piper focused spotlight)
            double maxBlockEnergyFill = 0.0;
            for (int b = 0; b < BLOCK_COUNT; b++) {
                int total = blockTotalCells[b];
                if (total >= 16) {
                    double energyFill = blockBrightSum[b] / (total * 255.0);
                    if (energyFill > maxBlockEnergyFill) {
                        maxBlockEnergyFill = energyFill;
                    }
                }
            }
            double concT = Math.max(0.0, Math.min(1.0, (maxBlockEnergyFill - 0.36) / (0.72 - 0.36)));
            out.spatialConcentration = concT * concT * (3.0 - 2.0 * concT);
        } else {
            out.reset();
            return false;
        }

        System.arraycopy(curGrid, 0, prevGrid, 0, GRID_SIZE);
        hasPrevGrid = true;
        out.letterboxTopRows = topCrop;
        out.letterboxBottomRows = bottomCrop;

        int hardWake = wakeThreshold + 16;
        if (!runFftbScan) {
            out.maxRgb = ensureSubtitleBandMaxRgb(buf, subRows, gridMaxRgb, invLut);
            out.pixelsAboveThreshold = out.maxRgb > blackThreshold ? (pixelLimit + 1) : 0;
            out.fastVetoTriggered = out.maxRgb > hardWake;
            return true;
        }

        if (gridMaxRgb > hardWake) {
            out.maxRgb = ensureSubtitleBandMaxRgb(buf, subRows, gridMaxRgb, invLut);
            out.pixelsAboveThreshold = pixelLimit + 1;
            out.fastVetoTriggered = true;
            return true;
        }

        int maxRgb = gridMaxRgb;
        int above = 0;
        int softWakeCount = 0;
        boolean veto = false;
        final int phase = (fftbScanParity++) & 3;
        final int xParity = phase & 1;
        final int yParity = (phase >> 1) & 1;
        final int scaledLimit = Math.max(0, pixelLimit / 4);
        final int scaledSoftLimit = Math.max(3, MAX_SOFT_WAKE_NOISE_PIXELS / 4);
        for (int y = topSkipPx + yParity; y < FRAME_H; y += 2) {
            int rowBase = y * FRAME_W;
            for (int x = xParity; x < FRAME_W; x += 2) {
                int i = (rowBase + x) << 2;
                int r = buf[i] & 0xFF;
                int g = buf[i + 1] & 0xFF;
                int b = buf[i + 2] & 0xFF;
                if (invLut != null) {
                    r = invLut[r];
                    g = invLut[invGOff + g];
                    b = invLut[invBOff + b];
                }
                int px = r > g ? (r > b ? r : b) : (g > b ? g : b);
                if (px > maxRgb) maxRgb = px;
                if (px > hardWake) {
                    veto = true;
                    above = scaledLimit + 1;
                    break;
                }
                if (px > wakeThreshold) {
                    softWakeCount++;
                    if (softWakeCount > scaledSoftLimit) {
                        veto = true;
                        above = scaledLimit + 1;
                        break;
                    }
                }
                if (px > blackThreshold) {
                    above++;
                    if (above > scaledLimit) {
                        break;
                    }
                }
            }
            if (veto || above > scaledLimit) {
                break;
            }
        }
        out.maxRgb = ensureSubtitleBandMaxRgb(buf, subRows, maxRgb, invLut);
        out.pixelsAboveThreshold = (above <= scaledLimit) ? (above * 4) : (pixelLimit + 1);
        out.fastVetoTriggered = veto || (out.maxRgb > hardWake);
        return true;
    }

    private static int ensureSubtitleBandMaxRgb(byte[] buf, int subRows, int currentMax, int[] invLut) {
        if (subRows <= 0 || currentMax > 180) return currentMax;
        final int invGOff = (invLut != null && invLut.length >= 768) ? 256 : 0;
        final int invBOff = (invLut != null && invLut.length >= 768) ? 512 : 0;
        int startY = Math.max(0, FRAME_H - subRows * 15);
        int maxBelow136 = currentMax;
        int firstBrightPeak = 0;
        int brightGlyphCount = 0;
        for (int y = startY; y < FRAME_H; y += 4) {
            int rowBase = y * FRAME_W;
            for (int x = 160; x < FRAME_W - 160; x += 4) {
                int off = (rowBase + x) << 2;
                int r = buf[off] & 0xFF;
                int g = buf[off + 1] & 0xFF;
                int b = buf[off + 2] & 0xFF;
                if (invLut != null) {
                    r = invLut[r];
                    g = invLut[invGOff + g];
                    b = invLut[invBOff + b];
                }
                int px = r > g ? (r > b ? r : b) : (g > b ? g : b);
                if (px > 135) {
                    brightGlyphCount++;
                    if (px > firstBrightPeak) {
                        firstBrightPeak = px;
                    }
                    if (brightGlyphCount >= 3 && firstBrightPeak > 180) {
                        return firstBrightPeak;
                    }
                } else if (px > maxBelow136) {
                    maxBelow136 = px;
                }
            }
        }
        return (brightGlyphCount >= 3) ? Math.max(maxBelow136, firstBrightPeak) : maxBelow136;
    }

    @Override
    public synchronized void close() {
        closeQuietly();
    }

    public synchronized void closeQuietly() {
        Object inst = vssInstance;
        Method disc = mDisconnectEx;
        int pt = resolvedVssPoint;
        vssInstance = null;
        mSetTrigger = null;
        mGetFrameBuffer = null;
        mDisconnectEx = null;
        opened = false;
        if (inst != null && disc != null) {
            try { disc.invoke(inst, pt); } catch (Throwable ignored) {}
        }
    }

    private static int resolveVssCapturePointConstant(Class<?> vssClass, int requestedPoint) {
        String fieldName = null;
        if (requestedPoint == ConfigStore.CAPTURE_POINT_MON_OUT) {
            fieldName = "MTVSS_MON_OUT";
        } else if (requestedPoint == ConfigStore.CAPTURE_POINT_MAIN_MIB) {
            fieldName = "MTVSS_MAIN_MIB";
        } else if (requestedPoint == ConfigStore.CAPTURE_POINT_MAIN) {
            fieldName = "MTVSS_MAIN";
        }
        if (fieldName != null && vssClass != null) {
            try {
                return vssClass.getField(fieldName).getInt(null);
            } catch (Throwable ignored) {}
        }
        return requestedPoint;
    }

    private static int mapVssPointToHalSlot(int vssPoint) {
        switch (vssPoint) {
            case 0:
            case 1:
                return 9;
            case 4:
            case 5:
                return 7;
            default:
                return 8;
        }
    }

    private static void clearOwnVssHalSlot(ClassLoader cl, int vssPoint) {
        int halSlot = mapVssPointToHalSlot(vssPoint);
        if (halSlot < 0 || halSlot > 10) return;
        try {
            Class<?> smCls = Class.forName("android.os.ServiceManager");
            Method getSvc = smCls.getMethod("getService", String.class);
            Object binder = getSvc.invoke(null, "vendor.mediatek.tv.mtkvsscapture.IMtkVssCapture/default");
            if (binder == null) return;
            Class<?> stubCls = Class.forName("vendor.mediatek.tv.mtkvsscapture.IMtkVssCapture$Stub", true, cl);
            Class<?> iBinderCls = Class.forName("android.os.IBinder");
            Object svc = stubCls.getMethod("asInterface", iBinderCls).invoke(null, binder);
            if (svc == null) return;
            Method mStop = svc.getClass().getMethod("stopCapture", int.class);
            Method mUnreg = svc.getClass().getMethod("unregisterCallback", int.class);
            Method mClear = svc.getClass().getMethod("clear", int.class);
            try { mStop.invoke(svc, halSlot); } catch (Throwable ignored) {}
            try { mUnreg.invoke(svc, halSlot); } catch (Throwable ignored) {}
            try { mClear.invoke(svc, halSlot); } catch (Throwable ignored) {}
            Log.i(TAG, "Cleared stale IMtkVssCapture HAL slot " + halSlot + " (vssPt=" + vssPoint + ")");
        } catch (Throwable t) {
            Log.w(TAG, "Stale HAL slot cleanup skipped: " + t.getMessage());
        }
    }

    private static void invokeIntChecked(Object target, String name, Class<?>[] types, Object[] args)
            throws Exception {
        Method m = target.getClass().getMethod(name, types);
        Object res = m.invoke(target, args);
        int code = (res instanceof Number) ? ((Number) res).intValue() : -1;
        if (code != 0) {
            throw new IOException(name + " returned error code " + code);
        }
    }

    private static synchronized ClassLoader getOrCreateClassLoader(Context ctx, File nativeDir)
            throws IOException {
        if (sVssClassLoader != null) return sVssClassLoader;
        String foundJar = null;
        for (String p : CANDIDATE_JARS) {
            File f = new File(p);
            if (f.isFile() && f.canRead()) {
                foundJar = p;
                break;
            }
        }
        if (foundJar == null) {
            throw new IOException("com.mediatek.VSSCapture.jar not found in /vendor/framework");
        }
        sLoadedJarPath = foundJar;
        try {
            Class<?> pclCls = Class.forName("dalvik.system.PathClassLoader");
            Constructor<?> ctor = pclCls.getConstructor(String.class, String.class, ClassLoader.class);
            sVssClassLoader = (ClassLoader) ctor.newInstance(
                    foundJar, nativeDir.getAbsolutePath(), ctx.getClassLoader());
        } catch (Throwable t) {
            throw new IOException("Cannot create PathClassLoader: " + describeThrowable(t), t);
        }
        return sVssClassLoader;
    }

    private static synchronized void clearCachedClassLoader() {
        sVssClassLoader = null;
    }

    private static String probeSwallowedDlopenError(Class<?> vssClass) {
        if (vssClass == null) return null;
        try {
            Method m = Runtime.class.getDeclaredMethod("loadLibrary0", Class.class, String.class);
            m.setAccessible(true);
            m.invoke(Runtime.getRuntime(), vssClass, "vsscapture");
            return null;
        } catch (Throwable probeErr) {
            Throwable root = unwrapRootCause(probeErr);
            if (root instanceof UnsatisfiedLinkError) {
                return describeThrowable(root);
            }
            return null;
        }
    }

    private static File stageNativeLibs(Context ctx) throws IOException {
        boolean is64 = Process.is64Bit();
        String libSub = is64 ? "lib64" : "lib";
        String buildId = Build.FINGERPRINT + ":" + Build.TIME;
        String dirName = STAGE_DIR_PREFIX + Integer.toHexString(buildId.hashCode())
                + (is64 ? "-64" : "-32");
        File cacheRoot = ctx.getCodeCacheDir();
        File dir = new File(cacheRoot, dirName);
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IOException("Cannot create codeCache dir: " + dir);
        }
        File[] siblings = cacheRoot.listFiles();
        if (siblings != null) {
            for (File sib : siblings) {
                if (sib.isDirectory() && sib.getName().startsWith("vss-native-")
                        && !sib.getName().equals(dirName)) {
                    File[] oldFiles = sib.listFiles();
                    if (oldFiles != null) {
                        for (File of : oldFiles) {
                            of.setWritable(true);
                            of.delete();
                        }
                    }
                    sib.delete();
                }
            }
        }

        List<String> searchRoots = buildNativeSearchRoots(libSub);
        boolean foundPrimary = false;
        byte[] copyBuf = new byte[65536];
        for (String libName : NATIVE_LIB_NAMES) {
            File src = resolveVendorOrVndkLib(searchRoots, libName);
            if (src == null) continue;
            if ("libvsscapture.so".equals(libName)) foundPrimary = true;
            File dst = new File(dir, libName);
            if (dst.isFile() && dst.length() == src.length()) continue;

            byte[] elfBytes = readFileBytes(src, copyBuf);
            sanitizeElfUnusedVndkDeps(elfBytes);

            File tmp = new File(dir, libName + ".tmp");
            if (tmp.exists()) {
                tmp.setWritable(true);
                tmp.delete();
            }
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(elfBytes);
            }
            tmp.setReadOnly();
            if (dst.exists()) {
                dst.setWritable(true);
                dst.delete();
            }
            if (!tmp.renameTo(dst)) throw new IOException("Failed to stage " + libName);
        }
        if (!foundPrimary) {
            throw new IOException("libvsscapture.so missing or unreadable");
        }
        return dir;
    }

    private static List<String> buildNativeSearchRoots(String libSub) {
        List<String> roots = new ArrayList<>(10);
        roots.add("/vendor/" + libSub);
        roots.add("/vendor/" + libSub + "/vndk-sp");
        roots.add("/vendor/" + libSub + "/vndk");
        roots.add("/apex/com.android.vndk.v" + Build.VERSION.SDK_INT + "/" + libSub);
        File apexDir = new File("/apex");
        File[] apexEntries = apexDir.listFiles();
        if (apexEntries != null) {
            List<String> vndkApexNames = new ArrayList<>();
            for (File f : apexEntries) {
                String name = f.getName();
                if (f.isDirectory() && name.startsWith("com.android.vndk.v") && !name.contains("@")) {
                    vndkApexNames.add(name);
                }
            }
            Collections.sort(vndkApexNames, Collections.reverseOrder());
            for (String vndkName : vndkApexNames) {
                String candidate = "/apex/" + vndkName + "/" + libSub;
                if (!roots.contains(candidate)) {
                    roots.add(candidate);
                }
            }
        }
        roots.add("/system_ext/" + libSub);
        roots.add("/system/" + libSub);
        return roots;
    }

    private static File resolveVendorOrVndkLib(List<String> searchRoots, String libName) {
        for (int i = 0; i < searchRoots.size(); i++) {
            File cand = new File(searchRoots.get(i), libName);
            if (cand.isFile() && cand.canRead()) {
                return cand;
            }
        }
        return null;
    }

    private static byte[] readFileBytes(File src, byte[] scratchBuf) throws IOException {
        long len = src.length();
        int initCap = (len > 0L && len <= 16_777_216L) ? (int) len : 65536;
        ByteArrayOutputStream bos = new ByteArrayOutputStream(initCap);
        try (FileInputStream fis = new FileInputStream(src)) {
            int n;
            while ((n = fis.read(scratchBuf)) != -1) {
                bos.write(scratchBuf, 0, n);
            }
        }
        return bos.toByteArray();
    }

    static int sanitizeElfUnusedVndkDeps(byte[] elf) {
        if (elf == null || elf.length < 64) return 0;
        if (elf[0] != 0x7F || elf[1] != 'E' || elf[2] != 'L' || elf[3] != 'F') return 0;
        int eiClass = elf[4] & 0xFF;
        int eiData = elf[5] & 0xFF;
        if ((eiClass != 1 && eiClass != 2) || eiData != 1) return 0;

        boolean is64 = (eiClass == 2);
        long phoff = is64 ? readLe64(elf, 32) : readLe32U(elf, 28);
        int phentsize = readLe16(elf, is64 ? 54 : 42);
        int phnum = readLe16(elf, is64 ? 56 : 44);
        int minPhSize = is64 ? 56 : 32;
        if (phoff <= 0 || phentsize < minPhSize || phnum <= 0 || phnum > 128) return 0;
        if (phoff + (long) phentsize * phnum > elf.length) return 0;

        long[] loadOff = new long[phnum];
        long[] loadVaddr = new long[phnum];
        long[] loadFilesz = new long[phnum];
        int loadCount = 0;
        long dynOff = -1L;
        long dynSize = 0L;

        for (int i = 0; i < phnum; i++) {
            int base = (int) (phoff + (long) i * phentsize);
            int pType = readLe32(elf, base);
            long pOffset = is64 ? readLe64(elf, base + 8) : readLe32U(elf, base + 4);
            long pVaddr = is64 ? readLe64(elf, base + 16) : readLe32U(elf, base + 8);
            long pFilesz = is64 ? readLe64(elf, base + 32) : readLe32U(elf, base + 16);
            if (pType == 1 && pFilesz > 0 && pOffset >= 0 && pOffset + pFilesz <= elf.length) {
                loadOff[loadCount] = pOffset;
                loadVaddr[loadCount] = pVaddr;
                loadFilesz[loadCount] = pFilesz;
                loadCount++;
            } else if (pType == 2 && pFilesz > 0 && pOffset >= 0 && pOffset + pFilesz <= elf.length) {
                dynOff = pOffset;
                dynSize = pFilesz;
            }
        }
        if (dynOff < 0 || loadCount == 0) return 0;

        int dynEntSize = is64 ? 16 : 8;
        long strtabVaddr = -1L;
        long strtabSize = -1L;
        for (long p = dynOff; p + dynEntSize <= dynOff + dynSize; p += dynEntSize) {
            int off = (int) p;
            long dTag = is64 ? readLe64(elf, off) : readLe32(elf, off);
            long dVal = is64 ? readLe64(elf, off + 8) : readLe32U(elf, off + 4);
            if (dTag == 0L) break;
            if (dTag == 5L) strtabVaddr = dVal;
            if (dTag == 10L) strtabSize = dVal;
        }
        if (strtabVaddr < 0 || strtabSize <= 0) return 0;

        long strtabFileOff = -1L;
        for (int i = 0; i < loadCount; i++) {
            if (strtabVaddr >= loadVaddr[i] && strtabVaddr < loadVaddr[i] + loadFilesz[i]) {
                strtabFileOff = loadOff[i] + (strtabVaddr - loadVaddr[i]);
                break;
            }
        }
        if (strtabFileOff < 0 || strtabFileOff + strtabSize > elf.length) return 0;
        int strBase = (int) strtabFileOff;
        int strLimit = (int) (strtabFileOff + strtabSize);

        long libcStrVal = -1L;
        for (long p = dynOff; p + dynEntSize <= dynOff + dynSize; p += dynEntSize) {
            int off = (int) p;
            long dTag = is64 ? readLe64(elf, off) : readLe32(elf, off);
            long dVal = is64 ? readLe64(elf, off + 8) : readLe32U(elf, off + 4);
            if (dTag == 0L) break;
            if (dTag == 1L && dVal >= 0 && strBase + dVal < strLimit) {
                String needed = readNullTermAscii(elf, (int) (strBase + dVal), strLimit);
                if ("libc.so".equals(needed)) {
                    libcStrVal = dVal;
                    break;
                }
            }
        }
        if (libcStrVal < 0) return 0;

        int patched = 0;
        for (long p = dynOff; p + dynEntSize <= dynOff + dynSize; p += dynEntSize) {
            int off = (int) p;
            long dTag = is64 ? readLe64(elf, off) : readLe32(elf, off);
            long dVal = is64 ? readLe64(elf, off + 8) : readLe32U(elf, off + 4);
            if (dTag == 0L) break;
            if (dTag == 1L && dVal >= 0 && strBase + dVal < strLimit) {
                String needed = readNullTermAscii(elf, (int) (strBase + dVal), strLimit);
                if (isUnusedVndkBridgeDep(needed)) {
                    if (is64) {
                        writeLe64(elf, off + 8, libcStrVal);
                    } else {
                        writeLe32(elf, off + 4, (int) libcStrVal);
                    }
                    patched++;
                }
            }
        }
        return patched;
    }

    static List<String> extractElfDtNeededForTest(byte[] elf) {
        List<String> out = new ArrayList<>();
        if (elf == null || elf.length < 64) return out;
        if (elf[0] != 0x7F || elf[1] != 'E' || elf[2] != 'L' || elf[3] != 'F') return out;
        boolean is64 = (elf[4] & 0xFF) == 2;
        long phoff = is64 ? readLe64(elf, 32) : readLe32U(elf, 28);
        int phentsize = readLe16(elf, is64 ? 54 : 42);
        int phnum = readLe16(elf, is64 ? 56 : 44);
        long[] loadOff = new long[phnum];
        long[] loadVaddr = new long[phnum];
        long[] loadFilesz = new long[phnum];
        int loadCount = 0;
        long dynOff = -1L;
        long dynSize = 0L;
        for (int i = 0; i < phnum; i++) {
            int base = (int) (phoff + (long) i * phentsize);
            int pType = readLe32(elf, base);
            long pOffset = is64 ? readLe64(elf, base + 8) : readLe32U(elf, base + 4);
            long pVaddr = is64 ? readLe64(elf, base + 16) : readLe32U(elf, base + 8);
            long pFilesz = is64 ? readLe64(elf, base + 32) : readLe32U(elf, base + 16);
            if (pType == 1 && pFilesz > 0) {
                loadOff[loadCount] = pOffset;
                loadVaddr[loadCount] = pVaddr;
                loadFilesz[loadCount] = pFilesz;
                loadCount++;
            } else if (pType == 2 && pFilesz > 0) {
                dynOff = pOffset;
                dynSize = pFilesz;
            }
        }
        if (dynOff < 0 || loadCount == 0) return out;
        int dynEntSize = is64 ? 16 : 8;
        long strtabVaddr = -1L;
        long strtabSize = -1L;
        for (long p = dynOff; p + dynEntSize <= dynOff + dynSize; p += dynEntSize) {
            int off = (int) p;
            long dTag = is64 ? readLe64(elf, off) : readLe32(elf, off);
            long dVal = is64 ? readLe64(elf, off + 8) : readLe32U(elf, off + 4);
            if (dTag == 0L) break;
            if (dTag == 5L) strtabVaddr = dVal;
            if (dTag == 10L) strtabSize = dVal;
        }
        long strtabFileOff = -1L;
        for (int i = 0; i < loadCount; i++) {
            if (strtabVaddr >= loadVaddr[i] && strtabVaddr < loadVaddr[i] + loadFilesz[i]) {
                strtabFileOff = loadOff[i] + (strtabVaddr - loadVaddr[i]);
                break;
            }
        }
        if (strtabFileOff < 0) return out;
        int strBase = (int) strtabFileOff;
        int strLimit = (int) Math.min(elf.length, strtabFileOff + strtabSize);
        for (long p = dynOff; p + dynEntSize <= dynOff + dynSize; p += dynEntSize) {
            int off = (int) p;
            long dTag = is64 ? readLe64(elf, off) : readLe32(elf, off);
            long dVal = is64 ? readLe64(elf, off + 8) : readLe32U(elf, off + 4);
            if (dTag == 0L) break;
            if (dTag == 1L && dVal >= 0 && strBase + dVal < strLimit) {
                out.add(readNullTermAscii(elf, (int) (strBase + dVal), strLimit));
            }
        }
        return out;
    }

    private static boolean isUnusedVndkBridgeDep(String soname) {
        return "libutils.so".equals(soname)
                || "libhidlbase.so".equals(soname)
                || "libvndksupport.so".equals(soname)
                || "libdl_android.so".equals(soname);
    }

    private static String readNullTermAscii(byte[] b, int start, int limit) {
        int end = start;
        while (end < limit && b[end] != 0) end++;
        return new String(b, start, end - start, StandardCharsets.US_ASCII);
    }

    private static int readLe16(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    private static int readLe32(byte[] b, int off) {
        return (b[off] & 0xFF)
                | ((b[off + 1] & 0xFF) << 8)
                | ((b[off + 2] & 0xFF) << 16)
                | ((b[off + 3] & 0xFF) << 24);
    }

    private static long readLe32U(byte[] b, int off) {
        return readLe32(b, off) & 0xFFFFFFFFL;
    }

    private static long readLe64(byte[] b, int off) {
        return readLe32U(b, off) | (readLe32U(b, off + 4) << 32);
    }

    private static void writeLe32(byte[] b, int off, int val) {
        b[off] = (byte) (val & 0xFF);
        b[off + 1] = (byte) ((val >>> 8) & 0xFF);
        b[off + 2] = (byte) ((val >>> 16) & 0xFF);
        b[off + 3] = (byte) ((val >>> 24) & 0xFF);
    }

    private static void writeLe64(byte[] b, int off, long val) {
        writeLe32(b, off, (int) val);
        writeLe32(b, off + 4, (int) (val >>> 32));
    }

    private static Throwable unwrapRootCause(Throwable t) {
        Throwable root = t;
        while (root.getCause() != null && root.getCause() != root) root = root.getCause();
        return root;
    }

    private static String describeThrowable(Throwable t) {
        Throwable root = unwrapRootCause(t);
        String msg = root.getMessage();
        return root.getClass().getSimpleName() + (msg != null ? (": " + msg) : "");
    }
}