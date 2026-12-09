package dev.saltupdater.ui;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JScrollBar;
import javax.swing.JScrollPane;
import javax.swing.plaf.basic.BasicScrollBarUI;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;

/** Thin, rounded, trackless scrollbar matching the modern card UI. */
public final class ModernScrollBarUI extends BasicScrollBarUI {
    private final Theme theme;
    private final int thickness;

    public ModernScrollBarUI(Theme theme, int thickness) {
        this.theme = theme;
        this.thickness = thickness;
    }

    public static void apply(JScrollPane scroll, Theme theme) {
        if (scroll == null) {
            return;
        }
        scroll.setBorder(javax.swing.BorderFactory.createEmptyBorder());
        scroll.setOpaque(false);
        scroll.getViewport().setOpaque(false);
        style(scroll.getVerticalScrollBar(), theme);
        style(scroll.getHorizontalScrollBar(), theme);
    }

    private static void style(JScrollBar bar, Theme theme) {
        bar.setOpaque(false);
        ScrollSpec.configure(bar);
        bar.setUI(new ModernScrollBarUI(theme, 8));
        bar.setPreferredSize(new Dimension(8, 8));
    }

    @Override
    protected JButton createDecreaseButton(int orientation) {
        return zeroButton();
    }

    @Override
    protected JButton createIncreaseButton(int orientation) {
        return zeroButton();
    }

    private JButton zeroButton() {
        JButton button = new JButton();
        button.setPreferredSize(new Dimension(0, 0));
        button.setMinimumSize(new Dimension(0, 0));
        button.setMaximumSize(new Dimension(0, 0));
        button.setOpaque(false);
        button.setBorder(javax.swing.BorderFactory.createEmptyBorder());
        return button;
    }

    @Override
    protected void paintTrack(Graphics graphics, JComponent component, Rectangle bounds) {
        // Trackless: the card background is the track.
    }

    @Override
    protected void paintThumb(Graphics graphics, JComponent component, Rectangle bounds) {
        if (bounds.width <= 0 || bounds.height <= 0) {
            return;
        }
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            Color fill = isThumbRollover() ? theme.mix(theme.scroll, theme.muted, 0.65) : theme.scroll;
            g.setColor(fill);
            int inset = 2;
            g.fillRoundRect(bounds.x + inset, bounds.y + inset,
                    Math.max(1, bounds.width - inset * 2),
                    Math.max(1, bounds.height - inset * 2), 6, 6);
        } finally {
            g.dispose();
        }
    }
}
