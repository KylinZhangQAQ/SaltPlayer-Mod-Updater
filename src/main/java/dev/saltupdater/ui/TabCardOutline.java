package dev.saltupdater.ui;

import javax.swing.JComponent;
import java.awt.BasicStroke;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;

/** Draws the merged silhouette of the two tabs and the left content card. */
public final class TabCardOutline extends JComponent {
    private final Theme theme;
    private final TabStrip tabs;
    private final JComponent card;

    public TabCardOutline(Theme theme, TabStrip tabs, JComponent card) {
        this.theme = theme;
        this.tabs = tabs;
        this.card = card;
        setOpaque(false);
        setFocusable(false);
    }

    @Override
    public boolean contains(int x, int y) {
        return false;
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        paintOn(graphics, this);
    }

    public void paintOn(Graphics graphics, java.awt.Component host) {
        if (!tabs.isShowing() || card.getWidth() <= 0 || card.getHeight() <= 0) {
            return;
        }
        Point tabPoint = javax.swing.SwingUtilities.convertPoint(tabs, 0, 0, host);
        Point cardPoint = javax.swing.SwingUtilities.convertPoint(card, 0, 0, host);
        int tabWidth = tabs.tabWidth();
        int gap = tabs.tabGap();
        int tabTop = tabPoint.y;
        int tabBottom = tabTop + tabs.getHeight();
        int cardLeft = cardPoint.x;
        int cardTop = cardPoint.y;
        int cardRight = cardPoint.x + card.getWidth();
        int cardBottom = cardPoint.y + card.getHeight();
        if (cardTop < tabBottom) {
            cardTop = tabBottom;
        }

        double tabRadius = 20;
        double cardRadius = 24;
        double inset = 0.5;
        double firstLeft = tabPoint.x + inset;
        double firstRight = tabPoint.x + tabWidth - inset;
        double secondLeft = tabPoint.x + tabWidth + gap + inset;
        double secondRight = tabPoint.x + tabWidth * 2 + gap - inset;

        Path2D.Double path = new Path2D.Double();
        path.moveTo(cardLeft + inset, cardBottom - cardRadius);
        path.lineTo(cardLeft + inset, cardTop);
        path.lineTo(firstLeft, tabTop + tabRadius);
        path.quadTo(firstLeft, tabTop, firstLeft + tabRadius, tabTop);
        path.lineTo(firstRight - tabRadius, tabTop);
        path.quadTo(firstRight, tabTop, firstRight, tabTop + tabRadius);
        path.lineTo(firstRight, cardTop);
        path.lineTo(secondLeft, cardTop);
        path.lineTo(secondLeft, tabTop + tabRadius);
        path.quadTo(secondLeft, tabTop, secondLeft + tabRadius, tabTop);
        path.lineTo(secondRight - tabRadius, tabTop);
        path.quadTo(secondRight, tabTop, secondRight, tabTop + tabRadius);
        path.lineTo(secondRight, cardTop);
        path.lineTo(cardRight - cardRadius, cardTop);
        path.quadTo(cardRight, cardTop, cardRight, cardTop + cardRadius);
        path.lineTo(cardRight, cardBottom - cardRadius);
        path.quadTo(cardRight, cardBottom, cardRight - cardRadius, cardBottom);
        path.lineTo(cardLeft + cardRadius, cardBottom);
        path.quadTo(cardLeft, cardBottom, cardLeft, cardBottom - cardRadius);
        path.closePath();

        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,
                    RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(theme.border);
            g.setStroke(new BasicStroke(1f));
            g.draw(path);
        } finally {
            g.dispose();
        }
    }
}
