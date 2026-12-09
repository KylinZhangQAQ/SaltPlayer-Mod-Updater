package dev.saltupdater.ui;

import javax.swing.JLabel;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;

/** Single-line label driven by the shared MarqueeAnimator. */
public final class MarqueeLabel extends JLabel {
    private static final int GAP = 28;

    private float offset;

    public MarqueeLabel() {
        setOpaque(false);
        setHorizontalAlignment(LEFT);
    }

    @Override
    public void addNotify() {
        super.addNotify();
        MarqueeAnimator.register(this);
    }

    @Override
    public void removeNotify() {
        MarqueeAnimator.unregister(this);
        super.removeNotify();
    }

    boolean isOverflowing() {
        return getWidth() > 0 && textWidth() > getWidth();
    }

    void advance(double pixels) {
        if (!isOverflowing() || pixels <= 0) {
            return;
        }
        offset += (float) pixels;
        int textWidth = textWidth();
        if (offset > textWidth + GAP) {
            offset = 0;
        }
        repaint();
    }

    @Override
    public java.awt.Dimension getPreferredSize() {
        return new java.awt.Dimension(0, lineHeight());
    }

    @Override
    public java.awt.Dimension getMaximumSize() {
        return new java.awt.Dimension(Integer.MAX_VALUE, lineHeight());
    }

    @Override
    public java.awt.Dimension getMinimumSize() {
        return new java.awt.Dimension(0, lineHeight());
    }

    private int lineHeight() {
        return getFont() == null ? 18 : getFontMetrics(getFont()).getHeight() + 2;
    }

    @Override
    public void setText(String text) {
        offset = 0;
        super.setText(text);
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        if (!isOverflowing()) {
            super.paintComponent(graphics);
            return;
        }
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                    RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setFont(getFont());
            g.setColor(getForeground());
            java.awt.FontMetrics metrics = g.getFontMetrics();
            int baseline = (getHeight() - metrics.getHeight()) / 2 + metrics.getAscent();
            int textWidth = textWidth();
            int x = -Math.round(offset);
            g.drawString(getText(), x, baseline);
            g.drawString(getText(), x + textWidth + GAP, baseline);
        } finally {
            g.dispose();
        }
    }

    int preferredTextWidth() {
        return textWidth();
    }

    private int textWidth() {
        if (getText() == null || getFont() == null) {
            return 0;
        }
        return getFontMetrics(getFont()).stringWidth(getText());
    }
}
