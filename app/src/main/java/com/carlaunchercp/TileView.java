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
 * Square shortcut card: Radio, Musica, second music app, Telefono and Navigatore.
 *
 * <p>The key <em>is</em> the icon: there is no plate inside it any more, the glyph fills the whole
 * width of the button and only the caption stays at the bottom, so the row reads from the
 * driver's seat without a second look.</p>
 */
public class TileView extends FrameLayout {

    private final ThemePalette theme;
    private final int tint;
    private final boolean primary;
    private final ImageView iconView;
    private final TextView titleView;
    private final TextView subtitleView;

    public TileView(Context context, ThemePalette theme, boolean primary) {
        this(context, theme, primary, 0);
    }

    /**
     * @param accentColor colour of the key outline; 0 keeps the theme accent. Each shortcut gets
     *                    its own colour so the row stays readable at a glance while driving.
     */
    public TileView(Context context, ThemePalette theme, boolean primary, int accentColor) {
        super(context);
        this.theme = theme;
        this.primary = primary;
        this.tint = accentColor == 0 ? theme.accent : accentColor;

        setClickable(true);
        setFocusable(true);
        setBackground(background(primary));
        Ui.pressScale(this);

        LinearLayout column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setGravity(Gravity.CENTER_HORIZONTAL);
        column.setPadding(Ui.dp(context, 4), Ui.dp(context, 5), Ui.dp(context, 4), Ui.dp(context, 7));

        // No icon plate: the glyph takes every pixel the caption leaves, so it spans the whole
        // width of the key instead of sitting inside a small box.
        iconView = new ImageView(context);
        iconView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        column.addView(iconView, new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, 0, 1f));

        titleView = Ui.text(context, "", 21f,
                primary ? 0xFFFFFFFF : 0xFFF3F6FB, Ui.displayBold(context));
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        titleView.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        titleLp.topMargin = Ui.dp(context, 3);
        column.addView(titleView, titleLp);

        subtitleView = Ui.text(context, "", 13f,
                primary ? 0xD9FFFFFF : 0xFF9AA4B4, Ui.medium(context));
        subtitleView.setSingleLine(true);
        subtitleView.setEllipsize(TextUtils.TruncateAt.END);
        subtitleView.setGravity(Gravity.CENTER);
        column.addView(subtitleView, new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        addView(column, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }

    private Drawable background(boolean primary) {
        Context c = getContext();
        if (primary) {
            return Ui.card(c, Ui.mix(tint, 0xFFFFFFFF, 0.12f), Ui.darken(tint, 0.28f),
                    22f, 0x40FFFFFF, 1f, 0x33FFFFFF);
        }
        return Ui.card(c, 0xFF161B23, 0xFF10141A, 22f, Ui.alpha(tint, 0x66),
                1.5f, Ui.alpha(tint, 0x33));
    }

    public void setData(int iconRes, CharSequence title, CharSequence subtitle) {
        iconView.setImageResource(iconRes);
        iconView.setImageTintList(null);
        titleView.setText(title);
        subtitleView.setText(subtitle);
    }

    public void setSubtitle(CharSequence subtitle) {
        subtitleView.setText(subtitle);
    }
}
