package com.carlaunchercp;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

import java.util.Random;

/**
 * Piccolo equalizzatore decorativo accanto all'orologio: la stessa animazione
 * dell'altra app di Jos, CarPlayer (la sua EqView), replicata fedelmente.
 *
 * <p>Cinque barre arrotondate che crescono dal centro: durante la riproduzione
 * ogni barra insegue un'altezza a caso scelta ogni 170 ms, con un movimento
 * morbido a circa 25 fotogrammi al secondo (costo trascurabile anche sulle
 * autoradio lente); da fermo le barre tornano basse e l'animazione si spegne.
 * Non analizza l'audio, quindi niente permesso microfono.</p>
 */
public class EqualizerBarsView extends View {

    private static final int BARS = 5;

    private final float[] current = new float[BARS];
    private final float[] target = new float[BARS];
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF bar = new RectF();
    private final Random random = new Random();
    private boolean running;
    private long nextPick = 0L;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            long now = System.currentTimeMillis();
            if (running) {
                if (now >= nextPick) {
                    for (int i = 0; i < BARS; i++) {
                        target[i] = 0.25f + random.nextFloat() * 0.75f;
                    }
                    nextPick = now + 170L;
                }
            } else {
                for (int i = 0; i < BARS; i++) target[i] = 0.15f;
            }
            boolean moving = false;
            for (int i = 0; i < BARS; i++) {
                float delta = target[i] - current[i];
                current[i] += delta * 0.28f;
                if (Math.abs(delta) > 0.01f) moving = true;
            }
            invalidate();
            if (isAttachedToWindow() && (running || moving)) postDelayed(this, 40L);
        }
    };

    public EqualizerBarsView(Context context) {
        super(context);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xFFFFFFFF);
        for (int i = 0; i < BARS; i++) {
            current[i] = 0.15f;
            target[i] = 0.15f;
        }
    }

    /** Colore del tema scelto, come in CarPlayer. */
    public void setAccent(int color) {
        paint.setColor(color);
        invalidate();
    }

    public void setRunning(boolean value) {
        if (running == value) return;
        running = value;
        removeCallbacks(tick);
        if (isAttachedToWindow()) post(tick);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (running) post(tick);
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(tick);
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth();
        float h = getHeight();
        if (w <= 0f || h <= 0f) return;

        // Stessa geometria di CarPlayer: barra e spazio larghi uguali.
        float barWidth = w / (BARS * 2 - 1);
        for (int i = 0; i < BARS; i++) {
            float level = Math.max(0.1f, Math.min(1f, current[i]));
            float barHeight = h * level;
            float left = i * barWidth * 2f;
            bar.set(left, (h - barHeight) / 2f, left + barWidth, (h + barHeight) / 2f);
            canvas.drawRoundRect(bar, barWidth / 2f, barWidth / 2f, paint);
        }
    }
}
