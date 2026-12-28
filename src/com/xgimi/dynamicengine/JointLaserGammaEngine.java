package com.xgimi.dynamicengine;

/**
 * Physical optical solver & perceptual temporal controller coupling fine RAM-only laser
 * dimming (3..1000) with 256-point 12-bit hardware Dynamic Gamma compensation.
 * v2.0: Stanley & Davies Trolands, Naka-Rushton adaptation & subtitle readability floor,
 * Ricco pinpoint-aware dynamic knee (0.90 -> 0.78), Bartleson-Breneman & De Vries-Rose LUT.
 */
public final class JointLaserGammaEngine {

    private static final double HYSTERESIS_PRE_LUT = 0.018;
    private static final double HYSTERESIS_DYN_IRIS = 0.028;
    private static final double HYSTERESIS_FALLBACK = 0.032;
    private static final double MIN_OPTICAL_HYSTERESIS = 0.0045;
    private static final double CUT_MIN_STEP_REL = 0.22;

    // Ricco-aware Dynamic Knee: 0.90 default (clean mid/highlight punch) -> 0.78 on high-gain pinpoint peaks
    private static final double KNEE_MAX = 0.90;
    private static final double KNEE_MIN = 0.78;
    private static final double KNEE_GAIN_START = 1.85;
    private static final double KNEE_GAIN_MAX = 5.6;
    private static final double KNEE_SPEC_RATIO_MIN = 1.4;
    private static final double KNEE_SPEC_RATIO_MAX = 3.5;
    private static final double TAU_KNEE_DOWN_MS = 380.0;
    private static final double TAU_KNEE_UP_MS = 1400.0;

    private static final double SCOTOPIC_TARGET_NITS = 0.00070;
    private static final double REF_BLACK_FLOOR_NITS = 170.0 / 6000.0;
    public static final double SUBTITLE_ON_BLACK_TARGET_NITS = 14.3;
    private static final double SUBTITLE_NR_HALF_SAT_TD = 45.0;
    private static final double SUBTITLE_NR_GAIN_NITS = 12.2;
    private static final double MAX_SUBTITLE_FLOOR_OPTICAL = 0.16;
    public static final double OPTICAL_DRIFT_TOLERANCE = DynamicLutSolver.OPTICAL_DRIFT_TOLERANCE;

    private static final double TAU_ADAPT_UP_MS = 2500.0;
    private static final double TAU_ADAPT_DOWN_MS = 7500.0;

    private static final double TAU_UP_STEADY_MS = 560.0;
    private static final double TAU_DOWN_STEADY_MS = 1550.0;
    private static final double TAU_DOWN_DYN_IRIS_MS = 1650.0;
    private static final double TAU_UP_CUT_MS = 150.0;
    private static final double TAU_DOWN_CUT_MS = 250.0;
    private static final long CUT_ACTIVE_WINDOW_MS = 600L;

    private static final double TAU_PEAK_UP_MS = 320.0;
    private static final double TAU_PEAK_DOWN_MS = 850.0;
    private static final double TAU_BIMODAL_MS = 700.0;
    private static final int CEILING_HOLD_REQUIRED_FRAMES = 8;

    private static final double STATIC_DIFF_THRESHOLD_PCT = 0.03;
    private static final long STATIC_HOLD_DELAY_MS = 1800L;

    public static final class StepResult {
        public int targetLaser;
        public int effectiveFloorLaser;
        public double effectiveMaxGain;
        public double targetOpticalRatio;
        public double appliedOpticalRatio;
        public double sceneDemandY;
        public double intraSceneScatterNits;
        public boolean fastCutActive;
        public boolean staticUiHold;
        public DynamicLutSolver.Result lutResult;
    }

    private static final int NATIVE_SUB_ENTER_FRAMES = 8;
    private int subtitleEnterFrames = 0;
    private double smoothedL = -1.0;
    private double latchedTargetL = -1.0;
    private double smoothedKnee = KNEE_MAX;
    private double smoothedBimodal = -1.0;
    private double smoothedDarkFrac = -1.0;
    private double smoothedConcentration = -1.0;
    private double adaptedNits = -1.0;
    private double smoothedP95 = -1.0;
    private double smoothedP99 = -1.0;
    private double smoothedP995 = -1.0;
    private int ceilingHoldFrames = 0;
    private boolean latchedSubtitleOnlyBlack = false;
    private int subtitleExitFrames = 0;

    private long lastTickMs = 0L;
    private long staticSinceMs = 0L;
    private double staticAnchorL = -1.0;

