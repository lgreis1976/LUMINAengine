package com.xgimi.dynamicengine;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Persistent configuration for LUMINAengine v2.0.
 * Stores per-Iris F-stop colorimeter calibration profiles (f/2.0, f/3.0, f/4.0, f/5.5, f/7.0,
 * and Dynamic Iris) with Measured Peak Nits, Native On/Off Contrast, and ANSI Contrast,
 * plus room geometry (16:9 diagonal & viewing distance) and manual dark-toe pull.
 * All hardware laser/LUT writes remain strictly RAM-only.
 */
public final class ConfigStore {
    private static final String PREFS_NAME = "dynamic_engine_prefs";
    private static final Object PREFS_LOCK = new Object();
    private static final AtomicInteger CHANGE_EPOCH = new AtomicInteger(1);

    public interface SettingsMutator {
        void mutate(Settings s);
    }

    /** Monotonic in-process configuration version counter for zero-I/O UI synchronization. */
    public static int getChangeEpoch() {
        return CHANGE_EPOCH.get();
    }

    public static final int MODE_AUTO_NATIVE = 0;
    public static final int MODE_AUTO = MODE_AUTO_NATIVE;
    public static final int MODE_AUTO_PLUS = 1;
    public static final int MODE_SUBTLE = 2;
    public static final int MODE_CINEMA = 3;
    public static final int MODE_DEEP = 4;
    public static final int MODE_COUNT = 5;

    public static boolean isAutoMode(int mode) {
        return mode == MODE_AUTO_NATIVE || mode == MODE_AUTO_PLUS;
    }

    public static final int IRIS_F20 = 0;
    public static final int IRIS_F30 = 1;
    public static final int IRIS_F40 = 2;
    public static final int IRIS_F55 = 3;
    public static final int IRIS_F70 = 4;
    public static final int IRIS_DYNAMIC = 5;
    public static final int IRIS_COUNT = 6;

    private static final int[] DEFAULT_IRIS_NITS = { 360, 310, 260, 215, 170, 350 };
    private static final int[] DEFAULT_IRIS_NATIVE_CR = { 2200, 3000, 3900, 4900, 6000, 6000 };
    private static final int[] DEFAULT_IRIS_ANSI_CR = { 600, 680, 760, 830, 900, 750 };

    public static final int SHADOW_OFF = 0;
    public static final int SHADOW_LOW = 1;
    public static final int SHADOW_MED = 2;
    public static final int SHADOW_HIGH = 3;

    public static final int LASER_CURVE_LINEAR = 0;
    public static final int LASER_CURVE_SOFT_DIODE = 1;
    public static final int LASER_CURVE_DEEP_DIODE = 2;

    public static final int FFTB_STRICT = 0;
    public static final int FFTB_BALANCED = 1;
    public static final int FFTB_VIDEO_BLACK = 2;
    public static final int FFTB_AGGRESSIVE = 3;

    public static final int FFTB_FADE_INSTANT = 0;
    public static final int FFTB_FADE_FAST = 1;
    public static final int FFTB_FADE_CINEMA = 2;
    public static final int FFTB_FADE_SLOW = 3;

    public static final int CAPTURE_POINT_MAIN = 0;
    public static final int CAPTURE_POINT_MAIN_MIB = 2;
    public static final int CAPTURE_POINT_MON_OUT = 6;

    private static final String KEY_ENABLED = "enabled";
    private static final String KEY_ENGINE_MODE = "engine_mode_v22";
    private static final String LEGACY_KEY_ENGINE_MODE_V21 = "engine_mode_v21";
    private static final String KEY_IRIS_MODE = "iris_mode_v21";
    private static final String KEY_DIMMING_FLOOR = "dimming_floor";
    private static final String KEY_LUT_COMP_ENABLED = "lut_comp_enabled";
    private static final String KEY_SHADOW_EXPANSION = "shadow_expansion";
    private static final String KEY_FFTB_ENABLED = "fftb_enabled";
    private static final String KEY_FFTB_SENSITIVITY = "fftb_sensitivity";
    private static final String KEY_FFTB_FADE_MODE = "fftb_fade_mode";
    private static final String KEY_SUBTITLE_MASK_PCT = "subtitle_mask_pct";
    private static final String KEY_HUD_ENABLED = "hud_enabled";
    private static final String KEY_LASER_CURVE_MODE = "laser_curve_mode";
    private static final String KEY_LOW_LASER_R = "low_laser_r_trim";
    private static final String KEY_LOW_LASER_G = "low_laser_g_trim";
    private static final String KEY_LOW_LASER_B = "low_laser_b_trim";
    private static final String KEY_SCREEN_INCHES = "screen_inches";
    private static final String KEY_VIEW_DIST_CM = "viewing_distance_cm";
    private static final String KEY_SIM_CONTRAST_TOE_PCT = "sim_contrast_toe_pct";

