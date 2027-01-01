package com.xgimi.dynamicengine;

import java.util.Arrays;

/**
 * Pure analytical 256-point 12-bit (0..4095) hardware Dynamic Gamma LUT solver
 * incorporating colorimeter-measured Native Contrast (epsilon = 1 / CR_native)
 * and factory H0063 laser diode electro-optical polynomials (tempcoeff.json + current.ini/current01.ini).
 */
public final class DynamicLutSolver {

    public static final int LUT_SIZE = 256;
    public static final int MAX_LUT_VAL = 4095;
    public static final double SDR_PANEL_GAMMA = 2.2;
    public static final double HDR_SHADOW_GAMMA = 2.40;
    public static final double HDR_MID_GAMMA = 2.20;
    public static final int REF_NATIVE_CONTRAST = 6000;
    public static final double OPTICAL_DRIFT_TOLERANCE = 0.12;
    public static final double SIMULTANEOUS_CONTRAST_TOE = 0.20;

    // Factory H0063 current.ini (3-seg) / current01.ini (5-seg G_100=132, G_1000=483)
    private static final double H0063_R_0 = 225.0, H0063_R_100 = 275.0, H0063_R_1000 = 1020.0;
    private static final double H0063_G_0 = 90.0,  H0063_G_100 = 152.0, H0063_G_1000 = 585.0;
    private static final double H0063_G5_100 = 132.0, H0063_G5_1000 = 483.0;
    private static final double H0063_B_0 = 130.0, H0063_B_100 = 190.0, H0063_B_1000 = 725.0;

    // Factory H0063 tempcoeff.json cubic cg(u) polynomials at Tref=40C: c0*u^3 + c1*u^2 + c2*u + c3
    private static final double CG_R0 = -0.1994262979, CG_R1 = -0.4085438589, CG_R2 = 1.9339518253, CG_R3 = -0.3260212290;
    private static final double CG_G0 =  0.0354461228, CG_G1 = -0.3517255707, CG_G2 = 1.4570716720, CG_G3 = -0.1409298056;
    private static final double CG_B0 = -0.0116788383, CG_B1 =  0.0022841051, CG_B2 = 1.1321930469, CG_B3 = -0.1226838502;

    private static final double SHADOW_WIDTH = 0.06;
    private static final double SHADOW_END_NORM = Math.exp(-1.0 / SHADOW_WIDTH);

    private static final char[] IDENTITY_LUT = buildIdentityLutInternal();

    private DynamicLutSolver() {}

    public static final class Result {
        public final char[] lut;
        public final double opticalLevel;
        public final double linearGain;
        public final double codeScale;
        public final double effectiveKnee;
        public final boolean isIdentity;

        public Result(char[] lut, double opticalLevel, double linearGain,
                      double codeScale, double effectiveKnee, boolean isIdentity) {
            this.lut = lut;
            this.opticalLevel = opticalLevel;
            this.linearGain = linearGain;
            this.codeScale = codeScale;
            this.effectiveKnee = effectiveKnee;
            this.isIdentity = isIdentity;
        }
    }

    public static char[] buildIdentityLut() {
        return Arrays.copyOf(IDENTITY_LUT, LUT_SIZE);
    }

    static char[] sharedIdentityLut() {
        return IDENTITY_LUT;
    }

    private static char[] buildIdentityLutInternal() {
        char[] out = new char[LUT_SIZE];
        for (int i = 0; i < LUT_SIZE; i++) {
            out[i] = (char) Math.round((MAX_LUT_VAL * i) / 255.0);
        }
        out[0] = 0;
        out[255] = MAX_LUT_VAL;
        return out;
    }

    private static double evalCgPoly(double u, double c0, double c1, double c2, double c3) {
        double uc = clamp(u, 0.05, 1.0);
        return clamp(((c0 * uc + c1) * uc + c2) * uc + c3, 0.01, 1.05);
    }