    private boolean pendingCut = false;
    private int pendingCutDir = 0;
    private long cutModeUntilMs = 0L;
    private int lastEngineMode = -1;
    private int lastIrisMode = -1;
    private int lastCfgFingerprint = 0;

    public void reset() {
        smoothedL = -1.0;
        subtitleEnterFrames = 0;
        latchedTargetL = -1.0;
        smoothedKnee = KNEE_MAX;
        smoothedBimodal = -1.0;
        smoothedDarkFrac = -1.0;
        smoothedConcentration = -1.0;
        adaptedNits = -1.0;
        smoothedP95 = -1.0;
        smoothedP99 = -1.0;
        smoothedP995 = -1.0;
        ceilingHoldFrames = 0;
        latchedSubtitleOnlyBlack = false;
        subtitleExitFrames = 0;
        lastTickMs = 0L;
        staticSinceMs = 0L;
        staticAnchorL = -1.0;
        pendingCut = false;
        pendingCutDir = 0;
        cutModeUntilMs = 0L;
        lastEngineMode = -1;
        lastIrisMode = -1;
        lastCfgFingerprint = 0;
    }

    public static double computeScreenAreaDeg2(int screenInches, double viewingDistanceM) {
        double safeIn = clamp(screenInches, 40.0, 250.0);
        double safeDist = clamp(viewingDistanceM, 1.0, 10.0);
        double diagM = safeIn * 0.0254;
        double wM = diagM * (16.0 / Math.sqrt(337.0));
        double hM = diagM * (9.0 / Math.sqrt(337.0));
        double hFovDeg = Math.toDegrees(2.0 * Math.atan((wM * 0.5) / safeDist));
        double vFovDeg = Math.toDegrees(2.0 * Math.atan((hM * 0.5) / safeDist));
        return clamp(hFovDeg * vFovDeg, 50.0, 3500.0);
    }

    public static int computeAutoFloorLaser(int ceilingLaser, ConfigStore.Settings cfg) {
        return computeAutoFloorLaser(ceilingLaser, cfg, 0);
    }

    public static int computeAutoFloorLaser(int ceilingLaser, ConfigStore.Settings cfg, int lensDispMode) {
        int safeCeiling = Math.max(XgimiHardwareBridge.FINE_MIN_LASER,
                Math.min(XgimiHardwareBridge.FINE_MAX_LASER, ceilingLaser));
        double wEff = Math.max(40.0, cfg.measuredPeakNits) * (safeCeiling / 1000.0);
        double safeCr = clamp(cfg.nativeContrastRatio, 1000.0, 20000.0);
        double b0 = (wEff / safeCr) * (1.0 - 0.35 * OPTICAL_DRIFT_TOLERANCE);
        double minOpt = DynamicLutSolver.laserToOptical(
                XgimiHardwareBridge.FINE_MIN_LASER, safeCeiling, cfg.laserCurveMode, lensDispMode);
        double floorOpt = clamp(SCOTOPIC_TARGET_NITS / Math.max(1e-5, b0), minOpt, 0.15);
        if (cfg.irisMode == ConfigStore.IRIS_DYNAMIC) {
            floorOpt = Math.max(floorOpt, 0.045);
        }
        return DynamicLutSolver.opticalToLaser(
                floorOpt, safeCeiling, XgimiHardwareBridge.FINE_MIN_LASER, cfg.laserCurveMode, lensDispMode);
    }

    public static double computeAutoMaxGain(ConfigStore.Settings cfg) {
        if (cfg.irisMode == ConfigStore.IRIS_DYNAMIC) {
            return 4.5;
        }
        double safeCr = clamp(cfg.nativeContrastRatio * (1.0 - OPTICAL_DRIFT_TOLERANCE), 900.0, 20000.0);
        return clamp(4.8 + 2.48 * Math.log(safeCr / 2000.0), 4.2, 7.2);
    }

    public static int effectiveFloorLaserFor(int ceilingLaser, ConfigStore.Settings cfg) {
        return effectiveFloorLaserFor(ceilingLaser, cfg, 0);
    }

    public static int effectiveFloorLaserFor(int ceilingLaser, ConfigStore.Settings cfg, int lensDispMode) {
        int safeCeiling = Math.max(XgimiHardwareBridge.FINE_MIN_LASER,
                Math.min(XgimiHardwareBridge.FINE_MAX_LASER, ceilingLaser));
        int raw = ConfigStore.isAutoMode(cfg.engineMode)
                ? computeAutoFloorLaser(safeCeiling, cfg, lensDispMode)
                : cfg.dimmingFloor;
        return Math.max(XgimiHardwareBridge.FINE_MIN_LASER, Math.min(safeCeiling, raw));
    }

