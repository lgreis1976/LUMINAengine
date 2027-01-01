package com.xgimi.dynamicengine;

/**
 * Full-Frame Total Blackout (FFTB) state machine with Weber-Fechner smoothstep S-curve
 * fade-out to true hardware minimum (3/1000) before laser cutoff, and smooth fade-in
 * from 3/1000 on wake (never flashing 0 -> 1000 on bright cuts or white titles).
 *
 * State transitions:
 *   OPEN -> (N blank frames) -> FADING_OUT (log S-curve to hwMin=3) -> BLANKED (laser OFF)
 *   BLANKED -> (1st non-blank/subtitle frame, zero debounce!) -> OPEN laser at hwMin=3 -> FADING_IN -> OPEN
 *   FADING_OUT -> (any non-blank/subtitle frame) -> instant abort to FADING_IN -> OPEN
 */
public final class FftbEngine {

    public static final int ACTION_KEEP = 0;
    public static final int ACTION_CLOSE_LASER = 1;
    public static final int ACTION_OPEN_LASER = 2;
    public static final int ACTION_FADE_STEP = 3;

    public static final int STATE_OPEN = 0;
    public static final int STATE_FADING_OUT = 1;
    public static final int STATE_BLANKED = 2;
    public static final int STATE_FADING_IN = 3;

    private static final long STALE_FRAME_FAILSAFE_MS = 1500L;

    public static final class Step {
        public int action = ACTION_KEEP;
        public int state = STATE_OPEN;
        public int fadeBacklight = -1;
        public double fadeCompScale = 1.0; // Eases LUT compensation cleanly to/from identity during fade
        public boolean handoffToEngine;
        public boolean hardCutHandoff;
    }

    private int state = STATE_OPEN;
    private int consecutiveBlankFrames;
    private int fadeAbortConfirmFrames;
    private long lastValidFrameMs;

    private long fadeStartMs;
    private int fadeStartBl = 3;
    private int fadeTargetBl = 3;
    private int lastFadeBl = -1;
    private double fadeStartCompScale = 0.15;
    private double lastFadeCompScale = 1.0;

    public static int blackThresholdFor(int sensitivity) {
        switch (sensitivity) {
            case ConfigStore.FFTB_STRICT: return 4;
            case ConfigStore.FFTB_BALANCED: return 10;
            case ConfigStore.FFTB_AGGRESSIVE: return 22;
            default: return 16;
        }
    }

    public static int pixelLimitFor(int sensitivity) {
        switch (sensitivity) {
            case ConfigStore.FFTB_STRICT: return 0;
            case ConfigStore.FFTB_BALANCED: return 500;
            case ConfigStore.FFTB_AGGRESSIVE: return 6000;
            default: return 2000;
        }
    }

    public static int wakeThresholdFor(int sensitivity) {
        switch (sensitivity) {
            case ConfigStore.FFTB_STRICT: return 10;
            case ConfigStore.FFTB_BALANCED: return 18;
            case ConfigStore.FFTB_AGGRESSIVE: return 34;
            default: return 26;
        }
    }

    public static long fadeOutDurationMs(int fadeMode) {
        switch (fadeMode) {
            case ConfigStore.FFTB_FADE_INSTANT: return 0L;
            case ConfigStore.FFTB_FADE_FAST: return 300L;
            case ConfigStore.FFTB_FADE_SLOW: return 1200L;
            default: return 650L;
        }
    }

    public static long fadeInDurationMs(int fadeMode) {
        switch (fadeMode) {
            case ConfigStore.FFTB_FADE_INSTANT: return 0L;
            case ConfigStore.FFTB_FADE_FAST: return 200L;
            case ConfigStore.FFTB_FADE_SLOW: return 750L;
            default: return 450L;
        }
    }

    /**
     * Distinguishes an editorial hard cut from black directly into a lit scene or bright title card
     * from a gradual cinema fade-in or small subtitle on pure black.
     */
    public static boolean isHardBrightCut(FrameMetrics m) {
        if (m == null || !m.valid) return false;
        return m.linearAplPct >= 4.0
                || m.p95LumaPct >= 30.0
                || m.p95ChromaPct >= 48.0
                || (Math.max(m.p995LumaPct, m.p995ChromaPct) >= 62.0 && m.linearAplPct >= 0.8);
    }

    public boolean isLaserBlanked() { return state == STATE_BLANKED; }
    public boolean isOwningLaser() { return state != STATE_OPEN; }
    public int getState() { return state; }