    private static double h0063ChannelOpticalNorm(int laser, double c0, double c100, double c1000,
                                                  double p0, double p1, double p2, double p3) {
        double lv = clamp(laser, 0.0, 1000.0);
        double cur = (lv >= 100.0)
                ? (c100 + ((lv - 100.0) / 900.0) * (c1000 - c100))
                : (c0 + (lv / 100.0) * (c100 - c0));
        return evalCgPoly(cur / c1000, p0, p1, p2, p3);
    }

    public static double laserToOptical(int laser, int ceilingLaser, int curveMode) {
        return laserToOptical(laser, ceilingLaser, curveMode, 0);
    }

    public static double laserToOptical(int laser, int ceilingLaser, int curveMode, int lensDispMode) {
        int safeCeiling = Math.max(XgimiHardwareBridge.FINE_MIN_LASER, ceilingLaser);
        double c = clamp((double) laser / (double) safeCeiling, 0.001, 1.0);
        if (curveMode == ConfigStore.LASER_CURVE_LINEAR) {
            return c;
        }
        if (curveMode == ConfigStore.LASER_CURVE_DEEP_DIODE) {
            double knee = 0.18;
            double alpha = 0.38;
            if (c >= knee) return c;
            double roll = 1.0 - alpha * (1.0 - c / knee);
            return clamp(c * roll, 0.0015, 1.0);
        }
        if (laser >= 100) {
            return c;
        }
        double g100 = (lensDispMode == 2) ? H0063_G5_100 : H0063_G_100;
        double g1000 = (lensDispMode == 2) ? H0063_G5_1000 : H0063_G_1000;
        double rRatio = h0063ChannelOpticalNorm(laser, H0063_R_0, H0063_R_100, H0063_R_1000, CG_R0, CG_R1, CG_R2, CG_R3)
                / h0063ChannelOpticalNorm(100, H0063_R_0, H0063_R_100, H0063_R_1000, CG_R0, CG_R1, CG_R2, CG_R3);
        double gRatio = h0063ChannelOpticalNorm(laser, H0063_G_0, g100, g1000, CG_G0, CG_G1, CG_G2, CG_G3)
                / h0063ChannelOpticalNorm(100, H0063_G_0, g100, g1000, CG_G0, CG_G1, CG_G2, CG_G3);
        double bRatio = h0063ChannelOpticalNorm(laser, H0063_B_0, H0063_B_100, H0063_B_1000, CG_B0, CG_B1, CG_B2, CG_B3)
                / h0063ChannelOpticalNorm(100, H0063_B_0, H0063_B_100, H0063_B_1000, CG_B0, CG_B1, CG_B2, CG_B3);
        double lumDroop = 0.2126 * rRatio + 0.7152 * gRatio + 0.0722 * bRatio;
        double optAt100 = clamp(100.0 / (double) safeCeiling, 0.0015, 1.0);
        double t = clamp((double) laser / 100.0, 0.0, 1.0);
        double shaped = optAt100 * (t * (0.65 + 0.35 * lumDroop));
        return clamp(shaped, 0.0015, 1.0);
    }

    public static int opticalToLaser(double targetOptical, int ceilingLaser, int floorLaser, int curveMode) {
        return opticalToLaser(targetOptical, ceilingLaser, floorLaser, curveMode, 0);
    }

    public static int opticalToLaser(double targetOptical, int ceilingLaser, int floorLaser, int curveMode, int lensDispMode) {
        int safeCeiling = Math.max(XgimiHardwareBridge.FINE_MIN_LASER, ceilingLaser);
        int safeFloor = Math.max(XgimiHardwareBridge.FINE_MIN_LASER, Math.min(safeCeiling, floorLaser));
        if (curveMode == ConfigStore.LASER_CURVE_LINEAR) {
            int l = (int) Math.round(clamp(targetOptical, 0.0, 1.0) * safeCeiling);
            return Math.max(safeFloor, Math.min(safeCeiling, l));
        }
        double tgt = clamp(targetOptical, laserToOptical(safeFloor, safeCeiling, curveMode, lensDispMode), 1.0);
        int lo = safeFloor;
        int hi = safeCeiling;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (laserToOptical(mid, safeCeiling, curveMode, lensDispMode) < tgt) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        if (lo > safeFloor) {
            double dHi = Math.abs(laserToOptical(lo, safeCeiling, curveMode, lensDispMode) - tgt);
            double dLo = Math.abs(laserToOptical(lo - 1, safeCeiling, curveMode, lensDispMode) - tgt);
            if (dLo < dHi) return lo - 1;
        }
        return lo;
    }