    public static double effectiveMaxGainFor(ConfigStore.Settings cfg) {
        return ConfigStore.isAutoMode(cfg.engineMode)
                ? computeAutoMaxGain(cfg)
                : ConfigStore.manualMaxGainForMode(cfg.engineMode);
    }

    public static double computeIntraFrameScatterCoeff(int nativeCr, int ansiCr) {
        double safeCr = clamp(nativeCr * (1.0 - OPTICAL_DRIFT_TOLERANCE), 900.0, 20000.0);
        double safeAnsi = clamp(ansiCr * (1.0 - 0.5 * OPTICAL_DRIFT_TOLERANCE),
                135.0, Math.min(1500.0, safeCr - 50.0));
        return Math.max(0.00015, 2.0 * ((1.0 / safeAnsi) - (1.0 / safeCr)));
    }

    public static double nakaRushtonResponse(double trolands, double semiSatTrolands) {
        double safeT = Math.max(0.0, trolands);
        double safeSigma = Math.max(1.0, semiSatTrolands);
        double tn = Math.pow(safeT, 0.75);
        double sn = Math.pow(safeSigma, 0.75);
        return tn / (tn + sn);
    }

    public static double computeSubtitleTargetNits(double adaptedTrolands) {
        double nrAdapt = nakaRushtonResponse(adaptedTrolands, SUBTITLE_NR_HALF_SAT_TD);
        return SUBTITLE_ON_BLACK_TARGET_NITS + SUBTITLE_NR_GAIN_NITS * nrAdapt;
    }

    private static double computeTargetDynamicKnee(double yP95, double yP995, double opticalL, double maxGain) {
        double safeL = clamp(opticalL, 0.0015, 1.0);
        double currentGain = Math.min(maxGain, 1.0 / safeL);
        double gainWeight = clamp((currentGain - KNEE_GAIN_START) / (KNEE_GAIN_MAX - KNEE_GAIN_START), 0.0, 1.0);
        if (gainWeight <= 1e-4) {
            return KNEE_MAX;
        }
        double specRatio = yP995 / Math.max(yP95, 1e-4);
        double specWeight = smoothstep(KNEE_SPEC_RATIO_MIN, KNEE_SPEC_RATIO_MAX, specRatio);
        return KNEE_MAX - (KNEE_MAX - KNEE_MIN) * (specWeight * gainWeight);
    }

    private static int configFingerprint(ConfigStore.Settings cfg) {
        int h = cfg.engineMode;
        h = 31 * h + cfg.irisMode;
        h = 31 * h + cfg.measuredPeakNits;
        h = 31 * h + cfg.nativeContrastRatio;
        h = 31 * h + cfg.ansiContrastRatio;
        h = 31 * h + cfg.simContrastToePct;
        h = 31 * h + cfg.shadowExpansion;
        h = 31 * h + cfg.laserCurveMode;
        h = 31 * h + cfg.screenInches;
        h = 31 * h + cfg.viewingDistanceCm;
        h = 31 * h + cfg.dimmingFloor;
        return h;
    }

    public StepResult step(
            FrameMetrics m,
            long nowMs,
            boolean isHdr,
            int ceilingLaser,
            ConfigStore.Settings cfg
    ) {
        return step(m, nowMs, isHdr, ceilingLaser, cfg, 0);
    }

