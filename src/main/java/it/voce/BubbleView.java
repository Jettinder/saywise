package it.voce;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.View;

/**
 * Minimal round dictation button.
 * IDLE: microphone glyph · RECORDING: live level bars · BUSY: three breathing dots.
 */
public class BubbleView extends View {
    public static final int IDLE = 0, RECORDING = 1, BUSY = 2;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final float d;
    private int state = IDLE;
    private float level, shown;
    private final float[] bars = new float[4];

    public BubbleView(Context c) {
        super(c);
        d = c.getResources().getDisplayMetrics().density;
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(1f * d);
        ring.setColor(0x26FFFFFF);
        ink.setColor(0xFFFFFFFF);
        ink.setStrokeCap(Paint.Cap.ROUND);
    }

    public void setState(int s) { if (state != s) { state = s; invalidate(); } }

    /** 0..1 microphone level, smoothed while drawing. */
    public void setLevel(float l) { level = Math.max(0f, Math.min(1f, l)); if (state == RECORDING) invalidate(); }

    @Override protected void onMeasure(int w, int h) {
        int size = Math.round(46 * d);
        setMeasuredDimension(size, size);
    }

    @Override protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight(), cx = w / 2f, cy = h / 2f, rad = Math.min(w, h) / 2f - d;
        fill.setColor(state == RECORDING ? 0xFFE5484D : 0xF2161616);
        c.drawCircle(cx, cy, rad, fill);
        c.drawCircle(cx, cy, rad, ring);

        if (state == IDLE) drawMic(c, cx, cy);
        else if (state == RECORDING) drawBars(c, cx, cy);
        else drawDots(c, cx, cy);
    }

    private void drawMic(Canvas c, float cx, float cy) {
        ink.setStyle(Paint.Style.FILL);
        float bw = 7f * d, bh = 12f * d, top = cy - 10f * d;
        r.set(cx - bw / 2, top, cx + bw / 2, top + bh);
        c.drawRoundRect(r, bw / 2, bw / 2, ink);
        ink.setStyle(Paint.Style.STROKE);
        ink.setStrokeWidth(1.8f * d);
        float aw = 12f * d;
        r.set(cx - aw / 2, top + 2f * d, cx + aw / 2, top + bh + 3.5f * d);
        c.drawArc(r, 20, 140, false, ink);
        c.drawLine(cx, top + bh + 3.5f * d, cx, top + bh + 7.5f * d, ink);
    }

    private void drawBars(Canvas c, float cx, float cy) {
        shown += (level - shown) * 0.35f;
        long t = SystemClock.uptimeMillis();
        ink.setStyle(Paint.Style.STROKE);
        ink.setStrokeWidth(3f * d);
        float gap = 5.5f * d, start = cx - gap * 1.5f;
        for (int i = 0; i < bars.length; i++) {
            float wobble = 0.55f + 0.45f * (float) Math.sin(t / 110.0 + i * 1.7);
            float target = 0.18f + shown * wobble;
            bars[i] += (target - bars[i]) * 0.4f;
            float half = Math.max(1.5f * d, bars[i] * 13f * d);
            float x = start + i * gap;
            c.drawLine(x, cy - half, x, cy + half, ink);
        }
        postInvalidateOnAnimation();
    }

    private void drawDots(Canvas c, float cx, float cy) {
        long t = SystemClock.uptimeMillis();
        ink.setStyle(Paint.Style.FILL);
        for (int i = -1; i <= 1; i++) {
            float a = 0.35f + 0.65f * (float) (0.5 + 0.5 * Math.sin(t / 160.0 - (i + 1) * 0.9));
            ink.setAlpha(Math.round(255 * a));
            c.drawCircle(cx + i * 6.5f * d, cy, 2.3f * d, ink);
        }
        ink.setAlpha(255);
        postInvalidateOnAnimation();
    }
}