    public String stateLabel() {
        switch (state) {
            case STATE_FADING_OUT: return "FADE-OUT";
            case STATE_BLANKED: return "OFF";
            case STATE_FADING_IN: return "FADE-IN";
            default: return "ARM";
        }
    }

    public void reset() {
        state = STATE_OPEN;
        consecutiveBlankFrames = 0;
        fadeAbortConfirmFrames = 0;
        lastValidFrameMs = 0L;
        fadeStartMs = 0L;
        fadeStartBl = 3;
        fadeTargetBl = 3;
        lastFadeBl = -1;
        fadeStartCompScale = 0.15;
        lastFadeCompScale = 1.0;
    }

    public Step evaluateWithFade(
            FrameMetrics m,
            long nowMs,
            int sensitivity,
            int requiredEntryFrames,
            int fadeMode,
            int currentBl,
            int hwMin,
            int resumeBl
    ) {
        Step out = new Step();
        int safeFloor = Math.max(1, hwMin);
        int safeCurBl = Math.max(safeFloor, currentBl);
        int safeResumeBl = Math.max(safeFloor, resumeBl);

        if (m == null || !m.valid || !m.pixelExact) {
            consecutiveBlankFrames = 0;
            if (state == STATE_BLANKED) {
                state = STATE_OPEN;
                out.action = ACTION_OPEN_LASER;
                out.state = state;
                out.fadeBacklight = safeResumeBl;
                out.handoffToEngine = true;
                return out;
            }
            if (state == STATE_FADING_OUT || state == STATE_FADING_IN) {
                state = STATE_OPEN;
                lastFadeBl = safeResumeBl;
                out.action = ACTION_FADE_STEP;
                out.state = state;
                out.fadeBacklight = safeResumeBl;
                out.fadeCompScale = 1.0;
                out.handoffToEngine = true;
                return out;
            }
            out.state = STATE_OPEN;
            return out;
        }

        lastValidFrameMs = m.timestampMs > 0 ? m.timestampMs : nowMs;

        int pixelLimit = pixelLimitFor(sensitivity);
        int wakeThresh = wakeThresholdFor(sensitivity);
        int hardWake = wakeThresh + 16;

        boolean frameIsBlank = !m.fastVetoTriggered
                && m.maxRgb <= hardWake
                && m.pixelsAboveThreshold <= pixelLimit;
        boolean borderlineFadeAbortOnly = (state == STATE_FADING_OUT)
                && !frameIsBlank
                && !m.fastVetoTriggered
                && m.maxRgb <= wakeThresh
                && m.pixelsAboveThreshold <= Math.max(pixelLimit * 2, pixelLimit + 400);

        long fadeOutMs = fadeOutDurationMs(fadeMode);
        long fadeInMs = fadeInDurationMs(fadeMode);

        if (borderlineFadeAbortOnly && fadeAbortConfirmFrames < 1) {
            fadeAbortConfirmFrames++;
            frameIsBlank = true;
        } else {
            fadeAbortConfirmFrames = 0;
        }

        // NON-BLANK FRAME (zero debounce wake!)
        if (!frameIsBlank) {
            consecutiveBlankFrames = 0;
            fadeAbortConfirmFrames = 0;
            boolean hardCutWake = isHardBrightCut(m);

            if (state == STATE_BLANKED) {
                if (!hardCutWake && fadeInMs > 0L && safeResumeBl > safeFloor) {
                    state = STATE_FADING_IN;
                    fadeStartMs = nowMs;
                    fadeStartBl = safeFloor;
                    fadeTargetBl = safeResumeBl;
                    lastFadeBl = safeFloor;
                    fadeStartCompScale = 0.35;
                    lastFadeCompScale = 0.35;
                    out.action = ACTION_OPEN_LASER;
                    out.state = state;
                    out.fadeBacklight = safeFloor;
                    out.fadeCompScale = 0.35;
                    return out;
                } else {
                    state = STATE_OPEN;
                    lastFadeBl = safeResumeBl;
                    lastFadeCompScale = 1.0;
                    out.action = ACTION_OPEN_LASER;
                    out.state = state;
                    out.fadeBacklight = safeResumeBl;
                    out.fadeCompScale = 1.0;
                    out.handoffToEngine = true;
                    out.hardCutHandoff = hardCutWake;
                    return out;
                }
            }

            if (state == STATE_FADING_OUT) {
                int curPos = (lastFadeBl >= safeFloor) ? lastFadeBl : safeCurBl;
                if (!hardCutWake && fadeInMs > 0L && safeResumeBl > curPos + 1) {
                    state = STATE_FADING_IN;
                    fadeStartMs = nowMs;
                    fadeStartBl = curPos;
                    fadeTargetBl = safeResumeBl;
                    // Preserve continuous LUT compensation from the exact abort point (never dip to 0.15..0.45!)
                    fadeStartCompScale = Math.max(0.45, Math.min(1.0, lastFadeCompScale));
                    lastFadeCompScale = fadeStartCompScale;
                    out.action = ACTION_FADE_STEP;
                    out.state = state;
                    out.fadeBacklight = curPos;
                    out.fadeCompScale = fadeStartCompScale;
                    return out;
                } else {
                    state = STATE_OPEN;
                    lastFadeBl = safeResumeBl;
                    lastFadeCompScale = 1.0;
                    out.action = ACTION_FADE_STEP;
                    out.state = state;
                    out.fadeBacklight = safeResumeBl;
                    out.fadeCompScale = 1.0;
                    out.handoffToEngine = true;
                    out.hardCutHandoff = hardCutWake;
                    return out;
                }
            }

            if (state == STATE_FADING_IN) {
                fadeTargetBl = Math.max(safeFloor, safeResumeBl);
                boolean fullBrightCut = m.linearAplPct >= 18.0
                        || Math.max(m.p95LumaPct, m.p95ChromaPct) >= 65.0
                        || Math.max(m.p995LumaPct, m.p995ChromaPct) >= 82.0;
                boolean hardCutAbort = hardCutWake
                        && (m.shotCutDetected || fullBrightCut || (nowMs - fadeStartMs) <= 120L);
                if (fadeInMs <= 0L || fadeTargetBl <= fadeStartBl || hardCutAbort) {
                    state = STATE_OPEN;
                    lastFadeBl = fadeTargetBl;
                    lastFadeCompScale = 1.0;
                    out.action = ACTION_FADE_STEP;
                    out.state = state;
                    out.fadeBacklight = fadeTargetBl;
                    out.fadeCompScale = 1.0;
                    out.handoffToEngine = true;
                    out.hardCutHandoff = hardCutWake;
                    return out;
                }
                double progress = clamp01((double) (nowMs - fadeStartMs) / (double) fadeInMs);
                double s = progress * progress * (3.0 - 2.0 * progress);
                int bl = interpPerceptual(fadeStartBl, fadeTargetBl, s);
                bl = Math.max(safeFloor, Math.min(fadeTargetBl, bl));
                lastFadeBl = bl;
                if (progress >= 1.0) {
                    state = STATE_OPEN;
                    lastFadeCompScale = 1.0;
                    out.action = ACTION_FADE_STEP;
                    out.state = state;
                    out.fadeBacklight = fadeTargetBl;
                    out.fadeCompScale = 1.0;
                    out.handoffToEngine = true;
                    return out;
                }
                out.action = ACTION_FADE_STEP;
                out.state = state;
                out.fadeBacklight = bl;
                out.fadeCompScale = fadeStartCompScale + (1.0 - fadeStartCompScale) * s;
                lastFadeCompScale = out.fadeCompScale;
                return out;
            }

            lastFadeCompScale = 1.0;
            out.state = STATE_OPEN;
            return out;
        }

        // BLANK FRAME
        if (consecutiveBlankFrames < 1000) {
            consecutiveBlankFrames++;
        }

        if (state == STATE_BLANKED) {
            out.state = STATE_BLANKED;
            return out;
        }

        if (state == STATE_FADING_IN) {
            int curPos = (lastFadeBl >= safeFloor) ? lastFadeBl : safeCurBl;
            consecutiveBlankFrames = 1;
            if (fadeOutMs <= 0L) {
                state = STATE_BLANKED;
                lastFadeBl = safeFloor;
                lastFadeCompScale = 0.0;
                out.action = ACTION_CLOSE_LASER;
                out.state = state;
                out.fadeBacklight = safeFloor;
                out.fadeCompScale = 0.0;
                return out;
            }
            state = STATE_FADING_OUT;
            fadeStartMs = nowMs;
            fadeStartBl = curPos;
            fadeTargetBl = safeFloor;
            fadeStartCompScale = Math.max(0.0, Math.min(1.0, lastFadeCompScale));
            long effRev = effectiveFadeOutMs(fadeOutMs, fadeStartBl, safeFloor);
            double pRev = (effRev > 0L) ? clamp01(75.0 / (double) effRev) : 1.0;
            double sRev = Math.pow(1.0 - pRev, 1.35);
            int blRev = interpPerceptual(safeFloor, fadeStartBl, sRev);
            blRev = Math.max(safeFloor, Math.min(fadeStartBl, blRev));
            lastFadeBl = blRev;
            lastFadeCompScale = fadeStartCompScale * sRev;
            out.action = ACTION_FADE_STEP;
            out.state = state;
            out.fadeBacklight = blRev;
            out.fadeCompScale = lastFadeCompScale;
            return out;
        }

        int entryNeeded = Math.max(1, requiredEntryFrames);
        if (state == STATE_OPEN) {
            if (consecutiveBlankFrames >= entryNeeded) {
                if (fadeOutMs <= 0L) {
                    state = STATE_BLANKED;
                    lastFadeBl = safeFloor;
                    lastFadeCompScale = 0.0;
                    out.action = ACTION_CLOSE_LASER;
                    out.state = state;
                    out.fadeBacklight = safeFloor;
                    out.fadeCompScale = 0.0;
                    return out;
                }
                state = STATE_FADING_OUT;
                fadeStartMs = nowMs;
                fadeStartBl = safeCurBl;
                fadeTargetBl = safeFloor;
                fadeStartCompScale = 1.0;
                long eff0 = effectiveFadeOutMs(fadeOutMs, fadeStartBl, safeFloor);
                double p0 = (eff0 > 0L) ? clamp01(75.0 / (double) eff0) : 1.0;
                double s0 = Math.pow(1.0 - p0, 1.35);
                int bl0 = interpPerceptual(safeFloor, fadeStartBl, s0);
                bl0 = Math.max(safeFloor, Math.min(fadeStartBl, bl0));
                lastFadeBl = bl0;
                lastFadeCompScale = fadeStartCompScale * s0;
                out.action = ACTION_FADE_STEP;
                out.state = state;
                out.fadeBacklight = bl0;
                out.fadeCompScale = lastFadeCompScale;
                return out;
            }
            out.state = STATE_OPEN;
            return out;
        }

        // FADING_OUT
        long effFadeMs = effectiveFadeOutMs(fadeOutMs, fadeStartBl, safeFloor);
        double progress = (effFadeMs > 0L)
                ? clamp01((double) (nowMs - fadeStartMs) / (double) effFadeMs)
                : 1.0;

        if (progress >= 1.0) {
            state = STATE_BLANKED;
            lastFadeBl = safeFloor;
            lastFadeCompScale = 0.0;
            out.action = ACTION_CLOSE_LASER;
            out.state = state;
            out.fadeBacklight = safeFloor;
            out.fadeCompScale = 0.0;
            return out;
        }

        double s = Math.pow(1.0 - progress, 1.35);
        int bl = interpPerceptual(safeFloor, fadeStartBl, s);
        bl = Math.max(safeFloor, Math.min(fadeStartBl, bl));
        lastFadeBl = bl;
        lastFadeCompScale = fadeStartCompScale * s;

        out.action = ACTION_FADE_STEP;
        out.state = state;
        out.fadeBacklight = bl;
        out.fadeCompScale = lastFadeCompScale;
        return out;
    }

