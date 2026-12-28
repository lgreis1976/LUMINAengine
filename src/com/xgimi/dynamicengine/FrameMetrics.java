package com.xgimi.dynamicengine;

/**
 * Essential per-frame pre-LUT luminance, chroma, shot-cut, and full-frame FFTB metrics
 * computed from MediaTek VSSCapture with zero dead fields.
 */
public final class FrameMetrics {
    public boolean valid;
    public boolean pixelExact;
    public boolean preLutCapture = true;
    public String backendName = "none";

    // Active scene optical statistics (0..100%)
    public double linearAplPct;
    public double p10LumaPct;
    public double p90LumaPct;
    public double p95LumaPct;
    public double p99LumaPct;
    public double p995LumaPct;
    public double p95ChromaPct;
    public double p995ChromaPct;
    public double darkFraction;
    public double bimodalScore;
    public double spatialConcentration;

    // Lightweight shot-boundary & duplicate-frame signals
    public boolean duplicateFrame;
    public double sceneDiffPct;
    public double lumaHistDist;
    public boolean shotCutDetected;

    // Unmasked full-frame FFTB blackout metrics
    public int maxRgb;
    public int pixelsAboveThreshold;
    public boolean fastVetoTriggered;

    // Detected letterbox bars (rows in 72-row grid)
    public int letterboxTopRows;
    public int letterboxBottomRows;

    // Timing telemetry
    public long timestampMs;
    public float captureMs;
    public float analyzeMs;

    public void reset() {
        valid = false;
        pixelExact = false;
        preLutCapture = true;
        backendName = "none";
        linearAplPct = 0.0;
        p10LumaPct = 0.0;
        p90LumaPct = 0.0;
        p95LumaPct = 0.0;
        p99LumaPct = 0.0;
        p995LumaPct = 0.0;
        p95ChromaPct = 0.0;
        p995ChromaPct = 0.0;
        darkFraction = 0.0;
        bimodalScore = 0.0;
        spatialConcentration = 0.0;
        duplicateFrame = false;
        sceneDiffPct = 0.0;
        lumaHistDist = 0.0;
        shotCutDetected = false;
        maxRgb = 0;
        pixelsAboveThreshold = 0;
        fastVetoTriggered = false;
        letterboxTopRows = 0;
        letterboxBottomRows = 0;
        timestampMs = 0L;
        captureMs = 0f;
        analyzeMs = 0f;
    }
}
