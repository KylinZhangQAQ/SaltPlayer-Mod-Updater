package dev.saltupdater.ui;

import javax.swing.JPanel;
import javax.swing.Scrollable;
import java.awt.Dimension;
import java.awt.LayoutManager;
import java.awt.Rectangle;

/** Panel that always tracks the viewport width, preventing horizontal clipping. */
public class ScrollablePanel extends JPanel implements Scrollable {
    private final boolean fillViewportHeight;
    public ScrollablePanel() {
        super();
        this.fillViewportHeight = false;
    }

    public ScrollablePanel(LayoutManager layout) {
        super(layout);
        this.fillViewportHeight = false;
    }

    public ScrollablePanel(LayoutManager layout, boolean fillViewportHeight) {
        super(layout);
        this.fillViewportHeight = fillViewportHeight;
    }

    @Override
    public Dimension getPreferredSize() {
        Dimension preferred = super.getPreferredSize();
        if (fillViewportHeight && getParent() != null) {
            preferred.height = Math.max(preferred.height, getParent().getHeight());
        }
        return preferred;
    }

    @Override
    public Dimension getPreferredScrollableViewportSize() {
        return getPreferredSize();
    }

    @Override
    public int getScrollableUnitIncrement(Rectangle visibleRect, int orientation, int direction) {
        return Math.max(16, Math.min(44, ScrollSpec.unitIncrement() / 3));
    }

    @Override
    public int getScrollableBlockIncrement(Rectangle visibleRect, int orientation, int direction) {
        return Math.max(24, visibleRect.height - 24);
    }

    @Override
    public boolean getScrollableTracksViewportWidth() {
        return true;
    }

    @Override
    public boolean getScrollableTracksViewportHeight() {
        return false;
    }
}