    public static final int DEFAULT_SCREEN_INCHES = 119;
    public static final int DEFAULT_VIEW_DIST_CM = 420;
    public static final int DEFAULT_SIM_CONTRAST_TOE_PCT = 20; // 0..30%

    private static final String KEY_PREFIX_PEAK_NITS = "iris_peak_nits_";
    private static final String KEY_PREFIX_NATIVE_CR = "iris_native_cr_";
    private static final String KEY_PREFIX_ANSI_CR = "iris_ansi_cr_";

    private static final String LEGACY_KEY_PEAK_NITS = "measured_peak_nits";
    private static final String LEGACY_KEY_NATIVE_CR = "native_contrast_ratio";

    private static final String KEY_HW_DIRTY_SESSION = "hw_dirty_session";
    private static final String KEY_HW_SAVED_CEILING = "hw_saved_ceiling_laser";
    private static final String KEY_HW_SAVED_LUMENS_MODE = "hw_saved_lumens_mode";
    private static final String KEY_HW_SAVED_SYS_LEVEL = "hw_saved_sys_level";

    public static final int[] DIMMING_FLOOR_STOPS = { 3, 15, 25, 45, 75, 120, 200 };
    public static final int[] SUBTITLE_MASK_STOPS = { 0, 10, 14, 18, 22, 25 };
    public static final int[] RGB_TRIM_STOPS = { -20, -16, -12, -10, -8, -6, -4, -2, 0, 2, 4, 6, 8, 10, 12, 16, 20 };
    public static final int[] SIM_TOE_STOPS = { 0, 5, 10, 15, 20, 25, 30 };

    public static final class Settings {
        public boolean enabled = false;
        public int engineMode = MODE_AUTO;
        public int irisMode = IRIS_F70;
        public int dimmingFloor = 25;
        public boolean lutCompensationEnabled = true;
        public int shadowExpansion = SHADOW_OFF;
        public int subtitleMaskPct = 14;
        public boolean fftbEnabled = true;
        public int fftbSensitivity = FFTB_VIDEO_BLACK;
        public int fftbFadeMode = FFTB_FADE_CINEMA;
        public boolean hudEnabled = true;
        public int laserCurveMode = LASER_CURVE_SOFT_DIODE;
        public int lowLaserRedTrimPct = 0;
        public int lowLaserGreenTrimPct = 0;
        public int lowLaserBlueTrimPct = 0;

        public int screenInches = DEFAULT_SCREEN_INCHES;
        public int viewingDistanceCm = DEFAULT_VIEW_DIST_CM;
        public int simContrastToePct = DEFAULT_SIM_CONTRAST_TOE_PCT; // 0..30%

        public int measuredPeakNits = 170;
        public int nativeContrastRatio = 6000;
        public int ansiContrastRatio = 900;

        public final int[] irisPeakNits = DEFAULT_IRIS_NITS.clone();
        public final int[] irisNativeCr = DEFAULT_IRIS_NATIVE_CR.clone();
        public final int[] irisAnsiCr = DEFAULT_IRIS_ANSI_CR.clone();

        public void selectIrisSlot(int nextIris) {
            saveActiveIntoCurrentIrisSlot();
            irisMode = clamp(nextIris, 0, IRIS_COUNT - 1);
            measuredPeakNits = irisPeakNits[irisMode];
            nativeContrastRatio = irisNativeCr[irisMode];
            ansiContrastRatio = irisAnsiCr[irisMode];
        }

