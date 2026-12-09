package dev.saltupdater.ui;

import javax.swing.JButton;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Insets;
import java.awt.RenderingHints;

/** 56px detail action button with a 20px vector glyph and 17px label. */
public final class DetailButton extends JButton {
    public enum Glyph {
        PLAY, TRASH
    }

    private final Theme theme;
    private final Glyph glyph;
    private final boolean primary;

    public DetailButton(String text, Theme theme, Glyph glyph, boolean primary) {
        super(text);
        this.theme = theme;
        this.glyph = glyph;
        this.primary = primary;
        setContentAreaFilled(false);
        setBorderPainted(false);
        setFocusPainted(false);
        setOpaque(false);
        setFont(theme.button);
        setForeground(primary ? Color.WHITE : theme.textBody);
        setMargin(new Insets(0, 0, 0, 0));
        setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        setPreferredSize(new Dimension(0, 56));
        setMinimumSize(new Dimension(0, 56));
        setMaximumSize(new Dimension(Integer.MAX_VALUE, 56));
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
            boolean enabled = isEnabled();
            boolean hover = enabled && getModel().isRollover();
            boolean pressed = enabled && getModel().isPressed();
            if (!enabled) {
                g.setComposite(java.awt.AlphaComposite.getInstance(
                        java.awt.AlphaComposite.SRC_OVER, 0.45f));
            }
            if (primary) {
                g.setPaint(new GradientPaint(0, 0,
                        pressed ? theme.mix(theme.primaryFrom, Color.BLACK, 0.08)
                                : hover ? theme.mix(theme.primaryFrom, Color.WHITE, 0.06)
                                : theme.primaryFrom,
                        width, height, pressed ? theme.mix(theme.primaryTo, Color.BLACK, 0.08)
                                : theme.primaryTo));
                g.fillRoundRect(0, 0, width - 1, height - 1, 28, 28);
            } else {
                g.setColor(hover ? theme.pillFillHover : theme.pillFill);
                g.fillRoundRect(0, 0, width - 1, height - 1, 28, 28);
                g.setColor(theme.border);
                g.drawRoundRect(0, 0, width - 1, height - 1, 28, 28);
            }
            Color content = primary ? Color.WHITE : theme.textBody;
            g.setFont(getFont());
            FontMetrics metrics = g.getFontMetrics();
            int textWidth = metrics.stringWidth(getText());
            int total = 20 + 10 + textWidth;
            int startX = Math.max(18, (width - total) / 2);
            int cy = height / 2;
            if (glyph == Glyph.PLAY) {
                Icons.play(g, startX + 6, cy, 7, content);
            } else {
                Icons.trash(g, startX + 10, cy, 8, content);
            }
            g.setColor(content);
            g.drawString(getText(), startX + 30,
                    cy + (metrics.getAscent() - metrics.getHeight() / 2));
        } finally {
            g.dispose();
        }
    }
}
