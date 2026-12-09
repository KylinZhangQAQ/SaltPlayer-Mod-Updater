package dev.saltupdater.ui;

import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;

/**
 * Four-edge resize support for the undecorated window.  Eight thin glass
 * strips live in the layered pane's drag layer so child components keep
 * receiving their own mouse events.
 */
public final class WindowEdgeResizer {
    private static final int EDGE = 4;
    private static final int CORNER = 10;

    private WindowEdgeResizer() {
    }

    public static void install(JFrame frame) {
        JComponent layer = frame.getLayeredPane();
        int[] cursors = {
                Cursor.N_RESIZE_CURSOR, Cursor.S_RESIZE_CURSOR,
                Cursor.W_RESIZE_CURSOR, Cursor.E_RESIZE_CURSOR,
                Cursor.NW_RESIZE_CURSOR, Cursor.NE_RESIZE_CURSOR,
                Cursor.SW_RESIZE_CURSOR, Cursor.SE_RESIZE_CURSOR
        };
        for (int i = 0; i < 8; i++) {
            Strip strip = new Strip(frame, i, cursors[i]);
            layer.add(strip, Integer.valueOf(javax.swing.JLayeredPane.DRAG_LAYER));
            strip.setVisible(true);
        }
        frame.addComponentListener(new java.awt.event.ComponentAdapter() {
            @Override
            public void componentResized(java.awt.event.ComponentEvent event) {
                layout(frame);
            }
        });
        SwingUtilities.invokeLater(() -> layout(frame));
    }

    private static void layout(JFrame frame) {
        JComponent layer = frame.getLayeredPane();
        int width = layer.getWidth();
        int height = layer.getHeight();
        for (Component child : layer.getComponents()) {
            if (!(child instanceof Strip strip)) {
                continue;
            }
            int i = strip.index;
            switch (i) {
                case 0 -> strip.setBounds(CORNER, 0, Math.max(0, width - CORNER * 2), EDGE);
                case 1 -> strip.setBounds(CORNER, height - EDGE, Math.max(0, width - CORNER * 2), EDGE);
                case 2 -> strip.setBounds(0, CORNER, EDGE, Math.max(0, height - CORNER * 2));
                case 3 -> strip.setBounds(width - EDGE, CORNER, EDGE, Math.max(0, height - CORNER * 2));
                case 4 -> strip.setBounds(0, 0, CORNER, CORNER);
                case 5 -> strip.setBounds(width - CORNER, 0, CORNER, CORNER);
                case 6 -> strip.setBounds(0, height - CORNER, CORNER, CORNER);
                default -> strip.setBounds(width - CORNER, height - CORNER, CORNER, CORNER);
            }
        }
    }

    private static final class Strip extends JComponent {
        private final JFrame frame;
        private final int index;
        private Point start;
        private Rectangle startBounds;

        Strip(JFrame frame, int index, int cursor) {
            this.frame = frame;
            this.index = index;
            setOpaque(false);
            setCursor(Cursor.getPredefinedCursor(cursor));
            addMouseListener(new MouseAdapter() {
                @Override
                public void mousePressed(MouseEvent event) {
                    start = event.getLocationOnScreen();
                    startBounds = frame.getBounds();
                }
            });
            addMouseMotionListener(new MouseAdapter() {
                @Override
                public void mouseDragged(MouseEvent event) {
                    if (start == null || startBounds == null || frame.getExtendedState() == JFrame.MAXIMIZED_BOTH) {
                        return;
                    }
                    Point now = event.getLocationOnScreen();
                    int dx = now.x - start.x;
                    int dy = now.y - start.y;
                    Rectangle bounds = new Rectangle(startBounds);
                    boolean west = index == 2 || index == 4 || index == 6;
                    boolean east = index == 3 || index == 5 || index == 7;
                    boolean north = index == 0 || index == 4 || index == 5;
                    boolean south = index == 1 || index == 6 || index == 7;
                    if (west) {
                        bounds.x = startBounds.x + dx;
                        bounds.width = startBounds.width - dx;
                    }
                    if (east) {
                        bounds.width = startBounds.width + dx;
                    }
                    if (north) {
                        bounds.y = startBounds.y + dy;
                        bounds.height = startBounds.height - dy;
                    }
                    if (south) {
                        bounds.height = startBounds.height + dy;
                    }
                    if (bounds.width < 1000 || bounds.height < 680) {
                        return;
                    }
                    frame.setBounds(bounds);
                }
            });
        }
    }
}
