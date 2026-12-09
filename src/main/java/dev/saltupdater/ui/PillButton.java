package dev.saltupdater.ui;

import javax.swing.JButton;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Insets;
import java.awt.RenderingHints;

/** 56px pill action used in the hero bar. */
public final class PillButton extends JButton {
    public enum Glyph {
        SETTINGS, REFRESH, CHECK, UPDATE
    }

    private final Theme theme;
    private final Glyph glyph;
    private final boolean primary;
    private int badge;

    public PillButton(String text, Theme theme, Glyph glyph, boolean primary) {
        super(text);
        this.theme = theme;
        this.glyph = glyph;
        this.primary = primary;
        setContentAreaFilled(false);
        setBorderPainted(false);
        setFocusPainted(false);
        setOpaque(false);
        setFont(theme.subtitle16);
        setForeground(primary ? Color.WHITE : theme.textBody);
        setMargin(new Insets(0, 22, 0, 22));
        setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        setPreferredSize(new Dimension(widthFor(text), 56));
    }

    public void setBadge(int count) {
        this.badge = Math.max(0, count);
        repaint();
    }

    private int widthFor(String value) {
        FontMetrics metrics = getFontMetrics(theme.subtitle16);
        return metrics.stringWidth(value) + 32 + 20 + 10 + 22;
    }

    @Override
    public Dimension getPreferredSize() {
        return new Dimension(widthFor(getText()), 56);
    }

    @Override
    public Dimension getMaximumSize() {
        return getPreferredSize();
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                    RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            int width = getWidth();
            int height = getHeight();
            boolean hover = getModel().isRollover();
            boolean pressed = getModel().isPressed();
            if (primary) {
                // Draw the drop shadow first; painting it after the gradient put a
                // translucent band across the lower half of the button in dark mode.
                g.setColor(theme.shadow);
                g.fillRoundRect(0, 6, width - 1, height - 1, 28, 28);
                g.setPaint(new GradientPaint(0, 0,
                        pressed ? theme.mix(theme.primaryFrom, Color.BLACK, 0.08)
                                : hover ? theme.mix(theme.primaryFrom, Color.WHITE, 0.06) : theme.primaryFrom,
                        width, height,
                        pressed ? theme.mix(theme.primaryTo, Color.BLACK, 0.08) : theme.primaryTo));
                g.fillRoundRect(0, 0, width - 1, height - 1, 28, 28);
            } else {
                g.setColor(hover ? theme.pillFillHover : theme.pillFill);
                g.fillRoundRect(0, 0, width - 1, height - 1, 28, 28);
                g.setColor(theme.border);
                g.drawRoundRect(0, 0, width - 1, height - 1, 28, 28);
            }
            Color iconColor = primary ? Color.WHITE : theme.textBody;
            int cx = 32;
            int cy = height / 2;
            switch (glyph) {
                case SETTINGS -> Icons.gear(g, cx, cy, 7, iconColor);
                case REFRESH -> Icons.refresh(g, cx, cy, 7, iconColor);
                case CHECK -> Icons.checklist(g, cx, cy, 7, iconColor);
                default -> Icons.refresh(g, cx, cy, 7, iconColor);
            }
            g.setFont(getFont());
            g.setColor(primary ? Color.WHITE : theme.textBody);
            FontMetrics metrics = g.getFontMetrics();
            g.drawString(getText(), 60, (height - metrics.getHeight()) / 2 + metrics.getAscent());
            if (badge > 0) {
                int bx = width - 15;
                int by = 2;
                g.setColor(Color.WHITE);
                g.fillOval(bx - 12, by - 2, 24, 24);
                g.setColor(theme.pink);
                g.fillOval(bx - 10, by, 20, 20);
                g.setFont(theme.badge11);
                String text = String.valueOf(badge);
                FontMetrics bm = g.getFontMetrics();
                g.setColor(Color.WHITE);
                g.drawString(text, bx - bm.stringWidth(text) / 2,
                        by + 10 + (bm.getAscent() - bm.getHeight() / 2));
            }
        } finally {
            g.dispose();
        }
    }
}
