package dev.saltupdater.ui;

import javax.swing.JPanel;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.util.function.Consumer;

/** Two independent tab cards with a 3px active underline. */
public final class TabStrip extends JPanel {
    private static final int GAP = 10;
    private static final int ICON_SIZE = 18;
    private static final int ICON_GAP = 8;
    private static final int SIDE_PADDING = 20;

    private final Theme theme;
    private final Consumer<Boolean> onChange;
    private final int tabWidth;
    private boolean installed = true;
    private int hoverIndex = -1;

    public TabStrip(Theme theme, Consumer<Boolean> onChange) {
        this.theme = theme;
        this.onChange = onChange;
        java.awt.FontMetrics metrics = getFontMetrics(theme.bodyBold);
        int textWidth = Math.max(metrics.stringWidth("已安装插件"),
                metrics.stringWidth("插件市场"));
        tabWidth = SIDE_PADDING * 2 + ICON_SIZE + ICON_GAP + textWidth;
        setOpaque(false);
        setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
    }

    @Override
    public java.awt.Dimension getPreferredSize() {
        return new java.awt.Dimension(tabWidth * 2 + GAP, 60);
    }

    public void setHoverIndex(int index) {
        if (hoverIndex != index) {
            hoverIndex = index;
            repaint();
        }
    }

    public void selectIndex(int index) {
        boolean next = index == 0;
        if (next != installed) {
            installed = next;
            onChange.accept(next);
            repaint();
        }
    }

    public int tabWidth() {
        return tabWidth;
    }

    public int tabGap() {
        return GAP;
    }

    public boolean installedSelected() {
        return installed;
    }

    public int hoveredIndex() {
        return hoverIndex;
    }

    public void setSelected(boolean installed) {
        this.installed = installed;
        repaint();
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                    RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            card(g, 0, tabWidth, "已安装插件", installed, Icons.Glyph.CUBE, 0);
            card(g, tabWidth + GAP, tabWidth, "插件市场", !installed, Icons.Glyph.SHOP, 1);

        } finally {
            g.dispose();
        }
    }

    private void card(Graphics2D g, int x, int width, String label, boolean active,
                      Icons.Glyph glyph, int index) {
        int height = getHeight() - 1;
        boolean hover = hoverIndex == index && !active;
        // TabbedLeftCard owns the tab/background silhouette. This layer only
        // paints the label, icon and active underline.
        Color color = active ? theme.text : theme.alpha(theme.textFaint, hover ? 255 : 210);
        g.setFont(theme.bodyBold);
        g.setColor(color);
        java.awt.FontMetrics metrics = g.getFontMetrics();
        int contentWidth = ICON_SIZE + ICON_GAP + metrics.stringWidth(label);
        int contentX = x + (width - contentWidth) / 2;
        int iconX = contentX + ICON_SIZE / 2;
        int centerY = height / 2;
        Color iconColor = active ? theme.accentBlue : theme.alpha(theme.textFaint, 200);
        if (glyph == Icons.Glyph.CUBE) {
            Icons.cube(g, iconX, centerY, ICON_SIZE / 2, iconColor);
        } else {
            Icons.shop(g, iconX, centerY, ICON_SIZE / 2, iconColor);
        }
        g.setColor(color);
        g.drawString(label, contentX + ICON_SIZE + ICON_GAP, centerY + 7);
        if (active) {
            g.setColor(theme.accentBlue);
            g.fillRoundRect(contentX, height - 3, contentWidth, 3, 2, 2);
        }
    }
}
