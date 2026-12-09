package dev.saltupdater.ui;

import javax.swing.JPanel;
import java.awt.Color;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;

/** Rounded card surface; content is added normally. */
public class RoundedPanel extends JPanel {
    private final int radius;
    private Color fill;
    private Color stroke;
    private boolean hideTopBorder;
    private boolean squareTopLeft;
    private int hideTopBorderWidth = Integer.MAX_VALUE;

    public RoundedPanel(int radius, Color fill, Color stroke) {
        this.radius = radius;
        this.fill = fill;
        this.stroke = stroke;
        setOpaque(false);
    }

    public void setFill(Color fill) {
        this.fill = fill;
        repaint();
    }

    public void setHideTopBorderWidth(int width) {
        this.hideTopBorderWidth = Math.max(0, width);
        repaint();
    }

    public void setSquareTopLeft(boolean squareTopLeft) {
        this.squareTopLeft = squareTopLeft;
        repaint();
    }

    public void setHideTopBorder(boolean hideTopBorder) {
        this.hideTopBorder = hideTopBorder;
        repaint();
    }

    public void setStroke(Color stroke) {
        this.stroke = stroke;
        repaint();
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int width = getWidth();
            int height = getHeight();
            if (fill != null) {
                g.setColor(fill);
                g.fillRoundRect(0, 0, width - 1, height - 1, radius, radius);
            }
            if (stroke != null) {
                g.setColor(stroke);
                g.drawRoundRect(0, 0, width - 1, height - 1, radius, radius);
                if (hideTopBorder && fill != null) {
                    g.setColor(fill);
                    int hideWidth = Math.min(width, hideTopBorderWidth);
                    g.fillRect(radius / 2, 0, Math.max(0, hideWidth - radius / 2), 2);
                }
                if (squareTopLeft && fill != null) {
                    g.setColor(fill);
                    g.fillRect(0, 0, radius, radius);
                    g.setColor(stroke);
                    g.drawLine(0, 0, radius, 0);
                    g.drawLine(0, 0, 0, radius);
                }
            }
        } finally {
            g.dispose();
        }
        super.paintComponent(graphics);
    }
}
