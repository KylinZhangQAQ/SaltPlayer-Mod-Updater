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

/** 44px category chip. */
public final class FilterChip extends JButton {
    private final Theme theme;
    private boolean selected;

    public FilterChip(String text, Theme theme) {
        super(text);
        this.theme = theme;
        setContentAreaFilled(false);
        setBorderPainted(false);
        setFocusPainted(false);
        setOpaque(false);
        setFont(theme.sized(theme.body, 15f));
        setMargin(new Insets(0, 20, 0, 20));
        setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
    }

    private boolean hover;

    @Override
    public void addNotify() {
        super.addNotify();
        if (getMouseListeners().length == 0) {
            addMouseListener(new java.awt.event.MouseAdapter() {
                @Override
                public void mouseEntered(java.awt.event.MouseEvent event) {
                    hover = true;
                    repaint();
                }

                @Override
                public void mouseExited(java.awt.event.MouseEvent event) {
                    hover = false;
                    repaint();
                }
            });
        }
    }

    public void setSelectedChip(boolean selected) {
        this.selected = selected;
        repaint();
    }

    @Override
    public Dimension getPreferredSize() {
        FontMetrics metrics = getFontMetrics(getFont());
        return new Dimension(metrics.stringWidth(getText()) + 30, 44);
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                    RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            if (selected) {
                g.setPaint(new GradientPaint(0, 0, theme.chipFrom, getWidth(), getHeight(), theme.chipTo));
                g.fillRoundRect(0, 0, getWidth(), getHeight(), 22, 22);
            } else {
                g.setColor(hover ? theme.mix(theme.chipIdle, theme.chipFrom, 0.10) : theme.chipIdle);
                g.fillRoundRect(0, 0, getWidth(), getHeight(), 22, 22);
            }
            g.setFont(getFont());
            FontMetrics metrics = g.getFontMetrics();
            g.setColor(selected ? Color.WHITE : theme.chipText);
            g.drawString(getText(), (getWidth() - metrics.stringWidth(getText())) / 2,
                    (getHeight() - metrics.getHeight()) / 2 + metrics.getAscent());
        } finally {
            g.dispose();
        }
    }
}
