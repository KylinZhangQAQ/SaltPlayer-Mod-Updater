package dev.saltupdater.ui;

import javax.swing.JLabel;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;

/** Small rounded source/status badge. */
public final class Badge extends JLabel {
    private final Color fill;
    private final Color foreground;

    public Badge(String text, Color fill, Color foreground, Theme theme) {
        super(text);
        this.fill = fill;
        this.foreground = foreground;
        setFont(theme.smallBold);
        setForeground(foreground);
        setOpaque(false);
    }

    @Override
    public Dimension getPreferredSize() {
        FontMetrics metrics = getFontMetrics(getFont());
        int width = metrics.stringWidth(getText()) + 16;
        int height = metrics.getHeight() + 5;
        return new Dimension(width, height);
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(fill);
            g.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 8, 8);
            g.setColor(foreground);
            g.setFont(getFont());
            FontMetrics metrics = g.getFontMetrics();
            int x = (getWidth() - metrics.stringWidth(getText())) / 2;
            int y = (getHeight() - metrics.getHeight()) / 2 + metrics.getAscent();
            g.drawString(getText(), x, y);
        } finally {
            g.dispose();
        }
    }
}