        public void saveActiveIntoCurrentIrisSlot() {
            int slot = clamp(irisMode, 0, IRIS_COUNT - 1);
            measuredPeakNits = clamp(measuredPeakNits, 50, 600);
            nativeContrastRatio = clamp(nativeContrastRatio, 1000, 20000);
            ansiContrastRatio = clamp(ansiContrastRatio, 150, Math.min(1500, nativeContrastRatio - 100));
            irisPeakNits[slot] = measuredPeakNits;
            irisNativeCr[slot] = nativeContrastRatio;
            irisAnsiCr[slot] = ansiContrastRatio;
        }

        public void resetCurrentIrisSlotToDefaults() {
            int slot = clamp(irisMode, 0, IRIS_COUNT - 1);
            measuredPeakNits = DEFAULT_IRIS_NITS[slot];
            nativeContrastRatio = DEFAULT_IRIS_NATIVE_CR[slot];
            ansiContrastRatio = DEFAULT_IRIS_ANSI_CR[slot];
            irisPeakNits[slot] = measuredPeakNits;
            irisNativeCr[slot] = nativeContrastRatio;
            irisAnsiCr[slot] = ansiContrastRatio;
        }

        public Settings copy() {
            Settings s = new Settings();
            s.enabled = enabled;
            s.engineMode = engineMode;
            s.irisMode = irisMode;
            s.dimmingFloor = dimmingFloor;
            s.lutCompensationEnabled = lutCompensationEnabled;
            s.shadowExpansion = shadowExpansion;
            s.subtitleMaskPct = subtitleMaskPct;
            s.fftbEnabled = fftbEnabled;
            s.fftbSensitivity = fftbSensitivity;
            s.fftbFadeMode = fftbFadeMode;
            s.hudEnabled = hudEnabled;
            s.laserCurveMode = laserCurveMode;
            s.lowLaserRedTrimPct = lowLaserRedTrimPct;
            s.lowLaserGreenTrimPct = lowLaserGreenTrimPct;
            s.lowLaserBlueTrimPct = lowLaserBlueTrimPct;
            s.screenInches = screenInches;
            s.viewingDistanceCm = viewingDistanceCm;
            s.simContrastToePct = simContrastToePct;
            s.measuredPeakNits = measuredPeakNits;
            s.nativeContrastRatio = nativeContrastRatio;
            s.ansiContrastRatio = ansiContrastRatio;
            System.arraycopy(irisPeakNits, 0, s.irisPeakNits, 0, IRIS_COUNT);
            System.arraycopy(irisNativeCr, 0, s.irisNativeCr, 0, IRIS_COUNT);
            System.arraycopy(irisAnsiCr, 0, s.irisAnsiCr, 0, IRIS_COUNT);
            return s;
        }
    }

    private final SharedPreferences prefs;

