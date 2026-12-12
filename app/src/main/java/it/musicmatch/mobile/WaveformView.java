package it.musicmatch.mobile;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;

public class WaveformView extends View {
    private final Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint midLinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float[] peaks = new float[]{
            0.18f, 0.32f, 0.48f, 0.35f, 0.62f, 0.74f, 0.49f, 0.25f,
            0.41f, 0.78f, 0.88f, 0.64f, 0.37f, 0.52f, 0.80f, 0.55f,
            0.31f, 0.44f, 0.68f, 0.51f, 0.28f, 0.36f, 0.61f, 0.84f
    };

    public WaveformView(Context context, AttributeSet attrs) {
        super(context, attrs);
        barPaint.setStrokeCap(Paint.Cap.ROUND);
        barPaint.setColor(0xFF29E7FF);
        midLinePaint.setColor(0x1AFFFFFF);
        midLinePaint.setStrokeWidth(2f);
    }

    public void setBarColor(int color) {
        barPaint.setColor(color);
        invalidate();
    }

    public void setPeaks(float[] newPeaks) {
        if (newPeaks != null && newPeaks.length > 0) {
            this.peaks = newPeaks;
            invalidate();
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        float midY = h / 2f;

        canvas.drawLine(0f, midY, w, midY, midLinePaint);

        if (w <= 0f || h <= 0f || peaks == null || peaks.length == 0) return;
        float step = w / peaks.length;
        barPaint.setStrokeWidth(Math.max(4f, step * 0.52f));

        for (int i = 0; i < peaks.length; i++) {
            float x = i * step + step / 2f;
            float amp = Math.max(0.06f, Math.min(1.0f, peaks[i]));
            float halfH = amp * (midY * 0.9f);
            canvas.drawLine(x, midY - halfH, x, midY + halfH, barPaint);
        }
    }
}