    public StepResult step(
            FrameMetrics m,
            long nowMs,
            boolean isHdr,
            int ceilingLaser,
            ConfigStore.Settings cfg,
            int lensDispMode
    ) {
        int safeCeiling = Math.max(XgimiHardwareBridge.FINE_MIN_LASER,
                Math.min(XgimiHardwareBridge.FINE_MAX_LASER, ceilingLaser));
        boolean autoMode = ConfigStore.isAutoMode(cfg.engineMode);
        boolean autoPlus = (cfg.engineMode == ConfigStore.MODE_AUTO_PLUS);
        boolean dynIris = (cfg.irisMode == ConfigStore.IRIS_DYNAMIC);
        int fp = configFingerprint(cfg);
        boolean profileSwitched = (lastEngineMode != -1 && (cfg.engineMode != lastEngineMode
                || cfg.irisMode != lastIrisMode || fp != lastCfgFingerprint));
        lastEngineMode = cfg.engineMode;
        lastIrisMode = cfg.irisMode;
        lastCfgFingerprint = fp;

        int safeFloor = effectiveFloorLaserFor(safeCeiling, cfg, lensDispMode);
        double floorRatio = DynamicLutSolver.laserToOptical(safeFloor, safeCeiling, cfg.laserCurveMode, lensDispMode);
        double baseMaxGain = effectiveMaxGainFor(cfg);

        if (m == null || !m.valid) {
            if (smoothedL < 0.0) {
                smoothedL = 1.0;
            } else if (smoothedL < 0.999) {
                double dtMs = (lastTickMs > 0L && nowMs > lastTickMs)
                        ? Math.min(250.0, (double) (nowMs - lastTickMs)) : 33.0;
                double alpha = 1.0 - Math.exp(-dtMs / TAU_UP_STEADY_MS);
                smoothedL = clamp(smoothedL + alpha * (1.0 - smoothedL), floorRatio, 1.0);
                if (smoothedL > 0.995) smoothedL = 1.0;
            }
            smoothedKnee = KNEE_MAX;
            smoothedBimodal = -1.0;
            smoothedDarkFrac = -1.0;
            smoothedConcentration = -1.0;
            adaptedNits = -1.0;
            smoothedP95 = -1.0;
            smoothedP99 = -1.0;
            smoothedP995 = -1.0;
            ceilingHoldFrames = 0;
            latchedSubtitleOnlyBlack = false;
            subtitleExitFrames = 0;
            latchedTargetL = 1.0;
            pendingCut = false;
            pendingCutDir = 0;
            staticSinceMs = 0L;
            staticAnchorL = -1.0;
            lastTickMs = nowMs;
            return buildResult(1.0, smoothedL, 1.0, 0.0, -1.0, false, false, false,
                    KNEE_MAX, 0.0, 0.0, baseMaxGain, safeCeiling, safeFloor, isHdr, cfg, lensDispMode);
        }

        double wEff = Math.max(40.0, cfg.measuredPeakNits) * (safeCeiling / 1000.0);
        double safeContrast = clamp(cfg.nativeContrastRatio * (1.0 - OPTICAL_DRIFT_TOLERANCE), 900.0, 20000.0);
        double b0 = (wEff * (1.0 - 0.5 * OPTICAL_DRIFT_TOLERANCE)) / safeContrast;

        double yApl = clamp01(m.linearAplPct / 100.0);
        double yP90 = pctToLinear(m.p90LumaPct, isHdr);
        double yP95Luma = pctToLinear(m.p95LumaPct, isHdr);
        double yP95Chroma = pctToLinear(m.p95ChromaPct, isHdr);
        double rawP95 = Math.max(yP95Luma, yP95Chroma);

        double dtMs = (lastTickMs > 0L && nowMs > lastTickMs)
                ? Math.min(250.0, (double) (nowMs - lastTickMs))
                : 33.0;

        double rawP99 = Math.max(rawP95, pctToLinear(m.p99LumaPct, isHdr));
        double rawP995 = Math.max(rawP99, Math.max(
                pctToLinear(m.p995LumaPct, isHdr),
                pctToLinear(m.p995ChromaPct, isHdr)));
        if (smoothedP95 < 0.0 || smoothedP99 < 0.0 || profileSwitched) {
            smoothedP95 = rawP95;
            smoothedP99 = rawP99;
            smoothedP995 = rawP995;
        } else {
            double peakUpTau = m.shotCutDetected ? TAU_PEAK_UP_MS * 0.65 : TAU_PEAK_UP_MS;
            double a95 = 1.0 - Math.exp(-dtMs / (rawP95 > smoothedP95 ? peakUpTau : TAU_PEAK_DOWN_MS));
            double a99 = 1.0 - Math.exp(-dtMs / (rawP99 > smoothedP99 ? peakUpTau : TAU_PEAK_DOWN_MS));
            double a995 = 1.0 - Math.exp(-dtMs / (rawP995 > smoothedP995 ? peakUpTau : TAU_PEAK_DOWN_MS));
            smoothedP95 += a95 * (rawP95 - smoothedP95);
            smoothedP99 += a99 * (rawP99 - smoothedP99);
            smoothedP995 += a995 * (rawP995 - smoothedP995);
        }
        double yP95 = smoothedP95;
        double yP99 = Math.max(yP95, smoothedP99);
        double yP995 = Math.max(yP99, smoothedP995);

        double rawBimodal = clamp01(m.bimodalScore);
        double rawDarkFrac = clamp01(m.darkFraction);
        double rawConc = clamp01(m.spatialConcentration);
        if (smoothedBimodal < 0.0 || smoothedDarkFrac < 0.0 || profileSwitched) {
            smoothedBimodal = rawBimodal;
            smoothedDarkFrac = rawDarkFrac;
            smoothedConcentration = rawConc;
        } else {
            double bAlpha = 1.0 - Math.exp(-dtMs / TAU_BIMODAL_MS);
            smoothedBimodal += bAlpha * (rawBimodal - smoothedBimodal);
            smoothedDarkFrac += bAlpha * (rawDarkFrac - smoothedDarkFrac);
            smoothedConcentration += bAlpha * (rawConc - smoothedConcentration);
        }

        // Retinal adaptation (Stanley & Davies) — H-K boost intentionally disabled
        double areaDeg2 = computeScreenAreaDeg2(cfg.screenInches, cfg.viewingDistanceCm / 100.0);
        double frameNits = Math.max(0.001, wEff * (0.85 * yApl + 0.15 * yP90));
        if (adaptedNits < 0.0 || profileSwitched) {
            adaptedNits = frameNits;
        } else {
            double tauA = (frameNits > adaptedNits) ? TAU_ADAPT_UP_MS : TAU_ADAPT_DOWN_MS;
            double alphaA = 1.0 - Math.exp(-dtMs / tauA);
            double logCurA = Math.log(Math.max(0.001, adaptedNits));
            double logNewA = Math.log(frameNits);
            adaptedNits = Math.max(0.001, Math.exp(logCurA + alphaA * (logNewA - logCurA)));
        }
        double tAdapt = toTrolands(adaptedNits, areaDeg2);
        double tScene = toTrolands(frameNits, areaDeg2);
        // Use current scene Trolands for LUT Bartleson-Breneman / De Vries-Rose so shadows never creep post-cut
        double tLut = tScene;
        double darkFactor = 1.0 - smoothstep(10.0, 120.0, tAdapt);
        double dropRatio = clamp(Math.log(Math.max(1.0, tAdapt / Math.max(0.1, tScene))), 0.0, 3.0);

        boolean nativeAutoMode = autoMode && !autoPlus;
        boolean enterSubOnly = (m.linearAplPct < 0.06)
                && (m.p995LumaPct >= 10.0 && m.p995LumaPct < 24.0)
                && (m.maxRgb > 135);
        if (nativeAutoMode) {
            // Stricter entry + debounce so dark ship/starfield scenes do not trigger it
            boolean strictCandidate = (m.linearAplPct < 0.03)
                    && (m.p995LumaPct >= 12.0 && m.p995LumaPct < 22.0)
                    && (m.maxRgb > 150);
            if (m.shotCutDetected || !strictCandidate) {
                subtitleEnterFrames = 0;
            } else if (!m.duplicateFrame && subtitleEnterFrames < 1000) {
                subtitleEnterFrames++;
            }
            enterSubOnly = strictCandidate && subtitleEnterFrames >= NATIVE_SUB_ENTER_FRAMES;
        }
        boolean exitSubOnlyNow = m.shotCutDetected
                || m.linearAplPct >= 0.40
                || m.p995LumaPct >= 28.0;
        boolean exitSubOnlySoft = (m.linearAplPct >= 0.12) || (m.p995LumaPct >= 22.0) || (m.maxRgb < 105);
        if (enterSubOnly) {
            latchedSubtitleOnlyBlack = true;
            subtitleExitFrames = 0;
        } else if (latchedSubtitleOnlyBlack) {
            if (exitSubOnlyNow) {
                latchedSubtitleOnlyBlack = false;
                subtitleExitFrames = 0;
            } else if (exitSubOnlySoft) {
                subtitleExitFrames++;
                if (subtitleExitFrames >= 2) {
                    latchedSubtitleOnlyBlack = false;
                    subtitleExitFrames = 0;
                }
            } else {
                subtitleExitFrames = 0;
            }
        }
        boolean subtitleOnlyBlack = latchedSubtitleOnlyBlack;

        double kScatter = computeIntraFrameScatterCoeff(cfg.nativeContrastRatio, cfg.ansiContrastRatio);
        double bScatterNits = kScatter * (yApl * wEff);

        double lRaw;
        double yDemand;
        if (autoMode) {
            double scatterWeight = autoPlus ? 0.22 : 0.30;
            double lAnsi = clamp((SCOTOPIC_TARGET_NITS + scatterWeight * bScatterNits) / b0, floorRatio, 1.0);

            double bodyMass = 0.35 * yApl + 0.65 * yP90;
            double lBody = autoPlus
                    ? Math.max(bodyMass / 0.45, yP95 / 0.65)
                    : Math.max(bodyMass / 0.38, yP95 / 0.56);

            double starfieldRelax = smoothstep(0.25, 0.60, smoothedBimodal)
                    * smoothstep(0.80, 0.90, smoothedDarkFrac)
                    * (1.0 - smoothstep(0.02, 0.07, yP95))
                    * (1.0 - 0.70 * clamp01(smoothedConcentration));
            double baseP99Scale = autoPlus ? 0.85 : (1.0 / 0.88);
            double baseSpecScale = autoPlus ? 0.76 : (1.0 / 0.90);
            double starFloorScale = autoPlus ? 0.35 : 0.42;
            double p99Scale = baseP99Scale - starfieldRelax * (baseP99Scale - starFloorScale);
            double specScale = baseSpecScale - starfieldRelax * (baseSpecScale - starFloorScale);
            double lNoClip = Math.max(lBody, Math.max(yP99 * p99Scale, yP995 * specScale));

            yDemand = clamp01(Math.max(bodyMass, yP995));
            lRaw = clamp(Math.max(floorRatio, Math.max(lAnsi, lNoClip)), floorRatio, 1.0);
        } else {
            double yMass = isHdr
                    ? (0.58 * yApl + 0.42 * yP90)
                    : (0.45 * yApl + 0.55 * yP90);
            double yFullScale;
            switch (cfg.engineMode) {
                case ConfigStore.MODE_SUBTLE:
                    yDemand = 0.55 * yMass + 0.30 * yP95 + 0.15 * yP995;
                    yFullScale = isHdr ? 0.28 : 0.30;
                    break;
                case ConfigStore.MODE_DEEP:
                    yDemand = 0.86 * yMass + 0.14 * yP95;
                    if (smoothedBimodal > 0.14 && yP995 > 0.40) {
                        yDemand += 0.025 * yP995;
                    }
                    yFullScale = isHdr ? 0.17 : 0.19;
                    break;
                default:
                    yDemand = 0.72 * yMass + 0.28 * yP95;
                    if (smoothedBimodal > 0.12 && yP995 > 0.35) {
                        yDemand += 0.05 * yP995;
                    }
                    yFullScale = isHdr ? 0.22 : 0.24;
                    break;
            }
            yDemand = clamp01(yDemand);
            double dimExp = clamp(0.58 + 0.07 * Math.log(b0 / REF_BLACK_FLOOR_NITS), 0.52, 0.66);
            double norm = clamp01(yDemand / yFullScale);
            lRaw = clamp(floorRatio + (1.0 - floorRatio) * Math.pow(norm, dimExp), floorRatio, 1.0);
        }

        if (subtitleOnlyBlack) {
            double glyphScale = clamp(m.maxRgb / 235.0, 0.55, 1.0);
            double subTargetNits = computeSubtitleTargetNits(tAdapt);
            double lSubtitleFloor = clamp(
                    (subTargetNits * glyphScale) / wEff,
                    floorRatio,
                    MAX_SUBTITLE_FLOOR_OPTICAL);
            lRaw = Math.max(lRaw, lSubtitleFloor);
        }

        double baseHyst = !m.preLutCapture
                ? HYSTERESIS_FALLBACK
                : (dynIris ? HYSTERESIS_DYN_IRIS : HYSTERESIS_PRE_LUT);
        double hystBand = baseHyst * (1.0 + 0.45 * darkFactor);

        if (profileSwitched) {
            staticSinceMs = 0L;
            staticAnchorL = -1.0;
            ceilingHoldFrames = 0;
            latchedTargetL = lRaw;
            cutModeUntilMs = nowMs + CUT_ACTIVE_WINDOW_MS;
        }

        boolean isStaticUi = false;
        boolean hasVisibleContentForHold = subtitleOnlyBlack
                || m.linearAplPct >= 0.05
                || m.p995LumaPct >= 3.0
                || m.maxRgb > 48;
        boolean convergedForHold = (smoothedL < 0.0)
                || (Math.abs(lRaw - smoothedL) / Math.max(0.01, smoothedL) <= hystBand)
                || (Math.abs(lRaw - smoothedL) <= 0.004);
        if (!profileSwitched && hasVisibleContentForHold && convergedForHold
                && !m.shotCutDetected && m.sceneDiffPct <= STATIC_DIFF_THRESHOLD_PCT) {
            if (staticSinceMs == 0L || Math.abs(lRaw - staticAnchorL) > 0.018) {
                staticSinceMs = nowMs;
                staticAnchorL = lRaw;
            }
            isStaticUi = (nowMs - staticSinceMs) >= STATIC_HOLD_DELAY_MS;
        } else {
            staticSinceMs = 0L;
            staticAnchorL = -1.0;
        }

        if (smoothedL < 0.0) {
            smoothedL = lRaw;
            latchedTargetL = lRaw;
            smoothedKnee = computeTargetDynamicKnee(yP95, yP995, smoothedL, baseMaxGain);
            lastTickMs = nowMs;
            return buildResult(lRaw, smoothedL, yDemand, bScatterNits, tLut, false,
                    subtitleOnlyBlack, isStaticUi, smoothedKnee, smoothedBimodal, m.p10LumaPct,
                    baseMaxGain, safeCeiling, safeFloor, isHdr, cfg, lensDispMode);
        }

        if (isStaticUi) {
            lastTickMs = nowMs;
            return buildResult(smoothedL, smoothedL, yDemand, bScatterNits, tLut, false,
                    subtitleOnlyBlack, true, smoothedKnee, smoothedBimodal, m.p10LumaPct,
                    baseMaxGain, safeCeiling, safeFloor, isHdr, cfg, lensDispMode);
        }

        lastTickMs = nowMs;

        double relDiff = (lRaw - smoothedL) / Math.max(0.01, smoothedL);
        int dir = relDiff > CUT_MIN_STEP_REL ? 1 : (relDiff < -CUT_MIN_STEP_REL ? -1 : 0);

        if (!m.duplicateFrame) {
            if (pendingCut) {
                boolean flashSustained = (dir > 0)
                        ? (rawP995 >= smoothedP995 * 0.85 || yApl >= 0.05)
                        : (rawP995 <= smoothedP995 * 1.15);
                if (dir == pendingCutDir && dir != 0 && flashSustained) {
                    cutModeUntilMs = nowMs + CUT_ACTIVE_WINDOW_MS;
                }
                pendingCut = false;
                pendingCutDir = 0;
            }
            if (m.shotCutDetected && dir != 0) {
                pendingCut = true;
                pendingCutDir = dir;
            }
        }

        boolean inCutWindow = (nowMs <= cutModeUntilMs);
        if (latchedTargetL < 0.0) {
            latchedTargetL = smoothedL;
        }
        double anchorAbsDiff = Math.abs(lRaw - latchedTargetL);
        if (lRaw >= 0.995) {
            if (ceilingHoldFrames < 20) ceilingHoldFrames++;
        } else {
            ceilingHoldFrames = 0;
        }
        double effectiveHyst = (subtitleOnlyBlack && lRaw < latchedTargetL)
                ? Math.max(hystBand, 0.06)
                : hystBand;
        double requiredOptDelta = Math.max(effectiveHyst * Math.max(0.01, latchedTargetL), MIN_OPTICAL_HYSTERESIS);
        if (inCutWindow
                || ceilingHoldFrames >= CEILING_HOLD_REQUIRED_FRAMES
                || lRaw <= floorRatio + 0.002
                || anchorAbsDiff >= requiredOptDelta) {
            latchedTargetL = lRaw;
        }
        double lEffectiveTarget = latchedTargetL;

        double tauDownSteady = clamp(
                (dynIris ? TAU_DOWN_DYN_IRIS_MS : TAU_DOWN_STEADY_MS)
                        * (1.0 + 0.25 * darkFactor)
                        * (1.0 - 0.12 * dropRatio),
                800.0, 2000.0);
        if (Math.abs(lEffectiveTarget - smoothedL) > 1e-4) {
            boolean goingUp = lEffectiveTarget > smoothedL;
            double tau = inCutWindow
                    ? (goingUp ? TAU_UP_CUT_MS : TAU_DOWN_CUT_MS)
                    : (goingUp ? TAU_UP_STEADY_MS : tauDownSteady);
            double alpha = 1.0 - Math.exp(-dtMs / tau);
            double logCur = Math.log(Math.max(0.0015, smoothedL));
            double logTgt = Math.log(Math.max(0.0015, lEffectiveTarget));
            smoothedL = clamp(Math.exp(logCur + alpha * (logTgt - logCur)), floorRatio, 1.0);
        }

        double targetKnee = computeTargetDynamicKnee(yP95, yP995, smoothedL, baseMaxGain);
        if (inCutWindow || profileSwitched) {
            smoothedKnee = targetKnee;
        } else {
            double kneeTau = (targetKnee < smoothedKnee) ? TAU_KNEE_DOWN_MS : TAU_KNEE_UP_MS;
            double kneeAlpha = 1.0 - Math.exp(-dtMs / kneeTau);
            smoothedKnee += kneeAlpha * (targetKnee - smoothedKnee);
        }

        return buildResult(lRaw, smoothedL, yDemand, bScatterNits, tLut, inCutWindow,
                subtitleOnlyBlack, false, smoothedKnee, smoothedBimodal, m.p10LumaPct,
                baseMaxGain, safeCeiling, safeFloor, isHdr, cfg, lensDispMode);
    }

