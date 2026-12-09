package dev.saltupdater.ui;

import javax.swing.JPanel;
import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.MultipleGradientPaint;
import java.awt.RadialGradientPaint;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;

/** Recreated page backdrop matching the approved design's gradient and ribbon. */
public final class BackdropPanel extends JPanel {
    private final Theme theme;

    public BackdropPanel(Theme theme) {
        this.theme = theme;
        setOpaque(true);
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int width = Math.max(1, getWidth());
            int height = Math.max(1, getHeight());
            if (theme.dark) {
                paintDark(g, width, height);
                return;
            }
            g.setPaint(new GradientPaint(0, 0, new Color(0xE3, 0xEB, 0xFE),
                    0, height * 0.45f, new Color(0xF2, 0xEF, 0xFD)));
            g.fillRect(0, 0, width, height);
            g.setPaint(new GradientPaint(0, height * 0.42f, new Color(0xF2, 0xEF, 0xFD),
                    0, height, new Color(0xFA, 0xF8, 0xFE)));
            g.fillRect(0, (int) (height * 0.42), width, height);

            blob(g, (int) (width * 0.42), (int) (height * 0.04), (int) (width * 0.30),
                    new Color(0xC9, 0xD8, 0xFF), 120);
            blob(g, (int) (width * 0.90), (int) (height * 0.10), (int) (width * 0.30),
                    new Color(0xD9, 0xC0, 0xFF), 110);
            blob(g, (int) (width * 0.98), (int) (height * 0.55), (int) (width * 0.22),
                    new Color(0xFF, 0xD1, 0xE6), 80);
            blob(g, (int) (width * 0.55), height, (int) (width * 0.24),
                    new Color(0xC9, 0xD8, 0xFF), 70);

            ribbon(g, width, height);

            g.setColor(new Color(0xFF, 0xC2, 0xDE, 190));
            g.fillOval((int) (width * 0.86), (int) (height * 0.19), 10, 10);
        } finally {
            g.dispose();
        }
    }

    private void paintDark(Graphics2D g, int width, int height) {
        g.setPaint(new GradientPaint(0, 0, new Color(0x0E, 0x0F, 0x14),
                0, height * 0.45f, new Color(0x15, 0x12, 0x1D)));
        g.fillRect(0, 0, width, height);
        g.setPaint(new GradientPaint(0, height * 0.42f, new Color(0x15, 0x12, 0x1D),
                0, height, new Color(0x18, 0x14, 0x1F)));
        g.fillRect(0, (int) (height * 0.42), width, height);

        blob(g, (int) (width * 0.42), (int) (height * 0.04), (int) (width * 0.30),
                new Color(0x1C, 0x2B, 0x4D), 70);
        blob(g, (int) (width * 0.90), (int) (height * 0.10), (int) (width * 0.30),
                new Color(0x2A, 0x1E, 0x45), 64);
        blob(g, (int) (width * 0.98), (int) (height * 0.55), (int) (width * 0.22),
                new Color(0x3A, 0x1B, 0x2B), 42);
        blob(g, (int) (width * 0.55), height, (int) (width * 0.24),
                new Color(0x1C, 0x2B, 0x4D), 42);

        Path2D band = new Path2D.Double();
        band.moveTo(width * 0.55, -20);
        band.curveTo(width * 0.72, height * 0.10, width * 0.93, height * 0.18,
                width + 30, height * 0.42);
        band.lineTo(width + 30, height * 0.52);
        band.curveTo(width * 0.91, height * 0.30, width * 0.70, height * 0.20,
                width * 0.50, height * 0.06);
        band.closePath();
        g.setColor(new Color(255, 255, 255, 10));
        g.fill(band);

        Path2D violet = new Path2D.Double();
        violet.moveTo(width * 0.86, -20);
        violet.curveTo(width * 0.94, height * 0.10, width * 0.98, height * 0.15,
                width + 30, height * 0.30);
        violet.lineTo(width + 30, 0);
        violet.closePath();
        g.setColor(new Color(0xB4, 0xA8, 0xFF, 22));
        g.fill(violet);

        g.setColor(new Color(0xFF, 0xC2, 0xDE, 100));
        g.fillOval((int) (width * 0.86), (int) (height * 0.19), 10, 10);
    }

    private void blob(Graphics2D g, int cx, int cy, int r, Color color, int alpha) {
        Color solid = new Color(color.getRed(), color.getGreen(), color.getBlue(), alpha);
        Color clear = new Color(color.getRed(), color.getGreen(), color.getBlue(), 0);
        g.setPaint(new RadialGradientPaint(new Point2D.Float(cx, cy), Math.max(40, r),
                new float[]{0f, 0.55f, 1f}, new Color[]{solid, solid, clear},
                MultipleGradientPaint.CycleMethod.NO_CYCLE));
        g.fillOval(cx - r, cy - r, r * 2, r * 2);
    }

    private void ribbon(Graphics2D g, int width, int height) {
        Path2D band = new Path2D.Double();
        band.moveTo(width * 0.55, -20);
        band.curveTo(width * 0.72, height * 0.10, width * 0.93, height * 0.18,
                width + 30, height * 0.42);
        band.lineTo(width + 30, height * 0.52);
        band.curveTo(width * 0.91, height * 0.30, width * 0.70, height * 0.20,
                width * 0.50, height * 0.06);
        band.closePath();
        g.setColor(new Color(255, 255, 255, 55));
        g.fill(band);

        Path2D violet = new Path2D.Double();
        violet.moveTo(width * 0.86, -20);
        violet.curveTo(width * 0.94, height * 0.10, width * 0.98, height * 0.15,
                width + 30, height * 0.30);
        violet.lineTo(width + 30, 0);
        violet.closePath();
        g.setColor(new Color(0xB4, 0xA8, 0xFF, 35));
        g.fill(violet);
    }
}
