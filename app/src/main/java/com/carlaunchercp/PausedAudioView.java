package com.carlaunchercp;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/**
 * The sign that says the sound is on hold: two pause bars breathing inside a soft halo that
 * keeps opening and fading. It replaces the dancing level bars of the header, which would say
 * the opposite — that something is playing — exactly while a call has stopped the music.
 */
public class PausedAudioView extends View {

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF bar = new RectF();
    private int accent = 0xFFFFFFFF;
    private boolean running = true;

    public PausedAudioView(Context context) {
        super(context);
        paint.setStyle(Paint.Style.FILL);
    }

    public void setAccent(int color) {
        accent = color;
        invalidate();
    }

    public void setRunning(boolean value) {
        if (running == value) return;
        running = value;
        invalidate();
        if (running) postInvalidateOnAnimation();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (running) postInvalidateOnAnimation();
    }

    @Override
    protected void onDetachedFromWindow() {
        running = false;
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        float cx = w / 2f;
        float cy = h / 2f;
        float base = Math.min(w, h);
        float radius = base * 0.32f;
        double seconds = System.nanoTime() / 1_000_000_000.0;

        // Halo: one ring every 2.2 s that grows and fades, so the sign reads as live.
        float phase = (float) ((seconds % 2.2) / 2.2);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(1f, base * 0.045f));
        paint.setColor(accent);
        paint.setAlpha((int) (0x5A * (1f - phase)));
        canvas.drawCircle(cx, cy, radius * 1.05f + radius * 0.55f * phase, paint);

        // Plate under the bars.
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(accent);
        paint.setAlpha(0x1F);
        canvas.drawCircle(cx, cy, radius * 1.04f, paint);

        // The two bars breathe slowly instead of dancing: the track is stopped, not playing.
        float breath = 0.5f + 0.5f * (float) Math.sin(seconds * 2.0);
        float barHeight = base * 0.30f + base * 0.04f * breath;
        float barWidth = Math.max(2f, base * 0.10f);
        float gap = base * 0.12f;
        paint.setColor(accent);
        paint.setAlpha(0xC8 + (int) (0x30 * breath));
        bar.set(cx - gap / 2f - barWidth, cy - barHeight / 2f,
                cx - gap / 2f, cy + barHeight / 2f);
        canvas.drawRoundRect(bar, barWidth / 2f, barWidth / 2f, paint);
        bar.set(cx + gap / 2f, cy - barHeight / 2f,
                cx + gap / 2f + barWidth, cy + barHeight / 2f);
        canvas.drawRoundRect(bar, barWidth / 2f, barWidth / 2f, paint);

        if (running) postInvalidateOnAnimation();
    }
}
