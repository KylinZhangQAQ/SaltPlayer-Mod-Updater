package dev.saltupdater.ui;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;

/** Vector glyphs shared by the P0 shell. */
public final class Icons {
    public enum Glyph {
        CUBE, SHOP
    }

    private Icons() {
    }

    /** Font-independent status dot. */
    public static javax.swing.Icon dot(final Color color, final int size) {
        return new javax.swing.Icon() {
            @Override
            public void paintIcon(java.awt.Component component, java.awt.Graphics graphics,
                                  int x, int y) {
                java.awt.Graphics2D g = (java.awt.Graphics2D) graphics.create();
                try {
                    g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING,
                            java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
                    g.setColor(color);
                    g.fillOval(x, y, size, size);
                } finally {
                    g.dispose();
                }
            }

            @Override
            public int getIconWidth() {
                return size;
            }

            @Override
            public int getIconHeight() {
                return size;
            }
        };
    }

    public static void stroke(Graphics2D g, Color color, float width) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(color);
        g.setStroke(new BasicStroke(width, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
    }

    public static void puzzle(Graphics2D g, int x, int y, int size) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setPaint(new java.awt.GradientPaint(x, y, new Color(0x5B, 0x8C, 0xFF),
                x + size, y + size, new Color(0xFF, 0x9B, 0xC8)));
        int gap = Math.max(2, size / 20);
        int half = (size - gap) / 2;
        int radius = Math.max(4, size / 8);
        g.fillRoundRect(x, y, half, half, radius, radius);
        g.fillRoundRect(x + half + gap, y, half, half, radius, radius);
        g.fillRoundRect(x, y + half + gap, half, half, radius, radius);
        g.setColor(new Color(255, 255, 255, 185));
        g.fillOval(x + size / 2 - size / 10, y + half - size / 10, size / 5, size / 5);
        g.setColor(new Color(0xA4, 0x6B, 0xFF));
        g.fillRoundRect(x + half + gap, y + half + gap, half, half, radius, radius);
        g.setColor(new Color(255, 255, 255, 110));
        g.fillOval(x + size / 8, y + size / 8, size / 7, size / 7);
    }

    public static void gear(Graphics2D g, int cx, int cy, int r, Color color) {
        stroke(g, color, 1.6f);
        g.drawOval(cx - r, cy - r, r * 2, r * 2);
        g.fillOval(cx - 2, cy - 2, 4, 4);
        for (int i = 0; i < 8; i++) {
            double a = Math.PI * i / 4;
            g.drawLine(cx + (int) Math.round(Math.cos(a) * r), cy + (int) Math.round(Math.sin(a) * r),
                    cx + (int) Math.round(Math.cos(a) * (r + 3)), cy + (int) Math.round(Math.sin(a) * (r + 3)));
        }
    }

    public static void refresh(Graphics2D g, int cx, int cy, int r, Color color) {
        stroke(g, color, 1.7f);
        g.drawArc(cx - r, cy - r, r * 2, r * 2, 35, 285);
        Path2D arrow = new Path2D.Double();
        double a = Math.toRadians(35);
        int x = cx + (int) Math.round(Math.cos(a) * r);
        int y = cy - (int) Math.round(Math.sin(a) * r);
        arrow.moveTo(x + 2, y - 4);
        arrow.lineTo(x + 7, y + 1);
        arrow.lineTo(x, y + 4);
        arrow.closePath();
        g.fill(arrow);
    }

    public static void checklist(Graphics2D g, int cx, int cy, int r, Color color) {
        stroke(g, color, 1.5f);
        g.drawRoundRect(cx - r, cy - r, r * 2, r * 2, 4, 4);
        g.drawLine(cx - r + 4, cy - 2, cx - 2, cy + 2);
        g.drawLine(cx - 2, cy + 2, cx + r - 4, cy - 4);
        g.drawLine(cx - 3, cy + 6, cx + r - 5, cy + 6);
    }

    public static void cube(Graphics2D g, int cx, int cy, int r, Color color) {
        stroke(g, color, 1.6f);
        Path2D p = new Path2D.Double();
        p.moveTo(cx, cy - r);
        p.lineTo(cx + r, cy - r / 2);
        p.lineTo(cx + r, cy + r / 2);
        p.lineTo(cx, cy + r);
        p.lineTo(cx - r, cy + r / 2);
        p.lineTo(cx - r, cy - r / 2);
        p.closePath();
        g.draw(p);
        g.drawLine(cx, cy - r, cx, cy);
        g.drawLine(cx, cy, cx + r, cy - r / 2);
        g.drawLine(cx, cy, cx - r, cy - r / 2);
    }

    public static void shop(Graphics2D g, int cx, int cy, int r, Color color) {
        stroke(g, color, 1.6f);
        g.drawRoundRect(cx - r, cy - r + 3, r * 2, r * 2 - 3, 4, 4);
        g.drawArc(cx - r / 2, cy - r - 1, r, r, 0, 180);
    }

    public static void search(Graphics2D g, int cx, int cy, int r, Color color) {
        stroke(g, color, 1.7f);
        g.drawOval(cx - r, cy - r, r * 2, r * 2);
        g.drawLine(cx + r - 2, cy + r - 2, cx + r + 4, cy + r + 4);
    }

    public static void play(Graphics2D g, int cx, int cy, int r, Color color) {
        g.setColor(color);
        Path2D p = new Path2D.Double();
        p.moveTo(cx - r / 2, cy - r);
        p.lineTo(cx + r, cy);
        p.lineTo(cx - r / 2, cy + r);
        p.closePath();
        g.fill(p);
    }

    public static void trash(Graphics2D g, int cx, int cy, int r, Color color) {
        stroke(g, color, 1.6f);
        g.drawLine(cx - r, cy - r + 2, cx + r, cy - r + 2);
        g.drawRoundRect(cx - r + 2, cy - r + 4, r * 2 - 4, r * 2 - 4, 3, 3);
        g.drawLine(cx - 3, cy - r - 1, cx + 3, cy - r - 1);
    }
}
