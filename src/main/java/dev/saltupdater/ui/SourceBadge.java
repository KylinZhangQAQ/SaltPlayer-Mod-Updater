package dev.saltupdater.ui;

import javax.swing.JComponent;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;

/** Source badge with a small GitHub/Steam mark and a text label. */
public final class SourceBadge extends JComponent {
    public enum Kind {
        GITHUB,
        STEAM
    }

    private final Kind kind;
    private final String text;
    private final Theme theme;
    private final Color fill;

    public SourceBadge(Kind kind, String text, Theme theme) {
        this.kind = kind;
        this.text = text;
        this.theme = theme;
        this.fill = kind == Kind.GITHUB ? theme.accent
                : theme.dark ? new Color(0x66, 0x9C, 0xFF) : new Color(0x1B, 0x28, 0x38);
        setFont(theme.smallBold);
        setForeground(Color.WHITE);
    }

    @Override
    public Dimension getPreferredSize() {
        FontMetrics metrics = getFontMetrics(getFont());
        int content = 18 + 6 + metrics.stringWidth(text);
        return new Dimension(content + 22, Math.max(26, metrics.getHeight() + 8));
    }

    @Override
    public Dimension getMaximumSize() {
        return getPreferredSize();
    }

    @Override
    public Dimension getMinimumSize() {
        return getPreferredSize();
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                    RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setColor(fill);
            g.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 8, 8);
            int cy = getHeight() / 2;
            g.setColor(Color.WHITE);
            FontMetrics metrics = g.getFontMetrics();
            int contentWidth = 18 + 6 + metrics.stringWidth(text);
            int startX = (getWidth() - contentWidth) / 2;
            int iconX = startX - 5;
            g.translate(iconX, 0);
            g.setStroke(new BasicStroke(1.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            if (kind == Kind.GITHUB) {
                g.drawOval(5, cy - 8, 4, 4);
                g.drawOval(5, cy + 4, 4, 4);
                g.drawOval(13, cy - 2, 4, 4);
                g.drawLine(7, cy - 4, 7, cy + 4);
                g.drawLine(7, cy - 4, 13, cy);
                g.drawLine(7, cy + 4, 13, cy);
            } else {
                g.drawOval(5, cy - 6, 12, 12);
                g.drawOval(12, cy - 4, 4, 4);
                g.drawLine(6, cy + 4, 12, cy);
            }
            g.translate(-iconX, 0);
            g.setFont(getFont());
            metrics = g.getFontMetrics();
            int y = (getHeight() - metrics.getHeight()) / 2 + metrics.getAscent();
            g.drawString(text, startX + 18 + 6, y);
        } finally {
            g.dispose();
        }
    }
}
