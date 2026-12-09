package dev.saltupdater.ui;

import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseMotionAdapter;

/** Subtle bottom-right resize grip for the undecorated plugin center. */
public final class ResizeGrip extends JComponent {
    private final javax.swing.JFrame window;
    private final Theme theme;
    private java.awt.Point start;
    private java.awt.Dimension size;

    public ResizeGrip(javax.swing.JFrame window, Theme theme) {
        this.window = window;
        this.theme = theme;
        setPreferredSize(new java.awt.Dimension(14, 14));
        setCursor(Cursor.getPredefinedCursor(Cursor.SE_RESIZE_CURSOR));
        addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent event) {
                start = event.getLocationOnScreen();
                size = window.getSize();
            }
        });
        addMouseMotionListener(new MouseMotionAdapter() {
            @Override
            public void mouseDragged(MouseEvent event) {
                if (start == null || size == null) {
                    return;
                }
                int dx = event.getLocationOnScreen().x - start.x;
                int dy = event.getLocationOnScreen().y - start.y;
                window.setSize(Math.max(window.getMinimumSize().width, size.width + dx),
                        Math.max(window.getMinimumSize().height, size.height + dy));
            }
        });
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(theme.alpha(theme.muted, 150));
            g.setStroke(new BasicStroke(1.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            for (int i = 0; i < 3; i++) {
                int offset = 3 + i * 4;
                g.drawLine(getWidth() - offset, getHeight() - 2,
                        getWidth() - 2, getHeight() - offset);
            }
        } finally {
            g.dispose();
        }
    }
}
