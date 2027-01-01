package com.xgimi.dynamicengine;

/**
 * Asynchronous hardware output pump decoupling capture/analysis from Binder I/O and
 * laser-before-LUT phase-lead sleeps, while subdividing gradual optical transitions
 * into ~55 Hz (18 ms) sub-frame steps with re-solved 12-bit gamma LUTs.
 */
public final class OutputPump {

    public static final long DEFAULT_SUB_STEP_INTERVAL_MS = 14L;
    private static final long SUB_STEP_PHASE_LEAD_MS = 6L;

    public interface HardwareSink {
        int getLastAppliedLaser();
        boolean commitOrdered(
                char[] lut,
                int targetLaser,
                ConfigStore.Settings cfg,
                long leadMs,
                double gain,
                double knee,
                int lensDispMode);
    }

    public static final class FrameRequest {
        public final char[] lut;
        public final int targetLaser;
        public final ConfigStore.Settings cfg;
        public final boolean fastCut;
        public final boolean interpolate;
        public final long leadMs;
        public final double gain;
        public final double knee;
        public final int ceilingLaser;
        public final boolean isHdr;
        public final int lensDispMode;
        public final JointLaserGammaEngine.StepResult jointRes;

        public FrameRequest(
                char[] lut,
                int targetLaser,
                ConfigStore.Settings cfg,
                boolean fastCut,
                boolean interpolate,
                long leadMs,
                double gain,
                double knee,
                int ceilingLaser,
                boolean isHdr,
                int lensDispMode,
                JointLaserGammaEngine.StepResult jointRes
        ) {
            this.lut = lut;
            this.targetLaser = targetLaser;
            this.cfg = cfg;
            this.fastCut = fastCut;
            this.interpolate = interpolate;
            this.leadMs = leadMs;
            this.gain = gain;
            this.knee = knee;
            this.ceilingLaser = ceilingLaser;
            this.isHdr = isHdr;
            this.lensDispMode = lensDispMode;
            this.jointRes = jointRes;
        }
    }

    private final HardwareSink sink;
    private final long subStepIntervalMs;
    private final Runnable threadInit;
    private final Object queueLock = new Object();
    private final Object execLock = new Object();

    private volatile boolean running = false;
    private volatile long generation = 0L;
    private FrameRequest pending = null;
    private Thread worker = null;

    public OutputPump(HardwareSink sink) {
        this(sink, DEFAULT_SUB_STEP_INTERVAL_MS, null);
    }

    public OutputPump(HardwareSink sink, long subStepIntervalMs, Runnable threadInit) {
        if (sink == null) throw new IllegalArgumentException("sink == null");
        this.sink = sink;
        this.subStepIntervalMs = Math.max(4L, subStepIntervalMs);
        this.threadInit = threadInit;
    }

    public void start() {
        synchronized (queueLock) {
            if (running) return;
            running = true;
            pending = null;
            worker = new Thread(this::pumpLoop, "DynOutputPump");
            worker.setDaemon(true);
            worker.start();
        }
    }

    /** Coalesces the latest steady-state target onto the pump thread (drops stale pending work). */
    public void submitFrame(FrameRequest req) {
        if (req == null) return;
        synchronized (queueLock) {
            if (!running) return;
            generation++;
            pending = req;
            queueLock.notifyAll();
        }
    }

    /** Cancels pending async updates and runs an exclusive hardware action serialized with the pump. */
    public void runExclusive(Runnable action) {
        if (action == null) return;
        synchronized (queueLock) {
            generation++;
            pending = null;
            queueLock.notifyAll();
        }
        synchronized (execLock) {
            action.run();
        }
    }

    public void shutdownAndAwait(long timeoutMs) {
        Thread w;
        synchronized (queueLock) {
            running = false;
            generation++;
            pending = null;
            queueLock.notifyAll();
            w = worker;
            worker = null;
        }
        if (w != null && w != Thread.currentThread()) {
            try {
                w.join(Math.max(0L, timeoutMs));
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void pumpLoop() {
        if (threadInit != null) {
            try { threadInit.run(); } catch (Throwable ignored) {}
        }
        while (true) {
            FrameRequest req;
            long myGen;
            synchronized (queueLock) {
                while (running && pending == null) {
                    try {
                        queueLock.wait();
                    } catch (InterruptedException ie) {
                        if (!running) return;
                    }
                }
                if (!running) return;
                req = pending;
                pending = null;
                myGen = generation;
            }
            executeFrameRequest(req, myGen);
        }
    }

    private void executeFrameRequest(FrameRequest req, long myGen) {
        boolean didSubStep = false;
        long subStepStartNs = 0L;

        synchronized (execLock) {
            if (!running || generation != myGen) return;
            int prevLaser = sink.getLastAppliedLaser();
            int delta = req.targetLaser - prevLaser;
            boolean canSubdivide = req.interpolate
                    && !req.fastCut
                    && prevLaser > 0
                    && req.jointRes != null
                    && Math.abs(delta) >= 2;
            if (canSubdivide) {
                int midLaser = prevLaser + (delta / 2);
                DynamicLutSolver.Result midRes = JointLaserGammaEngine.solveLutForLaser(
                        req.jointRes, midLaser, req.ceilingLaser, req.isHdr, req.cfg, req.lensDispMode);
                if (midRes != null && midRes.lut != null) {
                    subStepStartNs = System.nanoTime();
                    long subLeadMs = Math.min(req.leadMs, SUB_STEP_PHASE_LEAD_MS);
                    sink.commitOrdered(
                            midRes.lut,
                            midLaser,
                            req.cfg,
                            subLeadMs,
                            midRes.linearGain,
                            midRes.effectiveKnee,
                            req.lensDispMode);
                    didSubStep = true;
                }
            }
            if (!didSubStep) {
                sink.commitOrdered(
                        req.lut,
                        req.targetLaser,
                        req.cfg,
                        req.leadMs,
                        req.gain,
                        req.knee,
                        req.lensDispMode);
                return;
            }
        }

        long elapsedNs = Math.max(0L, System.nanoTime() - subStepStartNs);
        long waitNs = (subStepIntervalMs * 1_000_000L) - elapsedNs;
        if (waitNs > 1_000_000L) {
            long deadlineNs = System.nanoTime() + waitNs;
            synchronized (queueLock) {
                while (running && generation == myGen) {
                    long remNs = deadlineNs - System.nanoTime();
                    if (remNs <= 500_000L) break;
                    long remMs = remNs / 1_000_000L;
                    int remExtraNs = (int) (remNs % 1_000_000L);
                    try {
                        queueLock.wait(remMs, remExtraNs);
                    } catch (InterruptedException ie) {
                        break;
                    }
                }
            }
        }

        synchronized (execLock) {
            if (!running || generation != myGen) return;
            long finalLeadMs = Math.min(req.leadMs, SUB_STEP_PHASE_LEAD_MS);
            sink.commitOrdered(
                    req.lut,
                    req.targetLaser,
                    req.cfg,
                    finalLeadMs,
                    req.gain,
                    req.knee,
                    req.lensDispMode);
        }
    }
}