    public static double hdrPctToDisplayLinear(double lumaPct) {
        double norm = clamp01(lumaPct / 100.0);
        if (norm <= 0.0) return 0.0;
        if (norm >= 1.0) return 1.0;
        return Math.pow(norm, DynamicLutSolver.hdrEffectiveGamma(norm));
    }

    private static double pctToLinear(double lumaPct, boolean isHdr) {
        double norm = clamp01(lumaPct / 100.0);
        if (!isHdr) {
            return Math.pow(norm, DynamicLutSolver.SDR_PANEL_GAMMA);
        }
        return hdrPctToDisplayLinear(lumaPct);
    }

    private StepResult buildResult(
            double targetL,
            double smoothedL,
            double yDemand,
            double bScatterNits,
            double adaptedTrolands,
            boolean fastCutActive,
            boolean subtitleOnlyBlack,
            boolean staticUiHold,
            double effectiveKneeNorm,
            double bimodalScore,
            double p10LumaPct,
            double baseMaxGain,
            int ceilingLaser,
            int floorLaser,
            boolean isHdr,
            ConfigStore.Settings cfg,
            int lensDispMode
    ) {
        int laser = DynamicLutSolver.opticalToLaser(smoothedL, ceilingLaser, floorLaser, cfg.laserCurveMode, lensDispMode);
        double appliedL = DynamicLutSolver.laserToOptical(laser, ceilingLaser, cfg.laserCurveMode, lensDispMode);

        boolean nativeAutoCfg = ConfigStore.isAutoMode(cfg.engineMode) && cfg.engineMode != ConfigStore.MODE_AUTO_PLUS;
        // Auto Nativo: no hard 2.6 gain cap (it throttled dark scenes); other modes keep it
        double effectiveMaxGain = (subtitleOnlyBlack && !nativeAutoCfg) ? Math.min(baseMaxGain, 2.6) : baseMaxGain;

        DynamicLutSolver.Result lutRes = DynamicLutSolver.solve(
                appliedL,
                true,
                effectiveMaxGain,
                effectiveKneeNorm,
                cfg.shadowExpansion,
                isHdr,
                cfg.nativeContrastRatio,
                cfg.simContrastToePct / 100.0,
                bimodalScore,
                p10LumaPct,
                adaptedTrolands,
                bScatterNits
        );

        StepResult out = new StepResult();
        out.targetLaser = laser;
        out.effectiveFloorLaser = floorLaser;
        out.effectiveMaxGain = effectiveMaxGain;
        out.targetOpticalRatio = targetL;
        out.appliedOpticalRatio = appliedL;
        out.sceneDemandY = yDemand;
        out.intraSceneScatterNits = bScatterNits;
        out.fastCutActive = fastCutActive;
        out.staticUiHold = staticUiHold;
        out.lutResult = lutRes;
        return out;
    }

    private static double pupilDiameterMm(double nits, double areaDeg2) {
        double safeL = Math.max(0.0005, nits);
        double f = Math.pow((areaDeg2 * safeL) / 846.0, 0.41);
        return 7.75 - 5.75 * (f / (f + 2.0));
    }

    private static double toTrolands(double nits, double areaDeg2) {
        double d = pupilDiameterMm(nits, areaDeg2);
        return Math.max(0.01, nits) * (Math.PI * 0.25 * d * d);
    }

    private static double smoothstep(double e0, double e1, double x) {
        double t = clamp((x - e0) / (e1 - e0), 0.0, 1.0);
        return t * t * (3.0 - 2.0 * t);
    }

    private static double clamp01(double v) {
        return v < 0.0 ? 0.0 : (v > 1.0 ? 1.0 : v);
    }

    private static double clamp(double v, double lo, double hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}