    public static double hdrEffectiveGamma(double normX) {
        return HDR_SHADOW_GAMMA - (HDR_SHADOW_GAMMA - HDR_MID_GAMMA) * smoothstep(0.08, 0.50, normX);
    }

    public static double shadowStrengthFactor(int shadowExpansion) {
        switch (shadowExpansion) {
            case ConfigStore.SHADOW_LOW: return 0.09;
            case ConfigStore.SHADOW_MED: return 0.18;
            case ConfigStore.SHADOW_HIGH: return 0.28;
            default: return 0.0;
        }
    }

    public static Result solve(
            double opticalLevelL,
            boolean compEnabled,
            double maxLinearGain,
            double kneeNorm,
            int shadowExpand,
            boolean isHdr
    ) {
        return solve(opticalLevelL, compEnabled, maxLinearGain, kneeNorm, shadowExpand,
                isHdr, REF_NATIVE_CONTRAST, SIMULTANEOUS_CONTRAST_TOE, 0.25, 2.0);
    }

    public static Result solve(
            double opticalLevelL,
            boolean compEnabled,
            double maxLinearGain,
            double kneeNorm,
            int shadowExpand,
            boolean isHdr,
            int nativeContrastRatio
    ) {
        return solve(opticalLevelL, compEnabled, maxLinearGain, kneeNorm, shadowExpand,
                isHdr, nativeContrastRatio, SIMULTANEOUS_CONTRAST_TOE, 0.25, 2.0);
    }

    public static Result solve(
            double opticalLevelL,
            boolean compEnabled,
            double maxLinearGain,
            double kneeNorm,
            int shadowExpand,
            boolean isHdr,
            int nativeContrastRatio,
            double simContrastToe
    ) {
        return solve(opticalLevelL, compEnabled, maxLinearGain, kneeNorm, shadowExpand,
                isHdr, nativeContrastRatio, simContrastToe, 0.25, 2.0);
    }

    public static Result solve(
            double opticalLevelL,
            boolean compEnabled,
            double maxLinearGain,
            double kneeNorm,
            int shadowExpand,
            boolean isHdr,
            int nativeContrastRatio,
            double simContrastToe,
            double bimodalScore,
            double p10LumaPct
    ) {
        return solve(opticalLevelL, compEnabled, maxLinearGain, kneeNorm, shadowExpand,
                isHdr, nativeContrastRatio, simContrastToe, bimodalScore, p10LumaPct, -1.0, 0.0);
    }

