package com.xgimi.dynamicremote;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.view.View;

import java.util.Locale;

/**
 * Hardware-accelerated OLED dark-room graph rendering the live 256-pt 12-bit hardware LUT
 * (17 checkpoints 0..4095), Identity diagonal, Dynamic Knee guide (90% -> 78%),
 * and active Low-Laser R/G/B white-point trim split curves.
 */
public final class LutCurveView extends View {

    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint identityPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint kneePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint kneeTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint curvePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final Path mainPath = new Path();
    private final Path rPath = new Path();
    private final Path gPath = new Path();
    private final Path bPath = new Path();

    private final int[] curve17 = new int[RemoteProtocol.LUT_CURVE_POINTS];
    private double knee = 0.90;
    private int trimR = 0;
    private int trimG = 0;
    private int trimB = 0;
    private int appliedLaser = 1000;

    public LutCurveView(Context context) {
        super(context);
        float d = context.getResources().getDisplayMetrics().density;

        gridPaint.setStyle(Paint.Style.STROKE);
        gridPaint.setStrokeWidth(1f * d);
        gridPaint.setColor(Color.parseColor("#182232"));

        identityPaint.setStyle(Paint.Style.STROKE);
        identityPaint.setStrokeWidth(1.2f * d);
        identityPaint.setColor(Color.parseColor("#475569"));
        identityPaint.setPathEffect(new DashPathEffect(new float[]{ 5f * d, 5f * d }, 0f));

        kneePaint.setStyle(Paint.Style.STROKE);
        kneePaint.setStrokeWidth(1.2f * d);
        kneePaint.setColor(Color.parseColor("#90FBBF24"));
        kneePaint.setPathEffect(new DashPathEffect(new float[]{ 4f * d, 4f * d }, 0f));

        kneeTextPaint.setStyle(Paint.Style.FILL);
        kneeTextPaint.setColor(Color.parseColor("#FBBF24"));
        kneeTextPaint.setTextSize(10f * d);
        kneeTextPaint.setTypeface(Typeface.MONOSPACE);
        kneeTextPaint.setTextAlign(Paint.Align.RIGHT);

        curvePaint.setStyle(Paint.Style.STROKE);
        curvePaint.setStrokeWidth(2.4f * d);
        curvePaint.setStrokeCap(Paint.Cap.ROUND);
        curvePaint.setStrokeJoin(Paint.Join.ROUND);
        curvePaint.setColor(Color.parseColor("#22D3EE"));

        rPaint.setStyle(Paint.Style.STROKE);
        rPaint.setStrokeWidth(1.5f * d);
        rPaint.setColor(Color.parseColor("#CCFF2E63"));

        gPaint.setStyle(Paint.Style.STROKE);
        gPaint.setStrokeWidth(1.5f * d);
        gPaint.setColor(Color.parseColor("#CC2DD4BF"));

        bPaint.setStyle(Paint.Style.STROKE);
        bPaint.setStrokeWidth(1.5f * d);
        bPaint.setColor(Color.parseColor("#CC60A5FA"));

        dotPaint.setStyle(Paint.Style.FILL);
        dotPaint.setColor(Color.parseColor("#22D3EE"));

        for (int k = 0; k < RemoteProtocol.LUT_CURVE_POINTS; k++) {
            int idx = (k == RemoteProtocol.LUT_CURVE_POINTS - 1) ? 255 : (k * 16);
            curve17[k] = (int) Math.round((4095.0 * idx) / 255.0);
        }
    }

    public void updateCurve(int[] src17, double kneeNorm, int tr, int tg, int tb, int laser) {
        if (src17 != null && src17.length == RemoteProtocol.LUT_CURVE_POINTS) {
            System.arraycopy(src17, 0, curve17, 0, RemoteProtocol.LUT_CURVE_POINTS);
        }
        this.knee = Math.max(0.50, Math.min(1.0, kneeNorm));
        this.trimR = tr;
        this.trimG = tg;
        this.trimB = tb;
        this.appliedLaser = laser;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 8 || h <= 8) return;

        float d = getResources().getDisplayMetrics().density;
        float pad = 6f * d;
        float plotW = w - 2f * pad;
        float plotH = h - 2f * pad;

        // 25%, 50%, 75% subtle grid lines
        for (int g = 1; g <= 3; g++) {
            float f = g * 0.25f;
            float gy = pad + plotH * (1f - f);
            float gx = pad + plotW * f;
            canvas.drawLine(pad, gy, pad + plotW, gy, gridPaint);
            canvas.drawLine(gx, pad, gx, pad + plotH, gridPaint);
        }

        // Identity dashed diagonal
        canvas.drawLine(pad, pad + plotH, pad + plotW, pad, identityPaint);

        // Dynamic Knee guide line (90% -> 78%)
        float kneeY = (float) (pad + plotH * (1.0 - knee));
        canvas.drawLine(pad, kneeY, pad + plotW, kneeY, kneePaint);
        canvas.drawText(String.format(Locale.US, "KNEE %.0f%%", knee * 100.0),
                pad + plotW - 4f * d, kneeY + 12f * d, kneeTextPaint);

        // Optional per-channel RGB trim preview when active below 250/1000
        double blend = RemoteProtocol.lowLaserTrimBlend(appliedLaser);
        boolean showRgbSplit = (trimR != 0 || trimG != 0 || trimB != 0) && blend >= 0.01;
        if (showRgbSplit) {
            double gR = Math.max(0.5, 1.0 + (trimR / 100.0) * blend);
            double gG = Math.max(0.5, 1.0 + (trimG / 100.0) * blend);
            double gB = Math.max(0.5, 1.0 + (trimB / 100.0) * blend);
            double maxG = Math.max(1.0, Math.max(gR, Math.max(gG, gB)));
            buildScaledPath(rPath, gR / maxG, pad, plotW, plotH);
            buildScaledPath(gPath, gG / maxG, pad, plotW, plotH);
            buildScaledPath(bPath, gB / maxG, pad, plotW, plotH);
            canvas.drawPath(rPath, rPaint);
            canvas.drawPath(gPath, gPaint);
            canvas.drawPath(bPath, bPaint);
        }

        // Main 12-bit LUT curve
        buildScaledPath(mainPath, 1.0, pad, plotW, plotH);
        canvas.drawPath(mainPath, curvePaint);

        float dotR = 2.6f * d;
        int[] highlightPts = { 0, 1, 4, 8, 16 };
        for (int k : highlightPts) {
            float xNorm = (k == 16) ? 1f : ((k * 16f) / 255f);
            float yNorm = Math.min(1f, Math.max(0f, curve17[k] / 4095f));
            canvas.drawCircle(pad + xNorm * plotW, pad + (1f - yNorm) * plotH, dotR, dotPaint);
        }
    }

    private void buildScaledPath(Path out, double scale, float pad, float plotW, float plotH) {
        out.reset();
        for (int k = 0; k < RemoteProtocol.LUT_CURVE_POINTS; k++) {
            float xNorm = (k == RemoteProtocol.LUT_CURVE_POINTS - 1) ? 1f : ((k * 16f) / 255f);
            float yNorm = (float) Math.min(1.0, Math.max(0.0, (curve17[k] * scale) / 4095.0));
            float px = pad + xNorm * plotW;
            float py = pad + (1f - yNorm) * plotH;
            if (k == 0) out.moveTo(px, py);
            else out.lineTo(px, py);
        }
    }
}