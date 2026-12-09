package dev.saltupdater.ui;

import javax.swing.JButton;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Insets;
import java.awt.RenderingHints;

/** Flat, rounded button that does not depend on the host look and feel. */
public final class FlatButton extends JButton {
    public enum Variant {
        PRIMARY,
        SECONDARY,
        GHOST,
        DANGER
    }

    private final Theme theme;
    private Variant variant;
    private int arc = 14;

    public FlatButton(String text, Theme theme, Variant variant) {
        super(text);
        this.theme = theme;
        this.variant = variant;
        setContentAreaFilled(false);
        setBorderPainted(false);
        setFocusPainted(false);
        setOpaque(false);
        setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        setFont(theme.bodyBold);
        setForeground(textColor());
        setMargin(new Insets(7, 14, 7, 14));
    }

    public void setVariant(Variant variant) {
        this.variant = variant;
        setForeground(textColor());
        repaint();
    }

    public void setArc(int arc) {
        this.arc = arc;
        repaint();
    }

    @Override
    public Dimension getPreferredSize() {
        FontMetrics metrics = getFontMetrics(getFont());
        Insets insets = getInsets();
        int width = metrics.stringWidth(getText()) + insets.left + insets.right + 8;
        int height = Math.max(32, metrics.getHeight() + insets.top + insets.bottom);
        return new Dimension(width, height);
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            Color background = background();
            if (variant == Variant.PRIMARY && isEnabled()) {
                Color start = getModel().isPressed()
                        ? theme.mix(theme.accent, Color.BLACK, 0.18)
                        : getModel().isRollover() ? theme.mix(theme.accent, Color.WHITE, 0.08)
                        : theme.accent;
                Color end = getModel().isPressed()
                        ? theme.mix(new Color(0x9B, 0x6C, 0xFF), Color.BLACK, 0.18)
                        : new Color(0x9B, 0x6C, 0xFF);
                g.setPaint(new java.awt.GradientPaint(0, 0, start,
                        getWidth(), getHeight(), end));
                g.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, arc, arc);
            } else if (background != null) {
                g.setColor(background);
                g.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, arc, arc);
            }
            if (variant == Variant.SECONDARY) {
                g.setColor(theme.border);
                g.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, arc, arc);
            }
            if (hasFocus()) {
                g.setColor(theme.alpha(theme.accent, 120));
                g.drawRoundRect(1, 1, getWidth() - 3, getHeight() - 3, arc, arc);
            }
            g.setFont(getFont());
            g.setColor(isEnabled() ? foreground() : theme.muted);
            FontMetrics metrics = g.getFontMetrics();
            String text = getText();
            int x = (getWidth() - metrics.stringWidth(text)) / 2;
            int y = (getHeight() - metrics.getHeight()) / 2 + metrics.getAscent();
            g.drawString(text, x, y);
        } finally {
            g.dispose();
        }
    }

    private Color background() {
        if (!isEnabled()) {
            return variant == Variant.GHOST ? null : theme.surfaceAlt;
        }
        boolean hover = getModel().isRollover();
        boolean pressed = getModel().isPressed();
        return switch (variant) {
            case PRIMARY -> pressed ? theme.mix(theme.accent, Color.BLACK, 0.18)
                    : hover ? theme.mix(theme.accent, Color.WHITE, 0.10) : theme.accent;
            case DANGER -> pressed ? theme.mix(theme.danger, Color.BLACK, 0.18)
                    : hover ? theme.mix(theme.danger, Color.WHITE, 0.10) : theme.danger;
            case SECONDARY -> pressed ? theme.border : hover ? theme.selection : theme.surfaceAlt;
            case GHOST -> pressed ? theme.selection : hover ? theme.surfaceAlt : null;
        };
    }

    private Color foreground() {
        return switch (variant) {
            case PRIMARY, DANGER -> Color.WHITE;
            case SECONDARY -> theme.text;
            case GHOST -> theme.muted;
        };
    }

    private Color textColor() {
        return foreground();
    }
}