    public static Result solve(
            double opticalLevelL,
            boolean compEnabled,
            double maxLinearGain,
            double kneeNorm,
            int shadowExpand,
            boolean isHdr,
            int nativeContrastRatio,
            double simContrastToe,
            double bimodalScore,
            double p10LumaPct,
            double adaptedTrolands,
            double intraScatterNits
    ) {
        double safeL = clamp(opticalLevelL, 0.0015, 1.0);
        double safeMaxGain = clamp(maxLinearGain, 1.0, 8.0);
        double knee = clamp(kneeNorm, 0.60, 0.94);
        double baseToe = clamp(simContrastToe, 0.0, 0.30);

        // Micro-contrast boost: 0.88x em cenas difusas ate 1.15x em cenas de alta separacao tonal
        double dispFactor = 0.88 + 0.27 * smoothstep(0.08, 0.45, clamp(bimodalScore, 0.0, 1.0));
        double noiseFactor = (!isHdr && p10LumaPct < 1.5)
                ? (0.85 + 0.15 * clamp(p10LumaPct / 1.5, 0.0, 1.0))
                : 1.0;
        double safeToe = clamp(baseToe * dispFactor * noiseFactor, 0.0, 0.38);

        if (!compEnabled) {
            return new Result(buildIdentityLut(), safeL, 1.0, 1.0, 1.0, true);
        }

        double nominalCr = clamp(nativeContrastRatio, 1000.0, 20000.0);
        double safeCr = Math.max(900.0, nominalCr * (1.0 - OPTICAL_DRIFT_TOLERANCE));
        double eps = 1.0 / safeCr;
        double toeGamma = isHdr ? HDR_SHADOW_GAMMA : SDR_PANEL_GAMMA;
        double xFloor = Math.pow(eps, 1.0 / toeGamma);
        double maxVeilEnd = isHdr ? (26.0 / 255.0) : (19.0 / 255.0);
        double veilGuardEnd = clamp(2.10 * xFloor, 6.0 / 255.0, maxVeilEnd);
        double contrastScale = clamp(Math.sqrt(safeCr / (double) REF_NATIVE_CONTRAST), 0.65, 1.25);

        // De Vries-Rose shadow sensitivity scale in mesopic/dark Trolands, bounded strictly by xFloor
        double dvrScale = (adaptedTrolands >= 0.0)
                ? (0.85 + 0.30 * (1.0 - smoothstep(1.5, 35.0, adaptedTrolands)))
                : 1.0;

        double linearGain = Math.min(safeMaxGain, 1.0 / safeL);
        double shadowCoeff = shadowStrengthFactor(shadowExpand) * contrastScale * dvrScale
                * clamp((1.0 - safeL) * 1.8, 0.0, 1.0);
        if (linearGain < 1.001 && shadowCoeff < 1e-4) {
            return new Result(buildIdentityLut(), safeL, 1.0, 1.0, 1.0, true);
        }

        double sEnd = Math.pow(linearGain, 1.0 / (isHdr ? HDR_MID_GAMMA : SDR_PANEL_GAMMA));
        if (sEnd < 1.001 && shadowCoeff < 1e-4) {
            return new Result(buildIdentityLut(), safeL, 1.0, 1.0, 1.0, true);
        }

        char[] lut = new char[LUT_SIZE];
        lut[0] = 0;

        double spanIn = Math.max(1e-4, sEnd - knee);
        double spanOut = 1.0 - knee;
        double m = spanIn / spanOut;
        boolean hasToe = (safeToe > 1e-4 && safeL < 0.85);
        double lFactor = hasToe ? clamp((0.85 - safeL) / 0.70, 0.0, 1.0) : 0.0;
        double dimStrength;
        if (!hasToe) {
            dimStrength = 0.0;
        } else if (adaptedTrolands >= 0.0) {
            // Bartleson-Breneman contrast compensation scaled by retinal Trolands & intra-frame ANSI scatter
            double trolandDrop = 1.0 - smoothstep(4.0, 95.0, adaptedTrolands);
            double scatterBoost = clamp(Math.max(0.0, intraScatterNits) / 0.08, 0.0, 0.25);
            dimStrength = lFactor * clamp(0.35 + 0.65 * trolandDrop + scatterBoost, 0.0, 1.15);
        } else {
            dimStrength = lFactor;
        }

        for (int i = 1; i < LUT_SIZE - 1; i++) {
            double x = i / 255.0;

            double xShaped = x;
            if (shadowCoeff > 1e-5) {
                double rawBump = x * Math.exp(-x / SHADOW_WIDTH) - x * SHADOW_END_NORM;
                if (rawBump > 0.0) {
                    double toeEnd = Math.max(isHdr ? 0.025 : 0.012, xFloor * 0.95);
                    double toeGuard = smoothstep(xFloor * 0.45, toeEnd, x);
                    xShaped = Math.min(1.0, x + shadowCoeff * toeGuard * rawBump);
                }
            }

            double effGamma = isHdr ? hdrEffectiveGamma(x) : SDR_PANEL_GAMMA;
            double sX = isHdr ? Math.pow(linearGain, 1.0 / effGamma) : sEnd;

            double noiseRamp = smoothstep(0.0, veilGuardEnd, x);
            double effectiveS = 1.0 + (sX - 1.0) * (0.24 + 0.76 * noiseRamp);

            double u0 = effectiveS * xShaped;
            double yLin0 = Math.pow(u0, effGamma);
            double pedEnv = smoothstep(xFloor, 3.0 * xFloor, x) * (1.0 - smoothstep(0.55, 0.90, x));
            double pedestal = pedEnv * (1.0 - safeL) * eps;
            double u = Math.pow(Math.max(0.0, yLin0 - pedestal), 1.0 / effGamma);

            if (hasToe && x < 0.32) {
                // Separate Dark-Toe Pull (~6%..32% IRE, peaking near 11%) from Shadow Expansion peak (2%..8% IRE)
                double nearBlackRelease = smoothstep(Math.max(0.055, xFloor * 1.4), Math.max(0.110, xFloor * 3.0), x);
                double toeMask = nearBlackRelease * (1.0 - smoothstep(0.08, 0.32, x));
                u *= (1.0 - safeToe * dimStrength * toeMask);
            }

            double y;
            if (sEnd <= 1.0005 || u <= knee) {
                y = clamp(u, 0.0, 1.0);
            } else {
                double t = clamp((u - knee) / spanIn, 0.0, 1.0);
                y = knee + spanOut * ((m * t) / (1.0 + (m - 1.0) * t));
            }

            int q = (int) Math.round(clamp(y, 0.0, 1.0) * MAX_LUT_VAL);
            if (q < lut[i - 1]) q = lut[i - 1];
            if (q > MAX_LUT_VAL) q = MAX_LUT_VAL;
            lut[i] = (char) q;
        }

        lut[LUT_SIZE - 1] = MAX_LUT_VAL;
        return new Result(lut, safeL, linearGain, sEnd, knee, false);
    }

