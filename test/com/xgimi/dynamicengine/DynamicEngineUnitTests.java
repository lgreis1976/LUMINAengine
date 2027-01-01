package com.xgimi.dynamicengine;

import com.xgimi.dynamicremote.RemoteProtocol;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

public final class DynamicEngineUnitTests {

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) {
        testLutIdentity();
        testLutEndpointsMonotonicityAndNoPlateau();
        testLutLuminanceInvarianceAndShoulder();
        testLutHdrProgressiveGammaAndNoiseGuard();
        testLutShadowExpansion();
        testNativeContrastPhysicsInLut();
        testLutBlendWithIdentity();
        testRgbTrimWhitePointAndMonotonicity();
        testLaserCurveInversion();

        testIrisProfilesAndAutoPhysicalBounds();
        testAutoZeroClipBarrierAndAnsiScatterPhysics();
        testEngineBrightDarkAndSmoothAdaptiveKnee();
        testEngineShotCutConfirmationVsFlash();
        testEngineHysteresisAndFallbackDeadband();
        testEngineHdrDarkScene();
        testEngineStaticHoldVsSlowFadeAndChroma();

        testFftbFadeAndZeroDebounceWake();
        testFftbStaleFailsafe();
        testFftbMidFadeCaptureLossRestoresResumeLevel();
        testBidirectionalConfigStepHelpers();
        testVssHudSubtitlePanVsCutAndDarkLetterboxRelease();
        testThermalOpticalDriftToleranceColdVsWarm();
        testHdr10PostTmoDimmingLutAlignmentAndDriftResilience();
        testPostLutInverseLutPreventsFeedbackOscillation();
        testDrmCaptureLossSmoothRecoveryToBaseline();
        testFftbFourPhase2x2CoverageAndSubtitleNoiseResilience();
        testCollisionFreeRgbTrimHash();
        testAutoNativeVsAutoPlusDynamicPopAndPausedSwitch();
        testSparsePinpointStarfieldBimodalP995Relaxation();
        testLetterbox239HoldsSteadyOnBottomBarSubtitlesAndReleasesOnImax();
        testSubtitleOnPureBlackReadabilityFloor();
        testFftbSmartHardCutWakeVsGradualFadeIn();
        testHudActive16x9DarkBottomNeverFalseCrops();
        testThreeChannelRgbTrimPostLutInverseRecovery();
        testFftbDirectFadeInToFadeOutReversalWithoutOpenFlash();
        testPureBlackoutNeverTriggersStaticUiHoldAfterTwoSeconds();
        testBleProtocolCrossApkRoundTripAndMtu23Chunking();
        testElfUnusedVndkDtNeededSanitizer64And32Bit();
        testNoMidTransition114LockAndFlickerFreeConvergence();
        testProjectorHalMappingHdrClassify5SegAndWebRemoteJson();
        testFftbOneFrameWakeFollowedByFullLaserBrightCut();
        testPsychophysicalV11Laws();
        testFlickerFreeSmoothingHandoffAndDeadband();
        testSmoothOutOfBlackDeadbandAndCutConvergence();
        testDissolveAntiPumpAndBroadHdrHighlightAntiClip();
        testOutputPumpSubFrameInterpolationAndExclusiveSync();
        testSmoothRgbTrimBlendAndSeedKneePreservation();
        testV211LaserStabilizationAndUnthrottledFftbTarget();

        System.out.printf(Locale.US, "\nSUMMARY: %d passed, %d failed\n", passed, failed);
        if (failed > 0) System.exit(1);
    }

    private static void check(String name, boolean cond) {
        if (cond) {
            passed++;
        } else {
            failed++;
            System.out.println("FAIL: " + name);
        }
    }

    private static void testLutIdentity() {
        DynamicLutSolver.Result r1 = DynamicLutSolver.solve(1.0, true, 6.0, 0.75, ConfigStore.SHADOW_OFF, false);
        check("identity L=1.0 flag", r1.isIdentity);
        check("identity L=1.0 endpoints", r1.lut[0] == 0 && r1.lut[255] == 4095);
        boolean linearOk = true;
        for (int i = 0; i < 256; i++) {
            int expected = (int) Math.round(4095.0 * i / 255.0);
            if (Math.abs(r1.lut[i] - expected) > 1) {
                linearOk = false;
                break;
            }
        }
        check("identity L=1.0 exact linear", linearOk);

        DynamicLutSolver.Result rOff = DynamicLutSolver.solve(0.20, false, 6.0, 0.75, ConfigStore.SHADOW_HIGH, true);
        check("compDisabled returns identity", rOff.isIdentity && rOff.lut[128] == r1.lut[128]);
    }

    private static void testLutEndpointsMonotonicityAndNoPlateau() {
        double[] levels = { 0.005, 0.025, 0.08, 0.20, 0.50, 0.85, 1.0 };
        double[] gains = { 3.5, 5.0, 7.5, 8.0 };
        double[] knees = { 0.70, 0.78, 0.85, 0.90 };
        int[] shadows = { ConfigStore.SHADOW_OFF, ConfigStore.SHADOW_LOW, ConfigStore.SHADOW_MED, ConfigStore.SHADOW_HIGH };
        int[] contrasts = { 1200, 3900, 6000, 15000 };
        boolean[] hdrFlags = { false, true };

        boolean allEndpointsOk = true;
        boolean allMonotonicOk = true;
        boolean allHighlightGradedOk = true;
        for (double L : levels) {
            for (double maxG : gains) {
                for (double knee : knees) {
                    for (int sh : shadows) {
                        for (int cr : contrasts) {
                            for (boolean hdr : hdrFlags) {
                                DynamicLutSolver.Result res = DynamicLutSolver.solve(L, true, maxG, knee, sh, hdr, cr);
                                if (res.lut[0] != 0 || res.lut[255] != 4095) {
                                    allEndpointsOk = false;
                                }
                                for (int i = 1; i < 256; i++) {
                                    if (res.lut[i] < res.lut[i - 1]) {
                                        allMonotonicOk = false;
                                    }
                                }
                                if (res.lut[235] <= res.lut[195]) {
                                    allHighlightGradedOk = false;
                                }
                            }
                        }
                    }
                }
            }
        }
        check("lut[0]==0 && lut[255]==4095 across all regimes", allEndpointsOk);
        check("monotonic non-decreasing across all regimes", allMonotonicOk);
        check("highlight shoulder remains graded (zero flat plateau) across all regimes", allHighlightGradedOk);
    }

    private static void testLutLuminanceInvarianceAndShoulder() {
        double L = 0.25;
        DynamicLutSolver.Result res = DynamicLutSolver.solve(
                L, true, 6.0, 0.75, ConfigStore.SHADOW_OFF, false,
                DynamicLutSolver.REF_NATIVE_CONTRAST, 0.0);
        check("L=0.25 linearGain == 4.0", Math.abs(res.linearGain - 4.0) < 1e-6);

        double x64 = 64.0 / 255.0;
        double out64 = res.lut[64] / 4095.0;
        double targetLum = Math.pow(x64, 2.2);
        double actualLum = L * Math.pow(out64, 2.2);
        check("luminance invariance below knee (i=64)", Math.abs(actualLum - targetLum) < 0.002);

        DynamicLutSolver.Result resToe = DynamicLutSolver.solve(
                L, true, 6.0, 0.75, ConfigStore.SHADOW_OFF, false,
                DynamicLutSolver.REF_NATIVE_CONTRAST, 0.20);
        check("Dark-Toe Pull (0.08..0.32) deepens dark greys (i=32, 48)",
                resToe.lut[32] < res.lut[32] && resToe.lut[48] < res.lut[48]);

        check("shoulder graded above knee (no early clip at i=210)", res.lut[210] < 4095 && res.lut[210] > res.lut[180]);
        check("shoulder positive slope near white (lut[240] < 4095)", res.lut[240] < 4095);
    }

    private static void testLutHdrProgressiveGammaAndNoiseGuard() {
        double L = 0.20;
        DynamicLutSolver.Result sdr = DynamicLutSolver.solve(L, true, 6.0, 0.75, ConfigStore.SHADOW_OFF, false);
        DynamicLutSolver.Result hdr = DynamicLutSolver.solve(L, true, 6.0, 0.75, ConfigStore.SHADOW_OFF, true);

        check("HDR10 shadow/low-mid lift gentler than SDR (i=64)", hdr.lut[64] < sdr.lut[64]);
        check("near-black noise guard keeps code 1 restrained (<= 32)", hdr.lut[1] <= 32);
        // Verify Post-TMO HDR10 2.40-gamma xFloor adapts near-black veil guard (i=16) across contrast ratios
        DynamicLutSolver.Result hdrLowCr = DynamicLutSolver.solve(0.18, true, 6.0, 0.75, ConfigStore.SHADOW_OFF, true, 2200);
        DynamicLutSolver.Result hdrHighCr = DynamicLutSolver.solve(0.18, true, 6.0, 0.75, ConfigStore.SHADOW_OFF, true, 12000);
        check("HDR10 2.40-gamma xFloor adapts near-black veil guard (i=16) across contrast ratios",
                hdrLowCr.lut[16] < hdrHighCr.lut[16]);

        // Verify Post-TMO HDR10 LUT preserves midtone luminance invariance on 2.25..2.40 DLP panel without old 3.30 crush
        double x64 = 64.0 / 255.0;
        double effG64 = DynamicLutSolver.hdrEffectiveGamma(x64);
        double refHdrMid = Math.pow(x64, effG64);
        double outHdrMid = L * Math.pow(hdr.lut[64] / 4095.0, effG64);
        check("HDR10 Post-TMO LUT preserves midtone luminance invariance (< 0.4% error at i=64)",
                Math.abs(outHdrMid - refHdrMid) < 0.004);
    }

    private static void testLutShadowExpansion() {
        double L = 0.30;
        DynamicLutSolver.Result base = DynamicLutSolver.solve(L, true, 5.0, 0.75, ConfigStore.SHADOW_OFF, false);
        DynamicLutSolver.Result med = DynamicLutSolver.solve(L, true, 5.0, 0.75, ConfigStore.SHADOW_MED, false);
        check("shadow boost pins lut[0]==0", med.lut[0] == 0);
        check("shadow boost raises toe (i=16)", med.lut[16] > base.lut[16]);

        DynamicLutSolver.Result hdrMed = DynamicLutSolver.solve(L, true, 5.0, 0.75, ConfigStore.SHADOW_MED, true);
        check("HDR shadow boost stays tight at lut[0]==0", hdrMed.lut[0] == 0);
        check("HDR shadow boost gentler at code 2 than SDR", hdrMed.lut[2] <= med.lut[2]);
    }

    private static void testNativeContrastPhysicsInLut() {
        DynamicLutSolver.Result lowCr = DynamicLutSolver.solve(0.25, true, 5.0, 0.75, ConfigStore.SHADOW_MED, false, 1200);
        DynamicLutSolver.Result highCr = DynamicLutSolver.solve(0.25, true, 5.0, 0.75, ConfigStore.SHADOW_MED, false, 12000);
        check("lower native contrast restrains near-black veil lift (i=10) vs high contrast",
                lowCr.lut[10] < highCr.lut[10]);
    }

    private static void testLutBlendWithIdentity() {
        DynamicLutSolver.Result res = DynamicLutSolver.solve(0.20, true, 6.0, 0.75, ConfigStore.SHADOW_OFF, false);
        char[] mid = DynamicLutSolver.blendWithIdentity(res.lut, 0.5);
        char[] id = DynamicLutSolver.buildIdentityLut();
        check("blend(0.5) stays between identity and active", mid[64] > id[64] && mid[64] < res.lut[64]);
        check("blend(0.0) returns identity", DynamicLutSolver.blendWithIdentity(res.lut, 0.0)[64] == id[64]);
    }

    private static void testRgbTrimWhitePointAndMonotonicity() {
        DynamicLutSolver.Result base = DynamicLutSolver.solve(0.15, true, 6.0, 0.75, ConfigStore.SHADOW_LOW, false);
        char[] r = new char[256];
        char[] g = new char[256];
        char[] b = new char[256];

        check("RGB trim inactive at laser >= 250",
                !DynamicLutSolver.applyRgbTrim(base.lut, 8, 0, -6, 300, r, g, b));
        check("RGB trim inactive when all trims == 0",
                !DynamicLutSolver.applyRgbTrim(base.lut, 0, 0, 0, 30, r, g, b));

        boolean active = DynamicLutSolver.applyRgbTrim(base.lut, 8, 0, -6, 30, r, g, b);
        check("RGB trim active at laser=30", active);
        check("RGB trim pins zero and never clips dominant channel early",
                r[0] == 0 && g[0] == 0 && b[0] == 0 && r[255] == 4095 && r[245] < 4095);

        boolean mono = true;
        for (int i = 1; i < 256; i++) {
            if (r[i] < r[i - 1] || g[i] < g[i - 1] || b[i] < b[i - 1]) {
                mono = false;
                break;
            }
        }
        check("RGB trim preserves strict monotonicity across all channels", mono);

        double ratioRG = (double) r[255] / (double) g[255];
        double ratioBG = (double) b[255] / (double) g[255];
        check("RGB trim preserves requested R:G:B white-point ratio",
                Math.abs(ratioRG - 1.08) < 0.003 && Math.abs(ratioBG - 0.94) < 0.003);
    }

    private static void testLaserCurveInversion() {
        for (int mode : new int[] {
                ConfigStore.LASER_CURVE_LINEAR,
                ConfigStore.LASER_CURVE_SOFT_DIODE,
                ConfigStore.LASER_CURVE_DEEP_DIODE
        }) {
            boolean mono = true;
            double prevOpt = 0.0;
            for (int l = 3; l <= 1000; l += 17) {
                double opt = DynamicLutSolver.laserToOptical(l, 1000, mode);
                if (opt < prevOpt) mono = false;
                prevOpt = opt;
                int inv = DynamicLutSolver.opticalToLaser(opt, 1000, 3, mode);
                if (Math.abs(inv - l) > 1) mono = false;
            }
            check("laserToOptical monotonic & invertible for mode " + mode, mono);
        }
    }

    private static void testIrisProfilesAndAutoPhysicalBounds() {
        ConfigStore.Settings cfg = new ConfigStore.Settings();
        check("default iris is f/7.0 with 170n | 6000:1 | 900 ANSI and Auto mode",
                cfg.irisMode == ConfigStore.IRIS_F70
                        && cfg.engineMode == ConfigStore.MODE_AUTO
                        && cfg.measuredPeakNits == 170
                        && cfg.nativeContrastRatio == 6000
                        && cfg.ansiContrastRatio == 900);

        int prevFloor = 0;
        double prevGain = 0.0;
        boolean floorMono = true;
        boolean gainMono = true;
        int[] staticIrises = {
                ConfigStore.IRIS_F20, ConfigStore.IRIS_F30, ConfigStore.IRIS_F40,
                ConfigStore.IRIS_F55, ConfigStore.IRIS_F70
        };
        for (int iris : staticIrises) {
            cfg.selectIrisSlot(iris);
            int fl = JointLaserGammaEngine.computeAutoFloorLaser(1000, cfg);
            double g = JointLaserGammaEngine.computeAutoMaxGain(cfg);
            if (fl <= prevFloor) floorMono = false;
            if (g <= prevGain) gainMono = false;
            prevFloor = fl;
            prevGain = g;
        }
        check("Auto floor rises monotonically from f/2.0 -> f/7.0 as native black deepens", floorMono);
        check("Auto max LUT gain rises monotonically from f/2.0 -> f/7.0 as DMD veil drops", gainMono);

        cfg.selectIrisSlot(ConfigStore.IRIS_DYNAMIC);
        int dynFloor = JointLaserGammaEngine.computeAutoFloorLaser(1000, cfg);
        double dynGain = JointLaserGammaEngine.computeAutoMaxGain(cfg);
        check("Dynamic Iris mode sets coordinated higher floor (>=45) and 4.5x LUT cap",
                dynFloor >= 45 && Math.abs(dynGain - 4.5) < 1e-6);

        // Per-slot memory isolation & reset
        cfg.selectIrisSlot(ConfigStore.IRIS_F70);
        cfg.measuredPeakNits = 185;
        cfg.nativeContrastRatio = 6500;
        cfg.ansiContrastRatio = 950;
        cfg.selectIrisSlot(ConfigStore.IRIS_F40);
        check("switching to f/4.0 loads f/4.0 defaults (260n | 3900:1)",
                cfg.measuredPeakNits == 260 && cfg.nativeContrastRatio == 3900);
        cfg.selectIrisSlot(ConfigStore.IRIS_F70);
        check("switching back to f/7.0 recalls customized colorimeter values (185n | 6500:1 | 950)",
                cfg.measuredPeakNits == 185 && cfg.nativeContrastRatio == 6500 && cfg.ansiContrastRatio == 950);
        cfg.resetCurrentIrisSlotToDefaults();
        check("resetting f/7.0 slot restores 170n | 6000:1 | 900 ANSI",
                cfg.measuredPeakNits == 170 && cfg.nativeContrastRatio == 6000 && cfg.ansiContrastRatio == 900);
    }

    private static void testAutoZeroClipBarrierAndAnsiScatterPhysics() {
        ConfigStore.Settings cfg = defaultCfg(); // MODE_AUTO, f/7.0 (170 nits, 6000:1, 900:1 ANSI)

        // 1. Dark scene WITH a bright 119-nit torch (1% of screen: P99=85%, P99.5=90% SDR) -> MUST NOT CLIP!
        FrameMetrics torch = makeMetrics(1.8, 15.0, 28.0, 90.0, 0.78, false);
        torch.p99LumaPct = 85.0;
        JointLaserGammaEngine.StepResult rTorch = new JointLaserGammaEngine().step(torch, 1000L, false, 1000, cfg);
        double torchReqNits = Math.pow(0.85, 2.2) * 170.0; // ~119 nits
        double mirrorCeilingNits = rTorch.appliedOpticalRatio * 170.0;
        check("Auto zero-clip barrier keeps DLP mirror ceiling above 119-nit torch",
                mirrorCeilingNits > torchReqNits);

        // 2. Medium-dark 7% APL scene without high speculars: 900:1 ANSI dims deeper than flared 180:1 ANSI room
        FrameMetrics midDark = makeMetrics(7.0, 24.0, 30.0, 36.0, 0.45, false);
        int laser900Ansi = new JointLaserGammaEngine().step(midDark, 1000L, false, 1000, cfg).targetLaser;

        ConfigStore.Settings cfgPoorAnsi = cfg.copy();
        cfgPoorAnsi.ansiContrastRatio = 180;
        int laser180Ansi = new JointLaserGammaEngine().step(midDark, 1000L, false, 1000, cfgPoorAnsi).targetLaser;
        check("900:1 ANSI unlocks deeper medium-APL laser dimming than flared 180:1 ANSI room",
                laser900Ansi < laser180Ansi);
    }

    private static FrameMetrics makeMetrics(double apl, double p90, double p95, double p995, double darkFrac, boolean cut) {
        FrameMetrics m = new FrameMetrics();
        m.valid = true;
        m.pixelExact = true;
        m.preLutCapture = true;
        m.linearAplPct = apl;
        m.p10LumaPct = Math.min(p90, 2.0);
        m.p90LumaPct = p90;
        m.p95LumaPct = p95;
        m.p99LumaPct = p995;
        m.p995LumaPct = p995;
        m.darkFraction = darkFrac;
        m.bimodalScore = Math.max(0.0, Math.min(1.0, (p995 - m.p10LumaPct) / 100.0)) * darkFrac;
        m.shotCutDetected = cut;
        m.maxRgb = (int) Math.round(p995 * 2.55);
        return m;
    }

    private static ConfigStore.Settings defaultCfg() {
        ConfigStore.Settings s = new ConfigStore.Settings();
        s.enabled = true;
        s.engineMode = ConfigStore.MODE_AUTO;
        s.irisMode = ConfigStore.IRIS_F70;
        s.lutCompensationEnabled = true;
        s.shadowExpansion = ConfigStore.SHADOW_LOW;
        s.fftbEnabled = true;
        return s;
    }

    private static void testEngineBrightDarkAndSmoothAdaptiveKnee() {
        JointLaserGammaEngine engBright = new JointLaserGammaEngine();
        ConfigStore.Settings cfg = defaultCfg();
        FrameMetrics bright = makeMetrics(32.0, 72.0, 84.0, 96.0, 0.05, false);
        JointLaserGammaEngine.StepResult resB = engBright.step(bright, 1000L, false, 1000, cfg);
        check("bright scene stays at ceiling 1000", resB.targetLaser == 1000);
        check("bright scene LUT is identity", resB.lutResult.isIdentity);

        JointLaserGammaEngine engDark = new JointLaserGammaEngine();
        FrameMetrics dark = makeMetrics(0.8, 14.0, 22.0, 26.0, 0.92, false);
        JointLaserGammaEngine.StepResult rDark = engDark.step(dark, 1000L, false, 1000, cfg);
        double darkPeakNits = Math.pow(0.26, 2.2) * 170.0;
        check("Auto dark scene dims deeply (<150/1000) without clipping 26% peak",
                rDark.targetLaser < 150 && (rDark.appliedOpticalRatio * 170.0) > darkPeakNits);
        check("Auto dark scene LUT compensates (>5x) with 85% pop knee (0.85 -> 0.75)",
                rDark.lutResult.linearGain > 5.0 && rDark.lutResult.effectiveKnee > 0.84);

        JointLaserGammaEngine engSpec = new JointLaserGammaEngine();
        FrameMetrics specDark = makeMetrics(1.0, 10.0, 14.0, 45.0, 0.90, false);
        JointLaserGammaEngine.StepResult rSpec = engSpec.step(specDark, 1000L, false, 1000, cfg);
        check("high-gain specular scene lowers adaptive knee toward 75%",
                rSpec.lutResult.linearGain > 3.5 && rSpec.lutResult.effectiveKnee < 0.81);

        JointLaserGammaEngine engBi = new JointLaserGammaEngine();
        FrameMetrics bimodal = makeMetrics(1.2, 8.0, 14.0, 92.0, 0.90, false);
        JointLaserGammaEngine.StepResult rBi = engBi.step(bimodal, 1000L, false, 1000, cfg);
        check("bimodal starfield dims substantially (<450/1000)", rBi.targetLaser < 450);
    }

    private static void testEngineShotCutConfirmationVsFlash() {
        JointLaserGammaEngine eng = new JointLaserGammaEngine();
        ConfigStore.Settings cfg = defaultCfg();
        FrameMetrics dark = makeMetrics(0.8, 14.0, 20.0, 30.0, 0.92, false);
        int baseLaser = eng.step(dark, 1000L, false, 1000, cfg).targetLaser;

        FrameMetrics flash = makeMetrics(35.0, 80.0, 90.0, 98.0, 0.05, true);
        JointLaserGammaEngine.StepResult rFlash = eng.step(flash, 1040L, false, 1000, cfg);
        check("1-frame flash does not latch fastCutActive on flash tick", !rFlash.fastCutActive);

        FrameMetrics flashDup = makeMetrics(35.0, 80.0, 90.0, 98.0, 0.05, false);
        flashDup.duplicateFrame = true;
        JointLaserGammaEngine.StepResult rFlashDup = eng.step(flashDup, 1062L, false, 1000, cfg);
        check("duplicate sample of 1-frame 24fps flash does NOT falsely confirm cut", !rFlashDup.fastCutActive);

        JointLaserGammaEngine.StepResult rBack = eng.step(dark, 1085L, false, 1000, cfg);
        check("after double-sampled 1-frame flash returns dark, fastCutActive stays false", !rBack.fastCutActive);
        check("1-frame flash produces minimal laser drift", rBack.targetLaser - baseLaser < 250);

        JointLaserGammaEngine.StepResult rCut1 = eng.step(flash, 1120L, false, 1000, cfg);
        FrameMetrics brightHold = makeMetrics(35.0, 80.0, 90.0, 98.0, 0.05, false);
        JointLaserGammaEngine.StepResult rCut2 = eng.step(brightHold, 1160L, false, 1000, cfg);
        check("2-frame confirmed cut activates fastCutActive", !rCut1.fastCutActive && rCut2.fastCutActive);
        JointLaserGammaEngine.StepResult rCut3 = eng.step(brightHold, 1200L, false, 1000, cfg);
        JointLaserGammaEngine.StepResult rCut4 = eng.step(brightHold, 1240L, false, 1000, cfg);
        check("confirmed bright cut ramps upward substantially", rCut4.targetLaser > baseLaser + 200);
    }

    private static void testEngineHysteresisAndFallbackDeadband() {
        JointLaserGammaEngine eng = new JointLaserGammaEngine();
        ConfigStore.Settings cfg = defaultCfg();
        FrameMetrics m1 = makeMetrics(3.5, 28.0, 36.0, 48.0, 0.60, false);
        int l0 = eng.step(m1, 1000L, false, 1000, cfg).targetLaser;

        FrameMetrics mTiny = makeMetrics(3.55, 28.2, 36.2, 48.2, 0.60, false);
        int l1 = eng.step(mTiny, 1040L, false, 1000, cfg).targetLaser;
        check("steady-shot 1.8% hysteresis deadband holds laser rock solid", l1 == l0);

        // ~3.5% optical peak shift (>1.8% pre-LUT deadband, smoothly tracks across peak filter)
        FrameMetrics shift35 = makeMetrics(3.7, 28.5, 36.5, 48.75, 0.60, false);
        int lPreMoved = l0;
        for (int k = 1; k <= 8; k++) {
            lPreMoved = eng.step(shift35, 1040L + k * 40L, false, 1000, cfg).targetLaser;
        }
        check("pre-LUT tracks >1.8% genuine optical shift", lPreMoved > l0);

        JointLaserGammaEngine engFb = new JointLaserGammaEngine();
        FrameMetrics fb0 = makeMetrics(3.5, 28.0, 36.0, 48.0, 0.60, false);
        fb0.preLutCapture = false;
        int lFb0 = engFb.step(fb0, 1000L, false, 1000, cfg).targetLaser;
        shift35.preLutCapture = false;
        int lFb1 = engFb.step(shift35, 1040L, false, 1000, cfg).targetLaser;
        check("MAIN fallback 3.2% deadband absorbs ~3.5% post-LUT ripple", lFb1 == lFb0);
    }

    private static void testEngineHdrDarkScene() {
        JointLaserGammaEngine eng = new JointLaserGammaEngine();
        ConfigStore.Settings cfg = defaultCfg();
        FrameMetrics hdrDark = makeMetrics(0.9, 15.0, 22.0, 40.0, 0.88, false);
        JointLaserGammaEngine.StepResult res = eng.step(hdrDark, 1000L, true, 650, cfg);
        check("HDR10 dark scene respects custom ceiling 650 and dims deeply",
                res.targetLaser < 250 && res.targetLaser >= res.effectiveFloorLaser);
        check("HDR10 dark scene drives compensating LUT gain > 2.5x", res.lutResult.linearGain > 2.5);
    }

    private static void testEngineStaticHoldVsSlowFadeAndChroma() {
        JointLaserGammaEngine eng = new JointLaserGammaEngine();
        ConfigStore.Settings cfg = defaultCfg();

        FrameMetrics m = makeMetrics(1.5, 16.0, 22.0, 35.0, 0.82, false);
        m.sceneDiffPct = 0.005;
        JointLaserGammaEngine.StepResult r0 = eng.step(m, 1000L, false, 1000, cfg);
        check("steady frame starts without static hold", !r0.staticUiHold);

        JointLaserGammaEngine.StepResult rHold = eng.step(m, 3200L, false, 1000, cfg);
        check("static frame >2s triggers staticUiHold", rHold.staticUiHold);

        JointLaserGammaEngine.StepResult rDrift = null;
        for (int i = 1; i <= 10; i++) {
            FrameMetrics mDrift = makeMetrics(1.5 + i * 0.8, 16.0 + i * 2.5, 22.0 + i * 3.0, 35.0 + i * 3.5,
                    Math.max(0.1, 0.82 - i * 0.05), false);
            mDrift.sceneDiffPct = 0.01;
            rDrift = eng.step(mDrift, 3200L + i * 250L, false, 1000, cfg);
        }
        check("slow cross-fade releases staticUiHold", !rDrift.staticUiHold);

        JointLaserGammaEngine engGrey = new JointLaserGammaEngine();
        FrameMetrics grey = makeMetrics(0.6, 10.0, 12.0, 15.0, 0.90, false);
        grey.p95ChromaPct = 12.0;
        grey.p995ChromaPct = 15.0;
        int greyLaser = engGrey.step(grey, 1000L, false, 1000, cfg).targetLaser;

        JointLaserGammaEngine engSat = new JointLaserGammaEngine();
        FrameMetrics sat = makeMetrics(0.6, 10.0, 12.0, 15.0, 0.90, false);
        sat.p95ChromaPct = 65.0;
        sat.p995ChromaPct = 85.0;
        int satLaser = engSat.step(sat, 1000L, false, 1000, cfg).targetLaser;
        check("saturated chroma raises laser floor vs neutral dark frame", satLaser > greyLaser);
    }

    private static void testFftbFadeAndZeroDebounceWake() {
        FftbEngine fftb = new FftbEngine();
        FrameMetrics blank = new FrameMetrics();
        blank.valid = true;
        blank.pixelExact = true;
        blank.maxRgb = 2;
        blank.pixelsAboveThreshold = 0;

        FftbEngine.Step s1 = fftb.evaluateWithFade(blank, 1000L, ConfigStore.FFTB_VIDEO_BLACK, 1,
                ConfigStore.FFTB_FADE_FAST, 150, 3, 150);
        check("FFTB enters FADING_OUT on 1st black frame with immediate drop",
                s1.state == FftbEngine.STATE_FADING_OUT && s1.action == FftbEngine.ACTION_FADE_STEP && s1.fadeBacklight < 150);

        FrameMetrics wake = new FrameMetrics();
        wake.valid = true;
        wake.pixelExact = true;
        wake.maxRgb = 45;
        wake.pixelsAboveThreshold = 300;
        wake.fastVetoTriggered = true;
        FftbEngine.Step abortStep = fftb.evaluateWithFade(wake, 1040L, ConfigStore.FFTB_VIDEO_BLACK, 1,
                ConfigStore.FFTB_FADE_FAST, s1.fadeBacklight, 3, 150);
        check("FFTB aborts FADING_OUT immediately on content", abortStep.state == FftbEngine.STATE_FADING_IN);

        FftbEngine fftbInst = new FftbEngine();
        FftbEngine.Step sInst = fftbInst.evaluateWithFade(blank, 1000L, ConfigStore.FFTB_VIDEO_BLACK, 1,
                ConfigStore.FFTB_FADE_INSTANT, 150, 3, 150);
        check("FFTB Instant mode closes laser on 1st black frame",
                fftbInst.isLaserBlanked() && sInst.action == FftbEngine.ACTION_CLOSE_LASER);

        FftbEngine fftbFull = new FftbEngine();
        long t = 1000L;
        FftbEngine.Step s = null;
        for (int i = 0; i < 16 && !fftbFull.isLaserBlanked(); i++) {
            s = fftbFull.evaluateWithFade(blank, t, ConfigStore.FFTB_VIDEO_BLACK, 1,
                    ConfigStore.FFTB_FADE_FAST, 150, 3, 150);
            t += 40L;
        }
        check("FFTB completes fade-out to BLANKED", fftbFull.isLaserBlanked() && s.action == FftbEngine.ACTION_CLOSE_LASER);

        FftbEngine.Step w = fftbFull.evaluateWithFade(wake, t, ConfigStore.FFTB_VIDEO_BLACK, 1,
                ConfigStore.FFTB_FADE_FAST, 3, 3, 150);
        check("FFTB wakes on 1st non-blank frame at hwMin=3",
                w.action == FftbEngine.ACTION_OPEN_LASER && w.fadeBacklight == 3);
    }

    private static void testFftbStaleFailsafe() {
        FftbEngine fftb = new FftbEngine();
        FrameMetrics blank = new FrameMetrics();
        blank.valid = true;
        blank.pixelExact = true;
        blank.maxRgb = 0;
        blank.timestampMs = 1000L;

        fftb.evaluateWithFade(blank, 1000L, ConfigStore.FFTB_VIDEO_BLACK, 1,
                ConfigStore.FFTB_FADE_INSTANT, 50, 3, 50);
        check("FFTB instant blanked", fftb.isLaserBlanked());
        int fail = fftb.checkStaleFailsafe(2600L);
        check("FFTB stale frame >1.5s forces laser OPEN", fail == FftbEngine.ACTION_OPEN_LASER && !fftb.isLaserBlanked());
    }

    private static void testBidirectionalConfigStepHelpers() {
        check("dimming floor forward wrap", ConfigStore.stepInCycle(200, ConfigStore.DIMMING_FLOOR_STOPS, +1) == 3);
        check("dimming floor backward wrap", ConfigStore.stepInCycle(3, ConfigStore.DIMMING_FLOOR_STOPS, -1) == 200);
        check("iris modulo backward wrap", ConfigStore.stepModulo(0, ConfigStore.IRIS_COUNT, -1) == ConfigStore.IRIS_DYNAMIC);
        check("peak nits forward wrap 600 -> 50", ConfigStore.stepPeakNits(600, +1) == 50);
        check("peak nits backward step 175 -> 170", ConfigStore.stepPeakNits(175, -1) == 170);
        check("contrast ratio backward step 6250 -> 6000", ConfigStore.stepContrastRatio(6250, -1) == 6000);
        check("ANSI contrast step respects upper bound", ConfigStore.stepAnsiContrast(900, +1, 6000) == 925);
        check("Manual Deep gain is 7x", ConfigStore.manualMaxGainForMode(ConfigStore.MODE_DEEP) == 7.0);
    }

    private static void testVssHudSubtitlePanVsCutAndDarkLetterboxRelease() {
        final int w = 1920;
        final int h = 1080;
        byte[] buf = new byte[w * h * 4];
        VssLumaCapture vss = new VssLumaCapture();
        FrameMetrics m = new FrameMetrics();

        fillRect(buf, w, 0, 72, 0, w, 220);
        vss.analyzeFrameForTest(buf, m, true, 14, true, 16, 2000, 26, 75, false);
        check("HUD strip in top 72px excluded from maxRgb when excludeTopPx=75",
                m.maxRgb == 0 && !m.fastVetoTriggered);

        fillRect(buf, w, 995, 1015, 700, 1200, 230);
        vss.analyzeFrameForTest(buf, m, true, 14, true, 16, 2000, 26, 75, false);
        check("subtitle triggers fastVeto while masked linearApl stays near 0",
                m.fastVetoTriggered && m.linearAplPct < 0.05);

        VssLumaCapture vssCut = new VssLumaCapture();
        Arrays.fill(buf, (byte) 20);
        fillRect(buf, w, 250, 800, 200, 650, 180);
        vssCut.analyzeFrameForTest(buf, m, false, 0, false, 16, 2000, 26, 0, false);

        Arrays.fill(buf, (byte) 20);
        fillRect(buf, w, 250, 800, 320, 770, 180);
        vssCut.analyzeFrameForTest(buf, m, false, 0, false, 16, 2000, 26, 0, false);
        check("pure horizontal camera pan does NOT trigger shotCutDetected", !m.shotCutDetected);

        Arrays.fill(buf, (byte) 170);
        vssCut.analyzeFrameForTest(buf, m, false, 0, false, 16, 2000, 26, 0, false);
        check("true bright shot cut triggers shotCutDetected", m.shotCutDetected && !m.duplicateFrame);

        vssCut.analyzeFrameForTest(buf, m, false, 0, false, 16, 2000, 26, 0, false);
        check("identical frame marks duplicateFrame=true", m.duplicateFrame && !m.shotCutDetected);

        VssLumaCapture vssLb = new VssLumaCapture();
        for (int f = 0; f < 6; f++) {
            Arrays.fill(buf, (byte) 0);
            fillRect(buf, w, 8, 68, 320, 1600, 210); // Centered Top HUD pill
            fillRect(buf, w, 135, 945, 0, w, 90);
            vssLb.analyzeFrameForTest(buf, m, true, 0, false, 16, 2000, 26, 75, false);
        }
        check("2.39:1 letterbox latches 9 rows cleanly even with HUD active",
                m.letterboxTopRows == 9 && m.letterboxBottomRows == 9);

        for (int f = 0; f < 4; f++) {
            Arrays.fill(buf, (byte) 24);
            fillRect(buf, w, 8, 68, 320, 1600, 210);
            vssLb.analyzeFrameForTest(buf, m, true, 0, false, 16, 2000, 26, 75, false);
        }
        check("dark 16:9 IMAX scene (luma=24) releases letterbox crop cleanly",
                m.letterboxBottomRows == 0 && m.letterboxTopRows == 5);
    }

    private static void testFftbMidFadeCaptureLossRestoresResumeLevel() {
        FftbEngine fftb = new FftbEngine();
        FrameMetrics blank = new FrameMetrics();
        blank.valid = true;
        blank.pixelExact = true;
        blank.maxRgb = 0;

        FftbEngine.Step s1 = fftb.evaluateWithFade(blank, 1000L, ConfigStore.FFTB_VIDEO_BLACK, 1,
                ConfigStore.FFTB_FADE_CINEMA, 180, 3, 180);
        check("mid-fade starts in STATE_FADING_OUT", s1.state == FftbEngine.STATE_FADING_OUT);

        FftbEngine.Step lost = fftb.evaluateWithFade(null, 1040L, ConfigStore.FFTB_VIDEO_BLACK, 1,
                ConfigStore.FFTB_FADE_CINEMA, 5, 3, 180);
        check("capture loss mid-fade actively restores resume laser instead of stranding dark",
                lost.state == FftbEngine.STATE_OPEN
                        && lost.action == FftbEngine.ACTION_FADE_STEP
                        && lost.fadeBacklight == 180
                        && Math.abs(lost.fadeCompScale - 1.0) < 1e-6);
    }

    private static void testThermalOpticalDriftToleranceColdVsWarm() {
        // Simulates real cold projector startup (190 nits | 6500:1) vs 1-hour warm equilibrium (170 nits | 6000:1)
        ConfigStore.Settings coldCfg = defaultCfg();
        coldCfg.measuredPeakNits = 190;
        coldCfg.nativeContrastRatio = 6500;
        coldCfg.ansiContrastRatio = 930;

        ConfigStore.Settings warmCfg = defaultCfg();
        warmCfg.measuredPeakNits = 170;
        warmCfg.nativeContrastRatio = 6000;
        warmCfg.ansiContrastRatio = 900;

        int coldFloor = JointLaserGammaEngine.computeAutoFloorLaser(1000, coldCfg);
        int warmFloor = JointLaserGammaEngine.computeAutoFloorLaser(1000, warmCfg);
        check("auto floor stable within <= 4 steps across 190n/6500:1 -> 170n/6000:1 thermal drift",
                Math.abs(coldFloor - warmFloor) <= 4);

        // If calibrated cold (190n | 6500:1) and actual projector has warmed down to 170n | 5800:1,
        // verify a 75% highlight (170 * 0.75^2.2 = 90.3 actual warm nits) STILL never clips!
        FrameMetrics midHighlight = makeMetrics(4.5, 30.0, 42.0, 75.0, 0.55, false);
        midHighlight.p99LumaPct = 75.0;
        JointLaserGammaEngine.StepResult rColdCal =
                new JointLaserGammaEngine().step(midHighlight, 1000L, false, 1000, coldCfg);
        double actualWarmMirrorCeilingNits = rColdCal.appliedOpticalRatio * 170.0;
        double actualWarmHighlightNits = Math.pow(0.75, 2.2) * 170.0;
        check("12% optical headroom prevents highlight clipping even after 190n -> 170n warm droop",
                actualWarmMirrorCeilingNits > actualWarmHighlightNits);
    }

    private static void testHdr10PostTmoDimmingLutAlignmentAndDriftResilience() {
        ConfigStore.Settings warmCfg = defaultCfg(); // 170 nits | 6000:1
        ConfigStore.Settings coldCfg = defaultCfg();
        coldCfg.measuredPeakNits = 195;
        coldCfg.nativeContrastRatio = 6600;

        // Dark Post-TMO HDR10 cave with candle at 55.8% post-TMO code (~26.9% panel light):
        // previously held near 550..1000 by pre-TMO PQ clamping; now dims cleanly to ~305/1000 with 0% clip!
        FrameMetrics hdrCaveCandle = makeMetrics(1.4, 18.0, 28.0, 55.8, 0.85, false);
        hdrCaveCandle.p99LumaPct = 55.8;
        JointLaserGammaEngine.StepResult warmRes =
                new JointLaserGammaEngine().step(hdrCaveCandle, 1000L, true, 1000, warmCfg);
        int warmLaser = warmRes.targetLaser;
        int coldLaser = new JointLaserGammaEngine().step(hdrCaveCandle, 1000L, true, 1000, coldCfg).targetLaser;
        check("Post-TMO HDR10 dark cave with 55.8% candle dims deeply (< 380/1000) with zero clipping",
                warmLaser < 380 && warmLaser > 220
                        && warmRes.appliedOpticalRatio > JointLaserGammaEngine.hdrPctToDisplayLinear(55.8));
        check("Post-TMO HDR10 target laser remains rock-solid (<= 15/1000 delta) across 195n -> 170n drift",
                Math.abs(warmLaser - coldLaser) <= 15);

        // Bright Post-TMO HDR10 daytime scene (P95=86%, P99.5=97%) reaches full 1000/1000 ceiling + Identity LUT
        FrameMetrics hdrBright = makeMetrics(28.0, 78.0, 86.0, 97.0, 0.06, false);
        hdrBright.p99LumaPct = 94.0;
        JointLaserGammaEngine.StepResult brightRes =
                new JointLaserGammaEngine().step(hdrBright, 1000L, true, 1000, warmCfg);
        check("Post-TMO HDR10 bright daytime scene reaches full 1000/1000 ceiling + identity LUT",
                brightRes.targetLaser == 1000 && brightRes.lutResult.isIdentity);
    }

    private static void testPostLutInverseLutPreventsFeedbackOscillation() {
        DynamicLutSolver.Result activeLut = DynamicLutSolver.solve(0.16, true, 6.5, 0.75, ConfigStore.SHADOW_LOW, false);
        int[] inv256 = new int[256];
        DynamicLutSolver.buildInverseLut256(activeLut.lut, inv256);

        final int w = 1920;
        final int h = 1080;
        byte[] preBuf = new byte[w * h * 4];
        byte[] postBuf = new byte[w * h * 4];
        Arrays.fill(preBuf, (byte) 18);
        fillRect(preBuf, w, 200, 850, 300, 1600, 52);

        for (int i = 0; i < preBuf.length; i += 4) {
            int c = preBuf[i] & 0xFF;
            byte post8 = (byte) Math.round((activeLut.lut[c] * 255.0) / 4095.0);
            postBuf[i] = post8;
            postBuf[i + 1] = post8;
            postBuf[i + 2] = post8;
        }

        VssLumaCapture vssPre = new VssLumaCapture();
        FrameMetrics mPre = new FrameMetrics();
        vssPre.analyzeFrameForTest(preBuf, mPre, true, 14, true, 16, 2000, 26, 0, false);

        VssLumaCapture vssPost = new VssLumaCapture();
        FrameMetrics mPost = new FrameMetrics();
        vssPost.analyzePostLutFrameForTest(postBuf, mPost, inv256, false);

        check("inverse LUT recovers post-LUT MAIN P95 within 1.2% of true pre-LUT P95 (zero pumping)",
                Math.abs(mPre.p95LumaPct - mPost.p95LumaPct) <= 1.2
                        && Math.abs(mPre.linearAplPct - mPost.linearAplPct) <= 0.4);
    }

    private static void testDrmCaptureLossSmoothRecoveryToBaseline() {
        JointLaserGammaEngine eng = new JointLaserGammaEngine();
        ConfigStore.Settings cfg = defaultCfg();
        FrameMetrics dark = makeMetrics(0.6, 10.0, 15.0, 22.0, 0.94, false);
        int darkLaser = eng.step(dark, 1000L, false, 1000, cfg).targetLaser;
        check("starts deeply dimmed before DRM capture loss", darkLaser < 120);

        JointLaserGammaEngine.StepResult rec = null;
        for (int i = 1; i <= 55; i++) {
            rec = eng.step(null, 1000L + i * 60L, false, 1000, cfg);
        }
        check("sustained capture loss smoothly restores ceiling 1000 & identity LUT",
                rec != null && rec.targetLaser == 1000 && rec.lutResult.isIdentity);
    }

    private static void testFftbFourPhase2x2CoverageAndSubtitleNoiseResilience() {
        final int w = 1920;
        final int h = 1080;
        byte[] buf = new byte[w * h * 4];
        VssLumaCapture vss = new VssLumaCapture();
        FrameMetrics m = new FrameMetrics();

        // Test all 4 sub-pixel offsets (0,0), (1,0), (0,1), (1,1) — previously (1,0) & (0,1) were blind!
        int[][] offsets = { {0, 0}, {1, 0}, {0, 1}, {1, 1} };
        boolean allOffsetsDetected = true;
        for (int[] off : offsets) {
            Arrays.fill(buf, (byte) 0);
            int px = 500 + off[0];
            int py = 500 + off[1];
            int idx = (py * w + px) << 2;
            buf[idx] = (byte) 200;
            boolean hit = false;
            for (int tick = 0; tick < 4; tick++) {
                vss.analyzeFrameForTest(buf, m, false, 14, true, 16, 0, 26, 0, false);
                if (m.fastVetoTriggered && m.maxRgb == 200) hit = true;
            }
            if (!hit) allOffsetsDetected = false;
        }
        check("4-phase 2x2 FFTB scan covers all 4 sub-pixel parities (100% screen coverage)", allOffsetsDetected);

        // Upper-frame noise causing early FFTB break MUST still detect bright bottom subtitles for anti-blooming
        Arrays.fill(buf, (byte) 0);
        fillRect(buf, w, 90, 130, 100, 900, 24); // >600 dark-grey noise pixels -> early FFTB break in upper rows
        fillRect(buf, w, 1002, 1005, 760, 1160, 235); // thin bright subtitle between 15x15 grid lines
        vss.analyzeFrameForTest(buf, m, true, 14, true, 16, 500, 26, 0, false);
        check("subtitle band peak scan detects bright subtitles (maxRgb >= 230) despite upper-frame early break",
                m.maxRgb >= 230);

        // Broad lit 16:9 bottom content (>22% of bottom band) unmasks automatically to prevent clipping
        Arrays.fill(buf, (byte) 0);
        fillRect(buf, w, 940, 1075, 100, 1820, 190);
        vss.analyzeFrameForTest(buf, m, true, 14, true, 16, 2000, 26, 0, false);
        check("broad bright 16:9 bottom content unmasks cleanly so Zero-Clip barrier sees it",
                m.p95LumaPct > 60.0);
    }

    private static void testCollisionFreeRgbTrimHash() {
        // Previously (R=0, G=0, B=-2, laser=107 -> blendQ=62) evaluated to (-2)*31 + 62 == 0!
        int formerlyZero = DynamicLutSolver.computeRgbTrimHash(0, 0, -2, 107);
        check("RGB trim hash for (0, 0, -2, laser=107) is non-zero (no false-zero collision)",
                formerlyZero != 0);
        check("RGB trim hash is 0 when all trims are 0",
                DynamicLutSolver.computeRgbTrimHash(0, 0, 0, 50) == 0);
        check("RGB trim hash is 0 when laser >= 250 (inactive blend region)",
                DynamicLutSolver.computeRgbTrimHash(6, -4, 2, 260) == 0);
        int h1 = DynamicLutSolver.computeRgbTrimHash(0, 0, 2, 162); // formerly 2*31 + 38 = 100
        int h2 = DynamicLutSolver.computeRgbTrimHash(0, 0, 1, 91);  // formerly 1*31 + 69 = 100
        check("distinct (B, blendQ) pairs never collide in trimHash", h1 != h2);
    }

    private static void testAutoNativeVsAutoPlusDynamicPopAndPausedSwitch() {
        ConfigStore.Settings nativeCfg = defaultCfg();
        nativeCfg.engineMode = ConfigStore.MODE_AUTO_NATIVE;

        ConfigStore.Settings plusCfg = defaultCfg();
        plusCfg.engineMode = ConfigStore.MODE_AUTO_PLUS;

        check("both Auto Native and Auto+ are recognized by isAutoMode and share colorimeter bounds",
                ConfigStore.isAutoMode(nativeCfg.engineMode)
                        && ConfigStore.isAutoMode(plusCfg.engineMode)
                        && JointLaserGammaEngine.effectiveFloorLaserFor(1000, nativeCfg)
                            == JointLaserGammaEngine.effectiveFloorLaserFor(1000, plusCfg)
                        && Math.abs(JointLaserGammaEngine.effectiveMaxGainFor(nativeCfg)
                            - JointLaserGammaEngine.effectiveMaxGainFor(plusCfg)) < 1e-6);

        // Dark scene with bright torch (APL=1.8%, P95=28%, P99=85%, P99.5=92%)
        FrameMetrics torch = makeMetrics(1.8, 15.0, 28.0, 92.0, 0.78, false);
        torch.p99LumaPct = 85.0;

        JointLaserGammaEngine.StepResult rNative =
                new JointLaserGammaEngine().step(torch, 1000L, false, 1000, nativeCfg);
        JointLaserGammaEngine.StepResult rPlus =
                new JointLaserGammaEngine().step(torch, 1000L, false, 1000, plusCfg);

        check("Auto+ dims laser 22%..36% deeper than Auto Native on dark torch scene",
                rPlus.targetLaser < (int) (rNative.targetLaser * 0.80)
                        && rPlus.targetLaser > (int) (rNative.targetLaser * 0.60));

        // Verify Auto+ preserves 100% midtone pop (with neutral Dark-Toe, i=64 -> 25% code exact luminance invariance)
        ConfigStore.Settings plusPopCfg = plusCfg.copy();
        plusPopCfg.simContrastToePct = 0;
        JointLaserGammaEngine.StepResult rPlusNoToe =
                new JointLaserGammaEngine().step(torch, 1000L, false, 1000, plusPopCfg);
        double x64 = 64.0 / 255.0;
        double refMidLum = Math.pow(x64, 2.2);
        double plusMidLum = rPlusNoToe.appliedOpticalRatio * Math.pow(rPlusNoToe.lutResult.lut[64] / 4095.0, 2.2);
        check("Auto+ preserves exact midtone pop (< 0.3% luminance error at i=64)",
                Math.abs(plusMidLum - refMidLum) < 0.003);

        // Verify Auto+ adaptive knee stays in [0.78..0.90] and highlight core retains smooth internal gradation
        check("Auto+ adaptive knee stays in [0.78..0.90] and preserves highlight core texture (lut[252] > lut[225])",
                rPlus.lutResult.effectiveKnee >= 0.78
                        && rPlus.lutResult.effectiveKnee <= 0.90
                        && rPlus.lutResult.lut[252] > rPlus.lutResult.lut[225] + 40);

        // Bright daytime scene still opens laser to full 1000/1000 ceiling + Identity LUT in Auto+
        FrameMetrics daytime = makeMetrics(38.0, 76.0, 86.0, 97.0, 0.04, false);
        JointLaserGammaEngine.StepResult rDay =
                new JointLaserGammaEngine().step(daytime, 1000L, false, 1000, plusCfg);
        check("Auto+ opens to 1000/1000 + identity LUT on bright daytime scene",
                rDay.targetLaser == 1000 && rDay.lutResult.isIdentity);

        // Live A/B switch on paused frame (staticUiHold == true) responds immediately
        JointLaserGammaEngine liveEng = new JointLaserGammaEngine();
        torch.sceneDiffPct = 0.0;
        liveEng.step(torch, 1000L, false, 1000, nativeCfg);
        JointLaserGammaEngine.StepResult held = liveEng.step(torch, 3500L, false, 1000, nativeCfg);
        check("paused frame latches staticUiHold before mode toggle", held.staticUiHold);

        JointLaserGammaEngine.StepResult switched = liveEng.step(torch, 3540L, false, 1000, plusCfg);
        check("toggling Auto Native -> Auto+ on paused frame wakes immediately with fast cut response",
                !switched.staticUiHold && switched.fastCutActive && switched.targetLaser < held.targetLaser);
    }

    private static void testSparsePinpointStarfieldBimodalP995Relaxation() {
        final int w = 1920;
        final int h = 1080;
        byte[] buf = new byte[w * h * 4];
        // ~0.65% bright pinpoint stars (52 of 7936 active grid samples): P99 stays 0% while P99.5 hits 90.2%
        fillRect(buf, w, 200, 260, 300, 495, 230); // 4 grid rows x 13 grid cols = 52 grid samples

        VssLumaCapture vss = new VssLumaCapture();
        FrameMetrics m = new FrameMetrics();
        vss.analyzeFrameForTest(buf, m, true, 14, true, 16, 2000, 26, 0, false);

        check("sparse 0.65% starfield has P99 in black sky (<5%) and P99.5 on stars (>85%)",
                m.p99LumaPct < 5.0 && m.p995LumaPct > 85.0);
        check("bimodalScore captures P99.5 pinpoint stars (>0.75 instead of collapsing near 0)",
                m.bimodalScore > 0.75);

        ConfigStore.Settings nativeCfg = defaultCfg();
        ConfigStore.Settings plusCfg = defaultCfg();
        plusCfg.engineMode = ConfigStore.MODE_AUTO_PLUS;

        int nativeLaser = new JointLaserGammaEngine().step(m, 1000L, false, 1000, nativeCfg).targetLaser;
        int plusLaser = new JointLaserGammaEngine().step(m, 1000L, false, 1000, plusCfg).targetLaser;
        check("sparse starfield engages starfieldRelax deeply (Auto Native < 420, Auto+ < 340)",
                nativeLaser < 420 && plusLaser < 340 && plusLaser < nativeLaser);
    }

    private static void testLetterbox239HoldsSteadyOnBottomBarSubtitlesAndReleasesOnImax() {
        final int w = 1920;
        final int h = 1080;
        byte[] buf = new byte[w * h * 4];
        VssLumaCapture vss = new VssLumaCapture();
        FrameMetrics m = new FrameMetrics();

        // Latch symmetric 9-row 2.39:1 bars with centered top HUD active (excludeTopPx=75)
        for (int f = 0; f < 6; f++) {
            Arrays.fill(buf, (byte) 0);
            fillRect(buf, w, 8, 68, 320, 1600, 210);
            fillRect(buf, w, 135, 945, 0, w, 85);
            vss.analyzeFrameForTest(buf, m, true, 14, false, 16, 2000, 26, 75, false);
        }
        double cleanApl = m.linearAplPct;
        check("latches 9-row 2.39:1 crop before subtitles", m.letterboxTopRows == 9 && m.letterboxBottomRows == 9);

        // Render bright dialogue subtitles inside the bottom black bar across 8 consecutive frames
        for (int f = 0; f < 8; f++) {
            Arrays.fill(buf, (byte) 0);
            fillRect(buf, w, 8, 68, 320, 1600, 210);
            fillRect(buf, w, 135, 945, 0, w, 85);
            fillRect(buf, w, 965, 1025, 480, 1440, 235);
            vss.analyzeFrameForTest(buf, m, true, 14, false, 16, 2000, 26, 75, false);
        }
        check("2.39:1 letterbox crop stays locked at 9 rows during bottom-bar subtitles (zero APL breathing)",
                m.letterboxTopRows == 9 && m.letterboxBottomRows == 9 && Math.abs(m.linearAplPct - cleanApl) < 0.05);

        // True dark 16:9 IMAX transition still releases within 3-4 frames
        for (int f = 0; f < 4; f++) {
            Arrays.fill(buf, (byte) 24);
            fillRect(buf, w, 8, 68, 320, 1600, 210);
            vss.analyzeFrameForTest(buf, m, true, 14, false, 16, 2000, 26, 75, false);
        }
        check("true dark 16:9 IMAX transition releases bottom letterbox crop cleanly",
                m.letterboxBottomRows == 0);
    }

    private static void testSubtitleOnPureBlackReadabilityFloor() {
        // 1. Masked dark scene (Romulus ship / masked bottom subtitles, p995=0) keeps deep black floor & full LUT gain in Auto Native
        FrameMetrics maskedDark = makeMetrics(0.0, 0.0, 0.0, 0.0, 1.0, false);
        maskedDark.maxRgb = 235;
        ConfigStore.Settings f70 = defaultCfg();
        f70.selectIrisSlot(ConfigStore.IRIS_F70); // 170 nits | 6000:1
        JointLaserGammaEngine.StepResult rNativeMasked = new JointLaserGammaEngine().step(maskedDark, 1000L, false, 1000, f70);
        check("Auto Native keeps deep black floor & full LUT gain on masked dark scenes (no false 2.6x Romulus drop)",
                rNativeMasked.effectiveMaxGain > 6.0 && rNativeMasked.targetLaser <= rNativeMasked.effectiveFloorLaser + 2);

        // 2. Sustained (>=8 frames) pure-black title/subtitle with 15% peak keeps full LUT gain in Auto Native,
        // while non-native modes hold ~15.5 nits readability with 2.6x noise cap
        FrameMetrics subOnBlack = makeMetrics(0.01, 0.5, 2.0, 15.0, 0.99, false);
        subOnBlack.maxRgb = 235;

        JointLaserGammaEngine engNat = new JointLaserGammaEngine();
        JointLaserGammaEngine.StepResult rNat = null;
        for (int f = 0; f < 10; f++) {
            rNat = engNat.step(subOnBlack, 1000L + f * 40L, false, 1000, f70);
        }
        check("Auto Native never throttles LUT gain to 2.6x on sustained dark/subtitle scenes (Romulus fix)",
                rNat != null && rNat.effectiveMaxGain > 6.0);

        ConfigStore.Settings cinema70 = f70.copy();
        cinema70.engineMode = ConfigStore.MODE_CINEMA;
        JointLaserGammaEngine.StepResult r70 = new JointLaserGammaEngine().step(subOnBlack, 1000L, false, 1000, cinema70);
        double subNits70 = r70.appliedOpticalRatio * cinema70.measuredPeakNits;
        double bgBlack70 = (cinema70.measuredPeakNits / (double) cinema70.nativeContrastRatio) * r70.appliedOpticalRatio;

        ConfigStore.Settings cinema20 = defaultCfg();
        cinema20.engineMode = ConfigStore.MODE_CINEMA;
        cinema20.selectIrisSlot(ConfigStore.IRIS_F20); // 360 nits | 2200:1
        JointLaserGammaEngine.StepResult r20 = new JointLaserGammaEngine().step(subOnBlack, 1000L, false, 1000, cinema20);
        double subNits20 = r20.appliedOpticalRatio * cinema20.measuredPeakNits;

        check("white subtitle on pure black holds ~15.5 nits readability in Cinema mode across f/7.0 & f/2.0",
                subNits70 >= 13.5 && subNits70 <= 18.0 && subNits20 >= 13.5 && subNits20 <= 18.0);
        check("subtitle-on-black keeps pitch-black background (<0.003n on f/7.0) and caps Cinema LUT noise gain <= 2.6x",
                bgBlack70 < 0.0035 && r70.effectiveMaxGain <= 2.61);
    }

    private static void testFftbSmartHardCutWakeVsGradualFadeIn() {
        FrameMetrics blank = new FrameMetrics();
        blank.valid = true;
        blank.pixelExact = true;
        blank.maxRgb = 0;

        // 1. Gradual fade-in from black in Cinema mode -> smooth STATE_FADING_IN from hwMin=3
        FftbEngine fftbGrad = new FftbEngine();
        fftbGrad.evaluateWithFade(blank, 1000L, ConfigStore.FFTB_VIDEO_BLACK, 1,
                ConfigStore.FFTB_FADE_INSTANT, 200, 3, 200);
        check("setup blanked for gradual wake", fftbGrad.isLaserBlanked());

        FrameMetrics softFadeIn = makeMetrics(0.15, 2.0, 4.0, 12.0, 0.99, false);
        softFadeIn.maxRgb = 48;
        softFadeIn.fastVetoTriggered = true;
        FftbEngine.Step sGrad = fftbGrad.evaluateWithFade(softFadeIn, 1500L, ConfigStore.FFTB_VIDEO_BLACK, 1,
                ConfigStore.FFTB_FADE_CINEMA, 3, 3, 200);
        check("gradual fade-in wakes smoothly via STATE_FADING_IN from 3/1000",
                sGrad.action == FftbEngine.ACTION_OPEN_LASER
                        && sGrad.state == FftbEngine.STATE_FADING_IN
                        && sGrad.fadeBacklight == 3
                        && !sGrad.handoffToEngine);

        // 2. Editorial hard cut from black directly to lit scene in Cinema mode -> immediate handoff (zero dim lag)
        FftbEngine fftbHard = new FftbEngine();
        fftbHard.evaluateWithFade(blank, 1000L, ConfigStore.FFTB_VIDEO_BLACK, 1,
                ConfigStore.FFTB_FADE_INSTANT, 200, 3, 200);
        FrameMetrics hardCutScene = makeMetrics(14.0, 48.0, 58.0, 82.0, 0.20, true);
        hardCutScene.fastVetoTriggered = true;
        FftbEngine.Step sHard = fftbHard.evaluateWithFade(hardCutScene, 1500L, ConfigStore.FFTB_VIDEO_BLACK, 1,
                ConfigStore.FFTB_FADE_CINEMA, 3, 3, 750);
        check("editorial hard bright cut out of black hands off immediately without 450ms dim swell",
                sHard.action == FftbEngine.ACTION_OPEN_LASER
                        && sHard.state == FftbEngine.STATE_OPEN
                        && sHard.handoffToEngine
                        && sHard.fadeBacklight == 750
                        && Math.abs(sHard.fadeCompScale - 1.0) < 1e-6);
    }

    private static void testHudActive16x9DarkBottomNeverFalseCrops() {
        final int w = 1920;
        final int h = 1080;
        byte[] buf = new byte[w * h * 4];
        VssLumaCapture vss = new VssLumaCapture();
        FrameMetrics m = new FrameMetrics();

        // Full 16:9 frame: lit upper sky (luma=65), dark bottom floor (luma=6 <= 18), centered Top HUD active
        for (int f = 0; f < 8; f++) {
            Arrays.fill(buf, (byte) 6);
            fillRect(buf, w, 0, 740, 0, w, 65);
            fillRect(buf, w, 8, 68, 320, 1600, 215); // Centered Top HUD pill
            vss.analyzeFrameForTest(buf, m, true, 0, false, 16, 2000, 26, 75, false);
        }
        check("16:9 scene with dark bottom and active Top HUD never triggers false letterbox crop",
                m.letterboxBottomRows == 0 && m.letterboxTopRows == 5);
    }

    private static void testThreeChannelRgbTrimPostLutInverseRecovery() {
        DynamicLutSolver.Result base = DynamicLutSolver.solve(0.16, true, 6.5, 0.75, ConfigStore.SHADOW_LOW, false);
        char[] trimR = new char[256];
        char[] trimG = new char[256];
        char[] trimB = new char[256];
        boolean trimmed = DynamicLutSolver.applyRgbTrim(base.lut, 10, 0, -10, 35, trimR, trimG, trimB);
        check("asymmetric RGB trim applied for 3-channel inverse test", trimmed);

        int[] inv768 = new int[768];
        DynamicLutSolver.buildInverseLutRgb768(trimR, trimG, trimB, inv768);

        final int w = 1920;
        final int h = 1080;
        byte[] preBuf = new byte[w * h * 4];
        byte[] postBuf = new byte[w * h * 4];
        for (int i = 0; i < preBuf.length; i += 4) {
            preBuf[i] = 14;
            preBuf[i + 1] = 16;
            preBuf[i + 2] = 22;
        }
        for (int y = 220; y < 840; y++) {
            int rowBase = y * w;
            for (int x = 320; x < 1600; x++) {
                int off = (rowBase + x) << 2;
                preBuf[off] = 72;
                preBuf[off + 1] = 46;
                preBuf[off + 2] = 98;
            }
        }
        for (int i = 0; i < preBuf.length; i += 4) {
            int cr = preBuf[i] & 0xFF;
            int cg = preBuf[i + 1] & 0xFF;
            int cb = preBuf[i + 2] & 0xFF;
            postBuf[i] = (byte) Math.round((trimR[cr] * 255.0) / 4095.0);
            postBuf[i + 1] = (byte) Math.round((trimG[cg] * 255.0) / 4095.0);
            postBuf[i + 2] = (byte) Math.round((trimB[cb] * 255.0) / 4095.0);
        }

        VssLumaCapture vssPre = new VssLumaCapture();
        FrameMetrics mPre = new FrameMetrics();
        vssPre.analyzeFrameForTest(preBuf, mPre, true, 14, true, 16, 2000, 26, 0, false);

        VssLumaCapture vssPost = new VssLumaCapture();
        FrameMetrics mPost = new FrameMetrics();
        vssPost.analyzePostLutFrameForTest(postBuf, mPost, inv768, false);

        check("3-channel RGB-trimmed inverse LUT recovers both luma & chroma P95 within <= 1.2%",
                Math.abs(mPre.p95LumaPct - mPost.p95LumaPct) <= 1.2
                        && Math.abs(mPre.p95ChromaPct - mPost.p95ChromaPct) <= 1.2);
    }

    private static void testFftbDirectFadeInToFadeOutReversalWithoutOpenFlash() {
        FftbEngine fftb = new FftbEngine();
        FrameMetrics blank = new FrameMetrics();
        blank.valid = true;
        blank.pixelExact = true;
        blank.maxRgb = 0;

        fftb.evaluateWithFade(blank, 1000L, ConfigStore.FFTB_VIDEO_BLACK, 1,
                ConfigStore.FFTB_FADE_INSTANT, 250, 3, 250);
        check("blanked before mid-fade-in reversal test", fftb.isLaserBlanked());

        FrameMetrics dimWake = makeMetrics(0.3, 4.0, 8.0, 18.0, 0.96, false);
        dimWake.maxRgb = 52;
        dimWake.fastVetoTriggered = true;
        fftb.evaluateWithFade(dimWake, 1100L, ConfigStore.FFTB_VIDEO_BLACK, 1,
                ConfigStore.FFTB_FADE_CINEMA, 3, 3, 300);
        FftbEngine.Step midIn = fftb.evaluateWithFade(dimWake, 1280L, ConfigStore.FFTB_VIDEO_BLACK, 1,
                ConfigStore.FFTB_FADE_CINEMA, 3, 3, 300);
        check("mid-fade-in progressed above floor",
                midIn.state == FftbEngine.STATE_FADING_IN && midIn.fadeBacklight > 10);

        // Sudden return to pure black mid-FADING_IN must reverse directly into FADING_OUT (never STATE_OPEN)
        FftbEngine.Step rev = fftb.evaluateWithFade(blank, 1320L, ConfigStore.FFTB_VIDEO_BLACK, 1,
                ConfigStore.FFTB_FADE_CINEMA, midIn.fadeBacklight, 3, 300);
        check("blank frame during FADING_IN reverses directly to FADING_OUT without 1-frame STATE_OPEN flash",
                rev.state == FftbEngine.STATE_FADING_OUT
                        && rev.action == FftbEngine.ACTION_FADE_STEP
                        && rev.fadeBacklight <= midIn.fadeBacklight);
    }

    private static void testPureBlackoutNeverTriggersStaticUiHoldAfterTwoSeconds() {
        JointLaserGammaEngine joint = new JointLaserGammaEngine();
        FftbEngine fftb = new FftbEngine();
        ConfigStore.Settings cfg = defaultCfg();

        FrameMetrics pureBlack = makeMetrics(0.0, 0.0, 0.0, 0.0, 1.0, false);
        pureBlack.maxRgb = 0;
        pureBlack.pixelsAboveThreshold = 0;
        pureBlack.sceneDiffPct = 0.0;
        pureBlack.duplicateFrame = true;

        boolean everStaticHold = false;
        long now = 1000L;
        for (int tick = 0; tick < 120; tick++) { // 4.8 seconds (> 2.0s STATIC_HOLD_DELAY_MS)
            pureBlack.timestampMs = now;
            JointLaserGammaEngine.StepResult jr = joint.step(pureBlack, now, false, 1000, cfg);
            if (jr.staticUiHold) everStaticHold = true;
            fftb.evaluateWithFade(pureBlack, now, ConfigStore.FFTB_VIDEO_BLACK, 1,
                    ConfigStore.FFTB_FADE_CINEMA, jr.targetLaser, 3, jr.targetLaser);
            now += 40L;
        }
        check("sustained >4.5s pure-black blackout never latches staticUiHold and stays FFTB BLANKED",
                !everStaticHold && fftb.isLaserBlanked());
    }

    private static void testBleProtocolCrossApkRoundTripAndMtu23Chunking() {
        check("Projector & Phone BLE UUIDs match byte-for-byte",
                BleProtocol.SERVICE_UUID.equals(RemoteProtocol.SERVICE_UUID)
                        && BleProtocol.CHAR_TELEMETRY_UUID.equals(RemoteProtocol.CHAR_TELEMETRY_UUID)
                        && BleProtocol.CHAR_COMMAND_UUID.equals(RemoteProtocol.CHAR_COMMAND_UUID)
                        && BleProtocol.CCCD_UUID.equals(RemoteProtocol.CCCD_UUID)
                        && BleProtocol.MANUFACTURER_ID == RemoteProtocol.MANUFACTURER_ID);

        ConfigStore.Settings cfg = defaultCfg();
        cfg.enabled = true;
        cfg.selectIrisSlot(ConfigStore.IRIS_F55);
        cfg.measuredPeakNits = 220;
        cfg.nativeContrastRatio = 5100;
        cfg.ansiContrastRatio = 845;
        cfg.saveActiveIntoCurrentIrisSlot();
        cfg.engineMode = ConfigStore.MODE_AUTO_PLUS;
        cfg.shadowExpansion = ConfigStore.SHADOW_MED;
        cfg.subtitleMaskPct = 18;
        cfg.fftbEnabled = true;
        cfg.fftbSensitivity = ConfigStore.FFTB_BALANCED;
        cfg.fftbFadeMode = ConfigStore.FFTB_FADE_FAST;
        cfg.hudEnabled = false;
        cfg.laserCurveMode = ConfigStore.LASER_CURVE_DEEP_DIODE;
        cfg.lowLaserRedTrimPct = -7;
        cfg.lowLaserGreenTrimPct = 2;
        cfg.lowLaserBlueTrimPct = 9;
        cfg.dimmingFloor = 35;

        DynamicLutSolver.Result lutRes = DynamicLutSolver.solve(0.24, true, 7.1, 0.79, ConfigStore.SHADOW_MED, true, 5100);
        DynamicEngineService.TelemetrySnapshot snap = new DynamicEngineService.TelemetrySnapshot();
        snap.serviceRunning = true;
        snap.halDisplayReady = true;
        snap.halTvReady = true;
        snap.halLutReady = true;
        snap.vssOpen = true;
        snap.vssBackend = "VSS(MON_OUT)";
        snap.isHdr = true;
        snap.hdrType = 2;
        snap.pictureMode = 4;
        snap.hdrDyTone = 1;
        snap.ceilingLaser = 950;
        snap.appliedLaser = 238;
        snap.effectiveFloorLaser = 21;
        snap.targetOpticalRatio = 0.2415;
        snap.intraSceneScatterNits = 1.2845;
        snap.linearAplPct = 2.47;
        snap.p90Pct = 21.4;
        snap.p995Pct = 63.8;
        snap.maxRgb = 168;
        snap.letterboxTopRows = 9;
        snap.letterboxBottomRows = 9;
        snap.fastCutActive = true;
        snap.loopLatencyMs = 3.4f;
        snap.linearGain = lutRes.linearGain;
        snap.effectiveMaxGain = 7.10;
        snap.effectiveKnee = 0.790;
        snap.hwCurrentRgb = new int[]{ 314, 418, 287 };
        snap.fftbState = "ARM";
        snap.tempUltraHigh = true;
        snap.hdrFormat = XgimiHardwareBridge.HDR_FORMAT_DOLBY_VISION;
        snap.systemTempC = 34.5f;
        snap.lensDispMode = 2;
        cfg.simContrastToePct = 15;
        cfg.screenInches = 133;
        cfg.viewingDistanceCm = 385;
        for (int k = 0; k < BleProtocol.LUT_CURVE_POINTS; k++) {
            int idx = (k == BleProtocol.LUT_CURVE_POINTS - 1) ? 255 : (k * 16);
            snap.lutCurve17[k] = lutRes.lut[idx];
        }

        byte[] pkt = BleProtocol.encodeTelemetry(cfg, snap, false, true, true);
        check("BLE telemetry packet is exact 104 bytes (single GATT notify at MTU>=107)",
                pkt.length == BleProtocol.TELEMETRY_PACKET_BYTES);

        RemoteProtocol.ProjectorState phoneDec = new RemoteProtocol.ProjectorState();
        check("Phone RemoteProtocol decodes Projector telemetry packet cleanly",
                RemoteProtocol.decodeTelemetry(pkt, phoneDec));
        check("Phone decoded flags & mode settings match Projector state",
                phoneDec.enabled && phoneDec.serviceRunning && !phoneDec.bypassActive
                        && phoneDec.isHdr && phoneDec.vssOpen && phoneDec.vssIsMonOut
                        && phoneDec.panelVisible && phoneDec.hotkeyConnected
                        && phoneDec.irisMode == ConfigStore.IRIS_F55
                        && phoneDec.engineMode == ConfigStore.MODE_AUTO_PLUS
                        && phoneDec.shadowExpansion == ConfigStore.SHADOW_MED
                        && phoneDec.subtitleMaskPct == 18
                        && phoneDec.trimRedPct == -7 && phoneDec.trimGreenPct == 2 && phoneDec.trimBluePct == 9);
        check("Phone decoded colorimeter, optical, and 17-pt LUT curve match Projector state",
                phoneDec.measuredPeakNits == 220 && phoneDec.nativeContrastRatio == 5100 && phoneDec.ansiContrastRatio == 845
                        && phoneDec.appliedLaser == 238 && phoneDec.ceilingLaser == 950 && phoneDec.effectiveFloorLaser == 21
                        && Math.abs(phoneDec.targetOpticalRatio - 0.2415) < 0.0002
                        && Math.abs(phoneDec.intraSceneScatterNits - 1.2845) < 0.0002
                        && Math.abs(phoneDec.linearAplPct - 2.47) < 0.02
                        && phoneDec.letterboxTopRows == 9 && phoneDec.letterboxBottomRows == 9
                        && phoneDec.hwCurrentR == 314 && phoneDec.hwCurrentG == 418 && phoneDec.hwCurrentB == 287
                        && phoneDec.tempUltraHigh && phoneDec.isDolbyVision
                        && phoneDec.simContrastToePct == 15 && phoneDec.screenInches == 133 && phoneDec.viewingDistanceCm == 385
                        && Math.abs(phoneDec.systemTempC - 34.5f) < 0.11f
                        && phoneDec.hdrFormat == XgimiHardwareBridge.HDR_FORMAT_DOLBY_VISION
                        && phoneDec.lensDispMode == 2
                        && phoneDec.lutCurve17[0] == 0 && phoneDec.lutCurve17[4] == lutRes.lut[64]
                        && phoneDec.lutCurve17[16] == 4095);

        // Legacy MTU=23 (20-byte ATT limit) chunking & recovery after dropped partial sequence
        byte[][] staleChunks = BleProtocol.splitIntoMtu23Chunks(pkt, 1);
        byte[][] freshChunks = BleProtocol.splitIntoMtu23Chunks(pkt, 2);
        RemoteProtocol.ChunkReassembler reasm = new RemoteProtocol.ChunkReassembler();
        check("partial stale chunk returns null", reasm.accept(staleChunks[0]) == null);
        boolean allFit20 = true;
        byte[] rebuilt = null;
        for (byte[] ch : freshChunks) {
            if (ch.length > 20) allFit20 = false;
            rebuilt = reasm.accept(ch);
        }
        check("all MTU=23 fallback chunks fit <= 20 bytes and reassemble exact 92-byte packet",
                allFit20 && rebuilt != null && Arrays.equals(pkt, rebuilt));

        // Phone -> Projector signed 10-byte command round-trip
        byte[] trimCmdBytes = RemoteProtocol.encodeCommand(RemoteProtocol.CMD_SET_RGB_TRIM, -9, 4, -5);
        BleProtocol.DecodedCommand projCmd = new BleProtocol.DecodedCommand();
        check("Phone 10-byte signed command decodes accurately on Projector",
                trimCmdBytes.length <= 20
                        && BleProtocol.decodeCommand(trimCmdBytes, projCmd)
                        && projCmd.cmdId == BleProtocol.CMD_SET_RGB_TRIM
                        && projCmd.val1 == -9 && projCmd.val2 == 4 && projCmd.val3 == -5);

        byte[] calCmdBytes = RemoteProtocol.encodeCommand(RemoteProtocol.CMD_SET_IRIS_CAL, 185, 6450, 920);
        check("Phone colorimeter calibration command decodes accurately on Projector",
                BleProtocol.decodeCommand(calCmdBytes, projCmd)
                        && projCmd.cmdId == BleProtocol.CMD_SET_IRIS_CAL
                        && projCmd.val1 == 185 && projCmd.val2 == 6450 && projCmd.val3 == 920);

        byte[] modeCmdBytes = RemoteProtocol.encodeCommand(
                RemoteProtocol.CMD_SET_ENGINE_MODE, RemoteProtocol.ENGINE_MODE_AUTO_PLUS, 0, 0);
        check("Phone Auto+ mode command decodes accurately on Projector",
                BleProtocol.decodeCommand(modeCmdBytes, projCmd)
                        && projCmd.cmdId == BleProtocol.CMD_SET_ENGINE_MODE
                        && projCmd.val1 == ConfigStore.MODE_AUTO_PLUS);

        // Signed int16 extremes (-32768 .. +32767) and malformed/truncated command rejection
        byte[] extremeCmd = RemoteProtocol.encodeCommand(0x7F, Short.MIN_VALUE, Short.MAX_VALUE, -1);
        check("Signed int16 min/max command payload round-trips without sign corruption",
                BleProtocol.decodeCommand(extremeCmd, projCmd)
                        && projCmd.cmdId == 0x7F
                        && projCmd.val1 == Short.MIN_VALUE
                        && projCmd.val2 == Short.MAX_VALUE
                        && projCmd.val3 == -1);

        byte[] badMagicCmd = Arrays.copyOf(calCmdBytes, calCmdBytes.length);
        badMagicCmd[1] = 0x00;
        byte[] badVerCmd = Arrays.copyOf(calCmdBytes, calCmdBytes.length);
        badVerCmd[3] = 0x7E;
        check("decodeCommand rejects null, truncated (<10B), bad-magic, and bad-version packets safely",
                !BleProtocol.decodeCommand(null, projCmd)
                        && !BleProtocol.decodeCommand(calCmdBytes, null)
                        && !BleProtocol.decodeCommand(new byte[0], projCmd)
                        && !BleProtocol.decodeCommand(Arrays.copyOf(calCmdBytes, 9), projCmd)
                        && !BleProtocol.decodeCommand(badMagicCmd, projCmd)
                        && !BleProtocol.decodeCommand(badVerCmd, projCmd));

        // Malformed/truncated telemetry & invalid chunk headers rejected safely without exceptions
        byte[] badMagicTele = Arrays.copyOf(pkt, pkt.length);
        badMagicTele[0] = 0x00;
        byte[] badVerTele = Arrays.copyOf(pkt, pkt.length);
        badVerTele[2] = 0x01;
        BleProtocol.DecodedState projDec = new BleProtocol.DecodedState();
        check("decodeTelemetry and ChunkReassembler reject null, truncated (<104B), and corrupt packets safely",
                !RemoteProtocol.decodeTelemetry(null, phoneDec)
                        && !RemoteProtocol.decodeTelemetry(pkt, null)
                        && !RemoteProtocol.decodeTelemetry(Arrays.copyOf(pkt, BleProtocol.TELEMETRY_PACKET_BYTES - 1), phoneDec)
                        && !RemoteProtocol.decodeTelemetry(badMagicTele, phoneDec)
                        && !RemoteProtocol.decodeTelemetry(badVerTele, phoneDec)
                        && !BleProtocol.decodeTelemetry(null, projDec)
                        && !BleProtocol.decodeTelemetry(Arrays.copyOf(pkt, 40), projDec)
                        && !BleProtocol.decodeTelemetry(badMagicTele, projDec)
                        && reasm.accept(null) == null
                        && reasm.accept(new byte[0]) == null
                        && reasm.accept(new byte[]{ 0x12, 0x34 }) == null
                        && reasm.accept(new byte[]{ (byte) (BleProtocol.CHUNK_PREFIX_VAL | 0x07), 1, 2 }) == null);

        // Upper (> 6.5535 nits) and lower (< 0 nits) intraSceneScatterNits uint16 saturation without overflow
        snap.intraSceneScatterNits = 14.8000;
        byte[] satHighPkt = BleProtocol.encodeTelemetry(cfg, snap, false, false, true);
        RemoteProtocol.ProjectorState satHighDec = new RemoteProtocol.ProjectorState();
        check("intraSceneScatterNits > 6.5535 nits saturates cleanly at 6.5535 without uint16 wrap-around",
                RemoteProtocol.decodeTelemetry(satHighPkt, satHighDec)
                        && Math.abs(satHighDec.intraSceneScatterNits - 6.5535) < 1e-6);

        snap.intraSceneScatterNits = -0.5000;
        byte[] satLowPkt = BleProtocol.encodeTelemetry(cfg, snap, false, false, true);
        RemoteProtocol.ProjectorState satLowDec = new RemoteProtocol.ProjectorState();
        check("negative intraSceneScatterNits clamps cleanly at 0.0000 nits without underflow",
                RemoteProtocol.decodeTelemetry(satLowPkt, satLowDec)
                        && satLowDec.intraSceneScatterNits == 0.0);

        FrameMetrics dirtyMetrics = new FrameMetrics();
        dirtyMetrics.valid = true;
        dirtyMetrics.backendName = "VSS(MON_OUT)";
        dirtyMetrics.timestampMs = 987654L;
        dirtyMetrics.reset();
        check("FrameMetrics.reset() deterministically clears backendName and timestampMs",
                !dirtyMetrics.valid
                        && "none".equals(dirtyMetrics.backendName)
                        && dirtyMetrics.timestampMs == 0L
                        && dirtyMetrics.preLutCapture);
    }

    private static void testElfUnusedVndkDtNeededSanitizer64And32Bit() {
        byte[] elf64 = buildSyntheticElfForDtNeededTest(true);
        List<String> before64 = VssLumaCapture.extractElfDtNeededForTest(elf64);
        check("synthetic ELF64 starts with libutils.so and libhidlbase.so DT_NEEDED",
                before64.contains("libutils.so")
                        && before64.contains("libhidlbase.so")
                        && before64.contains("libmtkdmabuffer.so")
                        && before64.contains("libc.so"));
        int origLen64 = elf64.length;
        int patched64 = VssLumaCapture.sanitizeElfUnusedVndkDeps(elf64);
        List<String> after64 = VssLumaCapture.extractElfDtNeededForTest(elf64);
        check("ELF64 sanitizer redirects unused libutils.so & libhidlbase.so to libc.so in-place",
                patched64 == 2
                        && elf64.length == origLen64
                        && !after64.contains("libutils.so")
                        && !after64.contains("libhidlbase.so")
                        && after64.contains("libmtkdmabuffer.so")
                        && after64.contains("libc.so")
                        && VssLumaCapture.sanitizeElfUnusedVndkDeps(elf64) == 0);

        byte[] elf32 = buildSyntheticElfForDtNeededTest(false);
        int patched32 = VssLumaCapture.sanitizeElfUnusedVndkDeps(elf32);
        List<String> after32 = VssLumaCapture.extractElfDtNeededForTest(elf32);
        check("ELF32 sanitizer redirects unused libutils.so & libhidlbase.so to libc.so in-place",
                patched32 == 2
                        && !after32.contains("libutils.so")
                        && !after32.contains("libhidlbase.so")
                        && after32.contains("libmtkdmabuffer.so")
                        && after32.contains("libc.so"));

        check("ELF sanitizer safely ignores null, truncated, and non-ELF buffers",
                VssLumaCapture.sanitizeElfUnusedVndkDeps(null) == 0
                        && VssLumaCapture.sanitizeElfUnusedVndkDeps(new byte[16]) == 0
                        && VssLumaCapture.sanitizeElfUnusedVndkDeps(new byte[128]) == 0);
    }

    private static void testNoMidTransition114LockAndFlickerFreeConvergence() {
        check("CAPTURE_POINT_MON_OUT maps to true MediaTek MTVSS_MON_OUT (6 -> pure VIDEO plane 8)",
                ConfigStore.CAPTURE_POINT_MON_OUT == 6
                        && ConfigStore.CAPTURE_POINT_MAIN_MIB == 2
                        && ConfigStore.CAPTURE_POINT_MAIN == 0);

        // 1. Regression for 114/1000 mid-descent lock: bright scene -> still dark frame (sceneDiffPct=0, no cut flag).
        // Previously staticUiHold latched at t=2.0s mid-decay (~114/1000) before smoothedL reached floor (31/1000).
        JointLaserGammaEngine eng = new JointLaserGammaEngine();
        ConfigStore.Settings cfg = defaultCfg();
        cfg.engineMode = ConfigStore.MODE_AUTO_PLUS;
        cfg.irisMode = ConfigStore.IRIS_F70;

        FrameMetrics bright = makeMetrics(36.0, 75.0, 86.0, 96.0, 0.05, false);
        eng.step(bright, 1000L, false, 1000, cfg);

        FrameMetrics stillVeryDark = makeMetrics(0.12, 3.0, 5.0, 8.0, 0.96, false);
        stillVeryDark.sceneDiffPct = 0.0; // static dark shot without shotCutDetected
        JointLaserGammaEngine.StepResult last = null;
        long now = 1040L;
        for (int tick = 0; tick < 240; tick++) { // 9.6 seconds with smooth 1550ms tau
            last = eng.step(stillVeryDark, now, false, 1000, cfg);
            now += 40L;
        }
        check("still dark shot never freezes mid-descent (~114/1000) and reaches true f/7.0 floor (<=33/1000)",
                last != null && last.targetLaser <= last.effectiveFloorLaser + 2);
        check("staticUiHold engages cleanly only AFTER converging to dark target",
                last != null && last.staticUiHold);

        // 2. Input-latched hysteresis: after reaching steady dark scene, +/-0.6% film grain causes zero laser chatter
        JointLaserGammaEngine grainEng = new JointLaserGammaEngine();
        long t = 1000L;
        for (int i = 0; i < 120; i++) {
            FrameMetrics baseDark = makeMetrics(1.4, 14.0, 20.0, 28.0, 0.86, false);
            baseDark.sceneDiffPct = 0.4;
            grainEng.step(baseDark, t, false, 1000, cfg);
            t += 40L;
        }
        int settledLaser = grainEng.step(makeMetrics(1.4, 14.0, 20.0, 28.0, 0.86, false), t, false, 1000, cfg).targetLaser;
        int chatterChanges = 0;
        int prevLaser = settledLaser;
        for (int i = 0; i < 30; i++) {
            t += 40L;
            double ripple = ((i & 1) == 0) ? 0.12 : -0.12;
            FrameMetrics grainy = makeMetrics(1.4, 14.0 + ripple, 20.0 + ripple, 28.0 + ripple, 0.86, false);
            grainy.sceneDiffPct = 0.35;
            int cur = grainEng.step(grainy, t, false, 1000, cfg).targetLaser;
            if (cur != prevLaser) chatterChanges++;
            prevLaser = cur;
        }
        check("latched hysteresis converges completely and produces zero grain micro-flicker steps",
                chatterChanges == 0);

        // 3. FFTB fade-out abort preserves continuous LUT compensation (no dip to 0.15..0.45 dark flash)
        FftbEngine fftb = new FftbEngine();
        FrameMetrics blank = new FrameMetrics();
        blank.valid = true;
        blank.pixelExact = true;
        blank.maxRgb = 4;
        FftbEngine.Step fout = fftb.evaluateWithFade(blank, 1000L, ConfigStore.FFTB_AGGRESSIVE, 1,
                ConfigStore.FFTB_FADE_CINEMA, 120, 3, 120);
        FrameMetrics abortWake = makeMetrics(0.4, 8.0, 12.0, 22.0, 0.94, false);
        abortWake.maxRgb = 56;
        abortWake.fastVetoTriggered = true;
        FftbEngine.Step abort1 = fftb.evaluateWithFade(abortWake, 1025L, ConfigStore.FFTB_AGGRESSIVE, 1,
                ConfigStore.FFTB_FADE_CINEMA, fout.fadeBacklight, 3, 120);
        FftbEngine.Step abort2 = fftb.evaluateWithFade(abortWake, 1050L, ConfigStore.FFTB_AGGRESSIVE, 1,
                ConfigStore.FFTB_FADE_CINEMA, abort1.fadeBacklight, 3, 120);
        check("aborted FFTB fade-out preserves continuous LUT fadeCompScale (>= fout scale, zero dark flash)",
                abort1.state == FftbEngine.STATE_FADING_IN
                        && abort1.fadeCompScale >= fout.fadeCompScale - 1e-6
                        && abort2.fadeCompScale >= abort1.fadeCompScale - 1e-6);

        // 4. Single rogue hot pixel in bottom band never falsely latches ~114/1000 subtitleOnlyBlack floor
        byte[] buf = new byte[1920 * 1080 * 4];
        int singleHotOff = (1004 * 1920 + 800) << 2;
        buf[singleHotOff] = (byte) 235;
        VssLumaCapture vss = new VssLumaCapture();
        FrameMetrics mSingle = new FrameMetrics();
        vss.analyzeFrameForTest(buf, mSingle, true, 14, false, 16, 2000, 26, 0, false);
        check("1 isolated hot noise pixel in bottom band is ignored by subtitle peak detector",
                mSingle.maxRgb == 0);
    }

    private static void testProjectorHalMappingHdrClassify5SegAndWebRemoteJson() {
        // 1. HDR format classification (XGIMI EN_XGIMI_HDR_TYPE: 0=none,1=HDR10,2=Dolby,3=TCH,4=HLG,5=HDR10+,6=CUVA)
        check("HDR classification differentiates SDR, HDR10, Dolby Vision (hdrType=2 or pm=21..23), HLG (hdrType=4), and HDR10+ (hdrType=5/6/vivid)",
                XgimiHardwareBridge.classifyHdrFormat(0, 35, false, false) == XgimiHardwareBridge.HDR_FORMAT_SDR
                        && XgimiHardwareBridge.classifyHdrFormat(1, 35, true, false) == XgimiHardwareBridge.HDR_FORMAT_HDR10
                        && XgimiHardwareBridge.classifyHdrFormat(2, 35, true, false) == XgimiHardwareBridge.HDR_FORMAT_DOLBY_VISION
                        && XgimiHardwareBridge.classifyHdrFormat(4, 35, true, false) == XgimiHardwareBridge.HDR_FORMAT_HLG
                        && XgimiHardwareBridge.classifyHdrFormat(1, 22, true, false) == XgimiHardwareBridge.HDR_FORMAT_DOLBY_VISION
                        && XgimiHardwareBridge.classifyHdrFormat(5, 35, true, false) == XgimiHardwareBridge.HDR_FORMAT_HDR10_PLUS
                        && XgimiHardwareBridge.classifyHdrFormat(1, 35, true, true) == XgimiHardwareBridge.HDR_FORMAT_HDR10_PLUS);

        // 2. 5-segment (current01.ini) diode curve monotonicity & invertibility
        boolean mono5 = true;
        double prev5 = 0.0;
        for (int l = 3; l <= 1000; l += 17) {
            double opt = DynamicLutSolver.laserToOptical(l, 1000, ConfigStore.LASER_CURVE_SOFT_DIODE, 2);
            if (opt < prev5) mono5 = false;
            prev5 = opt;
            int inv = DynamicLutSolver.opticalToLaser(opt, 1000, 3, ConfigStore.LASER_CURVE_SOFT_DIODE, 2);
            if (Math.abs(inv - l) > 1) mono5 = false;
        }
        check("5-segment (current01.ini) tempcoeff cg(u) diode curve is monotonic & invertible", mono5);

        // 3. WebRemoteServer JSON command parsing & state serialization for iPhone Web Remote
        BleProtocol.DecodedCommand wc = WebRemoteServer.parseCommandJson("{\"cmdId\":20,\"val1\":135,\"val2\":400,\"val3\":0}");
        check("WebRemoteServer parses room geometry JSON command accurately",
                wc != null && wc.cmdId == BleProtocol.CMD_SET_ROOM_GEOM && wc.val1 == 135 && wc.val2 == 400);
        check("WebRemoteServer rejects empty/malformed command JSON safely",
                WebRemoteServer.parseCommandJson("") == null && WebRemoteServer.parseCommandJson("{}") == null);

        ConfigStore.Settings wCfg = defaultCfg();
        wCfg.engineMode = ConfigStore.MODE_CINEMA;
        wCfg.dimmingFloor = 45;
        DynamicEngineService.TelemetrySnapshot wSnap = new DynamicEngineService.TelemetrySnapshot();
        wSnap.serviceRunning = true;
        wSnap.systemTempC = 33.0f;
        wSnap.hdrFormat = XgimiHardwareBridge.HDR_FORMAT_HDR10;
        String json = WebRemoteServer.buildStateJson(wCfg, wSnap, false, false, true);
        check("WebRemoteServer JSON exposes temperature, HDR label, engineMode, dimmingFloor, and 17-pt LUT",
                json.contains("\"systemTempC\":33.0")
                        && json.contains("\"hdrLabel\":\"HDR10\"")
                        && json.contains("\"engineMode\":" + ConfigStore.MODE_CINEMA)
                        && json.contains("\"dimmingFloor\":45")
                        && json.contains("\"lut17\":["));

        // Verify computeAutoFloorLaser / effectiveFloorLaserFor respect 5-segment lensDispMode=2 consistently with step()
        ConfigStore.Settings auto5SegCfg = defaultCfg();
        int floor5Seg = JointLaserGammaEngine.effectiveFloorLaserFor(1000, auto5SegCfg, 2);
        int computed5Seg = JointLaserGammaEngine.computeAutoFloorLaser(1000, auto5SegCfg, 2);
        FrameMetrics pureDark5 = makeMetrics(0.0, 0.0, 0.0, 0.0, 1.0, false);
        JointLaserGammaEngine.StepResult step5 =
                new JointLaserGammaEngine().step(pureDark5, 1000L, false, 1000, auto5SegCfg, 2);
        check("effectiveFloorLaserFor & computeAutoFloorLaser propagate lensDispMode=2 consistently with step()",
                floor5Seg == computed5Seg && step5.effectiveFloorLaser == floor5Seg && step5.targetLaser == floor5Seg);

        check("WebRemoteServer rejects malformed/overflow JSON and foreign Origin CSRF",
                WebRemoteServer.parseCommandJson("not-json") == null
                        && WebRemoteServer.parseCommandJson("{\"cmdId\":999999999999999}") == null
                        && WebRemoteServer.parseCommandJson("{\"cmdId\":19,\"val1\":25}").cmdId == 19
                        && WebRemoteServer.isSameOrigin("http://192.168.1.151:8765", "192.168.1.151:8765")
                        && !WebRemoteServer.isSameOrigin("https://evil.example", "192.168.1.151:8765"));

        FftbEngine staleFftb = new FftbEngine();
        FrameMetrics darkM = new FrameMetrics();
        darkM.valid = true;
        darkM.pixelExact = true;
        darkM.maxRgb = 0;
        darkM.pixelsAboveThreshold = 0;
        darkM.timestampMs = 1000L;
        staleFftb.evaluateWithFade(darkM, 1000L, ConfigStore.FFTB_VIDEO_BLACK, 1,
                ConfigStore.FFTB_FADE_CINEMA, 200, 3, 200);
        check("FftbEngine.checkStaleFailsafe returns FADE_STEP and fully resets stale state",
                staleFftb.checkStaleFailsafe(3000L) == FftbEngine.ACTION_FADE_STEP
                        && staleFftb.getState() == FftbEngine.STATE_OPEN
                        && staleFftb.checkStaleFailsafe(4000L) == FftbEngine.ACTION_KEEP);

        byte[] testPkt = BleProtocol.encodeTelemetry(wCfg, wSnap, false, false, true);
        byte[][] seq0Chunks = BleProtocol.splitIntoMtu23Chunks(testPkt, 0);
        BleProtocol.ChunkReassembler reassembler = new BleProtocol.ChunkReassembler();
        byte[] reassembled = null;
        for (byte[] ch : seq0Chunks) {
            reassembled = reassembler.accept(ch);
        }
        check("BleProtocol.ChunkReassembler resets activeSeq after packet completion",
                reassembled != null
                        && reassembled.length == BleProtocol.TELEMETRY_PACKET_BYTES
                        && reassembler.accept(seq0Chunks[0]) == null);
    }

    private static byte[] buildSyntheticElfForDtNeededTest(boolean is64) {
        String strtabStr = "\0libmtkdmabuffer.so\0libutils.so\0libhidlbase.so\0libc.so\0";
        byte[] strtab = strtabStr.getBytes(StandardCharsets.US_ASCII);
        int offMtk = strtabStr.indexOf("libmtkdmabuffer.so");
        int offUtils = strtabStr.indexOf("libutils.so");
        int offHidl = strtabStr.indexOf("libhidlbase.so");
        int offLibc = strtabStr.indexOf("libc.so");

        int phoff = is64 ? 64 : 52;
        int phentsize = is64 ? 56 : 32;
        int phnum = 2; // PT_LOAD + PT_DYNAMIC
        int strFileOff = 256;
        int strVaddr = 0x10000 + strFileOff;
        int dynFileOff = 384;
        int dynEntSize = is64 ? 16 : 8;
        int dynCount = 7; // STRTAB, STRSZ, 4x NEEDED, DT_NULL
        int dynSize = dynCount * dynEntSize;
        int totalLen = 640;

        ByteBuffer bb = ByteBuffer.allocate(totalLen).order(ByteOrder.LITTLE_ENDIAN);
        bb.put((byte) 0x7F).put((byte) 'E').put((byte) 'L').put((byte) 'F');
        bb.put((byte) (is64 ? 2 : 1)); // EI_CLASS
        bb.put((byte) 1);              // EI_DATA = little-endian
        bb.put((byte) 1);              // EI_VERSION
        if (is64) {
            bb.position(32);
            bb.putLong(phoff);
            bb.position(54);
            bb.putShort((short) phentsize);
            bb.putShort((short) phnum);
            // Phdr 0: PT_LOAD mapping [0..totalLen) at vaddr 0x10000
            bb.position(phoff);
            bb.putInt(1); // PT_LOAD
            bb.putInt(5); // p_flags
            bb.putLong(0L);
            bb.putLong(0x10000L);
            bb.putLong(0x10000L);
            bb.putLong(totalLen);
            bb.putLong(totalLen);
            bb.putLong(0x1000L);
            // Phdr 1: PT_DYNAMIC
            bb.position(phoff + phentsize);
            bb.putInt(2); // PT_DYNAMIC
            bb.putInt(6);
            bb.putLong(dynFileOff);
            bb.putLong(0x10000L + dynFileOff);
            bb.putLong(0x10000L + dynFileOff);
            bb.putLong(dynSize);
            bb.putLong(dynSize);
            bb.putLong(8L);
            // Dynamic entries
            bb.position(dynFileOff);
            bb.putLong(5L).putLong(strVaddr);
            bb.putLong(10L).putLong(strtab.length);
            bb.putLong(1L).putLong(offMtk);
            bb.putLong(1L).putLong(offUtils);
            bb.putLong(1L).putLong(offHidl);
            bb.putLong(1L).putLong(offLibc);
            bb.putLong(0L).putLong(0L);
        } else {
            bb.position(28);
            bb.putInt(phoff);
            bb.position(42);
            bb.putShort((short) phentsize);
            bb.putShort((short) phnum);
            // Phdr 0: PT_LOAD
            bb.position(phoff);
            bb.putInt(1);
            bb.putInt(0);
            bb.putInt(0x10000);
            bb.putInt(0x10000);
            bb.putInt(totalLen);
            bb.putInt(totalLen);
            bb.putInt(5);
            bb.putInt(0x1000);
            // Phdr 1: PT_DYNAMIC
            bb.position(phoff + phentsize);
            bb.putInt(2);
            bb.putInt(dynFileOff);
            bb.putInt(0x10000 + dynFileOff);
            bb.putInt(0x10000 + dynFileOff);
            bb.putInt(dynSize);
            bb.putInt(dynSize);
            bb.putInt(6);
            bb.putInt(4);
            // Dynamic entries
            bb.position(dynFileOff);
            bb.putInt(5).putInt(strVaddr);
            bb.putInt(10).putInt(strtab.length);
            bb.putInt(1).putInt(offMtk);
            bb.putInt(1).putInt(offUtils);
            bb.putInt(1).putInt(offHidl);
            bb.putInt(1).putInt(offLibc);
            bb.putInt(0).putInt(0);
        }
        bb.position(strFileOff);
        bb.put(strtab);
        return bb.array();
    }

    private static void testFftbOneFrameWakeFollowedByFullLaserBrightCut() {
        FrameMetrics blank = new FrameMetrics();
        blank.valid = true;
        blank.pixelExact = true;
        blank.maxRgb = 0;

        // 1. Frame 1 wakes FFTB via STATE_FADING_IN (subtle frame), Frame 2 cuts to 100% laser
        // even if shotCutDetected was missed on Frame 2 (within 120ms of wake): must exit immediately with hardCutHandoff!
        FftbEngine fftb = new FftbEngine();
        fftb.evaluateWithFade(blank, 1000L, ConfigStore.FFTB_VIDEO_BLACK, 1,
                ConfigStore.FFTB_FADE_INSTANT, 200, 3, 200);
        check("FFTB blanked before 1-frame wake -> 100% laser test", fftb.isLaserBlanked());

        FrameMetrics subtleWake = makeMetrics(0.15, 2.0, 4.0, 12.0, 0.99, false);
        subtleWake.maxRgb = 48;
        subtleWake.fastVetoTriggered = true;
        FftbEngine.Step s1 = fftb.evaluateWithFade(subtleWake, 1500L, ConfigStore.FFTB_VIDEO_BLACK, 1,
                ConfigStore.FFTB_FADE_CINEMA, 3, 3, 200);
        check("Frame 1 wakes FFTB into STATE_FADING_IN at floor",
                s1.action == FftbEngine.ACTION_OPEN_LASER
                        && s1.state == FftbEngine.STATE_FADING_IN
                        && !s1.handoffToEngine);

        FrameMetrics fullDesertNextFrame = makeMetrics(42.0, 82.0, 90.0, 98.0, 0.02, false);
        fullDesertNextFrame.fastVetoTriggered = true;
        FftbEngine.Step s2 = fftb.evaluateWithFade(fullDesertNextFrame, 1525L, ConfigStore.FFTB_VIDEO_BLACK, 1,
                ConfigStore.FFTB_FADE_CINEMA, 3, 3, 29);
        check("Frame 2 (100% laser right after 1-frame FFTB exit) hands off immediately with hardCutHandoff=true",
                s2.action == FftbEngine.ACTION_FADE_STEP
                        && s2.state == FftbEngine.STATE_OPEN
                        && s2.handoffToEngine
                        && s2.hardCutHandoff
                        && Math.abs(s2.fadeCompScale - 1.0) < 1e-6);

        // 2. Gradual cinema fade-in (>120ms after wake without shotCutDetected) stays smooth in STATE_FADING_IN
        FftbEngine fftbSlow = new FftbEngine();
        fftbSlow.evaluateWithFade(blank, 1000L, ConfigStore.FFTB_VIDEO_BLACK, 1,
                ConfigStore.FFTB_FADE_INSTANT, 200, 3, 200);
        fftbSlow.evaluateWithFade(subtleWake, 1500L, ConfigStore.FFTB_VIDEO_BLACK, 1,
                ConfigStore.FFTB_FADE_CINEMA, 3, 3, 200);
        FrameMetrics midFade = makeMetrics(5.0, 22.0, 32.0, 45.0, 0.50, false);
        midFade.fastVetoTriggered = true;
        FftbEngine.Step sMid = fftbSlow.evaluateWithFade(midFade, 1700L, ConfigStore.FFTB_VIDEO_BLACK, 1,
                ConfigStore.FFTB_FADE_CINEMA, 30, 3, 400);
        check("gradual fade-in at +200ms without shotCutDetected continues smooth STATE_FADING_IN",
                sMid.state == FftbEngine.STATE_FADING_IN && !sMid.handoffToEngine && !sMid.hardCutHandoff);

        // 3. Direct wake from STATE_BLANKED into 100% laser sets hardCutHandoff=true
        FftbEngine fftbDirect = new FftbEngine();
        fftbDirect.evaluateWithFade(blank, 1000L, ConfigStore.FFTB_VIDEO_BLACK, 1,
                ConfigStore.FFTB_FADE_INSTANT, 200, 3, 200);
        fullDesertNextFrame.shotCutDetected = true;
        FftbEngine.Step sDirect = fftbDirect.evaluateWithFade(fullDesertNextFrame, 1500L, ConfigStore.FFTB_VIDEO_BLACK, 1,
                ConfigStore.FFTB_FADE_CINEMA, 3, 3, 1000);
        check("direct hard cut out of BLANKED sets ACTION_OPEN_LASER with handoffToEngine & hardCutHandoff",
                sDirect.action == FftbEngine.ACTION_OPEN_LASER
                        && sDirect.state == FftbEngine.STATE_OPEN
                        && sDirect.handoffToEngine
                        && sDirect.hardCutHandoff
                        && sDirect.fadeBacklight == 1000);

        // 4. Delayed (>120ms) 100% laser cut during STATE_FADING_IN without shotCutDetected still aborts immediately
        FftbEngine fftbDelayed100 = new FftbEngine();
        fftbDelayed100.evaluateWithFade(blank, 1000L, ConfigStore.FFTB_VIDEO_BLACK, 1,
                ConfigStore.FFTB_FADE_INSTANT, 200, 3, 200);
        fftbDelayed100.evaluateWithFade(subtleWake, 1500L, ConfigStore.FFTB_VIDEO_BLACK, 1,
                ConfigStore.FFTB_FADE_CINEMA, 3, 3, 200);
        FrameMetrics delayedFullBright = makeMetrics(22.0, 68.0, 78.0, 92.0, 0.05, false);
        delayedFullBright.fastVetoTriggered = true;
        FftbEngine.Step sDel = fftbDelayed100.evaluateWithFade(delayedFullBright, 1700L, ConfigStore.FFTB_VIDEO_BLACK, 1,
                ConfigStore.FFTB_FADE_CINEMA, 30, 3, 1000);
        check("delayed (+200ms) 100% bright cut during FADING_IN aborts immediately to 100% without LUT ramp",
                sDel.state == FftbEngine.STATE_OPEN
                        && sDel.handoffToEngine
                        && sDel.hardCutHandoff
                        && sDel.fadeBacklight == 1000
                        && Math.abs(sDel.fadeCompScale - 1.0) < 1e-6);

        // 5. Saturated chroma bright cut out of BLANKED (low luma, high chroma) triggers immediate hardCutHandoff
        FftbEngine fftbChroma = new FftbEngine();
        fftbChroma.evaluateWithFade(blank, 1000L, ConfigStore.FFTB_VIDEO_BLACK, 1,
                ConfigStore.FFTB_FADE_INSTANT, 200, 3, 200);
        FrameMetrics satChromaCut = makeMetrics(2.5, 18.0, 24.0, 28.0, 0.20, true);
        satChromaCut.p95ChromaPct = 78.0;
        satChromaCut.p995ChromaPct = 92.0;
        satChromaCut.fastVetoTriggered = true;
        FftbEngine.Step sChr = fftbChroma.evaluateWithFade(satChromaCut, 1500L, ConfigStore.FFTB_VIDEO_BLACK, 1,
                ConfigStore.FFTB_FADE_CINEMA, 3, 3, 1000);
        check("saturated chroma bright cut out of BLANKED wakes directly to 100% laser",
                sChr.action == FftbEngine.ACTION_OPEN_LASER
                        && sChr.state == FftbEngine.STATE_OPEN
                        && sChr.handoffToEngine
                        && sChr.hardCutHandoff
                        && sChr.fadeBacklight == 1000);
    }

    private static void testPsychophysicalV11Laws() {
        // 1. Naka-Rushton subtitle readability floor adapts from bright-adapted -> dark-adapted
        double brightSub = JointLaserGammaEngine.computeSubtitleTargetNits(250.0);
        double darkSub = JointLaserGammaEngine.computeSubtitleTargetNits(1.0);
        check("Naka-Rushton subtitle target higher after bright scene (>19n) and settles dark (~14.3n)",
                brightSub > 19.0 && darkSub >= 13.8 && darkSub <= 15.0);

        // 2. Bartleson-Breneman Troland modulation keeps punch at dark Trolands & cleaner toe at bright Trolands
        DynamicLutSolver.Result darkTd = DynamicLutSolver.solve(
                0.25, true, 6.0, 0.90, ConfigStore.SHADOW_LOW, false,
                6000, 0.20, 0.35, 1.5, 2.0, 0.02);
        DynamicLutSolver.Result brightTd = DynamicLutSolver.solve(
                0.25, true, 6.0, 0.90, ConfigStore.SHADOW_LOW, false,
                6000, 0.20, 0.35, 1.5, 120.0, 0.0);
        check("Bartleson-Breneman deepens low-mid punch at dark Trolands vs bright Trolands (i=48)",
                darkTd.lut[48] < brightTd.lut[48]);
        // Midtones above x=0.32 remain unaffected by toe pull & stay invariant below knee=0.90 (e.g. i=120 -> u~0.884)
        double x120 = 120.0 / 255.0;
        double ref120 = Math.pow(x120, 2.2);
        double out120 = 0.25 * Math.pow(darkTd.lut[120] / 4095.0, 2.2);
        check("midtones at i=120 preserve luminance invariance under 0.90 knee (< 0.4% error)",
                Math.abs(out120 - ref120) < 0.004);

        // 3. De Vries-Rose shadow separation gently lifts low-Troland shadow toe above xFloor without lifting 0
        DynamicLutSolver.Result dvrDark = DynamicLutSolver.solve(
                0.25, true, 6.0, 0.90, ConfigStore.SHADOW_MED, false,
                6000, 0.0, 0.25, 2.0, 1.0, 0.0);
        DynamicLutSolver.Result dvrBright = DynamicLutSolver.solve(
                0.25, true, 6.0, 0.90, ConfigStore.SHADOW_MED, false,
                6000, 0.0, 0.25, 2.0, 120.0, 0.0);
        check("De Vries-Rose shadow separation stronger at dark Trolands (i=16) with lut[0]==0",
                dvrDark.lut[0] == 0 && dvrDark.lut[16] > dvrBright.lut[16]);

        // 4. Naka-Rushton subtitle adaptation inside live engine step across bright -> subtitle-only cut
        ConfigStore.Settings cinemaCfg = defaultCfg();
        cinemaCfg.engineMode = ConfigStore.MODE_CINEMA;
        JointLaserGammaEngine eng = new JointLaserGammaEngine();
        FrameMetrics day = makeMetrics(35.0, 75.0, 85.0, 96.0, 0.05, false);
        eng.step(day, 1000L, false, 1000, cinemaCfg);
        FrameMetrics subOnBlack = makeMetrics(0.01, 0.5, 2.0, 15.0, 0.99, true);
        subOnBlack.maxRgb = 235;
        JointLaserGammaEngine.StepResult rightAfterBright = eng.step(subOnBlack, 1040L, false, 1000, cinemaCfg);
        JointLaserGammaEngine.StepResult settledDark = rightAfterBright;
        for (int k = 1; k <= 250; k++) {
            settledDark = eng.step(subOnBlack, 1040L + k * 200L, false, 1000, cinemaCfg);
        }
        check("subtitle floor eases downward smoothly as retina dark-adapts",
                rightAfterBright.targetLaser > settledDark.targetLaser && settledDark.targetLaser >= 70);

        // 5. Shadow Expansion default is OFF and separated cleanly from Dark-Toe Pull below 8% IRE
        check("default ConfigStore shadowExpansion is SHADOW_OFF",
                new ConfigStore.Settings().shadowExpansion == ConfigStore.SHADOW_OFF);
        DynamicLutSolver.Result shOffToeOn = DynamicLutSolver.solve(
                0.25, true, 6.0, 0.90, ConfigStore.SHADOW_OFF, false,
                6000, 0.20, 0.35, 1.5, 2.0, 0.0);
        DynamicLutSolver.Result shMedToeOn = DynamicLutSolver.solve(
                0.25, true, 6.0, 0.90, ConfigStore.SHADOW_MED, false,
                6000, 0.20, 0.35, 1.5, 2.0, 0.0);
        check("Shadow Expansion lifts 6% IRE (i=16) cleanly without Dark-Toe cancellation",
                shMedToeOn.lut[16] > shOffToeOn.lut[16]);

        // 6. Medium-APL specular scene (1.85x..2.2x gain) already begins easing dynamic knee below 0.90
        FrameMetrics medSpec = makeMetrics(9.5, 30.0, 36.0, 68.0, 0.30, false);
        JointLaserGammaEngine.StepResult rMedSpec =
                new JointLaserGammaEngine().step(medSpec, 1000L, false, 1000, defaultCfg());
        check("medium-APL specular eases knee gently below 0.90 once gain > 1.85x",
                rMedSpec.lutResult.linearGain > 1.85 && rMedSpec.lutResult.linearGain < 2.2
                        && rMedSpec.lutResult.effectiveKnee < 0.895);

        // 7. Bright-to-dark cut does NOT cause 15s shadow creep in LUT once laser has settled (~8s)
        JointLaserGammaEngine stabEng = new JointLaserGammaEngine();
        ConfigStore.Settings stabCfg = defaultCfg();
        stabEng.step(day, 1000L, false, 1000, stabCfg);
        FrameMetrics cutCave = makeMetrics(1.2, 16.0, 22.0, 30.0, 0.90, true);
        stabEng.step(cutCave, 1040L, false, 1000, stabCfg);
        FrameMetrics steadyCave = makeMetrics(1.2, 16.0, 22.0, 30.0, 0.90, false);
        steadyCave.sceneDiffPct = 0.25;
        JointLaserGammaEngine.StepResult settled = null;
        for (int k = 1; k <= 200; k++) {
            settled = stabEng.step(steadyCave, 1040L + k * 40L, false, 1000, stabCfg);
        }
        int laserAt9s = settled.targetLaser;
        int lut48At9s = settled.lutResult.lut[48];
        for (int k = 1; k <= 60; k++) {
            settled = stabEng.step(steadyCave, 9040L + k * 200L, false, 1000, stabCfg);
        }
        check("no 15s shadow creep or laser drift outside 3-LSB deadband after bright-to-dark cut settles",
                Math.abs(settled.targetLaser - laserAt9s) <= 3
                        && settled.lutResult.lut[48] == lut48At9s);

        // 8. 16x9 spatial blocks distinguish dispersed Ricco stars from concentrated Piper spotlight
        final int w = 1920;
        final int h = 1080;
        byte[] starsBuf = new byte[w * h * 4];
        for (int br = 2; br <= 3; br++) {
            for (int bc = 1; bc <= 6; bc++) {
                int x0 = bc * 120 + 30;
                int y0 = br * 120 + 30;
                fillRect(starsBuf, w, y0, y0 + 30, x0, x0 + 30, 230); // 12 dispersed 2x2 stars = 48 cells
            }
        }
        VssLumaCapture vssStars = new VssLumaCapture();
        FrameMetrics mStars = new FrameMetrics();
        vssStars.analyzeFrameForTest(starsBuf, mStars, false, 14, true, 16, 2000, 26, 0, false);

        byte[] spotBuf = new byte[w * h * 4];
        fillRect(spotBuf, w, 240, 360, 240, 330, 230); // 1 concentrated 6x8 block = 48 cells
        VssLumaCapture vssSpot = new VssLumaCapture();
        FrameMetrics mSpot = new FrameMetrics();
        vssSpot.analyzeFrameForTest(spotBuf, mSpot, false, 14, true, 16, 2000, 26, 0, false);

        check("16x9 spatial blocks score dispersed stars near 0 and concentrated spotlight > 0.85 at equal APL",
                Math.abs(mStars.linearAplPct - mSpot.linearAplPct) < 0.05
                        && mStars.spatialConcentration < 0.01
                        && mSpot.spatialConcentration > 0.85);

        int laserStars = new JointLaserGammaEngine().step(mStars, 1000L, false, 1000, defaultCfg()).targetLaser;
        int laserSpot = new JointLaserGammaEngine().step(mSpot, 1000L, false, 1000, defaultCfg()).targetLaser;
        check("dispersed stars dim deeper than concentrated Piper spotlight of equal pixel area",
                laserStars < 420 && laserSpot > laserStars + 150);

        // 9. f/7.0 Auto max gain reaches 7.2x cleanly with zero highlight plateau & cleaner near-black floor
        ConfigStore.Settings f70 = defaultCfg();
        double maxG70 = JointLaserGammaEngine.computeAutoMaxGain(f70);
        DynamicLutSolver.Result r72x = DynamicLutSolver.solve(0.10, true, maxG70, 0.78, ConfigStore.SHADOW_OFF, false);
        check("f/7.0 Auto max gain reaches 7.2x without highlight clipping/plateau and restrained code 1..2",
                Math.abs(maxG70 - 7.2) < 0.01 && Math.abs(r72x.linearGain - 7.2) < 0.01
                        && r72x.lut[1] <= 24 && r72x.lut[2] <= 50
                        && r72x.lut[254] < 4095 && r72x.lut[255] == 4095);

        // 9b. Low-Laser RGB Trim supports +-20% and stronger blend in 60..135/1000
        check("lowLaserTrimBlend holds >= 0.75 at laser=125 and matches RemoteProtocol",
                DynamicLutSolver.lowLaserTrimBlend(125) >= 0.75
                        && Math.abs(DynamicLutSolver.lowLaserTrimBlend(125)
                            - RemoteProtocol.lowLaserTrimBlend(125)) < 1e-6);
        char[] tr20 = new char[256], tg20 = new char[256], tb20 = new char[256];
        check("applyRgbTrim supports -18% Green at laser=125 monotonically",
                DynamicLutSolver.applyRgbTrim(r72x.lut, 4, -18, 2, 125, tr20, tg20, tb20)
                        && tg20[128] < tr20[128] && tg20[255] < tr20[255]);

        // 10. Dark-zone 1-code grain oscillation causes ZERO laser flicker
        JointLaserGammaEngine grainStab = new JointLaserGammaEngine();
        ConfigStore.Settings grainCfg = defaultCfg();
        FrameMetrics baseDark = makeMetrics(0.4, 8.0, 12.0, 20.0, 0.87, false);
        baseDark.sceneDiffPct = 0.35;
        int refDarkLaser = grainStab.step(baseDark, 1000L, false, 1000, grainCfg).targetLaser;
        boolean grainHeld = true;
        for (int k = 1; k <= 20; k++) {
            FrameMetrics jitter = makeMetrics(0.4, 8.0, (k % 2 == 0) ? 12.4 : 11.8,
                    (k % 2 == 0) ? 20.8 : 19.6, (k % 2 == 0) ? 0.89 : 0.85, false);
            jitter.sceneDiffPct = 0.35;
            int lk = grainStab.step(jitter, 1000L + k * 40L, false, 1000, grainCfg).targetLaser;
            if (lk != refDarkLaser) {
                grainHeld = false;
                break;
            }
        }
        check("dark-zone 1-code grain jitter holds laser rock solid (zero flicker)", grainHeld);

        // 11. ensureSubtitleBandMaxRgb detects 235 subtitle even when main grid has 140 pixel
        byte[] sub140Buf = new byte[w * h * 4];
        fillRect(sub140Buf, w, 300, 340, 400, 440, 140);
        fillRect(sub140Buf, w, 980, 1010, 600, 1300, 235);
        VssLumaCapture vssSub140 = new VssLumaCapture();
        FrameMetrics mSub140 = new FrameMetrics();
        vssSub140.analyzeFrameForTest(sub140Buf, mSub140, false, 14, true, 16, 2000, 26, 0, false);
        check("ensureSubtitleBandMaxRgb detects 235 bottom subtitle even with gridMaxRgb=140",
                mSub140.maxRgb >= 230);
    }

    private static void testFlickerFreeSmoothingHandoffAndDeadband() {
        ConfigStore.Settings cfg = defaultCfg();

        // 1. staticUiHold keeps 12-bit LUT rock-solid even with micro-noise in APL/P90/P10
        JointLaserGammaEngine holdEng = new JointLaserGammaEngine();
        FrameMetrics base = makeMetrics(2.5, 20.0, 28.0, 38.0, 0.72, false);
        base.sceneDiffPct = 0.01;
        holdEng.step(base, 1000L, false, 1000, cfg);
        JointLaserGammaEngine.StepResult held1 = holdEng.step(base, 3000L, false, 1000, cfg);
        FrameMetrics noisyHold = makeMetrics(2.54, 20.3, 28.1, 38.1, 0.72, false);
        noisyHold.p10LumaPct = 1.85;
        noisyHold.sceneDiffPct = 0.02;
        JointLaserGammaEngine.StepResult held2 = holdEng.step(noisyHold, 3040L, false, 1000, cfg);
        check("staticUiHold keeps 12-bit LUT identical across sub-threshold metric noise",
                held1.staticUiHold && held2.staticUiHold
                        && Arrays.equals(held1.lutResult.lut, held2.lutResult.lut));

        // 2. Non-native Cinema mode debounces 1-frame transient subtitle glitch & ramps gain smoothly
        ConfigStore.Settings cinemaCfg = defaultCfg();
        cinemaCfg.engineMode = ConfigStore.MODE_CINEMA;
        JointLaserGammaEngine subEng = new JointLaserGammaEngine();
        FrameMetrics steadyDark = makeMetrics(0.8, 12.0, 18.0, 26.0, 0.90, false);
        subEng.step(steadyDark, 1000L, false, 1000, cinemaCfg);
        FrameMetrics oneFrameSub = makeMetrics(0.02, 1.0, 3.0, 15.0, 0.99, false);
        oneFrameSub.maxRgb = 220;
        JointLaserGammaEngine.StepResult rGlitch = subEng.step(oneFrameSub, 1040L, false, 1000, cinemaCfg);
        check("Cinema mode ignores 1-frame subtitle glitch during active playback (no 2.6x snap)",
                rGlitch.effectiveMaxGain > 4.5);

        JointLaserGammaEngine.StepResult rSubConfirmed = rGlitch;
        for (int i = 1; i <= 5; i++) {
            rSubConfirmed = subEng.step(oneFrameSub, 1040L + i * 40L, false, 1000, cinemaCfg);
        }
        check("confirmed subtitle in Cinema mode ramps gain smoothly instead of 1-frame 5.0->2.6 snap",
                rSubConfirmed.effectiveMaxGain < 4.5 && rSubConfirmed.effectiveMaxGain > 2.61);

        // 3. solveLutForLaser matches held commitLaser accurately
        JointLaserGammaEngine.StepResult rRef =
                new JointLaserGammaEngine().step(steadyDark, 1000L, false, 1000, cfg);
        int heldLaser = Math.max(rRef.effectiveFloorLaser, rRef.targetLaser - 2);
        DynamicLutSolver.Result heldLut = JointLaserGammaEngine.solveLutForLaser(
                rRef, heldLaser, 1000, false, cfg, 0);
        double heldOpt = DynamicLutSolver.laserToOptical(heldLaser, 1000, cfg.laserCurveMode, 0);
        check("solveLutForLaser matches exact held laser optical level",
                Math.abs(heldLut.opticalLevel - heldOpt) < 1e-6);

        // 4. seedFromAppliedLaser ensures smooth FFTB handoff without sudden jump
        JointLaserGammaEngine handoffEng = new JointLaserGammaEngine();
        handoffEng.seedFromAppliedLaser(120, 1000, cfg, 0, 2000L);
        FrameMetrics wakeScene = makeMetrics(6.0, 34.0, 44.0, 62.0, 0.45, false);
        JointLaserGammaEngine.StepResult rHandoff = handoffEng.step(wakeScene, 2033L, false, 1000, cfg);
        check("seedFromAppliedLaser ramps smoothly from seeded laser instead of jumping instantly",
                rHandoff.targetLaser >= 120 && rHandoff.targetLaser < 220);

        // 5. VssLumaCapture debounces borderline (~24%) bottom band unmasking
        final int w = 1920;
        final int h = 1080;
        byte[] borderBuf = new byte[w * h * 4];
        fillRect(borderBuf, w, 960, 1000, 100, 1750, 90); // ~24% of bottom 14% band
        VssLumaCapture vssBorder = new VssLumaCapture();
        FrameMetrics mB1 = new FrameMetrics();
        vssBorder.analyzeFrameForTest(borderBuf, mB1, true, 14, false, 16, 2000, 26, 0, false);
        check("1-frame borderline (~24%) bottom band does not immediately unmask",
                mB1.p99LumaPct < 5.0);
        for (int f = 0; f < 2; f++) {
            vssBorder.analyzeFrameForTest(borderBuf, mB1, true, 14, false, 16, 2000, 26, 0, false);
        }
        check("3-frame sustained borderline (~24%) bottom band unmasks cleanly",
                mB1.p99LumaPct > 20.0);

        // 6. FftbEngine ignores 1-frame borderline compression noise during FADING_OUT
        FftbEngine fftbBorder = new FftbEngine();
        FrameMetrics blank = new FrameMetrics();
        blank.valid = true;
        blank.pixelExact = true;
        blank.maxRgb = 0;
        fftbBorder.evaluateWithFade(blank, 1000L, ConfigStore.FFTB_VIDEO_BLACK, 1,
                ConfigStore.FFTB_FADE_CINEMA, 140, 3, 140);
        FrameMetrics borderNoise = new FrameMetrics();
        borderNoise.valid = true;
        borderNoise.pixelExact = true;
        borderNoise.maxRgb = 20; // <= wakeThreshold(26)
        borderNoise.pixelsAboveThreshold = 2100; // slightly above 2000 limit
        borderNoise.fastVetoTriggered = false;
        FftbEngine.Step sBorder = fftbBorder.evaluateWithFade(borderNoise, 1033L,
                ConfigStore.FFTB_VIDEO_BLACK, 1, ConfigStore.FFTB_FADE_CINEMA, 130, 3, 140);
        check("FftbEngine ignores 1-frame borderline sub-threshold noise during FADING_OUT",
                sBorder.state == FftbEngine.STATE_FADING_OUT);
    }

    private static void testSmoothOutOfBlackDeadbandAndCutConvergence() {
        // 1. FftbEngine.interpPerceptual stays continuous across hi=20..21 (no step jump during low-laser fade-in)
        int v20 = FftbEngine.interpPerceptual(3, 20, 0.5);
        int v21 = FftbEngine.interpPerceptual(3, 21, 0.5);
        check("interpPerceptual continuous across hi=20->21", Math.abs(v21 - v20) <= 1 && v21 >= v20);

        // 2. JointLaserGammaEngine directional deadband allows 1-LSB smooth low-laser ramps while suppressing steady reversals
        int dbLowRamp = JointLaserGammaEngine.computeEffectiveLaserDeadband(30, 31, 1, true);
        int dbLowCont = JointLaserGammaEngine.computeEffectiveLaserDeadband(30, 31, 1, false);
        int dbLowRev  = JointLaserGammaEngine.computeEffectiveLaserDeadband(30, 29, 1, false);
        int dbMidCont = JointLaserGammaEngine.computeEffectiveLaserDeadband(520, 518, -1, false);
        int dbMidRev  = JointLaserGammaEngine.computeEffectiveLaserDeadband(520, 523, -1, false);
        check("low-laser out-of-black monotonic ramp uses 0 deadband (no 4-LSB staircase)",
                dbLowRamp == 0 && dbLowCont == 0);
        check("low-laser direction reversal applies 2-LSB chatter deadband", dbLowRev == 2);
        check("mid/high-laser steady deadband suppresses +-2..3 LSB micro-pulses",
                dbMidCont >= 3 && dbMidRev >= 4);

        // 3. Auto Native dark->bright cut (like Joan of Arc 20.26s) converges cleanly within ~850ms
        ConfigStore.Settings cfg = new ConfigStore.Settings();
        cfg.enabled = true;
        cfg.selectIrisSlot(ConfigStore.IRIS_F40);
        cfg.screenInches = 120;
        cfg.viewingDistanceCm = 270;
        cfg.engineMode = ConfigStore.MODE_AUTO_NATIVE;
        JointLaserGammaEngine eng = new JointLaserGammaEngine();
        FrameMetrics darkHut = makeMetrics(0.12, 7.8, 10.0, 19.2, 0.96, false);
        long t = 1000L;
        for (int i = 0; i < 20; i++) {
            eng.step(darkHut, t, true, 1000, cfg);
            t += 42L;
        }
        FrameMetrics outCut = makeMetrics(3.65, 44.3, 46.7, 55.3, 0.40, true);
        eng.step(outCut, t, true, 1000, cfg);
        t += 42L;
        FrameMetrics outSteady = makeMetrics(3.65, 44.3, 46.7, 55.3, 0.40, false);
        JointLaserGammaEngine.StepResult after850ms = null;
        for (int i = 0; i < 20; i++) {
            after850ms = eng.step(outSteady, t, true, 1000, cfg);
            t += 42L;
        }
        JointLaserGammaEngine.StepResult settled = eng.step(outSteady, t + 2000L, true, 1000, cfg);
        check("dark->bright cut converges within ~850ms (<=25 LSB of settled target)",
                after850ms != null && Math.abs(after850ms.targetLaser - settled.targetLaser) <= 25);
    }

    private static void testDissolveAntiPumpAndBroadHdrHighlightAntiClip() {
        ConfigStore.Settings cfg = new ConfigStore.Settings();
        cfg.enabled = true;
        cfg.selectIrisSlot(ConfigStore.IRIS_F40);
        cfg.screenInches = 120;
        cfg.viewingDistanceCm = 270;
        cfg.engineMode = ConfigStore.MODE_AUTO_NATIVE;

        JointLaserGammaEngine eng = new JointLaserGammaEngine();
        long t = 1000L;
        JointLaserGammaEngine.StepResult rampRes = null;
        for (int i = 0; i < 12; i++) {
            double apl = 0.2 + i * 0.25;
            double p90 = 6.0 + i * 2.2;
            double p95 = 8.0 + i * 2.4;
            double p995 = 12.0 + i * 2.6;
            FrameMetrics m = makeMetrics(apl, p90, p95, p995, 0.45, false);
            rampRes = eng.step(m, t, true, 1000, cfg);
            t += 33L;
        }
        check("monotonic smooth ramp keeps oscillationRisk == 0 (no slowdown)",
                rampRes != null && rampRes.oscillationRisk == 0.0);

        JointLaserGammaEngine oscEng = new JointLaserGammaEngine();
        long ot = 2000L;
        JointLaserGammaEngine.StepResult oscRes = null;
        for (int i = 0; i < 12; i++) {
            boolean high = (i % 2) == 0;
            FrameMetrics m = makeMetrics(
                    high ? 0.85 : 0.45,
                    high ? 24.0 : 16.0,
                    high ? 28.0 : 19.0,
                    high ? 34.0 : 24.0,
                    0.75,
                    false);
            oscRes = oscEng.step(m, ot, true, 1000, cfg);
            ot += 33L;
        }
        check("alternating pan/dissolve micro-shimmer raises oscillationRisk",
                oscRes != null && oscRes.oscillationRisk >= 0.15);
        int dbBase = JointLaserGammaEngine.computeEffectiveLaserDeadband(380, 376, 1, false, 0.0);
        int dbDamped = JointLaserGammaEngine.computeEffectiveLaserDeadband(380, 376, 1, false, oscRes.oscillationRisk);
        check("oscillationRisk boosts reversing deadband against pan flicker",
                dbDamped > dbBase);

        FrameMetrics cutFrame = makeMetrics(12.0, 72.0, 80.0, 92.0, 0.1, true);
        oscEng.step(cutFrame, ot, true, 1000, cfg);
        FrameMetrics cutConfirm = makeMetrics(12.0, 72.0, 80.0, 92.0, 0.1, false);
        JointLaserGammaEngine.StepResult cutRes = oscEng.step(cutConfirm, ot + 33L, true, 1000, cfg);
        check("confirmed shot cut resets oscillationRisk to 0 immediately",
                cutRes.oscillationRisk == 0.0 && cutRes.fastCutActive);

        double lowLumaKnee = JointLaserGammaEngine.evaluateDynamicKneeForTest(0.036, 0.052, 0.15, 6.5);
        double broadHdrKnee = JointLaserGammaEngine.evaluateDynamicKneeForTest(0.24, 0.34, 0.20, 6.5);
        check("broad elevated highlight under high gain softens knee while low-luma punch stays high",
                lowLumaKnee > 0.89 && broadHdrKnee < 0.87);
    }

    private static void testOutputPumpSubFrameInterpolationAndExclusiveSync() {
        ConfigStore.Settings cfg = new ConfigStore.Settings();
        cfg.enabled = true;
        cfg.selectIrisSlot(ConfigStore.IRIS_F40);
        cfg.engineMode = ConfigStore.MODE_AUTO_NATIVE;

        JointLaserGammaEngine eng = new JointLaserGammaEngine();
        FrameMetrics mLow = makeMetrics(0.15, 9.0, 12.0, 20.0, 0.85, false);
        JointLaserGammaEngine.StepResult stepRes = eng.step(mLow, 1000L, true, 1000, cfg);

        final AtomicInteger lastApplied = new AtomicInteger(40);
        final List<Integer> laserCommits = new ArrayList<>();
        final List<Double> gainCommits = new ArrayList<>();
        final Object logLock = new Object();

        OutputPump pump = new OutputPump(new OutputPump.HardwareSink() {
            @Override
            public int getLastAppliedLaser() {
                return lastApplied.get();
            }

            @Override
            public boolean commitOrdered(
                    char[] lut,
                    int targetLaser,
                    ConfigStore.Settings c,
                    long leadMs,
                    double gain,
                    double knee,
                    int lensDispMode
            ) {
                synchronized (logLock) {
                    laserCommits.add(targetLaser);
                    gainCommits.add(gain);
                    lastApplied.set(targetLaser);
                    logLock.notifyAll();
                }
                return true;
            }
        }, 10L, null);
        pump.start();

        DynamicLutSolver.Result target52Res = JointLaserGammaEngine.solveLutForLaser(
                stepRes, 52, 1000, true, cfg, 0);
        pump.submitFrame(new OutputPump.FrameRequest(
                target52Res.lut,
                52,
                cfg,
                false,
                true,
                0L,
                target52Res.linearGain,
                target52Res.effectiveKnee,
                1000,
                true,
                0,
                stepRes));

        long waitStart = System.currentTimeMillis();
        synchronized (logLock) {
            while (laserCommits.size() < 2 && (System.currentTimeMillis() - waitStart) < 1000L) {
                try { logLock.wait(20L); } catch (InterruptedException ignored) { break; }
            }
        }
        boolean twoSubSteps = false;
        boolean matchedMidLut = false;
        synchronized (logLock) {
            twoSubSteps = (laserCommits.size() == 2 && laserCommits.get(0) == 46 && laserCommits.get(1) == 52);
            if (twoSubSteps) {
                DynamicLutSolver.Result expected46 = JointLaserGammaEngine.solveLutForLaser(
                        stepRes, 46, 1000, true, cfg, 0);
                matchedMidLut = Math.abs(gainCommits.get(0) - expected46.linearGain) < 0.01
                        && Math.abs(gainCommits.get(1) - target52Res.linearGain) < 0.01;
            }
            laserCommits.clear();
            gainCommits.clear();
        }
        check("OutputPump subdivides gradual ramp into midpoint + target with re-solved LUT",
                twoSubSteps && matchedMidLut);

        DynamicLutSolver.Result cut200Res = JointLaserGammaEngine.solveLutForLaser(
                stepRes, 200, 1000, true, cfg, 0);
        pump.submitFrame(new OutputPump.FrameRequest(
                cut200Res.lut, 200, cfg, true, false, 0L,
                cut200Res.linearGain, cut200Res.effectiveKnee, 1000, true, 0, stepRes));
        waitStart = System.currentTimeMillis();
        synchronized (logLock) {
            while (laserCommits.isEmpty() && (System.currentTimeMillis() - waitStart) < 1000L) {
                try { logLock.wait(20L); } catch (InterruptedException ignored) { break; }
            }
        }
        try { Thread.sleep(25L); } catch (InterruptedException ignored) {}
        boolean cutSingleCommit;
        synchronized (logLock) {
            cutSingleCommit = (laserCommits.size() == 1 && laserCommits.get(0) == 200);
            laserCommits.clear();
            gainCommits.clear();
        }
        check("OutputPump executes hard cut in a single atomic commit without interpolation delay",
                cutSingleCommit);

        final int[] exclSeq = { 0 };
        pump.submitFrame(new OutputPump.FrameRequest(
                target52Res.lut, 64, cfg, false, true, 0L,
                target52Res.linearGain, target52Res.effectiveKnee, 1000, true, 0, stepRes));
        pump.runExclusive(() -> {
            exclSeq[0] = 999;
            lastApplied.set(999);
        });
        try { Thread.sleep(25L); } catch (InterruptedException ignored) {}
        check("OutputPump runExclusive cancels stale pending async updates cleanly",
                exclSeq[0] == 999 && lastApplied.get() == 999);

        pump.shutdownAndAwait(500L);
    }

    private static void testSmoothRgbTrimBlendAndSeedKneePreservation() {
        double b60 = DynamicLutSolver.lowLaserTrimBlend(60);
        double b135 = DynamicLutSolver.lowLaserTrimBlend(135);
        double b180 = DynamicLutSolver.lowLaserTrimBlend(180);
        double b220 = DynamicLutSolver.lowLaserTrimBlend(220);
        double b250 = DynamicLutSolver.lowLaserTrimBlend(250);
        check("lowLaserTrimBlend smoothstep preserves endpoints and monotonic falloff",
                Math.abs(b60 - 1.0) < 1e-6
                        && Math.abs(b135 - 0.75) < 1e-6
                        && b135 > b180 && b180 > b220 && b220 > b250
                        && Math.abs(b250) < 1e-6);

        boolean smoothSlope = true;
        double prev = DynamicLutSolver.lowLaserTrimBlend(1);
        for (int l = 2; l <= 260; l++) {
            double cur = DynamicLutSolver.lowLaserTrimBlend(l);
            if (cur > prev + 1e-9 || Math.abs(prev - cur) > 0.015) {
                smoothSlope = false;
                break;
            }
            prev = cur;
        }
        check("lowLaserTrimBlend is C1-smooth across 60/135/250 without abrupt jumps", smoothSlope);

        ConfigStore.Settings cfg = new ConfigStore.Settings();
        cfg.enabled = true;
        cfg.selectIrisSlot(ConfigStore.IRIS_F40);
        cfg.engineMode = ConfigStore.MODE_AUTO_NATIVE;
        JointLaserGammaEngine eng = new JointLaserGammaEngine();
        eng.seedFromAppliedLaser(120, 1000, cfg, 0, 1000L, 0.80);
        FrameMetrics dark = makeMetrics(0.8, 14.0, 22.0, 26.0, 0.92, false);
        JointLaserGammaEngine.StepResult res = eng.step(dark, 1033L, true, 1000, cfg, 0);
        check("seedFromAppliedLaser preserves appliedKnee across FFTB handoff",
                res.lutResult.effectiveKnee < 0.84);
    }

    private static void testV211LaserStabilizationAndUnthrottledFftbTarget() {
        check("OutputPump sub-step interval fits inside 33ms control loop (<=15ms)",
                OutputPump.DEFAULT_SUB_STEP_INTERVAL_MS <= 15L);

        ConfigStore.Settings cfg = new ConfigStore.Settings();
        cfg.enabled = true;
        cfg.selectIrisSlot(ConfigStore.IRIS_F40);
        cfg.engineMode = ConfigStore.MODE_AUTO_NATIVE;

        // 1. After initial 350ms peak-cut settle, transient downward flicker inside 350..850ms is damped by 850ms peakDownTau
        JointLaserGammaEngine eng = new JointLaserGammaEngine();
        FrameMetrics dark = makeMetrics(0.3, 10.0, 14.0, 22.0, 0.92, false);
        eng.step(dark, 1000L, true, 1000, cfg);
        FrameMetrics litCut = makeMetrics(4.0, 42.0, 50.0, 60.0, 0.35, true);
        eng.step(litCut, 1040L, true, 1000, cfg);
        FrameMetrics litSteady = makeMetrics(4.0, 42.0, 50.0, 60.0, 0.35, false);
        JointLaserGammaEngine.StepResult at420ms = null;
        for (int i = 1; i <= 10; i++) {
            at420ms = eng.step(litSteady, 1040L + i * 40L, true, 1000, cfg);
        }
        FrameMetrics briefDip = makeMetrics(1.2, 22.0, 26.0, 32.0, 0.70, false);
        JointLaserGammaEngine.StepResult afterDip = eng.step(briefDip, 1480L, true, 1000, cfg);
        check("post-cut >350ms transient downward dip resists sudden laser collapse",
                at420ms != null && (at420ms.targetLaser - afterDip.targetLaser) <= 25);

        // 2. Unthrottled targetOpticalRatio exceeds 560ms-throttled targetLaser when seeded at floor=3
        JointLaserGammaEngine wakeEng = new JointLaserGammaEngine();
        wakeEng.seedFromAppliedLaser(3, 1000, cfg, 0, 2000L);
        FrameMetrics desertFade = makeMetrics(8.0, 38.0, 46.0, 58.0, 0.15, false);
        JointLaserGammaEngine.StepResult fadeStep = wakeEng.step(desertFade, 2033L, true, 1000, cfg);
        int unthrottledResume = DynamicLutSolver.opticalToLaser(
                fadeStep.targetOpticalRatio, 1000, fadeStep.effectiveFloorLaser, cfg.laserCurveMode, 0);
        check("FADING_IN unthrottled targetOpticalRatio climbs out of low-laser tint zone faster than seeded 560ms ramp",
                unthrottledResume > fadeStep.targetLaser + 150 && unthrottledResume > 300);

        // 3. Reversal deadband strengthens on mid/high laser without breaking 0-deadband low-laser ramps
        check("mid-laser reversal deadband suppresses chatter while low-laser monotonic remains 0",
                JointLaserGammaEngine.computeEffectiveLaserDeadband(300, 297, 1, false, 0.3) >= 4
                        && JointLaserGammaEngine.computeEffectiveLaserDeadband(80, 81, 1, false, 0.0) == 0);
    }

    private static void fillRect(byte[] buf, int strideW, int y0, int y1, int x0, int x1, int greyVal) {
        byte v = (byte) greyVal;
        for (int y = y0; y < y1; y++) {
            int rowBase = y * strideW;
            for (int x = x0; x < x1; x++) {
                int off = (rowBase + x) << 2;
                buf[off] = v;
                buf[off + 1] = v;
                buf[off + 2] = v;
            }
        }
    }
}
