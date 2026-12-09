package dev.saltupdater.ui;

import javax.swing.BorderFactory;
import javax.swing.JComponent;
import javax.swing.JPanel;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;

/** Left card with a body rectangle and two tabs protruding above it. */
public final class TabbedLeftCard extends JPanel {
    private final Theme theme;
    private final TabStrip tabs;
    private int hoverIndex = -1;

    public TabbedLeftCard(Theme theme, TabStrip tabs, JComponent content) {
        this.theme = theme;
        this.tabs = tabs;
        setLayout(new BorderLayout());
        setOpaque(false);
        JPanel header = new JPanel(new BorderLayout());
        header.setOpaque(false);
        header.setBorder(BorderFactory.createEmptyBorder(10, 18, 0, 18));
        header.add(tabs, BorderLayout.WEST);
        MouseAdapter tabMouse = new MouseAdapter() {
            @Override
            public void mouseEntered(MouseEvent event) {
                updateHover(event.getX());
            }

            @Override
            public void mouseMoved(MouseEvent event) {
                updateHover(event.getX());
            }

            @Override
            public void mouseExited(MouseEvent event) {
                updateHover(-1);
            }

            @Override
            public void mouseClicked(MouseEvent event) {
                int index = tabIndexAt(event.getX());
                if (index >= 0) {
                    tabs.selectIndex(index);
                    updateHover(event.getX());
                }
            }
        };
        tabs.addMouseListener(tabMouse);
        tabs.addMouseMotionListener(tabMouse);
        add(header, BorderLayout.NORTH);
        add(content, BorderLayout.CENTER);
        setPreferredSize(new Dimension(0, 0));
    }

    private int tabIndexAt(int x) {
        if (x < 0) {
            return -1;
        }
        int width = tabs.tabWidth();
        if (x < width) {
            return 0;
        }
        return x < width * 2 + tabs.tabGap() ? 1 : -1;
    }

    private void updateHover(int x) {
        int next = tabIndexAt(x);
        if (next != hoverIndex) {
            hoverIndex = next;
            tabs.setHoverIndex(next);
            repaint();
        }
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int width = getWidth();
            int height = getHeight();
            if (width <= 0 || height <= 0) {
                return;
            }
            int tabY = tabs.getY();
            int tabHeight = tabs.getHeight();
            int tabLeft = tabs.getX();
            int tabWidth = tabs.tabWidth();
            int gap = tabs.tabGap();
            double bodyTop = Math.max(36, tabY + tabHeight * 0.60);
            bodyTop = Math.min(bodyTop, height - 30);
            double firstLeft = tabLeft;
            double firstRight = tabLeft + tabWidth;
            double secondLeft = firstRight + gap;
            double secondRight = secondLeft + tabWidth;
            double tabTop = tabY;
            double radius = 24;
            double tabRadius = 20;
            double inset = 0.5;
            // Keep the top-left body corner outside the first tab's footprint.
            // A 24px corner is wider than the 18px header inset, which made the
            // outline run back into the tab silhouette.
            double topLeftRadius = Math.min(radius, Math.max(8, firstLeft - inset - 1));

            Path2D.Double path = new Path2D.Double();
            path.moveTo(inset, bodyTop + topLeftRadius);
            path.quadTo(inset, bodyTop, inset + topLeftRadius, bodyTop);
            path.lineTo(firstLeft, bodyTop);
            path.lineTo(firstLeft, tabTop + tabRadius);
            path.quadTo(firstLeft, tabTop, firstLeft + tabRadius, tabTop);
            path.lineTo(firstRight - tabRadius, tabTop);
            path.quadTo(firstRight, tabTop, firstRight, tabTop + tabRadius);
            path.lineTo(firstRight, bodyTop);
            path.lineTo(secondLeft, bodyTop);
            path.lineTo(secondLeft, tabTop + tabRadius);
            path.quadTo(secondLeft, tabTop, secondLeft + tabRadius, tabTop);
            path.lineTo(secondRight - tabRadius, tabTop);
            path.quadTo(secondRight, tabTop, secondRight, tabTop + tabRadius);
            path.lineTo(secondRight, bodyTop);
            path.lineTo(width - inset - radius, bodyTop);
            path.quadTo(width - inset, bodyTop, width - inset, bodyTop + radius);
            path.lineTo(width - inset, height - inset - radius);
            path.quadTo(width - inset, height - inset, width - inset - radius, height - inset);
            path.lineTo(inset + radius, height - inset);
            path.quadTo(inset, height - inset, inset, height - inset - radius);
            path.closePath();

            g.setColor(theme.surfaceStrong);
            g.fill(path);
            int selected = tabs.installedSelected() ? 0 : 1;
            for (int index = 0; index < 2; index++) {
                if (index == selected) {
                    continue;
                }
                int x = tabLeft + index * (tabWidth + gap);
                boolean hover = hoverIndex == index;
                double bottom = hover ? tabY + tabHeight : bodyTop;
                if (bottom > tabY) {
                    Path2D.Double tint = new Path2D.Double();
                    tint.moveTo(x + 20, tabY);
                    tint.lineTo(x + tabWidth - 20, tabY);
                    tint.quadTo(x + tabWidth, tabY, x + tabWidth, tabY + 20);
                    tint.lineTo(x + tabWidth, bottom);
                    tint.lineTo(x, bottom);
                    tint.lineTo(x, tabY + 20);
                    tint.quadTo(x, tabY, x + 20, tabY);
                    tint.closePath();
                    g.setColor(theme.alpha(theme.surfaceAlt, hover ? 110 : 55));
                    g.fill(tint);
                }
            }
            g.setColor(theme.border);
            g.setStroke(new BasicStroke(1f));
            g.draw(path);
        } finally {
            g.dispose();
        }
    }
}