    public static char[] blendWithIdentity(char[] activeLut, double scale) {
        if (activeLut == null || activeLut.length != LUT_SIZE) return buildIdentityLut();
        double w = clamp(scale, 0.0, 1.0);
        if (w >= 0.999) return Arrays.copyOf(activeLut, LUT_SIZE);
        if (w <= 0.001) return buildIdentityLut();

        char[] out = new char[LUT_SIZE];
        out[0] = 0;
        for (int i = 1; i < LUT_SIZE - 1; i++) {
            double v = IDENTITY_LUT[i] + w * (activeLut[i] - IDENTITY_LUT[i]);
            int q = (int) Math.round(v);
            if (q < out[i - 1]) q = out[i - 1];
            if (q > MAX_LUT_VAL) q = MAX_LUT_VAL;
            out[i] = (char) q;
        }
        out[LUT_SIZE - 1] = MAX_LUT_VAL;
        return out;
    }

    public static void buildInverseLut256(char[] forwardLut, int[] outInv256) {
        if (outInv256 == null || outInv256.length < LUT_SIZE) return;
        buildInverseChannel(forwardLut, outInv256, 0);
    }

    public static void buildInverseLutRgb768(char[] rLut, char[] gLut, char[] bLut, int[] outInv768) {
        if (outInv768 == null || outInv768.length < LUT_SIZE * 3) return;
        buildInverseChannel(rLut, outInv768, 0);
        if (gLut == rLut) {
            System.arraycopy(outInv768, 0, outInv768, LUT_SIZE, LUT_SIZE);
        } else {
            buildInverseChannel(gLut, outInv768, LUT_SIZE);
        }
        if (bLut == rLut) {
            System.arraycopy(outInv768, 0, outInv768, LUT_SIZE * 2, LUT_SIZE);
        } else if (bLut == gLut) {
            System.arraycopy(outInv768, LUT_SIZE, outInv768, LUT_SIZE * 2, LUT_SIZE);
        } else {
            buildInverseChannel(bLut, outInv768, LUT_SIZE * 2);
        }
    }

