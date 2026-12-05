package com.carlaunchercp;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Square shortcut card: Radio, Musica BT, Musica, Telefono and Navigatore.
 *
 * <p>The key <em>is</em> the icon: there is no plate inside it, the glyph fills the whole width
 * of the button and only the name stays at the bottom, so the row reads from the driver's seat
 * without a second look. No caption under the name: the shortcut is the app it opens.</p>
 *
 * <p>The plate lights up only on the shortcut that owns the sound that is playing, so the
 * driver sees at a glance which source is on air instead of one key that is always lit.</p>
 */
public class TileView extends FrameLayout {

    private final int tint;
    private final ImageView iconView;
    private final TextView titleView;
    private boolean running;

    /**
     * @param accentColor colour of the key outline and of the lit plate; 0 keeps the theme accent.
     *                    Each shortcut gets its own colour so the row stays readable at a glance.
     */
    public TileView(Context context, ThemePalette theme, int accentColor) {
        super(context);
        this.tint = accentColor == 0 ? theme.accent : accentColor;

        setClickable(true);
        setFocusable(true);
        setBackground(background(false));
        Ui.pressScale(this);

        LinearLayout column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setGravity(Gravity.CENTER_HORIZONTAL);
        column.setPadding(Ui.dp(context, 4), Ui.dp(context, 5), Ui.dp(context, 4), Ui.dp(context, 10));

        // No icon plate: the glyph takes every pixel the name leaves, so it spans the whole
        // width of the key instead of sitting inside a small box.
        iconView = new ImageView(context);
        iconView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        column.addView(iconView, new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, 0, 1f));

        titleView = Ui.text(context, "", 21f, 0xFFF3F6FB, Ui.displayBold(context));
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        titleView.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        titleLp.topMargin = Ui.dp(context, 6);
        column.addView(titleView, titleLp);

        addView(column, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }

    private Drawable background(boolean highlighted) {
        Context c = getContext();
        if (highlighted) {
            return Ui.card(c, Ui.mix(tint, 0xFFFFFFFF, 0.20f), Ui.darken(tint, 0.34f),
                    22f, 0xE6FFFFFF, 2f, Ui.alpha(tint, 0x55));
        }
        return Ui.card(c, 0xFF161B23, 0xFF10141A, 22f, Ui.alpha(tint, 0x66),
                1.5f, Ui.alpha(tint, 0x33));
    }

    public void setData(int iconRes, CharSequence title) {
        iconView.setImageResource(iconRes);
        iconView.setImageTintList(null);
        titleView.setText(title);
    }

    /** Lights the plate of the shortcut whose app is playing, and dims it again when it stops. */
    public void setRunning(boolean running) {
        if (this.running == running) return;
        this.running = running;
        setBackground(background(running));
        titleView.setTextColor(running ? 0xFFFFFFFF : 0xFFF3F6FB);
    }
}