    private static long effectiveFadeOutMs(long fadeOutMs, int fadeStartBl, int safeFloor) {
        if (fadeStartBl <= safeFloor) {
            return Math.min(fadeOutMs, 180L);
        } else if (fadeStartBl <= safeFloor * 4) {
            return Math.max(250L, Math.round(fadeOutMs * 0.55));
        }
        return fadeOutMs;
    }

    public int checkStaleFailsafe(long nowMs) {
        if ((state == STATE_BLANKED || state == STATE_FADING_OUT || state == STATE_FADING_IN)
                && lastValidFrameMs > 0
                && (nowMs - lastValidFrameMs) >= STALE_FRAME_FAILSAFE_MS) {
            boolean wasBlanked = (state == STATE_BLANKED);
            reset();
            return wasBlanked ? ACTION_OPEN_LASER : ACTION_FADE_STEP;
        }
        return ACTION_KEEP;
    }

    public static int interpPerceptual(int lo, int hi, double t) {
        if (hi <= lo) return lo;
        double tc = clamp01(t);
        if (lo >= 1) {
            double ratio = (double) hi / (double) lo;
            return (int) Math.round(lo * Math.pow(ratio, tc));
        }
        return (int) Math.round(lo + Math.pow(tc, 1.6) * (hi - lo));
    }

    private static double clamp01(double v) {
        return v < 0.0 ? 0.0 : (v > 1.0 ? 1.0 : v);
    }
}