    public ConfigStore(Context context) {
        this.prefs = context.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public Settings load() {
        synchronized (PREFS_LOCK) {
            return loadUnlocked();
        }
    }

    private Settings loadUnlocked() {
        Settings s = new Settings();
        s.enabled = prefs.getBoolean(KEY_ENABLED, false);
        if (prefs.contains(KEY_ENGINE_MODE)) {
            s.engineMode = clamp(prefs.getInt(KEY_ENGINE_MODE, MODE_AUTO_NATIVE), 0, MODE_COUNT - 1);
        } else if (prefs.contains(LEGACY_KEY_ENGINE_MODE_V21)) {
            int legacyMode = prefs.getInt(LEGACY_KEY_ENGINE_MODE_V21, 0);
            s.engineMode = (legacyMode <= 0) ? MODE_AUTO_NATIVE : clamp(legacyMode + 1, 0, MODE_COUNT - 1);
        } else {
            s.engineMode = MODE_AUTO_NATIVE;
        }
        s.irisMode = clamp(prefs.getInt(KEY_IRIS_MODE, IRIS_F70), 0, IRIS_COUNT - 1);
        s.dimmingFloor = clamp(prefs.getInt(KEY_DIMMING_FLOOR, 25), 3, 300);
        // 256-pt hardware LUT compensation stays permanently enabled in LUMINAengine v2.0
        s.lutCompensationEnabled = true;
        s.shadowExpansion = clamp(prefs.getInt(KEY_SHADOW_EXPANSION, SHADOW_OFF), SHADOW_OFF, SHADOW_HIGH);
        s.subtitleMaskPct = clamp(prefs.getInt(KEY_SUBTITLE_MASK_PCT, 14), 0, 25);
        s.fftbEnabled = prefs.getBoolean(KEY_FFTB_ENABLED, true);
        s.fftbSensitivity = clamp(prefs.getInt(KEY_FFTB_SENSITIVITY, FFTB_VIDEO_BLACK), FFTB_STRICT, FFTB_AGGRESSIVE);
        s.fftbFadeMode = clamp(prefs.getInt(KEY_FFTB_FADE_MODE, FFTB_FADE_CINEMA), FFTB_FADE_INSTANT, FFTB_FADE_SLOW);
        s.hudEnabled = prefs.getBoolean(KEY_HUD_ENABLED, true);
        s.laserCurveMode = clamp(prefs.getInt(KEY_LASER_CURVE_MODE, LASER_CURVE_SOFT_DIODE),
                LASER_CURVE_LINEAR, LASER_CURVE_DEEP_DIODE);
        s.lowLaserRedTrimPct = clamp(prefs.getInt(KEY_LOW_LASER_R, 0), -20, 20);
        s.lowLaserGreenTrimPct = clamp(prefs.getInt(KEY_LOW_LASER_G, 0), -20, 20);
        s.lowLaserBlueTrimPct = clamp(prefs.getInt(KEY_LOW_LASER_B, 0), -20, 20);
        s.screenInches = clamp(prefs.getInt(KEY_SCREEN_INCHES, DEFAULT_SCREEN_INCHES), 40, 250);
        s.viewingDistanceCm = clamp(prefs.getInt(KEY_VIEW_DIST_CM, DEFAULT_VIEW_DIST_CM), 100, 1000);
        s.simContrastToePct = clamp(prefs.getInt(KEY_SIM_CONTRAST_TOE_PCT, DEFAULT_SIM_CONTRAST_TOE_PCT), 0, 30);

        for (int i = 0; i < IRIS_COUNT; i++) {
            int defNits = DEFAULT_IRIS_NITS[i];
            int defCr = DEFAULT_IRIS_NATIVE_CR[i];
            if (i == IRIS_F70 && !prefs.contains(KEY_PREFIX_PEAK_NITS + i)) {
                defNits = prefs.getInt(LEGACY_KEY_PEAK_NITS, defNits);
                defCr = prefs.getInt(LEGACY_KEY_NATIVE_CR, defCr);
            }
            s.irisPeakNits[i] = clamp(prefs.getInt(KEY_PREFIX_PEAK_NITS + i, defNits), 50, 600);
            s.irisNativeCr[i] = clamp(prefs.getInt(KEY_PREFIX_NATIVE_CR + i, defCr), 1000, 20000);
            s.irisAnsiCr[i] = clamp(prefs.getInt(KEY_PREFIX_ANSI_CR + i, DEFAULT_IRIS_ANSI_CR[i]),
                    150, Math.min(1500, s.irisNativeCr[i] - 100));
        }

        s.measuredPeakNits = s.irisPeakNits[s.irisMode];
        s.nativeContrastRatio = s.irisNativeCr[s.irisMode];
        s.ansiContrastRatio = s.irisAnsiCr[s.irisMode];
        return s;
    }

    public Settings update(SettingsMutator mutator) {
        synchronized (PREFS_LOCK) {
            Settings s = loadUnlocked();
            mutator.mutate(s);
            saveUnlocked(s);
            return s;
        }
    }

    public void save(Settings s) {
        synchronized (PREFS_LOCK) {
            saveUnlocked(s);
        }
    }

    private void saveUnlocked(Settings s) {
        s.lutCompensationEnabled = true;
        s.saveActiveIntoCurrentIrisSlot();
        SharedPreferences.Editor ed = prefs.edit()
                .putBoolean(KEY_ENABLED, s.enabled)
                .putInt(KEY_ENGINE_MODE, clamp(s.engineMode, 0, MODE_COUNT - 1))
                .putInt(KEY_IRIS_MODE, clamp(s.irisMode, 0, IRIS_COUNT - 1))
                .putInt(KEY_DIMMING_FLOOR, clamp(s.dimmingFloor, 3, 300))
                .putBoolean(KEY_LUT_COMP_ENABLED, true)
                .putInt(KEY_SHADOW_EXPANSION, clamp(s.shadowExpansion, SHADOW_OFF, SHADOW_HIGH))
                .putInt(KEY_SUBTITLE_MASK_PCT, clamp(s.subtitleMaskPct, 0, 25))
                .putBoolean(KEY_FFTB_ENABLED, s.fftbEnabled)
                .putInt(KEY_FFTB_SENSITIVITY, clamp(s.fftbSensitivity, FFTB_STRICT, FFTB_AGGRESSIVE))
                .putInt(KEY_FFTB_FADE_MODE, clamp(s.fftbFadeMode, FFTB_FADE_INSTANT, FFTB_FADE_SLOW))
                .putBoolean(KEY_HUD_ENABLED, s.hudEnabled)
                .putInt(KEY_LASER_CURVE_MODE, clamp(s.laserCurveMode, LASER_CURVE_LINEAR, LASER_CURVE_DEEP_DIODE))
                .putInt(KEY_LOW_LASER_R, clamp(s.lowLaserRedTrimPct, -20, 20))
                .putInt(KEY_LOW_LASER_G, clamp(s.lowLaserGreenTrimPct, -20, 20))
                .putInt(KEY_LOW_LASER_B, clamp(s.lowLaserBlueTrimPct, -20, 20))
                .putInt(KEY_SCREEN_INCHES, clamp(s.screenInches, 40, 250))
                .putInt(KEY_VIEW_DIST_CM, clamp(s.viewingDistanceCm, 100, 1000))
                .putInt(KEY_SIM_CONTRAST_TOE_PCT, clamp(s.simContrastToePct, 0, 30));

        for (int i = 0; i < IRIS_COUNT; i++) {
            ed.putInt(KEY_PREFIX_PEAK_NITS + i, clamp(s.irisPeakNits[i], 50, 600));
            ed.putInt(KEY_PREFIX_NATIVE_CR + i, clamp(s.irisNativeCr[i], 1000, 20000));
            ed.putInt(KEY_PREFIX_ANSI_CR + i, clamp(s.irisAnsiCr[i], 150, Math.min(1500, s.irisNativeCr[i] - 100)));
        }
        ed.apply();
        CHANGE_EPOCH.incrementAndGet();
    }

    public void markHardwareSessionActive(int ceilingLaser, int lumensMode, int sysLevel) {
        synchronized (PREFS_LOCK) {
            prefs.edit()
                    .putBoolean(KEY_HW_DIRTY_SESSION, true)
                    .putInt(KEY_HW_SAVED_CEILING, clamp(ceilingLaser, 100, 1000))
                    .putInt(KEY_HW_SAVED_LUMENS_MODE, lumensMode)
                    .putInt(KEY_HW_SAVED_SYS_LEVEL, sysLevel)
                    .commit();
        }
    }

    public void markHardwareSessionClean() {
        synchronized (PREFS_LOCK) {
            if (prefs.getBoolean(KEY_HW_DIRTY_SESSION, false)) {
                prefs.edit().putBoolean(KEY_HW_DIRTY_SESSION, false).commit();
            }
        }
    }

    public boolean isHardwareSessionDirty() {
        synchronized (PREFS_LOCK) {
            return prefs.getBoolean(KEY_HW_DIRTY_SESSION, false);
        }
    }

    public int getSavedCeilingLaser(int fallback) {
        synchronized (PREFS_LOCK) {
            return clamp(prefs.getInt(KEY_HW_SAVED_CEILING, fallback), 100, 1000);
        }
    }

    public int getSavedLumensMode() {
        synchronized (PREFS_LOCK) {
            return prefs.getInt(KEY_HW_SAVED_LUMENS_MODE, -1);
        }
    }

    public int getSavedSysLevel() {
        synchronized (PREFS_LOCK) {
            return prefs.getInt(KEY_HW_SAVED_SYS_LEVEL, -1);
        }
    }

    public static String irisLabel(int irisMode) {
        switch (irisMode) {
            case IRIS_F20: return "f/2.0";
            case IRIS_F30: return "f/3.0";
            case IRIS_F40: return "f/4.0";
            case IRIS_F55: return "f/5.5";
            case IRIS_DYNAMIC: return "Dynamic Mode";
            default: return "f/7.0";
        }
    }

    public static String engineModeLabel(int mode) {
        switch (mode) {
            case MODE_AUTO_PLUS: return "Auto+ (Dynamic Pop)";
            case MODE_SUBTLE: return "Manual Subtle (3.5x)";
            case MODE_CINEMA: return "Manual Cinema (5x)";
            case MODE_DEEP: return "Manual Deep (7x)";
            default: return "Auto Native (0-Clip)";
        }
    }

    public static double manualMaxGainForMode(int mode) {
        switch (mode) {
            case MODE_SUBTLE: return 3.5;
            case MODE_DEEP: return 7.0;
            default: return 5.0;
        }
    }

    public static int defaultNitsForIris(int irisMode) {
        return DEFAULT_IRIS_NITS[clamp(irisMode, 0, IRIS_COUNT - 1)];
    }

    public static int defaultNativeCrForIris(int irisMode) {
        return DEFAULT_IRIS_NATIVE_CR[clamp(irisMode, 0, IRIS_COUNT - 1)];
    }

    public static int defaultAnsiCrForIris(int irisMode) {
        return DEFAULT_IRIS_ANSI_CR[clamp(irisMode, 0, IRIS_COUNT - 1)];
    }

    public static String laserCurveLabel(int mode) {
        switch (mode) {
            case LASER_CURVE_LINEAR: return "Linear";
            case LASER_CURVE_DEEP_DIODE: return "Diode Deep";
            default: return "Diode Soft";
        }
    }

    public static String shadowLabel(int level) {
        switch (level) {
            case SHADOW_OFF: return "Off";
            case SHADOW_MED: return "Med";
            case SHADOW_HIGH: return "High";
            default: return "Low";
        }
    }

    public static String fftbSensLabel(int s) {
        switch (s) {
            case FFTB_STRICT: return "Strict";
            case FFTB_BALANCED: return "Balanced";
            case FFTB_AGGRESSIVE: return "Aggressive";
            default: return "Video Black";
        }
    }

    public static String fftbFadeLabel(int f) {
        switch (f) {
            case FFTB_FADE_INSTANT: return "Instant";
            case FFTB_FADE_FAST: return "Fast";
            case FFTB_FADE_SLOW: return "Slow";
            default: return "Cinema";
        }
    }

    public static int stepModulo(int cur, int count, int dir) {
        if (count <= 1) return 0;
        int c = ((cur % count) + count) % count;
        return (dir >= 0) ? ((c + 1) % count) : ((c + count - 1) % count);
    }

    public static int stepInCycle(int cur, int[] vals, int dir) {
        if (dir >= 0) {
            for (int i = 0; i < vals.length; i++) {
                if (cur <= vals[i]) {
                    return vals[(i + 1) % vals.length];
                }
            }
            return vals[0];
        } else {
            for (int i = vals.length - 1; i >= 0; i--) {
                if (cur >= vals[i]) {
                    return vals[(i + vals.length - 1) % vals.length];
                }
            }
            return vals[vals.length - 1];
        }
    }

    public static int stepPeakNits(int cur, int dir) {
        int next = cur + (dir >= 0 ? 5 : -5);
        if (next > 600) return 50;
        if (next < 50) return 600;
        return next;
    }

    public static int stepContrastRatio(int cur, int dir) {
        int next = cur + (dir >= 0 ? 250 : -250);
        if (next > 20000) return 1000;
        if (next < 1000) return 20000;
        return next;
    }

    public static int stepAnsiContrast(int cur, int dir, int maxNativeCr) {
        int hi = Math.min(1500, Math.max(300, maxNativeCr - 100));
        int next = cur + (dir >= 0 ? 25 : -25);
        if (next > hi) return 150;
        if (next < 150) return hi;
        return next;
    }

    public static int stepScreenInches(int cur, int dir) {
        int next = cur + (dir >= 0 ? 5 : -5);
        if (next > 250) return 40;
        if (next < 40) return 250;
        return next;
    }

    public static int stepViewingDistanceCm(int cur, int dir) {
        int next = cur + (dir >= 0 ? 10 : -10);
        if (next > 1000) return 100;
        if (next < 100) return 1000;
        return next;
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}