    private static void buildInverseChannel(char[] forwardLut, int[] out, int offset) {
        if (forwardLut == null || forwardLut.length != LUT_SIZE) {
            for (int v = 0; v < LUT_SIZE; v++) out[offset + v] = v;
            return;
        }
        int idx = 0;
        for (int v = 0; v < LUT_SIZE; v++) {
            int target12 = (v * MAX_LUT_VAL + 127) / 255;
            while (idx < LUT_SIZE - 1 && forwardLut[idx + 1] < target12) {
                idx++;
            }
            if (idx < LUT_SIZE - 1) {
                int d0 = Math.abs(target12 - forwardLut[idx]);
                int d1 = Math.abs(forwardLut[idx + 1] - target12);
                out[offset + v] = (d1 < d0) ? (idx + 1) : idx;
            } else {
                out[offset + v] = LUT_SIZE - 1;
            }
        }
        out[offset] = 0;
        out[offset + LUT_SIZE - 1] = LUT_SIZE - 1;
    }

    public static double lowLaserTrimBlend(int targetLaser) {
        if (targetLaser <= 0 || targetLaser >= 250) return 0.0;
        if (targetLaser <= 60) return 1.0;
        if (targetLaser <= 135) {
            return 1.0 - 0.25 * smoothstep(60.0, 135.0, targetLaser);
        }
        return 0.75 * (1.0 - smoothstep(135.0, 250.0, targetLaser));
    }

    public static int computeRgbTrimHash(int trimRPct, int trimGPct, int trimBPct, int targetLaser) {
        if (trimRPct == 0 && trimGPct == 0 && trimBPct == 0) return 0;
        int blendQ = (int) Math.round(lowLaserTrimBlend(targetLaser) * 100.0);
        if (blendQ <= 0) return 0;
        return (1 << 31)
                | (((trimRPct + 24) & 0x3F) << 22)
                | (((trimGPct + 24) & 0x3F) << 16)
                | (((trimBPct + 24) & 0x3F) << 10)
                | (blendQ & 0x3FF);
    }

    public static boolean applyRgbTrim(
            char[] src,
            int trimRPct,
            int trimGPct,
            int trimBPct,
            int targetLaser,
            char[] outR,
            char[] outG,
            char[] outB
    ) {
        if (trimRPct == 0 && trimGPct == 0 && trimBPct == 0) return false;
        double blend = lowLaserTrimBlend(targetLaser);
        if (blend < 0.005) return false;

        double gR = Math.max(0.5, 1.0 + (trimRPct / 100.0) * blend);
        double gG = Math.max(0.5, 1.0 + (trimGPct / 100.0) * blend);
        double gB = Math.max(0.5, 1.0 + (trimBPct / 100.0) * blend);
        double maxG = Math.max(1.0, Math.max(gR, Math.max(gG, gB)));

        double sR = gR / maxG;
        double sG = gG / maxG;
        double sB = gB / maxG;
        if (Math.abs(sR - 1.0) < 0.0005 && Math.abs(sG - 1.0) < 0.0005 && Math.abs(sB - 1.0) < 0.0005) {
            return false;
        }

        outR[0] = 0;
        outG[0] = 0;
        outB[0] = 0;
        for (int i = 1; i < LUT_SIZE; i++) {
            int base = src[i];
            int qr = (int) Math.round(base * sR);
            int qg = (int) Math.round(base * sG);
            int qb = (int) Math.round(base * sB);
            if (qr < outR[i - 1]) qr = outR[i - 1];
            if (qg < outG[i - 1]) qg = outG[i - 1];
            if (qb < outB[i - 1]) qb = outB[i - 1];
            outR[i] = (char) Math.min(MAX_LUT_VAL, qr);
            outG[i] = (char) Math.min(MAX_LUT_VAL, qg);
            outB[i] = (char) Math.min(MAX_LUT_VAL, qb);
        }
        return true;
    }

    private static double smoothstep(double e0, double e1, double x) {
        double t = clamp((x - e0) / (e1 - e0), 0.0, 1.0);
        return t * t * (3.0 - 2.0 * t);
    }

    private static double clamp(double v, double lo, double hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}