package dev.saltupdater.ui;

import javax.swing.JComponent;
import javax.swing.Timer;
import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.geom.Area;
import java.awt.geom.RoundRectangle2D;

/** Rounded, artifact-free progress bar for the download manager. */
public final class RoundedProgressBar extends JComponent {
    private final Theme theme;
    private final Timer animation;
    private int value;
    private boolean indeterminate;
    private float phase;

    public RoundedProgressBar(Theme theme) {
        this.theme = theme;
        setOpaque(false);
        animation = new Timer(35, event -> {
            phase += 2.2f;
            if (phase > 160) {
                phase = -40;
            }
            repaint();
        });
        setPreferredSize(new java.awt.Dimension(0, 6));
        setMaximumSize(new java.awt.Dimension(Integer.MAX_VALUE, 6));
    }

    public void setValue(int value) {
        this.value = Math.max(0, Math.min(100, value));
        repaint();
    }

    public void setIndeterminate(boolean indeterminate) {
        this.indeterminate = indeterminate;
        if (indeterminate && isShowing()) {
            animation.start();
        } else {
            animation.stop();
        }
        repaint();
    }

    @Override
    public void addNotify() {
        super.addNotify();
        if (indeterminate) {
            animation.start();
        }
    }

    @Override
    public void removeNotify() {
        animation.stop();
        super.removeNotify();
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            int width = getWidth();
            int height = getHeight();
            if (width <= 0 || height <= 0) {
                return;
            }
            int arc = height;
            Shape old = g.getClip();
            Area area = new Area(new RoundRectangle2D.Float(0, 0, width, height, arc, arc));
            if (old != null) {
                area.intersect(new Area(old));
            }
            g.setClip(area);
            g.setColor(theme.alpha(theme.accentBlue, 34));
            g.fillRect(0, 0, width, height);

            if (indeterminate) {
                int segment = Math.max(36, width / 4);
                int x = Math.round(phase);
                if (x < -segment) {
                    x = width;
                }
                g.setPaint(new GradientPaint(x, 0, theme.alpha(theme.accentBlue, 0),
                        x + segment, 0, theme.accentBlue));
                g.fillRect(x, 0, segment, height);
            } else if (value > 0) {
                int fill = Math.max(height, Math.round(width * value / 100f));
                g.setPaint(new GradientPaint(0, 0, theme.accentBlue,
                        Math.max(1, fill), 0, theme.pink));
                g.fillRect(0, 0, Math.min(width, fill), height);
            }
            g.setClip(old);
        } finally {
            g.dispose();
        }
    }
}
