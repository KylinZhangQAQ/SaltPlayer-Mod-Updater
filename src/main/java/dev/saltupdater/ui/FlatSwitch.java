package dev.saltupdater.ui;

import javax.swing.JToggleButton;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;

/** Material-style switch with a text label. */
public final class FlatSwitch extends JToggleButton {
    private final Theme theme;

    public FlatSwitch(String text, Theme theme) {
        super(text);
        this.theme = theme;
        setFont(theme.body);
        setForeground(theme.text);
        setOpaque(false);
        setContentAreaFilled(false);
        setBorderPainted(false);
        setFocusPainted(false);
        setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
    }

    @Override
    public Dimension getPreferredSize() {
        FontMetrics metrics = getFontMetrics(getFont());
        int width = 42 + 8 + metrics.stringWidth(getText()) + 4;
        int height = Math.max(24, metrics.getHeight() + 4);
        return new Dimension(width, height);
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            int trackWidth = 38;
            int trackHeight = 20;
            int y = (getHeight() - trackHeight) / 2;
            Color track = isSelected() ? theme.accent : theme.track;
            if (!isEnabled()) {
                track = theme.mix(track, theme.background, 0.55);
            }
            g.setColor(track);
            g.fillRoundRect(0, y, trackWidth, trackHeight, trackHeight, trackHeight);
            int knob = 14;
            int knobX = isSelected() ? trackWidth - knob - 3 : 3;
            g.setColor(isEnabled() ? Color.WHITE : theme.muted);
            g.fillOval(knobX, y + 3, knob, knob);
            g.setColor(isEnabled() ? theme.text : theme.muted);
            g.setFont(getFont());
            FontMetrics metrics = g.getFontMetrics();
            int textX = trackWidth + 8;
            int textY = (getHeight() - metrics.getHeight()) / 2 + metrics.getAscent();
            g.drawString(getText(), textX, textY);
        } finally {
            g.dispose();
        }
    }
}
